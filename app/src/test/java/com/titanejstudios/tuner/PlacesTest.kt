package com.titanejstudios.tuner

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

    private fun place(name: String, partWay: Boolean = false, opened: Boolean = false, works: Boolean = true) =
        PlayPlace(name, partWay, opened) { fromStart, onFail ->
            did += name + if (fromStart) " from the start" else ""
            if (!works) onFail?.invoke() ?: run { did += "error" }
        }

    private fun card(opened: InfoPlay?, places: List<PlayPlace>, series: Boolean = false) =
        cardPlay(opened, places, series) { order, fromStart -> playThrough(order, fromStart) {} }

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
    fun carriesOnWithTheCopyYouStarted() {
        val p = card(null, listOf(place("Plex"), place("Silo"), place("your provider", partWay = true)))!!
        assertEquals("▶ Resume", p.label)
        assertEquals("your provider", p.from)
        p.play()
        // From the start there's no place to lose: the usual order.
        p.fromStart!!()
        assertEquals(listOf("your provider", "Plex from the start"), did)
        // Two started: the one you opened.
        assertEquals("Silo", playOrder(listOf(place("Plex", partWay = true), place("Silo", partWay = true, opened = true))).first().name)
    }

    @Test
    fun showsOpenAndEpisodesStayExact() {
        assertEquals("▶ Episodes", card(null, listOf(place("Jellyfin"), place("your provider")), series = true)!!.label)
        val episode = InfoPlay("▶ Resume S2 E3", {}, from = "Plex", strict = true)
        assertSame(episode, card(episode, listOf(place("Silo")), series = true))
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
