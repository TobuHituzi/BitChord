package com.music.bitchord

import com.music.bitchord.data.lyrics.PetitLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * [PetitLyrics]'s three pure steps: reading a search page, choosing the row
 * for the song being played, and turning the ajax response's base64 lines back
 * into text. The markup below is a trimmed copy of what the real search page
 * returns — a link, its title span, and the artist in a separate cell.
 */
class PetitLyricsTest {

    private val searchPage = """
        <table class="lyrics-list">
          <tbody>
            <tr>
              <td class="lyrics-list-title-cell">
                <a href="/lyrics/2009311"><span class="lyrics-list-title">夜に駆ける</span></a>
              </td>
              <td class="lyrics-list-artist-cell">
                <span class="lyrics-list-artist">YOASOBI</span>
              </td>
            </tr>
            <tr>
              <td>
                <a href="/lyrics/1475038" class="lyrics-list-link"><span class="lyrics-list-title"><b>Lemon</b> &amp; <i>Lime</i></span></a>
              </td>
              <td>
                <span class="lyrics-list-artist">米津玄師&nbsp;band&#39;s &quot;set&quot;</span>
              </td>
            </tr>
          </tbody>
        </table>
    """.trimIndent()

    @Test
    fun `search rows are read with tags stripped and entities decoded`() {
        val hits = PetitLyrics.parseHits(searchPage)

        assertEquals(2, hits.size)
        assertEquals("2009311", hits[0].id)
        assertEquals("夜に駆ける", hits[0].title)
        assertEquals("YOASOBI", hits[0].artist)
        assertEquals("1475038", hits[1].id)
        assertEquals("Lemon & Lime", hits[1].title)
        assertEquals("米津玄師\u00A0band's \"set\"", hits[1].artist)
    }

    @Test
    fun `the closest title and the right artist win`() {
        val hits = listOf(
            PetitLyrics.Hit("1", "Lemon (Remastered)", "米津玄師"),
            PetitLyrics.Hit("2", "Lemon", "Someone Else"),
            PetitLyrics.Hit("3", "Lemon", "米津玄師"),
        )
        assertEquals("3", PetitLyrics.bestHit(hits, "Lemon", "米津玄師")!!.id)
    }

    @Test
    fun `a title that is another song is rejected`() {
        val hits = listOf(PetitLyrics.Hit("1", "Hello", "Adele"))
        assertNull(PetitLyrics.bestHit(hits, "Lemon", "米津玄師"))
    }

    @Test
    fun `a missing artist leaves the title to decide`() {
        val hits = listOf(
            PetitLyrics.Hit("1", "Lemon (Remastered)", "Various Artists"),
            PetitLyrics.Hit("2", "Lemon", "Various Artists"),
        )
        assertEquals("2", PetitLyrics.bestHit(hits, "Lemon", "")!!.id)
    }

    @Test
    fun `base64 lines are decoded and a run of blanks becomes one gap`() {
        val lines = PetitLyrics.parseLines(
            payload("", "夜に駆ける", "沈むように", "", "", "溶けてゆくように", ""),
        )

        assertEquals(
            listOf("夜に駆ける", "沈むように", "", "溶けてゆくように"),
            lines!!.map { it.text },
        )
        assertEquals(0L, lines[0].timeMs)
        assertTrue(lines[2].isGap)
    }

    @Test
    fun `a response of nothing but blank lines is no lyrics`() {
        assertNull(PetitLyrics.parseLines(payload("", "   ", "")))
        assertNull(PetitLyrics.parseLines(payload()))
    }

    @Test
    fun `something that is not a lyric array is no lyrics`() {
        assertNull(PetitLyrics.parseLines("""{"error":"not found"}"""))
        assertNull(PetitLyrics.parseLines("<html>not json</html>"))
    }

    /** One `get_lyrics.ajax` body, encoded exactly as the endpoint sends it. */
    private fun payload(vararg lines: String): String = lines.joinToString(
        separator = ",",
        prefix = "[",
        postfix = "]",
    ) { line ->
        val encoded = Base64.getEncoder().encodeToString(line.toByteArray(Charsets.UTF_8))
        """{"lyrics":"$encoded"}"""
    }
}
