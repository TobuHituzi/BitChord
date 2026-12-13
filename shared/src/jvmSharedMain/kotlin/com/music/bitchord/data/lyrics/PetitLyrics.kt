package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Plain-text lyrics from petitlyrics.com — the deepest Japanese catalogue of
 * the sources here, and the one that carries the songs under their own
 * Japanese titles where the romanised names the player has would miss.
 *
 * The site has no public API, so a lookup follows its own web client. A search
 * page names the lyric pages; visiting the winning one seeds the session's
 * cookies; then that page's ajax endpoint hands over the words, base64-encoded
 * one line per JSON element. The endpoint checks a CSRF token read out of the
 * site's script, which is cached in the object: the script is a whole file and
 * the token does not change while it is accepted. A stale copy is answered
 * with 400, which is the one failure worth retrying — refresh the token and
 * ask once more.
 *
 * No timestamps anywhere, so this is one of the plain-text fallbacks and
 * [LyricsRepository] starts it only when nothing timed has answered.
 */
object PetitLyrics {

    private const val BASE = "https://petitlyrics.com"

    private const val BAD_REQUEST = 400

    /** In the same spirit as [LyricsHttp]'s one request; this lookup makes three. */
    private const val CALL_TIMEOUT_SECONDS = 6L
    private const val CONNECT_TIMEOUT_SECONDS = 3L

