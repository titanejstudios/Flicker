package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.ChannelQuality
import com.titanejstudios.tuner.data.StreamProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelQualityTest {
    private fun ts(name: String) = javaClass.getResourceAsStream("/probe/$name")!!.readBytes()

    @Test
    fun readsThePictureSizeFromTheStream() {
        assertEquals(3840 to 2160, StreamProbe.tsPictureSize(ts("uhd_hevc.ts")))
        assertEquals(1920 to 1080, StreamProbe.tsPictureSize(ts("hd_h264.ts")))
        assertEquals(720 to 576, StreamProbe.tsPictureSize(ts("sd_mpeg2.ts")))
    }

    /** [bytes] of video with no sequence header in it, as the stream's own video packets. */
    private fun videoPackets(sample: ByteArray, bytes: Int): ByteArray {
        // The video's packet number: the one most of the sample's packets have.
        fun pid(p: Int) = ((sample[p + 1].toInt() and 0x1F) shl 8) or (sample[p + 2].toInt() and 0xFF)
        val video = (0 until sample.size / 188).groupingBy { pid(it * 188) }.eachCount().maxByOrNull { it.value }!!.key
        val out = ByteArray(bytes / 188 * 188) { 0x55 }
        for (p in out.indices step 188) {
            out[p] = 0x47
            out[p + 1] = (video shr 8).toByte()
            out[p + 2] = video.toByte()
            out[p + 3] = 0x10
        }
        return out
    }

    @Test
    fun findsThePictureSizeHoweverLongItTakes() {
        val s = ts("uhd_hevc.ts")
        // Joined part-way through a picture: the stream's list of contents, 6 MB of video, then the header.
        val lists = s.copyOf(188 * 3)
        val late = lists + videoPackets(s, 6 * 1024 * 1024) + s
        val start = System.nanoTime()
        assertEquals(3840 to 2160, StreamProbe.tsPictureSize(late))
        assertTrue("took too long", System.nanoTime() - start < 5_000_000_000L)
        // Arriving in awkward pieces, starting in the middle of a packet.
        val f = StreamProbe.SizeFinder()
        val cut = s.copyOfRange(0, s.size)
        val offset = ByteArray(77) { 1 } + cut
        for (i in offset.indices step 101) {
            val piece = offset.copyOfRange(i, minOf(i + 101, offset.size))
            f.feed(piece, piece.size)
        }
        assertEquals(3840 to 2160, f.finish())
    }

    @Test
    fun saysWhyItCouldntCheck() {
        val nothing = runCatching { StreamProbe.readTs(java.io.ByteArrayInputStream(ByteArray(0))) }.exceptionOrNull() as StreamProbe.Failed
        assertTrue(nothing.offAir)
        val junk = runCatching { StreamProbe.readTs(java.io.ByteArrayInputStream(ByteArray(500_000) { 9 })) }.exceptionOrNull() as StreamProbe.Failed
        assertFalse(junk.offAir)
        assertTrue(StreamProbe.refused(404).offAir)
        assertFalse(StreamProbe.refused(403).offAir)
        assertEquals("Off air", ChannelQuality.label(null, ChannelQuality.Miss.OFF_AIR))
        assertEquals("Couldn't check", ChannelQuality.label(null, ChannelQuality.Miss.FAILED))
        assertEquals("✓ Real 4K", ChannelQuality.label(ChannelQuality.Q(3840, 2160, 24.0, 1), ChannelQuality.Miss.FAILED))
    }

    @Test
    fun theSamePlaylistSentTwiceIsSpotted() {
        val a = com.titanejstudios.tuner.data.Source.M3u("1", "Mine", "http://example.com/a.m3u", null)
        assertTrue(a.sameAs(a.copy(id = "2", name = "Playlist")))
        assertFalse(a.sameAs(a.copy(id = "2", playlistUrl = "http://example.com/b.m3u")))
        val x = com.titanejstudios.tuner.data.Source.Xtream("1", "Mine", "http://example.com", "u", "p", false, null)
        assertTrue(x.sameAs(x.copy(id = "2", name = "Provider")))
        assertFalse(x.sameAs(x.copy(username = "other")))
        assertFalse(x.sameAs(a))
    }

    @Test
    fun verdicts() {
        assertEquals("✓ Real 4K", ChannelQuality.label(ChannelQuality.Q(3840, 2160, 24.0, 1)))
        assertEquals("4K size, low quality", ChannelQuality.label(ChannelQuality.Q(3840, 2160, 6.0, 1)))
        assertEquals("✗ Really 1080p", ChannelQuality.label(ChannelQuality.Q(1920, 1080, 8.0, 1)))
        assertEquals("? Not checked", ChannelQuality.label(null))
        // Size known, rate not: counted as real.
        assertEquals("✓ Real 4K", ChannelQuality.label(ChannelQuality.Q(3840, 2160, 0.0, 1)))
    }

    @Test
    fun whatClaimsToBe4k() {
        assertTrue(ChannelQuality.claims4k("Sky Sports Main Event 4K", "UK | Sport"))
        assertTrue(ChannelQuality.claims4k("Sky Sports Main Event", "UK | 4K"))
        assertTrue(ChannelQuality.claims4k("BT Sport UHD", "Sport"))
        assertTrue(ChannelQuality.claims4k("Nature 2160p", "Docs"))
        assertFalse(ChannelQuality.claims4k("4Kids TV", "Kids"))
        assertFalse(ChannelQuality.claims4k("Sky Sports Main Event FHD", "UK | Sport"))
        assertTrue(ChannelQuality.isFourKQuery("4K"))
        assertTrue(ChannelQuality.isFourKQuery("uhd channels"))
        assertFalse(ChannelQuality.isFourKQuery("4kids"))
    }

    @Test
    fun newestMeasurementWins() {
        val a = mapOf("sky" to ChannelQuality.Q(1920, 1080, 8.0, 10))
        val b = mapOf("sky" to ChannelQuality.Q(3840, 2160, 20.0, 20), "bt" to ChannelQuality.Q(3840, 2160, 18.0, 5))
        val m = ChannelQuality.merge(a, b)
        assertEquals(2160, m["sky"]!!.h)
        assertEquals(2, m.size)
        assertEquals(m.keys, ChannelQuality.decode(ChannelQuality.encode(m)).keys)
    }

    @Test
    fun playerBadgeIsWhatsReallyPlaying() {
        val name = "UK: BBC ONE LONDON 4K ◉"
        // Playing: 1080p, though the name says 4K.
        assertEquals("1080p · not 4K" to true, ChannelQuality.pictureBadge(name, "UK", 1920, 1080, null))
        // Really 4K.
        assertEquals("4K" to false, ChannelQuality.pictureBadge(name, "UK", 3840, 2160, null))
        // Before the picture arrives: what the check found…
        val checked = ChannelQuality.Q(1920, 1080, 6.0, 1L)
        assertEquals("1080p · not 4K" to true, ChannelQuality.pictureBadge(name, "UK", 0, 0, checked))
        // …or, not checked, what the name says.
        assertEquals("4K" to false, ChannelQuality.pictureBadge(name, "UK", 0, 0, null))
        assertEquals("HD" to false, ChannelQuality.pictureBadge("Cartoonio FHD (5.1)", "Kids", 0, 0, null))
        // Ordinary channels: their real size, nothing amber.
        assertEquals("720p" to false, ChannelQuality.pictureBadge("Dave HD", "UK", 1280, 720, null))
        assertEquals("SD" to false, ChannelQuality.pictureBadge("Old Channel", "UK", 720, 576, null))
        assertEquals(null, ChannelQuality.pictureBadge("Old Channel", "UK", 0, 0, null))
    }
}
