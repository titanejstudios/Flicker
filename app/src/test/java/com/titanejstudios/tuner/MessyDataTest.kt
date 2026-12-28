package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Catchup
import com.titanejstudios.tuner.data.KidsRules
import com.titanejstudios.tuner.data.M3uParser
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.WatchItem
import com.titanejstudios.tuner.data.Watchlist
import com.titanejstudios.tuner.data.XmltvParser
import com.titanejstudios.tuner.integrations.KidsSilo
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.MediaWho
import com.titanejstudios.tuner.integrations.SiloApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Random
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Playlists, guides and answers from servers as they really come: broken, cut off, or odd. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MessyDataTest {
    private val hour = 3_600_000L
    private val day = XmltvParser.parseTime("20261227000000 +0000")

    private fun prog(i: Int, title: String) = """<programme start="202612270${i}0000 +0000" stop="202612270${i + 1}0000 +0000" channel="bbc1"><title>$title</title><desc>About it</desc></programme>"""
    private fun guide(vararg p: String) = """<?xml version="1.0" encoding="UTF-8"?><tv><channel id="bbc1"><display-name>BBC One</display-name></channel>${p.joinToString("")}</tv>"""
    private fun read(xml: String) = XmltvParser.parseToMap(xml.byteInputStream(), mapOf("bbc1" to listOf("c1")), emptyMap(), day - hour, day + 48 * hour)["c1"].orEmpty()

    @Test
    fun aGuideCutOffAnywhereKeepsWhatCame() {
        val xml = guide(prog(1, "One"), prog(2, "Two"), prog(3, "Three"))
        assertEquals(3, read(xml).size)
        val firstEnds = xml.indexOf("</programme>") + 12
        for (n in firstEnds..xml.length) assertTrue("cut at $n", runCatching { read(xml.take(n)) }.getOrDefault(emptyList()).isNotEmpty())
    }

    @Test
    fun oneBadProgrammeDoesntLoseTheRestOfTheGuide() {
        val bad = mapOf(
            "a bare &" to "Ant & Dec",
            "a < in a title" to "Love <3 Actually",
            "a made-up entity" to "Caf&eacute; Rouge",
            "a control character" to "Bad \u0002 byte",
        )
        val lost = bad.filter { (_, title) -> runCatching { read(guide(prog(1, "One"), prog(2, title), prog(3, "Three"), prog(4, "Four"))) }.getOrDefault(emptyList()).none { it.title == "Four" } }.keys
        assertTrue("everything after it was lost, with: $lost", lost.isEmpty())
    }

    @Test
    fun guideTimesInEveryUsualForm() {
        val right = XmltvParser.parseTime("20260701190000 +0100")
        val forms = listOf("20260701180000 +0000", "20260701180000", "20260701180000Z", "20260701180000 Z", "20260701180000 UTC", "20260701190000 +01:00", "20260701190000+0100", "202607011900 +0100", "202607011800")
        val wrong = forms.filter { XmltvParser.parseTime(it) != right }
        assertTrue("read wrongly: ${wrong.map { it to XmltvParser.parseTime(it) }}", wrong.isEmpty())
    }

    @Test
    fun twoGuidesReadAtOnceKeepTheirTimes() {
        val pool = Executors.newFixedThreadPool(4)
        val jobs = (0 until 4).map { n ->
            Callable {
                (0 until 20_000).count { i ->
                    val h = (i + n) % 24
                    XmltvParser.parseTime("20261227%02d0000 +0000".format(h)) != day + h * hour
                }
            }
        }
        val wrong = pool.invokeAll(jobs).sumOf { it.get() }
        pool.shutdown()
        assertEquals("programme times read wrongly when two guides are read at once", 0, wrong)
    }

    @Test
    fun brokenPlaylistsNeverStopFlicker() {
        val good = "\uFEFF#EXTM3U url-tvg=\"http://x/g.xml\"\r\n" + (1..40).joinToString("") { "#EXTINF:-1 tvg-id=\"c$it\" tvg-chno=\"$it\" catchup=\"default\" catchup-days=\"7\" group-title=\"UK\",Channel $it 🎬\r\nhttp://x/$it.ts\r\n" }
        assertEquals(40, M3uParser.parse(good.byteInputStream(), "s").channels.size)
        val r = Random(5)
        val junk = "\"=,#:{}\n\r\u0000é🎄 "
        repeat(3_000) {
            val sb = StringBuilder(good)
            repeat(1 + r.nextInt(20)) { val at = r.nextInt(sb.length); if (r.nextBoolean()) sb.deleteCharAt(at) else sb.insert(at, junk[r.nextInt(junk.length)]) }
            val channels = M3uParser.parse(sb.take(r.nextInt(sb.length) + 1).toString().byteInputStream(), "s").channels
            assertEquals("ids are all different", channels.size, channels.map { it.id }.toSet().size)
        }
        assertEquals("a web page instead of a playlist", 0, M3uParser.parse("<!DOCTYPE html>\n<html>\n<body>Login</body>\n</html>".byteInputStream()).channels.count { it.url.startsWith("http") })
    }

    @Test
    fun oneDamagedEntryDoesntEmptyAList() {
        val film = WatchItem("a", false, "Elf", null, "Films", 1, url = "http://x")
        val saved = Watchlist.encode(listOf(film, film.copy(id = "b")))
        assertEquals("My list", 2, Watchlist.decode(saved.dropLast(1) + ",null]").size)
        assertEquals("My list, with text in it", 2, Watchlist.decode(saved.dropLast(1) + ",\"x\"]").size)
    }

    @Test
    fun clocksGoingForwardAndBack() {
        val was = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            // Back an hour, 25 October 2026: 1:30 happens twice, and they're an hour apart.
            assertEquals(hour, XmltvParser.parseTime("20261025013000 +0000") - XmltvParser.parseTime("20261025013000 +0100"))
            for (t in listOf("20260329003000 +0000", "20260329013000 +0000", "20261025003000 +0000", "20261025013000 +0000")) {
                val at = XmltvParser.parseTime(t)
                assertTrue("still night at $t", KidsRules.isBedtime(19 * 60, KidsRules.minutesOfDay(at)))
                val ch = com.titanejstudios.tuner.data.Channel(id = "c", name = "c", group = "g", logo = null, url = "http://x", epgId = null, sourceId = "s", catchupDays = 7, catchupTemplate = "http://x/{utc}/{duration}")
                assertEquals("http://x/${at / 1000}/3600", Catchup.url(ch, Programme(at, at + hour, "t", null, null), at + 5 * hour))
            }
        } finally {
            TimeZone.setDefault(was)
        }
    }

    /** One answer from a pretend Silo, whatever's asked. */
    private fun <T> answering(body: String, code: Int = 200, use: (SiloApi, MediaServer.Server) -> T): T {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching {
                socket.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val b = body.toByteArray()
                    c.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
                }
            }
        }
        try {
            val token = SiloApi.Auth("a", "r", "p1", null).encode()
            return use(SiloApi("d", "t", "1", tv = true), MediaServer.Server("srv", SiloApi.KIND, "Home", "http://127.0.0.1:${socket.localPort}", "1", "me", token))
        } finally {
            socket.close()
        }
    }

    @Test
    fun filmsWithDetailsMissing() {
        val body = """{"items":[null,7,{},{"type":"movie"},{"content_id":"a","type":"movie","title":"Elf","year":null,"overview":null,"poster_url":null,"content_rating":null,"genres":null,"runtime":null,"added_at":null},
            {"content_id":"b","type":"movie","title":null},{"content_id":"c","type":"something new","title":"X"},{"content_id":"d","type":"movie","title":"日本 🎬 \u202Eabc","year":"2001","rating_imdb":"7.1","genres":[null,"Family"]}],"page":null}"""
        val films = answering(body) { api, s -> api.search(s, "x") }
        val elf = films.single { it.id == "a" }
        assertTrue(films.any { it.id == "d" })
        val shown = films.flatMap { f -> listOf("description" to f.overview, "poster" to f.image, "rating" to f.rating, "title" to f.name).filter { it.second?.endsWith("null") == true }.map { it.first } + if ("null" in f.genres) listOf("genre") else emptyList() }.toSet()
        assertEquals(null, elf.year)
        assertTrue("the word \"null\" would be shown as: $shown", shown.isEmpty())
        assertNotNull(KidsSilo.Titles(films).search("elf"))
    }

    @Test
    fun aLoginPageOrRubbishInsteadOfAnAnswer() {
        for (body in listOf("", "<html>Sign in to the hotel Wi-Fi</html>", "[]", "null", "{\"items\":{}}", "{\"items\":[")) {
            val r = runCatching { answering(body) { api, s -> api.search(s, "x") } }
            assertTrue("\"$body\" gave ${r.exceptionOrNull()}", r.isSuccess || r.exceptionOrNull() is java.io.IOException || r.exceptionOrNull() is org.json.JSONException)
        }
        for (bad in listOf("", "null", "[]", "{\"a\":null}", "{\"a\":7}", "{\"a\":{}}", "{")) {
            MediaWho.placesFrom(bad)
            MediaWho.parse(bad)
            MediaServer.serversFromJson(bad) { null }
            runCatching { org.json.JSONArray(bad) }.getOrNull()?.let { Store.profilesFromJson(it) }
        }
    }
}
