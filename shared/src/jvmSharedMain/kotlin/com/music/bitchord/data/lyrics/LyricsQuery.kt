package com.music.bitchord.data.lyrics

import java.util.Locale

/**
 * A YouTube title, as a lyrics database would have indexed it.
 *
 * Every source here but [SimpMusicLyrics] is asked for a name, and the name
 * this app has is YouTube's, which is not the name anyone catalogued. "Dracula
 * (feat. JENNIE)" is filed by Apple, LRCLIB and everyone else as "Dracula", and
 * asked for verbatim it misses all of them — which is exactly how a track ends
 * up answered by whichever source happened to clean the title on its own
 * regardless of the order the user put their sources in.
 *
 * ### What is taken off, and what is deliberately left on
 *
 * Only credits and packaging: who else is on the record, and how the upload was
 * labelled. Those are not part of the recording's name anywhere.
 *
 * Anything that names a *different recording* stays — "(Remix)", "(Acoustic)",
 * "(Live)", "(Remastered 2011)", "(Sped Up)". Those look like the same kind of
 * bracket and are the opposite: stripping them turns a search for one recording
 * into a search for another, and the lyrics that come back are confidently
 * wrong rather than merely missing. A miss is recoverable; the wrong words
 * scrolling in time with the right song is not.
 */
fun String.forLyricsSearch(): String {
    var name = this
    CREDITS.forEach { pattern -> name = pattern.replace(name, " ") }
    return name.replace(WHITESPACE, " ").trim().trimEnd(',', '-', '–', '—').trim()
        // A title that was *only* packaging is no title at all; better to ask
        // with what we were given than with nothing.
        .ifBlank { trim() }
}

/**
 * Trims " - Topic" off an auto-generated channel name.
 *
 * YouTube's own artist channels for licensed music are named this way, and it
 * reaches the player as the artist on anything played from one.
 */
fun String.artistForLyricsSearch(): String =
    removeSuffix(" - Topic").trim().ifBlank { trim() }

/**
 * A name as the fuzzy matchers read it: case folded, and everything that is
 * not a letter or a digit taken out.
 *
 * Spacing and punctuation are the first things two catalogues disagree about —
 * "夜に駆ける" against "夜に駆ける (Remix)", "Bump of Chicken" against
 * "BUMP OF CHICKEN" — and none of it distinguishes one song from another. Both
 * [LiriQo] and [PetitLyrics] compare names this way, because they are relays
 * for catalogues that spell the same title several ways.
 */
internal fun String.normalizedForMatch(): String = buildString(length) {
    this@normalizedForMatch.lowercase(Locale.ROOT).forEach { char ->
        if (char.isLetterOrDigit()) append(char)
    }
}

/**
 * How close a candidate name is to [target], as a tier: 2 for the same name
 * once [normalizedForMatch] has had it, 1 when one contains the other, 0 when
 * there is nothing to compare, and -1 when it names a different song.
 *
 * The tiers are coarse on purpose. Everything finer than "exact" is already a
 * guess, and a scanner that ranks one near title above another by a point or
 * two is deciding between two wrong answers. Callers weigh the tiers against
 * each other and reject the -1s; see [LiriQo] and [PetitLyrics].
 */
internal fun nameMatchScore(candidate: String?, target: String): Int {
    val match = candidate?.normalizedForMatch().orEmpty()
    val wanted = target.normalizedForMatch()
    if (match.isEmpty() || wanted.isEmpty()) return 0
    return when {
        match == wanted -> 2
        match.contains(wanted) || wanted.contains(match) -> 1
        else -> -1
    }
}

private val WHITESPACE = Regex("""\s+""")

private val CREDITS = listOf(
    // Bracketed credits: (feat. X), [ft. X], (with X).
    Regex("""\s*[(\[]\s*(feat|ft|featuring|with)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
    // The same, unbracketed and running to the end of the title.
    Regex("""\s+(feat|ft|featuring)\.?\s+.*$""", RegexOption.IGNORE_CASE),
    // How the upload was labelled, not what was recorded.
    Regex(
        """\s*[(\[]\s*(official\s*)?(music\s*)?""" +
            """(video|audio|visuali[sz]er|lyrics?\s*video|lyrics?|m/?v|hd|hq|4k|full\s*song)""" +
            """\s*[)\]]""",
        RegexOption.IGNORE_CASE,
    ),
    Regex("""\s*[(\[]\s*official\s*[)\]]""", RegexOption.IGNORE_CASE),
)
