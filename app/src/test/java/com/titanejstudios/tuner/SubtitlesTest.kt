package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.SubtitleText
import com.titanejstudios.tuner.integrations.OpenSubtitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesTest {
    private val srt = """
        1
        00:00:01,000 --> 00:00:03,500
        [DOOR SLAMS]

        2
        00:00:04,000 --> 00:00:06,000
        JOHN: Where have you been?
        - (sighs) Out.

        3
        00:01:02,250 --> 00:01:04,000
        ♪ ♪

        4
        00:01:05,000 --> 00:01:07,000
        It's 10:30, love.
    """.trimIndent()

    @Test
    fun readsSrtAndVtt() {
        val cues = SubtitleText.parse(srt)
        assertEquals(4, cues.size)
        assertEquals(1_000L, cues[0].startMs)
        assertEquals(62_250L, cues[2].startMs)
        assertEquals("JOHN: Where have you been?\n- (sighs) Out.", cues[1].text)
        val vtt = "WEBVTT\n\n00:01.500 --> 00:03.000 line:90%\n<i>Hello</i>\n\n01:00:00.000 --> 01:00:01.000\nBye\n"
        val v = SubtitleText.parse(vtt)
        assertEquals(listOf(1_500L, 3_600_000L), v.map { it.startMs })
        assertEquals("<i>Hello</i>", v[0].text)
        assertTrue(SubtitleText.parse("[Script Info]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,Hi").isEmpty())
    }

    @Test
    fun movesTiming() {
        val cues = SubtitleText.parse(srt)
        assertEquals(1_500L, SubtitleText.shift(cues, 500)[0].startMs)
        // Moved before the start: the first goes, the second starts at 0.
        val early = SubtitleText.shift(cues, -4_500)
        assertEquals(3, early.size)
        assertEquals(0L, early[0].startMs)
        assertEquals(1_500L, early[0].endMs)
        // Written back out and read again, the same.
        val again = SubtitleText.parse(SubtitleText.toSrt(cues))
        assertEquals(cues.map { it.startMs to it.text }, again.map { it.startMs to it.text })
        assertEquals("+0.5 s", SubtitleText.offsetLabel(500))
        assertEquals("On time", SubtitleText.offsetLabel(0))
    }

    @Test
    fun takesOutSoundNotesAndNames() {
        val tidy = SubtitleText.tidy(SubtitleText.parse(srt))
        assertEquals(listOf("Where have you been?\n- Out.", "It's 10:30, love."), tidy.map { it.text })
        assertEquals("Hello", SubtitleText.tidyText("MAN 2: Hello"))
        assertEquals("Mr. Smith: hello", SubtitleText.tidyText("Mr. Smith: hello"))
        assertEquals("Out.", SubtitleText.tidyText("- (sighs) Out."))
    }

    @Test
    fun picksTheBestDownload() {
        val hits = listOf(
            OpenSubtitles.Hit(1, "Machine", "en", 9_000, machine = true),
            OpenSubtitles.Hit(2, "Popular SDH", "en", 5_000, hearingImpaired = true),
            OpenSubtitles.Hit(3, "Plain", "en", 2_000),
            OpenSubtitles.Hit(4, "Trusted SDH", "en", 100, hearingImpaired = true, trusted = true),
        )
        assertEquals(4L, OpenSubtitles.best(hits)?.fileId)
        assertEquals(3L, OpenSubtitles.best(hits.filter { !it.trusted })?.fileId)
        assertEquals(1L, OpenSubtitles.best(hits.take(1))?.fileId)
        assertNull(OpenSubtitles.best(emptyList()))
    }

    @Test
    fun languagesMatch() {
        assertTrue(sameLanguage("eng", "en"))
        assertTrue(sameLanguage("en-GB", "en"))
        assertFalse(sameLanguage("fr", "en"))
    }

    @Test
    fun settingsSync() {
        for (k in listOf("subtitle_yellow", "subtitle_bold", "subtitle_raised", "subtitle_tidy", "subs_shows")) assertTrue(k, k in Store.SYNCED_PREFS)
        assertTrue("sub_scale" in Store.SYNCED_PROFILE_PREFS)
    }
}
