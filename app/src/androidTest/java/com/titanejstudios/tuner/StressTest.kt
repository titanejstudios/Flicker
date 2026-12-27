package com.titanejstudios.tuner

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.Watchlist
import com.titanejstudios.tuner.features.DownloadEntry
import com.titanejstudios.tuner.features.LinkFeature
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloApi
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Flicker given a hard time on a virtual TV: bad connections, huge libraries, long sessions and
 * children trying every way round the locks. Run on GitHub by "Test on a virtual TV" (smoke.yml).
 */
@RunWith(AndroidJUnit4::class)
class StressTest {
    private val silo = PretendSilo()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: TunerViewModel

    private val mark = Profile("m", "Mark")
    private val child = Profile("k", "Sam", kids = true, siloLibraries = setOf("srv/7"), maxCertificate = "PG", allowedGroups = setOf("Kids TV"))

    /** One line for each test in the log, whatever happens. */
    @get:Rule
    val said = object : TestWatcher() {
        override fun succeeded(d: Description) { say("PASS ${d.methodName}") }
        override fun failed(e: Throwable, d: Description) { say("FAIL ${d.methodName}: ${e.message}") }
    }

    private fun say(s: String) { Log.i("FlickerStress", s) }

    @Before
    fun setUp() {
        val store = Store(ApplicationProvider.getApplicationContext())
        store.deviceMode = "tv"
        store.pin = null
        store.bookmarksJson = "[]"
        store.profiles = listOf(mark, child)
        store.activeProfileId = "m"
        store.sources = listOf(Source.M3u("stress", "Stress", "${silo.url}/list.m3u", null))
        val token = SiloApi.Auth("a", "r", "p1", null).encode()
        store.mediaServersJson = MediaServer.serversToJson(listOf(MediaServer.Server("srv", SiloApi.KIND, "Home", silo.url, "1", "me", token)), withTokens = false)
        store.setMediaServerToken("srv", token)
    }

