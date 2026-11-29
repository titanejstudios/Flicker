package com.titanejstudios.tuner

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.data.Store
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Flicker on a virtual TV with a 10,000-channel playlist: opens it, goes through the main screens,
 * switches profile and deletes the playlist – checking the screen never stops responding for
 * long (the kind of freeze that deleting a playlist used to cause) and nothing crashes.
 *
 * Run on GitHub by "Test on a virtual TV" (smoke.yml).
 */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private lateinit var server: ServerSocket
    @Volatile private var serving = true

    /** The longest the screen's thread was busy at once, and during what. */
    @Volatile private var worstMs = 0L
    @Volatile private var worstDuring = ""
    @Volatile private var doing = "starting"
    @Volatile private var watching = true

    private val channels = 10_000
    private val groups = listOf("UK: News", "UK: Sport", "UK: Entertainment", "US: Movies", "Kids", "Music", "DE: Sport", "FR: News")

    private fun playlist(): ByteArray {
        val sb = StringBuilder("#EXTM3U\n")
        for (i in 1..channels) {
            val g = groups[i % groups.size]
            sb.append("#EXTINF:-1 tvg-id=\"ch$i.uk\" group-title=\"$g\",${g.substringBefore(':')} Channel $i ${if (i % 3 == 0) "HD" else ""}\n")
            sb.append("http://127.0.0.1:9/live/$i.ts\n")
        }
        return sb.toString().toByteArray()
    }

    @Before
    fun setUp() {
        // The playlist, served from this test (no internet needed).
        val body = playlist()
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (serving) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    s.getInputStream().bufferedReader().let { r -> while (r.readLine()?.isNotEmpty() == true) Unit }
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: audio/x-mpegurl\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
                runCatching { s.close() }
            }
        }
        val store = Store(ApplicationProvider.getApplicationContext())
        store.deviceMode = "tv"
        store.sources = listOf(Source.M3u("smoke", "Smoke test", "http://127.0.0.1:${server.localPort}/list.m3u", null))

        // Watches the screen's thread: a tick every 50 ms, and how late each one ran.
        val main = Handler(Looper.getMainLooper())
        thread(isDaemon = true) {
            while (watching) {
                val posted = SystemClock.uptimeMillis()
                val ran = java.util.concurrent.CountDownLatch(1)
                main.post { ran.countDown() }
                ran.await()
                val late = SystemClock.uptimeMillis() - posted
                if (late > worstMs) {
                    worstMs = late
                    worstDuring = doing
                }
                if (late > 700) Log.w("FlickerSmoke", "Screen busy for $late ms while: $doing")
                Thread.sleep(50)
            }
        }
    }

    @After
    fun tearDown() {
        watching = false
        serving = false
        runCatching { server.close() }
    }

    private fun waitFor(what: String, timeoutMs: Long, check: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < until) {
            if (check()) return
            Thread.sleep(250)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private fun step(name: String, settleMs: Long = 3_000, action: (TunerViewModel) -> Unit) {
        doing = name
        Log.i("FlickerSmoke", "Step: $name")
        scenario.onActivity { action(ViewModelProvider(it)[TunerViewModel::class.java]) }
        Thread.sleep(settleMs)
    }

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Test
    fun bigPlaylistNoFreezes() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var vm: TunerViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[TunerViewModel::class.java] }

        doing = "loading 10,000 channels"
        waitFor("the channels to load", 180_000) { vm.allChannels.size >= channels * 9 / 10 }
        // The first few seconds after loading: caches warming, Home filling in.
        doing = "settling after loading"
        Thread.sleep(8_000)
        // Start-up work is allowed to be slower; what matters is what you do next.
        val startWorst = worstMs
        Log.i("FlickerSmoke", "Worst during start-up: $startWorst ms ($worstDuring)")
        worstMs = 0L

        step("opening the TV guide") { it.navigate(Screen.Guide) }
        step("back to Home") { it.navigate(Screen.Home) }
        step("opening Settings") { it.navigate(Screen.Settings) }
        step("opening Films") { it.navigate(Screen.Movies) }
        step("adding a profile") { it.saveProfile(com.titanejstudios.tuner.data.Profile("smoke-profile", "Smoke")) }
        step("switching profile") { v -> v.profiles.firstOrNull { p -> p.name == "Smoke" }?.let { v.switchProfile(it) } }
        step("back to Home") { it.navigate(Screen.Home) }
        step("deleting the playlist", settleMs = 10_000) { v -> v.sources.firstOrNull()?.let { v.deleteSource(it) } }
        doing = "after deleting"
        Thread.sleep(3_000)

        scenario.onActivity { assertTrue("Flicker should still be open", !it.isFinishing) }
        Log.i("FlickerSmoke", "Worst after start-up: $worstMs ms ($worstDuring) · speed: " + com.titanejstudios.tuner.data.Timings.summary())
        // A virtual TV is slow, so this is generous: a real freeze (like the old one) is many seconds.
        assertTrue("The screen stopped responding for $worstMs ms while: $worstDuring", worstMs < 4_000)
        scenario.close()
    }
}
