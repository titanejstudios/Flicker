package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.MemoryWatch
import com.titanejstudios.tuner.data.Scrub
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
        assertFalse(MemoryWatch.threadsClimbing(212, 200))
        assertTrue(MemoryWatch.threadsClimbing(99, 0))
        assertFalse(MemoryWatch.threadsClimbing(60, 0))
        val maps = listOf(
            "12c00000-32c00000 rw-p 00000000 00:00 0  [anon:dalvik-main space (region space)]",
            "70000000-70100000 r-xp 00000000 fd:00 123  /system/lib/libwebviewchromium.so",
            "70100000-70300000 r--p 00100000 fd:00 123  /system/lib/libwebviewchromium.so",
            "80000000-80100000 rw-p 00000000 00:00 0",
        )
        assertEquals(listOf("[anon:dalvik-main space (region space)] 512 MB", "libwebviewchromium.so 3 MB", "[unnamed] 1 MB"), MemoryWatch.biggestMaps(maps))
        assertTrue(MemoryWatch.addressSpaceShort(false, 2_800, 0))
        assertFalse(MemoryWatch.addressSpaceShort(true, 2_800, 0))
        assertFalse(MemoryWatch.addressSpaceShort(false, 2_800, 2_700))
        assertEquals(
            listOf("DefaultDispatcher-worker-# ×3", "live-subtitles ×1"),
            MemoryWatch.groupNames(listOf("DefaultDispatcher-worker-1", "live-subtitles", "DefaultDispatcher-worker-12", "DefaultDispatcher-worker-3")),
        )
    }

    @Test
    fun memoryCleanUpRunsAgain() {
        val long = 10 * 60_000L
        // FLICKER-H: cleaned up at 3,900 MB, dropped to 2,600, then filled up again.
        val from = MemoryWatch.climbFrom(2_600, 3_900)
        assertEquals(2_600L, from)
        assertEquals(2_600L, MemoryWatch.climbFrom(2_900, from))
        assertEquals(3_900L, MemoryWatch.climbFrom(0, 3_900)) // couldn't be read
        assertTrue(MemoryWatch.shouldFreeRoom(false, 2_900, from, long, 4_096))
        assertFalse(MemoryWatch.shouldFreeRoom(false, 2_900, from, 5_000, 4_096))
        // Nearly full and not climbing: again every 2 minutes, not on every heartbeat.
        assertTrue(MemoryWatch.shouldFreeRoom(false, 4_027, 3_900, long, 4_096))
        assertFalse(MemoryWatch.shouldFreeRoom(false, 4_027, 3_900, 60_000, 4_096))
        // Busy but steady, with room to spare: left alone. 64-bit: never.
        assertFalse(MemoryWatch.shouldFreeRoom(false, 3_200, 3_150, long, 4_096))
        assertFalse(MemoryWatch.shouldFreeRoom(true, 9_000, 0, long, 4_096))
        assertEquals(4_096L, MemoryWatch.roomMb("armv8l", 2_000))
        assertEquals(3_072L, MemoryWatch.roomMb("armv7l", 2_000))
        assertEquals(4_096L, MemoryWatch.roomMb("armv7l", 3_500))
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
        assertTrue(http.isOffline("Unable to resolve host \"iptv.example.com\": No address associated with hostname"))
        assertFalse(http.isOffline("HTTP 503 from iptv.example.com"))
        assertFalse(http.isOffline(null as String?))
    }

    @Test
    fun guideDaysOnSmallBoxes() {
        assertEquals(7, com.titanejstudios.tuner.data.guideDaysFor(is64 = true, lite = false))
        assertEquals(3, com.titanejstudios.tuner.data.guideDaysFor(is64 = false, lite = false))
        assertEquals(3, com.titanejstudios.tuner.data.guideDaysFor(is64 = true, lite = true))
    }

    @Test
    fun sportSorting() {
        val sports = com.titanejstudios.tuner.data.Sports
        fun p(title: String, cat: String? = null) = com.titanejstudios.tuner.data.Programme(0, 3_600_000, title, null, cat)
        assertEquals("US sports", sports.classify(p("College Football", "Sport"), "US | Sports", "ACC Network HD"))
        assertEquals("US sports", sports.classify(p("[NCAAF] College Football"), "US | Sports", "[Hulu] ACC Network"))
        assertEquals("Football", sports.classify(p("2026 FIFA U-17 World Cup"), "US | Sports", "Fox Soccer Plus HD"))
        assertEquals("Football", sports.classify(p("Liverpool v Arsenal"), "UK | Sports", "Sky Sports Main Event"))
        assertEquals("Football", sports.classify(p("Monday Night Football"), "UK | Sports", "Sky Sports Main Event"))
        assertEquals("US sports", sports.classify(p("Monday Night Football"), "US | Sports", "ESPN"))
        assertEquals(null, sports.classify(p("Tara vs Bilal (2022)"), "UK | Entertainment", "Sony Max FHD"))
        assertEquals(null, sports.classify(p("Godzilla vs Kong"), "UK | Entertainment", "Film4 HD"))
    }

    @Test
    fun catchupTitlesFromTheProvider() {
        val x = com.titanejstudios.tuner.data.XtreamClient
        assertEquals("Police Interceptors", x.decodeMaybeBase64("UG9saWNlIEludGVyY2VwdG9ycw=="))
        assertEquals("Traffic Cops", x.decodeMaybeBase64("Traffic Cops"))
        assertEquals(null, x.decodeMaybeBase64(""))
    }

    @Test
    fun switchedOffIsNotACrash() {
        val sm = com.titanejstudios.tuner.data.SafeMode
        val boot = 1_000_000L
        // The TV restarted (powered off with the TV) since the last note.
        assertEquals("the TV restarted", sm.switchedOff(5_000_000, 4_000_000, boot, 9_000_000, 100_000, boot + 3_000_000))
        // Slept: an hour passed on the clock but only seconds awake.
        assertEquals("it was asleep", sm.switchedOff(5_000_000, 4_000_000, boot, 5_000_000 + 3_600_000, 4_010_000, boot))
        // Awake the whole time: may really have crashed.
        assertEquals(null, sm.switchedOff(5_000_000, 4_000_000, boot, 5_030_000, 4_030_000, boot))
        // A Fire TV Stick back on after losing power, its clock still at the last start-up: the same
        // boot time as before, but it's only been awake 25 seconds.
        assertEquals("the TV restarted", sm.switchedOff(5_000_000, 4_000_000, boot, boot + 25_000, 25_000, boot))
        // The same, with Flicker opened later than it was last closed: Android's count of starts tells.
        assertEquals("the TV restarted", sm.switchedOff(5_000_000, 4_000_000, boot, 5_030_000, 4_030_000, boot, lastBoots = 7, bootsNow = 8))
        assertEquals(null, sm.switchedOff(5_000_000, 4_000_000, boot, 5_030_000, 4_030_000, boot, lastBoots = 7, bootsNow = 7))
    }

    @Test
    fun smoothnessSummary() {
        val s = com.titanejstudios.tuner.data.Smoothness.summary(mapOf("Guide" to (2_400 to 144), "Home" to (900 to 9), "Settings" to (50 to 40)))
        assertEquals("Guide 6% late (of 2,400 frames) · Home 1% late (of 900 frames)", s)
    }

    @Test
    fun pictureStickOnlyWhenFramesFollowOn() {
        val st = com.titanejstudios.tuner.data.Stutter
        // Half a second between two frames 40 ms apart in the video: a stick.
        assertTrue(st.isStick(500, 40))
        // Normal 25 fps.
        assertFalse(st.isStick(40, 40))
        // A skip or a new channel (the video jumps): not a stick.
        assertFalse(st.isStick(600, 30_000))
        // Paused for a minute: not counted.
        assertFalse(st.isStick(60_000, 40))
    }

    @Test
    fun playlistCheckSaysWhatsWrong() {
        val c = com.titanejstudios.tuner.data.SourceCheck
        assertEquals("Wrong username or password", c.xtreamProblem(org.json.JSONObject("""{"user_info":{"auth":0}}""")))
        assertEquals(null, c.xtreamProblem(org.json.JSONObject("""{"user_info":{"auth":1,"status":"Active","exp_date":"9999999999"}}""")))
        assertTrue(c.xtreamProblem(org.json.JSONObject("""{"user_info":{"auth":1,"status":"Expired"}}"""))!!.contains("expired"))
        assertTrue(c.xtreamProblem(org.json.JSONObject("""{"something":"else"}"""))!!.contains("not like an IPTV login"))
        assertEquals(null, c.m3uProblem("#EXTM3U\n#EXTINF:-1,BBC One\nhttp://x/1.ts"))
        assertTrue(c.m3uProblem("<!DOCTYPE html><html>")!!.contains("web page"))
        assertTrue(c.m3uProblem("")!!.contains("sent nothing"))
        assertEquals("Can't find that server – check the address", c.reason(java.net.UnknownHostException("nope"), true))
        assertEquals("Wrong username or password", c.reason(java.io.IOException("HTTP 401 from x.com"), true))
        assertEquals("Wrong username or password", c.reason(java.io.IOException("Login failed – check the server, username and password"), true))
    }

    @Test
    fun embyJellyfinAddresses() {
        val m = com.titanejstudios.tuner.integrations.MediaServer
        assertEquals("http://192.168.1.20:8096", m.normalise("192.168.1.20"))
        assertEquals("http://192.168.1.20:8096", m.normalise("http://192.168.1.20:8096/web/index.html"))
        assertEquals("https://jellyfin.example.com", m.normalise("https://jellyfin.example.com/"))
        assertTrue(m.isLocalAddress("http://192.168.1.20:8096"))
        assertTrue(m.isLocalAddress("http://nas.local:8096"))
        assertFalse(m.isLocalAddress("https://jellyfin.example.com"))
        assertEquals("Wrong username or password", m.reason(java.io.IOException("HTTP 401 from x")))
        val s = com.titanejstudios.tuner.integrations.MediaServer.Server("id1", "jellyfin", "Home", "http://192.168.1.20:8096", "u", "Mark", "tok")
        val json = m.serversToJson(listOf(s), withTokens = false)
        assertFalse(json.contains("tok"))
        assertEquals(listOf(s), m.serversFromJson(json) { if (it == "id1") "tok" else null })
    }

    @Test
    fun siloIsKnownAndItsAppPortUsed() {
        val m = com.titanejstudios.tuner.integrations.MediaServer
        assertEquals("silo", m.kindOf("Silo Server", false))
        assertEquals("jellyfin", m.kindOf("Jellyfin Server", true))
        assertEquals("emby", m.kindOf("Emby Server", false))
        assertEquals("jellyfin", m.kindOf("", true))
        assertEquals("Silo", m.labelOf("silo"))
        // The web page's address (8090) → the one apps use (8096); anything else left alone.
        assertEquals("http://192.168.1.20:8096", m.siloAppAddress(m.normalise("192.168.1.20:8090")))
        assertEquals("https://silo.example.com:8096", m.siloAppAddress("https://silo.example.com:8090"))
        assertEquals(null, m.siloAppAddress("http://192.168.1.20:8096"))
        assertEquals(null, m.siloAppAddress("https://silo.example.com"))
        val s = com.titanejstudios.tuner.integrations.MediaServer.Server("id2", "silo", "Home", "http://192.168.1.20:8096", "u", "Mark", "tok")
        assertEquals("Silo", s.label)
    }

    @Test
    fun hostedServersTriedWithHttpsFirst() {
        val m = com.titanejstudios.tuner.integrations.MediaServer
        // On the internet, typed bare: https first, then like a home server.
        assertEquals(listOf("https://media.example.com", "http://media.example.com:8096"), m.addressesToTry("media.example.com"))
        assertEquals(listOf("https://media.example.com/jellyfin", "http://media.example.com/jellyfin"), m.addressesToTry("media.example.com/jellyfin/"))
        // At home, or with a scheme or port given: as typed.
        assertEquals(listOf("http://192.168.1.20:8096"), m.addressesToTry("192.168.1.20"))
        assertEquals(listOf("http://nas.local:8096"), m.addressesToTry("nas.local"))
        assertEquals(listOf("https://media.example.com"), m.addressesToTry("https://media.example.com"))
        assertEquals(listOf("http://media.example.com:8920"), m.addressesToTry("media.example.com:8920"))
        // Silo's web page port still swapped first.
        assertEquals(listOf("http://192.168.1.20:8096", "http://192.168.1.20:8090"), m.addressesToTry("192.168.1.20:8090"))
    }
}
