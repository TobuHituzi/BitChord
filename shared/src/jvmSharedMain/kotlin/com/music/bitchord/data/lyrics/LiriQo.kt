package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

/**
 * Lyrics from LiriQo, an aggregator that fans one query out to several lyric
 * databases and answers with every hit it got.
 *
 * Worth a place of its own for the Japanese catalogue the Apple and Korean
 * hosts are thin on, and because it sometimes carries a timing — character,
 * word or line — that none of the hosts this app already asks produced. It is
 * a relay rather than an authority, though: the names it returns are its
 * upstreams' names, so the choosing below is as strict as any direct
 * provider's. The aggregate's own idea of "best" is whatever its sources
 * ranked first, and a near title is exactly how the wrong song's words arrive.
 *
 * One GET. `full=1` asks for the whole candidate list instead of the server's
 * pick, and the duration, where we have one, narrows the upstream search to
 * the right edit.
 */
object LiriQo {

    private const val ENDPOINT = "https://api.liriqo-alfarrizi.my.id/v1/lyrics"

    private const val PETITLYRICS = "petitlyrics"

    /**
     * One upstream answer. [timed] and its [TimedLine.words] can be absent,
     * hence the nullability: relays are not consistent about sending an empty
     * array and a missing field the same way.
     */
    @Serializable
    data class Track(
        val provider: String = "",
        val upstreamProvider: String? = null,
        val syncLevel: String? = null,
        val title: String? = null,
        val artist: String? = null,
        val timed: List<TimedLine>? = null,
    )

    /** One line as the upstream timed it. All times are milliseconds. */
    @Serializable
    data class TimedLine(
        val text: String? = null,
        val start: Long = 0L,
        val end: Long = 0L,
        val words: List<TimedWord>? = null,
    )

    /** One timed word or syllable; which of the two differs by upstream. */
    @Serializable
    data class TimedWord(
        val text: String = "",
        val start: Long = 0L,
        val end: Long = 0L,
    )

    @Serializable
    private data class Response(
        val primary: Track? = null,
        val tracks: List<Track>? = null,
    )

    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val url = ENDPOINT.toHttpUrl().newBuilder()
                .addQueryParameter("title", title)
                .addQueryParameter("artist", artist)
                .addQueryParameter("full", "1")
                .apply {
                    if (durationMs > 0) {
                        addQueryParameter("duration", (durationMs / 1_000).toString())
                    }
                }
                .build()
            val body = lyricsGet(url.toString()) ?: return@withContext null
            // A body that will not parse is a miss like any other; an upstream
            // changing the shape of its JSON must not take the panel down with
            // it, only hand the track to the next source.
            val track = best(parseResponse(body), title, artist) ?: return@withContext null
            toLyricLines(track)
        }

    /**
     * The candidate tracks in a response, the publisher's own pick included.
     *
     * `primary` is what the service would have returned on its own and is
     * usually repeated in `tracks`, so it is a candidate rather than a separate
     * answer; deduping keeps it from competing with itself.
     */
    fun parseResponse(body: String): List<Track> {
        val response = runCatching { lyricsJson.decodeFromString<Response>(body) }.getOrNull()
            ?: return emptyList()
        return (listOfNotNull(response.primary) + response.tracks.orEmpty()).distinct()
    }

    /** How closely [candidate] names [target]; see [nameMatchScore]. */
    fun matchScore(candidate: String?, target: String): Int = nameMatchScore(candidate, target)

    /**
     * The candidate worth fetching, or null when none of them names this song.
     *
     * Timed lines are a precondition: an untimed track has nothing to give a
     * player that highlights as it sings. A title that does not match rejects
     * the track outright, and so does an artist that names somebody else — an
     * aggregate will happily return a cover under the right title. A missing
     * artist is not held against the track, because the name it would be
     * compared against is often romanised while the catalogue's is not, and
     * refusing those would cost real Japanese hits.
     *
     * The weights order the things that matter: the title beyond everything,
     * the artist as confirmation, the sync level as the tie-break, and a
     * half-point for PetitLyrics because it is the upstream with the deepest
     * Japanese catalogue — enough to settle an exact tie, not enough to
     * outrank a better name.
     */
    fun best(tracks: List<Track>, title: String, artist: String): Track? =
        tracks.mapNotNull { track -> score(track, title, artist)?.let { track to it } }
            .maxByOrNull { it.second }
            ?.first

    private fun score(track: Track, title: String, artist: String): Double? {
        if (track.timed.orEmpty().none { it.hasText() }) return null
        val titleScore = matchScore(track.title, title)
        if (titleScore < 0) return null
        val artistScore = matchScore(track.artist, artist)
        if (!track.artist.isNullOrBlank() && artistScore < 0) return null
        val score = titleScore * 10 + maxOf(artistScore, 0) * 3 + syncRank(track.syncLevel)
        return score + if (track.provider.equals(PETITLYRICS, ignoreCase = true)) 0.5 else 0.0
    }

    private fun syncRank(level: String?): Int = when (level?.lowercase(Locale.ROOT)) {
        "character" -> 3
        "word" -> 2
        "line" -> 1
        else -> 0
    }

    /**
     * The timed lines of [track], or null when it has none that can be shown.
     *
     * A line's own text wins over its words' text: the line is what was
     * written, and re-joining its words with spaces would rewrite a Japanese
     * line that never had them. Where the upstream sent no line text, the
     * words are joined as they came, for the same reason.
     *
     * The words are kept only when each one really does appear in that text,
     * in order, one after the other. An upstream that stamps syllables but
     * writes the line slightly differently would otherwise put the sweep on
     * the wrong characters for the whole song — a worse outcome than the line
     * merely highlighting whole.
     */
    fun toLyricLines(track: Track): List<LyricLine>? {
        val lines = track.timed.orEmpty().mapNotNull { timed ->
            val words = timed.words.orEmpty().mapNotNull { word ->
                val text = word.text.trim()
                if (text.isEmpty()) return@mapNotNull null
                LyricWord(word.start, maxOf(word.start, word.end), text)
            }
            val text = timed.text?.trim().takeUnless { it.isNullOrEmpty() }
                ?: words.joinToString("") { it.text }
            if (text.isEmpty()) return@mapNotNull null
            LyricLine(
                timeMs = timed.start,
                text = text,
                words = words.takeIf { it.isNotEmpty() && it.inOrderIn(text) }.orEmpty(),
                sungUntilMs = timed.end.takeIf { it > timed.start },
            )
        }.sortedBy { it.timeMs }
        return lines.takeIf { it.isNotEmpty() }
    }

    /** Whether these words occur in [line] in order, without overlapping. */
    private fun List<LyricWord>.inOrderIn(line: String): Boolean {
        var offset = 0
        for (word in this) {
            val at = line.indexOf(word.text, offset)
            if (at < 0) return false
            offset = at + word.text.length
        }
        return true
    }

    /** Whether this line has anything to put on screen. */
    private fun TimedLine.hasText(): Boolean =
        !text.isNullOrBlank() || words.orEmpty().any { it.text.isNotBlank() }
}
