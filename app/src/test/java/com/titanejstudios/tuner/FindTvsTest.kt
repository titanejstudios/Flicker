package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.ExtraTime
import com.titanejstudios.tuner.integrations.LinkServer
import com.titanejstudios.tuner.integrations.TvShare
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Finding the TVs on the Wi-Fi, and extra minutes for the kids getting to them once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FindTvsTest {
    private fun at(vararg a: String) = a.map { InetAddress.getByName(it) }

    @Test
    fun aTvThatGivesAnIpv6AddressFirstIsStillFound() {
        assertEquals(listOf("192.168.1.20", "[2a00:23c5:0:0:0:0:0:7]"), TvShare.usable(at("fe80::1", "2a00:23c5::7", "192.168.1.20")))
        assertEquals(listOf("192.168.1.20"), TvShare.usable(at("192.168.1.20")))
        assertEquals(emptyList<String>(), TvShare.usable(at("fe80::1")))
    }

    private fun answering(status: String, body: String): ServerSocket {
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                runCatching {
                    c.use {
                        val r = it.getInputStream().bufferedReader()
                        while (!r.readLine().isNullOrEmpty()) Unit
                        it.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
            }
        }
        return s
    }

    @Test
    fun everyAddressAndPortIsTried() {
        val shut = ServerSocket(0).let { s -> s.localPort.also { s.close() } }
        answering("200 OK", """{"id":"tv1","name":"Living room"}""").use { tv ->
            val a = LinkServer.greet(listOf("127.0.0.1"), listOf(shut, tv.localPort), "k", 1_000)
            assertEquals("tv1", a?.info?.optString("id"))
            assertEquals(tv.localPort, a?.port)
        }
        assertNull(LinkServer.greet(listOf("127.0.0.1"), listOf(shut), "k", 1_000))
        // One that isn't linked any more is told apart from no answer at all.
        answering("403 Forbidden", "{}").use { tv ->
            val a = LinkServer.greet(listOf("127.0.0.1"), listOf(tv.localPort), "k", 1_000)
            assertNotNull(a)
            assertNull(a!!.info)
        }
    }

    private fun gift(id: String, day: String = "20261231") = ExtraTime.gift(id, "jack", 30, null, day, 5L)

    @Test
    fun waitingMinutesAreTakenOnceAndOnlyByTvsThatDidntHear() {
        var list = ExtraTime.waiting(null, gift("old", "20261230"), emptyList())
        list = ExtraTime.waiting(list, gift("a"), listOf("tv1"))
        list = ExtraTime.waiting(list, gift("b"), emptyList())
        fun due(me: String, taken: Set<String> = emptySet(), day: String = "20261231") = ExtraTime.due(JSONArray(list), day, me, taken).map { it.optString("gift") }
        assertEquals(listOf("b"), due("tv1"))
        assertEquals(listOf("a", "b"), due("tv2"))
        assertEquals(listOf("b"), due("tv2", taken = setOf("a")))
        assertEquals(emptyList<String>(), due("tv2", day = "20270101"))
        list = ExtraTime.without(list, "b")
        assertEquals(listOf("a"), due("tv2"))
        assertEquals(emptyList<String>(), ExtraTime.due(null, "20261231", "tv2", emptySet()).map { it.toString() })
    }

    @Test
    fun whatTheGrownUpIsTold() {
        fun said(reached: Int = 0, google: Boolean = false, refused: Boolean = false, linked: Boolean = true) = ExtraTime.said("Jack", 30, reached, google, refused, linked)
        assertEquals("+30 minutes for Jack today ✓", said(reached = 1, refused = true))
        assertTrue(said(google = true).contains("went through your Google account"))
        assertTrue(said(refused = true).contains("isn't linked to this phone any more"))
        assertTrue(said(linked = false).startsWith("Link your TV first"))
        assertTrue(said().startsWith("No TV answered"))
    }
}
