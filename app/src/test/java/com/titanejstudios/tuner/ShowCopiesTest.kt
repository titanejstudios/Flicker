package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.data.StreamReason
import com.titanejstudios.tuner.integrations.MediaServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A show in more than one place: what's next, with your place from all of them. And why a stream won't play. */
class ShowCopiesTest {
    private fun ep(s: Int, e: Int) = Episode("p/$s-$e", s, e, "T$s-$e", "http://x", null, null, 0)
    private fun item(s: Int, e: Int, pos: Long = 0, played: Boolean = false) = MediaServer.Item(
        "$s-$e", "silo", "Episode", "Silo $s-$e", "Show", "show", s, e, null, null, null, null, pos, 100, played, 0, null,
    )
    private val silo = item(0, 0).copy(id = "show", type = "Series", name = "Show")
    private val provider = SeriesItem("s", "src", "1", "Show", null, "", null, null)

    private fun show(atProvider: List<Episode>, onSilo: List<MediaServer.Item>) =
        ShowCopies("Show", null, provider, null, listOf(silo), providerEps = atProvider, serverEps = mapOf("silo" to onSilo))

    private fun next(c: ShowCopies, atProvider: Map<String, EpMark>): ShowCopies.Next = c.next(
        c.marks(emptyMap(), { atProvider[it.id] }, { null }) { i -> if (i.played) EpMark(0, 100, true, 0) else i.positionMs.takeIf { it > 0 }?.let { EpMark(it, 100, false, 0) } },
    )!!

    private fun done(at: Long) = EpMark(0, 100, true, at)

    @Test
    fun theNextOneAfterTheLastYouFinished() {
        val c = show(listOf(ep(1, 1), ep(1, 2), ep(1, 3), ep(1, 4), ep(0, 1)), emptyList())
        assertEquals("▶ Play S1 E1", next(c, emptyMap()).label)
        // (E1 skipped long ago doesn't take you back to it.)
        assertEquals("▶ Play next: S1 E3", next(c, mapOf("p/1-2" to done(5))).label)
        val going = next(c, mapOf("p/1-2" to done(5), "p/1-3" to EpMark(40, 100, false, 6)))
        assertEquals("▶ Resume S1 E3", going.label)
        assertEquals(40L, going.positionMs)
        // Half of an old one, then on to later ones: not back to the old one.
        assertEquals("▶ Play next: S1 E4", next(c, mapOf("p/1-1" to EpMark(40, 100, false, 2), "p/1-3" to done(5))).label)
        assertEquals("▶ Watch again: S1 E1", next(c, (1..4).associate { "p/1-$it" to done(it.toLong()) }).label)
    }

    @Test
    fun ticksFromYourProviderCountOnSilo() {
        // Watched up to E2 at the provider, E3 since on Silo (which doesn't say when); E5 is only at the provider.
        val c = show((1..5).map { ep(7, it) }, listOf(item(7, 1), item(7, 2), item(7, 3, played = true), item(7, 4)))
        assertEquals("▶ Play next: S7 E4", next(c, mapOf("p/7-1" to done(1), "p/7-2" to done(2))).label)
        assertEquals(5, c.keys.size)
        assertEquals("Silo 7-4", c.titleOf(ShowCopies.key(7, 4)))
        assertNull(c.onServer("silo", ShowCopies.key(7, 5)))
        assertEquals("T7-5", c.titleOf(ShowCopies.key(7, 5)))
        assertEquals(ShowCopies.key(7, 5), c.after(ShowCopies.key(7, 4)))
        assertNull(c.after(ShowCopies.key(7, 5)))
    }

    @Test
    fun specialsComeLastAndNamesAreRead() {
        val c = show(listOf(ep(0, 1), ep(2, 1), ep(1, 1)), emptyList())
        assertEquals(listOf(1, 2, 0), c.seasons)
        assertEquals(ShowCopies.key(7, 16), ShowCopies.keyIn("S7 E16  Desperate Housewives - S07E16 - Searching"))
        assertEquals(ShowCopies.key(2, 3), ShowCopies.keyIn("Severance · S2 E3"))
        assertNull(ShowCopies.keyIn("Drama"))
    }

    @Test
    fun theLatestPlaceWins() {
        val old = EpMark(10, 100, false, 1)
        val new = EpMark(60, 100, false, 9)
        assertEquals(new, ShowCopies.newest(listOf(new, old)))
        assertTrue(ShowCopies.newest(listOf(old, EpMark(0, 100, true, 0)))!!.done)
        // Watching it again since finishing it.
        assertFalse(ShowCopies.newest(listOf(done(5), new))!!.done)
        assertTrue(ShowCopies.mark(95, 100, 1).done)
    }

    @Test
    fun whatTheProviderReallySent() {
        fun said(code: Int, type: String?, body: String) = StreamReason.explain(code, type, body.toByteArray())
        assertEquals("it sent a message instead of the video: “Max connections reached”", said(200, "text/html", "<html><style>b{}</style><b>Max connections</b> reached</html>").text)
        assertEquals("it sent nothing at all", said(200, "video/mp4", "").text)
        // Never a link: it can have your password in.
        assertFalse("secret" in said(200, null, "Moved to http://host/user/secret/1.mkv now").text)
        assertTrue(said(403, null, "").text.startsWith("it was refused"))
        assertTrue(said(200, null, "#EXTM3U\n#EXT-X-VERSION:3").hls)
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1, 0, 0, 0)
        assertTrue(StreamReason.explain(206, "video/x-matroska", mkv).video)
    }
}
