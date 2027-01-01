package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.CastMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a Chromecast is sent. */
class CastMediaTest {
    private fun send(url: String?, live: Boolean): CastMedia.Ready = (CastMedia.plan(url, live) as CastMedia.Plan.Send).ready

    @Test
    fun aLiveChannelGoesAsItsHlsVersion() {
        val r = send("http://example.com:8080/live/user/pass/1234.ts", live = true)
        assertEquals("http://example.com:8080/live/user/pass/1234.m3u8", r.url)
        assertEquals("application/x-mpegURL", r.contentType)
        assertTrue(r.live)
        assertNull(r.warning)
    }

    @Test
    fun filmsGoAsTheyAre() {
        val r = send("http://example.com/movie/user/pass/99.mp4", live = false)
        assertEquals("video/mp4", r.contentType)
        assertNull(r.warning)
        // MKV is sent, with a warning: not every TV plays it.
        assertNotNull(send("http://example.com/movie/user/pass/99.mkv?x=1", live = false).warning)
    }

    @Test
    fun whatsOnThePhoneCantBeCast() {
        assertTrue(CastMedia.plan("file:///storage/emulated/0/Movies/Flicker/a.ts", false) is CastMedia.Plan.No)
        assertTrue(CastMedia.plan("http://127.0.0.1:8765/rec/1.ts", false) is CastMedia.Plan.No)
        assertTrue(CastMedia.plan(null, true) is CastMedia.Plan.No)
    }
}
