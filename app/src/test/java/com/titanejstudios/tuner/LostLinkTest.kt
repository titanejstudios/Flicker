package com.titanejstudios.tuner

import com.titanejstudios.tuner.playback.PlaybackController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A film whose link its server has closed (every address here answers 404): a new link's asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LostLinkTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val player = PlaybackController(RuntimeEnvironment.getApplication())

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching {
                    c.use {
                        val r = it.getInputStream().bufferedReader()
                        asked += r.readLine().split(' ')[1]
                        while (!r.readLine().isNullOrEmpty()) Unit
                        it.getOutputStream().apply {
                            write("HTTP/1.1 404 Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            flush()
                        }
                    }
                }
            }
        }
    }

    @After
    fun stop() {
        player.stop()
        socket.close()
    }

    private fun url(name: String) = "http://127.0.0.1:${socket.localPort}/$name.mkv"

    private fun until(what: String, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ready() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(20)
        }
        assertTrue("$what – asked $asked", ready())
    }

    @Test
    fun aClosedLinkIsReplacedAndCarriesOnFromTheSamePlace() {
        val places = ArrayList<Long>()
        player.play(url("old"), live = false, startPositionMs = 600_000)
        player.onLinkLost = { places += it }
        until("asked for a new link") { places.isNotEmpty() }
        assertTrue(player.reconnecting)
        assertEquals(600_000L, places.first())
        // None to be had just then: asked again a little later.
        player.notRenewed()
        until("asked again") { places.size == 2 }
        player.renewed(url("new"), 600_000)
        assertEquals(url("new"), player.currentUrl)
        until("the new link used") { "/new.mkv" in asked }
        assertEquals(600_000L, player.positionMs)
    }

    @Test
    fun itStaysPausedIfYouPausedMeanwhile() {
        val places = ArrayList<Long>()
        player.play(url("old"), live = false, startPositionMs = 600_000)
        player.onLinkLost = { places += it }
        until("asked for a new link") { places.isNotEmpty() }
        player.pause()
        player.renewed(url("new"), 600_000)
        assertTrue(player.isPaused)
        assertTrue(!player.reconnecting)
    }

    @Test
    fun otherFilmsAreLeftAsTheyWere() {
        val places = ArrayList<Long>()
        player.play(url("silo"), live = false)
        player.onLinkLost = { places += it }
        player.play(url("other"), live = false)
        assertEquals(null, player.onLinkLost)
        until("tried again at the same address") { asked.count { it == "/other.mkv" } >= 2 }
        assertTrue(places.isEmpty())
    }
}
