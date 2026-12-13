package com.music.bitchord

import com.music.bitchord.data.lyrics.LiriQo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LiriQo]'s choosing and conversion, on a fixture in the shape the real
 * aggregate answers with: a `primary` repeated in `tracks`, several upstreams
 * for the same song at different sync levels, and one cover that must not win
 * merely because its title is close.
 */
class LiriQoTest {

    private val response = """
        {
          "primary": {
            "provider": "petitlyrics",
            "upstreamProvider": "petitlyrics",
            "syncLevel": "word",
            "title": "夜に駆ける",
            "artist": "YOASOBI",
            "timed": [
              {
                "text": "沈むように溶けてゆくように",
                "start": 12000,
                "end": 15500,
                "words": [
                  { "text": "沈むように", "start": 12000, "end": 13400 },
                  { "text": "溶けてゆくように", "start": 13400, "end": 15500 }
                ]
              }
            ]
          },
          "tracks": [
            {
              "provider": "other",
              "syncLevel": "character",
              "title": "夜に駆ける (Remix)",
              "artist": "YOASOBI",
              "timed": [
                { "text": "remixed line", "start": 1000, "end": 2000 }
              ]
            },
            {
              "provider": "other",
              "syncLevel": "line",
              "title": "夜に駆ける",
              "artist": "Some Cover Band",
              "timed": [
                { "text": "cover line", "start": 1000, "end": 2000 }
              ]
            },
            {
              "provider": "other",
              "syncLevel": "line",
              "title": "夜に駆ける",
              "artist": "YOASOBI",
              "timed": []
            },
            {
              "provider": "other",
              "syncLevel": "line",
              "title": "夜に駆ける",
              "artist": "YOASOBI",
              "timed": [
                { "text": "line-synced line", "start": 1000, "end": 2000 }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `a title that names another song is rejected outright`() {
        val tracks = LiriQo.parseResponse(
            """{"tracks":[{"provider":"x","syncLevel":"line","title":"Lemon",""" +
                """"artist":"Kenshi Yonezu","timed":[{"text":"line","start":0,"end":1000}]}]}""",
        )
        assertNull(LiriQo.best(tracks, "夜に駆ける", "YOASOBI"))
    }

    @Test
    fun `an artist that names somebody else is rejected even under the right title`() {
        val tracks = LiriQo.parseResponse(response)
        val cover = tracks.single { it.artist == "Some Cover Band" }
        assertNull(LiriQo.best(listOf(cover), "夜に駆ける", "YOASOBI"))
    }

    @Test
    fun `an untimed track is no candidate`() {
        val tracks = LiriQo.parseResponse(response)
        val untimed = tracks.single { it.timed?.isEmpty() == true }
        assertNull(LiriQo.best(listOf(untimed), "夜に駆ける", "YOASOBI"))
    }

    @Test
    fun `the best candidate is the exact petitlyrics answer, not the remix`() {
        val best = LiriQo.best(LiriQo.parseResponse(response), "夜に駆ける", "YOASOBI")
        assertNotNull(best)
        assertEquals("petitlyrics", best!!.provider)
        assertEquals("word", best.syncLevel)
        assertEquals("夜に駆ける", best.title)
    }

    @Test
    fun `names are compared without case, spacing or punctuation`() {
        assertEquals(2, LiriQo.matchScore("Night Dancer!", "night dancer"))
        assertEquals(1, LiriQo.matchScore("Lemon (Remastered)", "Lemon"))
        assertEquals(-1, LiriQo.matchScore("Hello", "Lemon"))
        assertEquals(0, LiriQo.matchScore(null, "Lemon"))
        assertEquals(0, LiriQo.matchScore("Lemon", ""))
    }

    @Test
    fun `timed lines keep their text, word timing and line end`() {
        val track = LiriQo.best(LiriQo.parseResponse(response), "夜に駆ける", "YOASOBI")!!
        val line = LiriQo.toLyricLines(track)!!.single()

        assertEquals(12_000L, line.timeMs)
        assertEquals("沈むように溶けてゆくように", line.text)
        assertEquals(15_500L, line.sungUntilMs)
        assertTrue(line.isWordSynced)
        assertEquals(listOf("沈むように", "溶けてゆくように"), line.words.map { it.text })
        assertEquals(12_000L, line.words[0].startMs)
        assertEquals(13_400L, line.words[0].endMs)
    }

    @Test
    fun `words that are not in the line text are dropped rather than misplaced`() {
        val track = LiriQo.Track(
            provider = "upstream",
            syncLevel = "character",
            title = "t",
            artist = "a",
            timed = listOf(
                LiriQo.TimedLine(
                    text = "a different line entirely",
                    start = 0L,
                    end = 1_000L,
                    words = listOf(LiriQo.TimedWord("nowhere", 0L, 500L)),
                ),
            ),
        )
        val line = LiriQo.toLyricLines(track)!!.single()

        assertTrue(line.words.isEmpty())
        assertFalse(line.isWordSynced)
        assertEquals("a different line entirely", line.text)
    }

    @Test
    fun `a line with no text of its own is rebuilt from its words`() {
        val track = LiriQo.Track(
            timed = listOf(
                LiriQo.TimedLine(
                    text = null,
                    start = 2_000L,
                    end = 3_000L,
                    words = listOf(LiriQo.TimedWord("late", 2_000L, 2_500L)),
                ),
                LiriQo.TimedLine(text = "early", start = 1_000L, end = 1_500L),
            ),
        )
        val lines = LiriQo.toLyricLines(track)!!

        assertEquals(listOf("early", "late"), lines.map { it.text })
        assertEquals(listOf(1_000L, 2_000L), lines.map { it.timeMs })
        assertEquals("late", lines[1].words.single().text)
    }

    @Test
    fun `a track with nothing usable converts to no lyrics`() {
        assertNull(LiriQo.toLyricLines(LiriQo.Track()))
        assertNull(
            LiriQo.toLyricLines(
                LiriQo.Track(timed = listOf(LiriQo.TimedLine(text = "   ", start = 0L, end = 1_000L))),
            ),
        )
    }
}
