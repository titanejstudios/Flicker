package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloTitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** One ▶ Play: Plex, else Jellyfin or Emby, else Silo, else your provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlacesTest {
    private val did = ArrayList<String>()

    private fun place(name: String, at: Long = 0, seen: Long = 0, works: Boolean = true) =
        PlayPlace(name, if (at > 0) EpMark(at, 100_000, false, seen) else null) { from, onFail ->
            did += name + if (from != null) " at $from" else ""
            if (!works) onFail?.invoke() ?: run { did += "error" }
        }

    private fun card(opened: InfoPlay?, places: List<PlayPlace>, series: Boolean = false, show: InfoPlay? = null) =
        cardPlay(opened, places, series, show) { order, from -> playThrough(order, from) {} }

    @Test
    fun playsFromTheFirstPlaceThatHasIt() {
        val p = card(null, listOf(place("Plex"), place("Silo"), place("your provider")))!!
        assertEquals("▶ Play", p.label)
        assertEquals("Plex", p.from)
        assertNull(p.fromStart)
        p.play()
        assertEquals(listOf("Plex"), did)
    }

    @Test
    fun oneThatWontStartHandsOverToTheNext() {
        card(null, listOf(place("Plex", works = false), place("Silo", works = false), place("your provider")))!!.play()
        assertEquals(listOf("Plex", "Silo", "your provider"), did)
        did.clear()
        // The last one says what went wrong.
        card(null, listOf(place("your provider", works = false)))!!.play()
        assertEquals(listOf("your provider", "error"), did)
    }

    @Test
    fun yourPlaceComesWithYou() {
        // Started at the provider: Silo's still first, from the same place. (The newest place of two.)
        val p = card(null, listOf(place("Silo", at = 5, seen = 1), place("your provider", at = 700, seen = 2)))!!
        assertEquals("▶ Resume", p.label)
        assertEquals("Silo", p.from)
        p.play()
        p.fromStart!!()
        assertEquals(listOf("Silo at 700", "Silo at 0"), did)
        did.clear()
        card(null, listOf(place("Silo", works = false), place("your provider", at = 700, seen = 2)))!!.play()
        assertEquals(listOf("Silo at 700", "your provider at 700"), did)
    }

    @Test
    fun showsSayWhatsNextOnceTheyKnow() {
        assertEquals("▶ Episodes", card(null, listOf(place("Jellyfin"), place("your provider")), series = true)!!.label)
        val next = InfoPlay("▶ Play next: S7 E17", {}, from = "Silo")
        assertSame(next, card(null, listOf(place("Silo")), series = true, show = next))
        val opened = InfoPlay("▶ Play", {})
        assertSame(opened, card(opened, emptyList()))
        assertNull(card(null, emptyList()))
    }

    private fun item(id: String, server: String, name: String, year: Int?) = MediaServer.Item(
        id = id, serverId = server, type = "Movie", name = name, seriesName = null, seriesId = null, season = null, episode = null, year = year,
        overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 0, played = false, lastPlayedMs = 0, rating = null,
    )

    @Test
    fun everyServersCopyIsFound() {
        val t = SiloTitles(listOf(item("a", "silo", "Oldboy", 2003), item("b", "jelly", "Oldboy", 2003), item("c", "silo", "Oldboy", 2013)), emptyList())
        assertEquals(listOf("a", "b"), t.findAll("Oldboy", "2003", false).map { it.id })
        assertEquals(listOf("c"), t.findAll("UK | Oldboy (2013)", null, false).map { it.id })
        assertTrue(t.findAll("Oldboy", "1990", false).isEmpty())
    }

    @Test
    fun jellyfinsWholeLibraryIsRead() {
        val asked = CopyOnWriteArrayList<String>()
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching {
                socket.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    val path = r.readLine().split(' ')[1]
                    while (!r.readLine().isNullOrEmpty()) Unit
                    asked += path
                    val start = Regex("StartIndex=(\\d+)").find(path)!!.groupValues[1].toInt()
                    val items = (start until minOf(start + 200, 250)).joinToString(",") {
                        """{"Id":"$it","Type":"Movie","Name":"Film $it","ProductionYear":2000,"Genres":["Drama"],"CommunityRating":7.5,"DateCreated":"2026-01-02T03:04:05.0000000Z","UserData":{"PlaybackPositionTicks":50000000}}"""
                    }
                    val body = """{"Items":[$items],"TotalRecordCount":250}""".toByteArray()
                    c.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }
        val s = MediaServer.Server("jelly", "jellyfin", "Home", "http://127.0.0.1:${socket.localPort}", "u", "me", "token")
        val l = MediaServer("d", "TV", "1").titles(s, false, 20_000)
        socket.close()
        assertEquals(250, l.size)
        assertEquals(2, asked.size)
        assertEquals(listOf("Drama"), l[0].genres)
        assertEquals(7.5, l[0].score!!, 0.0)
        assertTrue(l[0].addedMs > 0)
        // Where you'd got to isn't kept in the list (it'd be hours old).
        assertEquals(0L, l[0].positionMs)
    }
}