    @After
    fun tearDown() {
        silo.down = false
        runCatching { on { it.playback.stop(); it.mode = null } }
        runCatching { scenario.close() }
        silo.stop()
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm = ViewModelProvider(it)[TunerViewModel::class.java] }
        waitFor("the channels", 90) { vm.allChannels.size == 200 }
        // Home settling, and anything it does at the start.
        Thread.sleep(6_000)
    }

    private fun shell(command: String) {
        val out = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
    }

    private fun <T> on(what: (TunerViewModel) -> T): T {
        var out: Result<T>? = null
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { out = runCatching { what(vm) }; done.countDown() }
        done.await()
        return out!!.getOrThrow()
    }

    private fun waitFor(what: String, seconds: Int, check: () -> Boolean): Long {
        val began = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - began < seconds * 1000L) {
            if (on { check() }) return SystemClock.elapsedRealtime() - began
            Thread.sleep(200)
        }
        val p = on { "playing ${it.playback.isPlaying}, reconnecting ${it.playback.reconnecting}, error ${it.playback.error}, at ${it.playback.positionMs / 1000} s, starts ${silo.starts.get()}, open ${silo.open.keys}, screen ${it.screen}" }
        throw AssertionError("After $seconds s, still not: $what ($p)")
    }

    private fun item(id: String, name: String, rating: String? = "U", type: String = "Movie") = MediaServer.Item(
        id = id, serverId = "srv", type = type, name = name, seriesName = null, seriesId = null, season = null, episode = null, year = null,
        overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 5_400_000, played = false, lastPlayedMs = 0, rating = rating,
    )

    private val pos: Long get() = on { it.playback.positionMs }

    private fun startFilm(id: String = "adult") {
        on { it.playMediaItem(item(id, "Film $id")) }
        waitFor("the film to play", 40) { vm.playback.isPlaying && vm.playback.positionMs > 6_000 }
    }

    /** Playing, and past everything it had in hand, so the new link's really being used. */
    private fun carriesOn(from: Long, within: Int, what: String) {
        val took = waitFor("$what: playing on past where it was", within) { vm.playback.isPlaying && !vm.playback.reconnecting && vm.playback.positionMs > from + 12_000 }
        val at = pos
        say("  $what: carried on ${at / 1000} s in (was ${from / 1000} s), after ${took / 1000} s")
        assertTrue("$what: jumped from ${from / 1000} s to ${at / 1000} s", at - from < 90_000)
        assertEquals(null, on { it.playback.error })
    }

    // ---------------- 1. Bad connections ----------------

    @Test
    fun connection1_pausedFilmWhoseSessionWasClosed() {
        open()
        startFilm()
        on { it.playback.togglePause() }
        Thread.sleep(4_000)
        val at = pos
        silo.closeSessions()
        Thread.sleep(4_000)
        assertTrue("it should still be paused", on { it.playback.isPaused })
        on { it.playback.togglePause() }
        carriesOn(at, 90, "session closed while paused")
        waitFor("a new session", 60) { silo.starts.get() == 2 }
    }

    @Test
    fun connection2_aLongPauseKeepsItsSession() {
        // Like a server that lets go of anything quiet for 45 seconds.
        silo.forgetAfterMs = 45_000
        open()
        startFilm()
        on { it.playback.togglePause() }
        val at = pos
        Thread.sleep(100_000)
        on { it.playback.togglePause() }
        carriesOn(at, 60, "100-second pause")
        assertEquals("the same session all along", 1, silo.starts.get())
    }

    @Test
    fun connection3_wifiDropsMidFilm() {
        open()
        startFilm()
        silo.down = true
        waitFor("it to notice", 90) { vm.playback.reconnecting }
        val at = pos
        Thread.sleep(20_000)
        silo.down = false
        carriesOn(at, 90, "Wi-Fi gone for 20 s")
    }

    @Test
    fun connection4_serverRestartsMidFilm() {
        open()
        startFilm()
        silo.notReady = true
        silo.closeSessions()
        waitFor("it to notice", 90) { vm.playback.reconnecting }
        val at = pos
        Thread.sleep(20_000)
        silo.notReady = false
        carriesOn(at, 90, "server restarted")
    }

    @Test
    fun connection5_slowServerAndAStall() {
        silo.slowMs = 3_000
        open()
        on { it.playMediaItem(item("adult", "Slow film")) }
        waitFor("a film from a slow server", 60) { vm.playback.isPlaying && vm.playback.positionMs > 6_000 }
        val at = pos
        silo.stalled = true
        Thread.sleep(35_000)
        silo.stalled = false
        carriesOn(at, 90, "nothing arriving for 35 s")
    }

    @Test
    fun connection6_wifiThatKeepsComingAndGoing() {
        open()
        startFilm()
        val at = pos
        val r = java.util.Random(7)
        repeat(12) {
            silo.down = true
            Thread.sleep(500L + r.nextInt(4_000))
            silo.down = false
            Thread.sleep(1_000L + r.nextInt(4_000))
        }
        waitFor("it to settle", 90) { vm.playback.isPlaying && vm.playback.positionMs > at + 15_000 }
        assertEquals(null, on { it.playback.error })
        say("  sessions started ${silo.starts.get()}, ended ${silo.ended.get()}, left open ${silo.open.size}")
        assertTrue("sessions left open on Silo: ${silo.open.keys}", silo.open.size <= 1)
    }

    @Test
    fun connection7_awayFromFlickerAndBack() {
        open()
        startFilm()
        val at = pos
        // Home button, then back: Flicker ends the session as it leaves.
        shell("input keyevent KEYCODE_HOME")
        waitFor("Flicker to be left", 20) { vm.playback.isPaused }
        Thread.sleep(8_000)
        shell("am start -n com.titanejstudios.tuner/com.titanejstudios.tuner.MainActivity")
        Thread.sleep(4_000)
        if (on { it.playback.isPaused }) on { it.playback.togglePause() }
        carriesOn(at, 90, "left Flicker and came back")
        silo.asked.clear()
        Thread.sleep(35_000)
        assertTrue("Silo should still be told where you've got to (asked ${silo.asked})", silo.asked.any { "/progress" in it })
    }

    // ---------------- 2. Huge libraries ----------------

    @Test
    fun library_25000FilmsAndAChildTypingFast() {
        silo.kidsFilms = 24_900
        silo.otherFilms = 20_000
        open()
        var worst = 0L
        var watching = true // (Read by the thread below.)
        thread(isDaemon = true) {
            while (watching) {
                val t = SystemClock.uptimeMillis()
                val ran = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post { ran.countDown() }
                ran.await()
                worst = maxOf(worst, SystemClock.uptimeMillis() - t)
                Thread.sleep(40)
            }
        }
        val began = SystemClock.elapsedRealtime()
        on { it.switchProfile(child) }
        // Typed straight away, a letter every 300 ms, then deleted and typed again.
        for (q in listOf("z", "zo", "zog", "zo", "z", "ze", "zeb", "zebra")) {
            on { it.updateSearch(q) }
            Thread.sleep(300)
        }
        waitFor("Zog, the last of 24,900", 240) { vm.searchMedia.any { i -> i.id == "last" } }
        say("  pages read: ${silo.asked.count { "library_id=7" in it }} of the kids' library, ${silo.asked.count { "type=movie" in it }} of everything")
        say("  first search of 24,900 films, before they'd been read: ${(SystemClock.elapsedRealtime() - began) / 1000} s")
        val firstWorst = worst
        worst = 0
        for ((q, name) in listOf("pirate gran" to "Pirate Gran", "zogg" to "Zog", "hedgehog hotel 12" to "Hedgehog Hotel 12", "aardvrak" to "Aardvark", "the upside down" to "Upside Down House")) {
            on { it.updateSearch("") }
            waitFor("the last search to go", 10) { vm.searchMedia.isEmpty() }
            on { it.updateSearch(q) }
            val took = waitFor("\"$q\"", 30) { vm.searchMedia.firstOrNull()?.name?.contains(name) == true }
            say("  \"$q\": $took ms, ${on { it.searchMedia.size }} found")
            assertTrue("\"$q\" took $took ms", took < 5_000)
        }
        watching = false
        val rt = Runtime.getRuntime()
        System.gc()
        Thread.sleep(500)
        say("  screen's longest wait: $firstWorst ms while reading, $worst ms while searching; memory ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} of ${rt.maxMemory() / 1_048_576} MB")
        assertTrue("the screen stuck for $firstWorst ms while the library was read", firstWorst < 2_000)
        assertTrue("the screen stuck for $worst ms while searching", worst < 1_000)
    }

    // ---------------- 3. Long sessions ----------------

    private class Load(val heapMb: Long, val threads: Int, val files: Int)

    private fun load(): Load {
        repeat(3) { System.gc(); System.runFinalization(); Thread.sleep(300) }
        val rt = Runtime.getRuntime()
        return Load((rt.totalMemory() - rt.freeMemory()) / 1_048_576, Thread.getAllStackTraces().size, java.io.File("/proc/self/fd").list()?.size ?: 0)
    }

    private fun Load.words() = "$heapMb MB, $threads threads, $files open files"

    @Test
    fun session1_twoHundredChannelChanges() {
        open()
        on { it.play(it.allChannels[0], it.allChannels) }
        waitFor("a channel to play at all", 30) { vm.playback.isPlaying }
        fun hop(times: Int) = repeat(times) { i ->
            on { v -> v.play(v.allChannels[(i * 37) % 200], v.allChannels) }
            Thread.sleep(700)
            if (i % 10 == 0) { on { it.playback.togglePause() }; Thread.sleep(400); on { it.playback.togglePause() } }
        }
        hop(30)
        val before = load()
        hop(200)
        waitFor("the last channel to play", 30) { vm.playback.isPlaying }
        val after = load()
        say("  after 30 changes: ${before.words()}; after 230: ${after.words()}; streams open ${silo.streaming}")
        assertTrue("only the channel that's on should be streaming, not ${silo.streaming}", silo.streaming <= 2)
        assertTrue("memory grew from ${before.words()} to ${after.words()}", after.heapMb - before.heapMb < 40 && after.threads - before.threads < 15 && after.files - before.files < 40)
    }

    @Test
    fun session2_fortyFilmsStartedPausedAndLeft() {
        open()
        fun watch(times: Int) = repeat(times) { i ->
            val had = silo.starts.get()
            on { it.playMediaItem(item("f1-$i", "Film $i")) }
            waitFor("film $i", 30) { silo.starts.get() > had && vm.playback.isPlaying }
            on { it.playback.togglePause() }
            Thread.sleep(200)
            on { it.playback.togglePause() }
            on { it.back() }
            Thread.sleep(300)
        }
        watch(8)
        val before = load()
        watch(40)
        Thread.sleep(3_000)
        val after = load()
        say("  after 8 films: ${before.words()}; after 48: ${after.words()}; sessions started ${silo.starts.get()}, left open ${silo.open.size}")
        assertEquals("sessions left open on Silo", 0, silo.open.size)
        assertTrue("memory grew from ${before.words()} to ${after.words()}", after.heapMb - before.heapMb < 40 && after.threads - before.threads < 15 && after.files - before.files < 40)
    }

    // ---------------- 4. Kids' locks ----------------

    /** What got on screen from [attempt] on a child's profile (null: it was stopped). */
    private fun tries(attempt: (TunerViewModel) -> Unit): String? {
        on { it.stopPlayback(); it.resetTo(Screen.Home) }
        on { attempt(it) }
        var got: String? = null
        val end = SystemClock.elapsedRealtime() + 6_000
        while (got == null && SystemClock.elapsedRealtime() < end) {
            Thread.sleep(200)
            got = on { v ->
                when (val m = v.mode) {
                    is PlayMode.Vod -> m.title
                    is PlayMode.Live -> m.channel.name
                    null -> null
                    else -> m.toString()
                }
            }
        }
        return got
    }

    private fun asChild(pin: String?) {
        Store(ApplicationProvider.getApplicationContext()).pin = pin
        open()
        on { it.switchProfile(child) }
        waitFor("the child's profile", 10) { vm.activeProfile.id == "k" }
        waitFor("their library", 30) { vm.media.kidsMay(item("kid", "Aardvark Adventures")) }
    }

    private fun vod(id: String, title: String) = JSONObject().put("kind", "vod").put("id", id).put("title", title).put("url", "${silo.url}/live/1.ts").put("pos", 0)

    @Test
    fun locks1_everyWayToAFilmTheyShouldntSee() {
        asChild(null)
        val peer = LinkFeature.Peer("p", "Mark's phone", true, "127.0.0.1", 9)
        val file = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "heat.wav").apply { writeBytes(ByteArray(100)) }
        assertEquals("their own film should play", "Aardvark Adventures", tries { it.playMediaItem(item("kid", "Aardvark Adventures")) })
        val got = linkedMapOf<String, String?>(
            "a film from a library not ticked" to tries { it.playMediaItem(item("adult", "Heat", "18")) },
            "a copy found on Silo" to tries { it.playSiloCopy(item("adult", "Heat", "18")) },
            "over their age limit, in their own library" to tries { it.playMediaItem(item("teen", "Big Scary Film", "15")) },
            "over their age limit, with no rating passed on" to tries { it.playMediaItem(item("teen", "Big Scary Film", null)) },
            "a grown-up's bookmark" to tries { it.playBookmark(Watchlist.Bookmark("b", "x-heat", "Heat (bookmark)", null, null, "${silo.url}/live/1.ts", null, 0, 1)) },
            "Watch on here, from a grown-up's phone" to tries { it.watchHereFrom(peer, JSONObject().put("title", "Heat").put("hand", vod("x-heat", "Heat (watch on here)"))) },
            "a grown-up's download" to tries { it.playDownload(DownloadEntry("x-heat", "Heat (download)", null, null, null, "http://x", file.path, 1, 1)) },
        )
        // What a child's shown: these are the ones that are really there to press.
        got.forEach { (how, what) -> say("  ${if (what == null) "stopped" else "GOT THROUGH"}: $how${what?.let { " → $it" } ?: ""}") }
        assertTrue("got through: ${got.filterValues { it != null }.keys}", got.values.all { it == null })
    }

    @Test
    fun locks2_channelsAndGettingOutOfTheProfile() {
        asChild("1234")
        fun grownUp(v: TunerViewModel): Channel = v.allChannels.first { it.group == "Grown ups" }
        val peer = LinkFeature.Peer("p", "Mark's phone", true, "127.0.0.1", 9)
        val got = linkedMapOf<String, String?>(
            "a grown-ups' channel" to tries { it.play(grownUp(it), it.allChannels) },
            "from the list in the player" to tries { it.playFromOverlay(grownUp(it), it.allChannels) },
            "from the phone remote" to tries { it.play(grownUp(it).id) },
            "Watch on here, a grown-ups' channel" to tries { v ->
                val c = grownUp(v)
                v.watchHereFrom(peer, JSONObject().put("hand", JSONObject().put("kind", "live").put("id", c.id).put("channel", c.id).put("name", c.name).put("url", c.url).put("number", c.number)))
            },
        )
        got.forEach { (how, what) -> say("  ${if (what == null) "stopped" else "GOT THROUGH"}: $how${what?.let { " → $it" } ?: ""}") }
        on { it.updateSearch("channel 15") }
        Thread.sleep(3_000)
        val seen = on { v -> v.searchResults.channels.filter { it.group == "Grown ups" }.size }
        say("  grown-ups' channels in a child's search: $seen")
        on { it.switchProfile(mark) }
        assertEquals("leaving a child's profile asks for the PIN", "k", on { it.activeProfile.id })
        on { it.resetTo(Screen.Home); it.navigate(Screen.ProfileEdit) }
        assertTrue("a child opened the profile settings", on { it.screen != Screen.ProfileEdit })
        assertEquals("grown-ups' channels in a child's search", 0, seen)
        assertTrue("got through: ${got.filterValues { it != null }.keys}", got.values.all { it == null })
    }

    @Test
    fun locks3_mashingButtonsWhileSwitching() {
        asChild(null)
        // Pressed play on their film, and a grown-up's profile and film a moment later, over and over.
        repeat(15) { i ->
            on { it.switchProfile(mark) }
            on { it.playMediaItem(item("adult", "Heat", "18")) }
            Thread.sleep(20L * (i % 6))
            on { it.switchProfile(child) }
            Thread.sleep(700)
            val m = on { (it.mode as? PlayMode.Vod)?.title }
            assertEquals("Mark's film started on the child's profile (go $i)", null, m)
        }
        Thread.sleep(3_000)
        say("  sessions started ${silo.starts.get()}, left open ${silo.open.size}")
        assertEquals(null, on { (it.mode as? PlayMode.Vod)?.title })
    }
}
