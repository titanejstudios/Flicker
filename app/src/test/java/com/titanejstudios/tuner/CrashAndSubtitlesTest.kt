package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.MemoryWatch
import com.titanejstudios.tuner.data.Scrub
import com.titanejstudios.tuner.subtitles.LiveSubtitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashAndSubtitlesTest {
    @Test
    fun scrubTakesOutPrivateDetails() {
        val s = Scrub.text(
            "Stream failed: http://line.example.tv:8080/live/markb/s3cret/1234.ts (HTTP 403) " +
                "X-Plex-Token=abcDEF123 password: hunter2 user=mark mark@example.com " +
                "PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=",
        )!!
        assertFalse(s, "line.example.tv" in s)
        assertFalse(s, "s3cret" in s)
        assertFalse(s, "abcDEF123" in s)
        assertFalse(s, "hunter2" in s)
        assertFalse(s, "mark@example.com" in s)
        assertFalse(s, "yAnz5TF" in s)
        assertTrue(s, "Stream failed: [link]" in s)
        assertTrue(s, "(HTTP 403)" in s)
        // Ordinary crash text is left alone.
        val crash = "java.lang.IllegalStateException: thread constructor failed: Try again\n\tat com.titanejstudios.tuner.playback.PlayerFactory.build(PlayerFactory.kt:103)"
        assertEquals(crash, Scrub.text(crash))
    }

    @Test
    fun memoryWatch() {
        val st = MemoryWatch.parseStatus("Name:\tflicker\nThreads:\t212\nVmSize:\t 2901234 kB\nVmRSS:\t  412000 kB\n")
        assertEquals("212", st["Threads"])
        assertEquals("2901234", st["VmSize"])
        assertTrue(MemoryWatch.threadsClimbing(212, 0))
        assertFalse(MemoryWatch.threadsClimbing(212, 190))
        assertFalse(MemoryWatch.threadsClimbing(120, 0))
        assertTrue(MemoryWatch.addressSpaceShort(false, 2_800, 0))
        assertFalse(MemoryWatch.addressSpaceShort(true, 2_800, 0))
        assertFalse(MemoryWatch.addressSpaceShort(false, 2_800, 2_700))
        assertEquals(
            listOf("DefaultDispatcher-worker-# ×3", "live-subtitles ×1"),
            MemoryWatch.groupNames(listOf("DefaultDispatcher-worker-1", "live-subtitles", "DefaultDispatcher-worker-12", "DefaultDispatcher-worker-3")),
        )
    }

    @Test
    fun subtitlesRollUpInWholeLines() {
        val text = "it's a very busy weekend of football and nothing will get past Conor Coady and Shane Long tonight"
        val shown = LiveSubtitles.rollUp(text, 42, 2)
        val lines = shown.split("\n")
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.length <= 42 })
        assertTrue(shown.endsWith("Shane Long tonight"))
        // Earlier lines don't change as more words arrive (no jumping about).
        val more = LiveSubtitles.rollUp("$text and", 42, 3).split("\n")
        assertEquals(lines[0], more[1])
        assertEquals("", LiveSubtitles.rollUp("   ", 42, 2))
        assertEquals("hello", LiveSubtitles.rollUp("hello", 42, 2))
    }

    @Test
    fun accurateModelOnlyWithRoom() {
        assertTrue(LiveSubtitles.accurateFits(true, 4_000_000_000L))
        assertFalse(LiveSubtitles.accurateFits(false, 4_000_000_000L))
        assertFalse(LiveSubtitles.accurateFits(true, 2_000_000_000L))
    }

    @Test
    fun phoneRemotePad() {
        val r = 100f
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_CENTER, com.titanejstudios.tuner.ui.padKey(5f, -5f, r))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_UP, com.titanejstudios.tuner.ui.padKey(10f, -80f, r))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_DOWN, com.titanejstudios.tuner.ui.padKey(-10f, 80f, r))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_LEFT, com.titanejstudios.tuner.ui.padKey(-80f, 5f, r))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, com.titanejstudios.tuner.ui.padKey(80f, 5f, r))
        assertEquals(null, com.titanejstudios.tuner.ui.swipeKey(20f, 10f, 44f))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_LEFT, com.titanejstudios.tuner.ui.swipeKey(-50f, 10f, 44f))
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_DOWN, com.titanejstudios.tuner.ui.swipeKey(5f, 60f, 44f))
        // Live: by the clock. Films: by position, moving on while playing.
        val live = org.json.JSONObject().put("start", 1_000L).put("stop", 3_000L)
        assertEquals(0.5f, com.titanejstudios.tuner.ui.remoteProgress(live, 2_000L, 0L)!!, 0.001f)
        val film = org.json.JSONObject().put("pos", 1_000L).put("dur", 10_000L).put("paused", false)
        assertEquals(0.2f, com.titanejstudios.tuner.ui.remoteProgress(film, 6_000L, 5_000L)!!, 0.001f)
        assertEquals(null, com.titanejstudios.tuner.ui.remoteProgress(org.json.JSONObject(), 0L, 0L))
    }

    @Test
    fun trimmingKeepsLinesSteady() {
        val words = (1..400).joinToString(" ") { "word$it" }
        val h = StringBuilder(words)
        val before = LiveSubtitles.rollUp(h.toString(), 50, 4)
        LiveSubtitles.trimHistory(h, 50)
        assertTrue(h.length < words.length)
        // The lines on screen are exactly the same after trimming.
        assertEquals(before, LiveSubtitles.rollUp(h.toString(), 50, 4))
    }

    @Test
    fun plexQualityPlan() {
        val q = com.titanejstudios.tuner.data.PlexQuality
        // At home, or set to Original: the file itself.
        assertEquals(listOf<Int?>(null), q.plan("auto", local = true, relay = false, bitrateKbps = 60_000, measuredMbps = 43f))
        assertEquals(listOf<Int?>(null), q.plan("original", local = false, relay = false, bitrateKbps = 60_000, measuredMbps = 43f))
        // A 60 Mbps film over a 43 Mbps connection: Plex converts to 20, then 12, 8…
        assertEquals(listOf<Int?>(20_000, 12_000, 8_000, 4_000, 2_000), q.plan("auto", false, false, 60_000, 43f))
        // An 8 Mbps film fits: the original, with lower ones to step down to.
        assertEquals(listOf<Int?>(null, 4_000, 2_000), q.plan("auto", false, false, 8_000, 43f))
        // No speed test yet: assume 15 Mbps.
        assertEquals(12_000, q.plan("auto", false, false, 30_000, 0f).first())
        // Plex's relay.
        assertEquals(1_500, q.plan("auto", false, true, 8_000, 43f).first())
        assertEquals("original", q.label(null))
        assertEquals("8 Mbps", q.label(8_000))
    }

    @Test
    fun youTubeSubtitlesScript() {
        val off = com.titanejstudios.tuner.integrations.YouTubeCaptions.pageScript(false)
        assertTrue(off.contains("var on = false;"))
        assertTrue(off.contains("sticky-caption"))
        assertTrue(com.titanejstudios.tuner.integrations.YouTubeCaptions.pageScript(true).contains("var on = true;"))
        // Balanced, so it doesn't break YouTube's page.
        assertEquals(off.count { it == '{' }, off.count { it == '}' })
        assertEquals(off.count { it == '(' }, off.count { it == ')' })
    }

    @Test
    fun stuckAndOfflineDownloads() {
        val http = com.titanejstudios.tuner.data.Http
        assertTrue(http.tooSlow(4_000, 60_000))
        assertFalse(http.tooSlow(500_000, 60_000))
        assertFalse(http.tooSlow(4_000, 30_000))
        assertTrue(http.isOffline(java.net.UnknownHostException("Unable to resolve host \"epg.pw\": No address associated with hostname")))
        assertTrue(http.isOffline(java.io.IOException("wrapped", java.net.UnknownHostException("x"))))
        assertFalse(http.isOffline(java.io.IOException("HTTP 404 from example.com")))
        assertTrue(http.isOffline("Unable to resolve host \"lecyvision.com\": No address associated with hostname"))
        assertFalse(http.isOffline("HTTP 503 from lecyvision.com"))
        assertFalse(http.isOffline(null as String?))
    }

    @Test
    fun guideDaysOnSmallBoxes() {
        assertEquals(7, com.titanejstudios.tuner.data.guideDaysFor(is64 = true, lite = false))
        assertEquals(3, com.titanejstudios.tuner.data.guideDaysFor(is64 = false, lite = false))
        assertEquals(3, com.titanejstudios.tuner.data.guideDaysFor(is64 = true, lite = true))
    }
}