    /**
     * Derived from the shared client like [LyricsHttp]'s, so DNS and the
     * connection pool stay common and only the deadline and the cookies, which
     * belong to this one lookup, differ.
     */
    private val httpClient by lazy {
        Http.client.newBuilder()
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    /**
     * The CSRF token last read from `lib/pl-lib.js`.
     *
     * Kept between lookups because the script that carries it is a whole file
     * and the token does not change between the three requests of a session.
     * A token that has gone stale is what an HTTP 400 means, and that path
     * refreshes this and asks once more.
     */
    @Volatile
    private var cachedToken: String? = null

    /** One search result: the lyric page's id, and the names it is filed under. */
    data class Hit(val id: String, val title: String, val artist: String)

    suspend fun lyrics(title: String, artist: String): List<LyricLine>? = withContext(Dispatchers.IO) {
        // Every way this can go wrong — a page that moved, a token that will
        // not parse, an upstream that is simply down — is the same answer to
        // the caller: no lyrics, try the next source.
        runCatching { lookup(title, artist) }.getOrNull()
    }

    private fun lookup(title: String, artist: String): List<LyricLine>? {
        val client = httpClient.newBuilder().cookieJar(SessionCookies()).build()
        val hit = bestHit(search(client, title, artist), title, artist) ?: return null

        val token = csrfToken(client) ?: return null
        // Not for the HTML. Visiting the page is what gives the session the
        // cookies the ajax endpoint checks the token against.
        get(client, "$BASE/lyrics/${hit.id}".toHttpUrl())

        val body = requestLyrics(client, hit.id, token) ?: return null
        return parseLines(body)
    }

    /**
     * The ajax call, with the one retry the protocol has.
     *
     * A token minted against another visit is answered 400; refreshing it is
     * cheap and the second ask is the difference between lyrics and a miss.
     */
    private fun requestLyrics(client: OkHttpClient, id: String, token: String): String? {
        var result = postLyrics(client, id, token)
        if (result.code == BAD_REQUEST) {
            val refreshed = csrfToken(client, refresh = true) ?: return null
            result = postLyrics(client, id, refreshed)
        }
        if (result.code !in 200..299) return null
        return result.body
    }

    private fun search(client: OkHttpClient, title: String, artist: String): List<Hit> {
        val hits = searchOnce(client, title, artist)
        if (hits.isNotEmpty() || artist.isBlank()) return hits
        // The site files some songs under an artist spelling the player does
        // not have. Dropping the artist widens the search rather than changing
        // it, and [bestHit] still refuses anything that is not this song.
        return searchOnce(client, title, "")
    }

    private fun searchOnce(client: OkHttpClient, title: String, artist: String): List<Hit> {
        val url = "$BASE/search_lyrics".toHttpUrl().newBuilder()
            .addQueryParameter("title", title)
            .apply { if (artist.isNotBlank()) addQueryParameter("artist", artist) }
            .build()
        return get(client, url)?.let(::parseHits).orEmpty()
    }

    /**
     * The rows of a search page.
     *
     * A row is the lyric page's link, its title and its artist; the artist span
     * can sit a little after the link, which is why the match is allowed to
     * cross the markup in between. Titles and artists are HTML — entities and
     * an occasional `<b>` — so both are flattened before they are compared.
     */
    fun parseHits(html: String): List<Hit> = SEARCH_ROW.findAll(html).map { row ->
        Hit(
            id = row.groupValues[1],
            title = row.groupValues[2].plainText(),
            artist = row.groupValues[3].plainText(),
        )
    }.toList()

    /**
     * The best of [hits] for this track, or null when none is this song.
     *
     * A title that is not this song at all rejects the hit; an exact title is
     * worth more than one that contains the target, and an exact artist more
     * than one that contains it. A missing artist only leaves the score where
     * the title put it — the site sometimes files the words under "Various
     * Artists", and the title is what was asked for.
     */
    fun bestHit(hits: List<Hit>, title: String, artist: String): Hit? =
        hits.mapNotNull { hit -> hitScore(hit, title, artist)?.let { hit to it } }
            .maxByOrNull { it.second }
            ?.first

    private fun hitScore(hit: Hit, title: String, artist: String): Int? {
        val score = when (nameMatchScore(hit.title, title)) {
            2 -> 4
            1 -> 2
            else -> return null
        }
        val artistScore = if (artist.isBlank()) 0 else when (nameMatchScore(hit.artist, artist)) {
            2 -> 4
            1 -> 2
            else -> 0
        }
        return score + artistScore
    }

    /**
     * The ajax response: a JSON array of `{ "lyrics": "<base64 UTF-8 line>" }`.
     *
     * A line that will not decode is dropped rather than costing the whole
     * song, and anything that decodes to nothing at either end falls out when
     * the lines are assembled.
     */
    fun parseLines(body: String): List<LyricLine>? {
        val array = runCatching { lyricsJson.parseToJsonElement(body) as? JsonArray }.getOrNull()
            ?: return null
        val decoded = array.mapNotNull { element ->
            val encoded = (element as? JsonObject)
                ?.get("lyrics")?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull()
        }
        return plainLines(decoded)
    }

    /**
     * Plain lines as [LyricLine]s, following the convention [Genius] set for
     * the other text-only source: no timestamps, leading and trailing blank
     * lines dropped, and a run of interior blanks collapsed to one gap so a
     * stanza break survives without a column of empty rows in the panel.
     */
    fun plainLines(raw: List<String>): List<LyricLine>? {
        val lines = mutableListOf<LyricLine>()
        var afterGap = false
        for (line in raw) {
            val text = line.trim()
            if (text.isEmpty()) {
                if (!afterGap && lines.isNotEmpty()) {
                    lines += LyricLine(0L, "")
                    afterGap = true
                }
            } else {
                lines += LyricLine(0L, text)
                afterGap = false
            }
        }
        while (lines.lastOrNull()?.isGap == true) lines.removeAt(lines.lastIndex)
        return lines.takeIf { it.isNotEmpty() }
    }

    private fun csrfToken(client: OkHttpClient, refresh: Boolean = false): String? {
        if (!refresh) cachedToken?.let { return it }
        val script = get(client, "$BASE/lib/pl-lib.js".toHttpUrl()) ?: return null
        return CSRF.find(script)?.groupValues?.getOrNull(1)?.also { cachedToken = it }
    }

    private fun get(client: OkHttpClient, url: HttpUrl): String? = runCatching {
        val request = Request.Builder().url(url)
            .header("User-Agent", LYRICS_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    }.getOrNull()

    private class PostResult(val code: Int, val body: String?)

    private fun postLyrics(client: OkHttpClient, id: String, token: String): PostResult = runCatching {
        val request = Request.Builder()
            .url("$BASE/com/get_lyrics.ajax")
            .header("User-Agent", LYRICS_AGENT)
            .header("Accept", "application/json")
            // What the site's own script sends; the endpoint refuses anything
            // that does not look like its own XHR.
            .header("X-Requested-With", "XMLHttpRequest")
            .header("X-CSRF-Token", token)
            .post("lyrics_id=$id".toRequestBody(FORM))
            .build()
        client.newCall(request).execute().use { response ->
            PostResult(response.code, response.body?.string())
        }
    }.getOrElse { PostResult(0, null) }

    /**
     * The cookies of one lookup, and only one.
     *
     * The three requests must share a session — the ajax endpoint checks the
     * token against the cookie the lyric page handed out — but a jar held on
     * the object would let two tracks looked up at once answer each other's
     * session. A jar per lookup costs nothing beyond the warm request the
     * protocol already makes.
     */
    private class SessionCookies : CookieJar {
        private val stored = mutableListOf<Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            stored.removeAll { old ->
                cookies.any { it.name == old.name && it.domain == old.domain && it.path == old.path }
            }
            stored += cookies
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return stored.filter { it.matches(url) && it.expiresAt > now }
        }
    }

    private fun String.plainText(): String = TAG.replace(this, "").decodeEntities().trim()

    /** Numeric, hex and the handful of named entities the search page uses. */
    private fun String.decodeEntities(): String {
        var text = HEX_ENTITY.replace(this) { match ->
            match.groupValues[1].toIntOrNull(16)?.let(::codePoint) ?: match.value
        }
        text = NUMERIC_ENTITY.replace(text) { match ->
            match.groupValues[1].toIntOrNull()?.let(::codePoint) ?: match.value
        }
        // `&amp;` last: decoding it first would turn `&amp;quot;` into a
        // quote the page never wrote.
        NAMED_ENTITIES.forEach { (name, replacement) -> text = text.replace("&$name;", replacement) }
        return text.replace("&amp;", "&")
    }

    private fun codePoint(value: Int): String =
        runCatching { String(Character.toChars(value)) }.getOrNull().orEmpty()

    private val FORM = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()

    private val CSRF = Regex("""'X-CSRF-Token', '([a-f0-9]{32})'""")

    private val SEARCH_ROW = Regex(
        """<a\s+href="/lyrics/(\d+)"[^>]*>\s*<span\s+class="lyrics-list-title">(.*?)</span>\s*</a>""" +
            """.*?<span\s+class="lyrics-list-artist">(.*?)</span>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    private val TAG = Regex("""<[^>]+>""")
    private val NUMERIC_ENTITY = Regex("""&#(\d+);""")
    private val HEX_ENTITY = Regex("""&#[xX]([0-9a-fA-F]+);""")

    private val NAMED_ENTITIES = listOf(
        "nbsp" to "\u00A0",
        "quot" to "\"",
        "apos" to "'",
        "lt" to "<",
        "gt" to ">",
    )
}
