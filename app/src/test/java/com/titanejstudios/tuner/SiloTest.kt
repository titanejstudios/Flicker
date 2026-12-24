package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiloTest {
    @Test
    fun keysAndProfileKeptTogetherInTheToken() {
        val a = SiloApi.Auth("acc", "ref", "7", null)
        assertEquals(a, SiloApi.Auth.decode(a.encode()))
        val b = a.copy(profileToken = "pvt_1")
        assertEquals(b, SiloApi.Auth.decode(b.encode()))
        // A Jellyfin token isn't one.
        assertNull(SiloApi.Auth.decode("abcdef0123"))
        assertEquals("Silo", MediaServer.labelOf(SiloApi.KIND))
    }

    @Test
    fun ownConnectionLookedForAtTheWebAddress() {
        // Hosted, typed bare: https first; at home, the web page's port before the Jellyfin-style one.
        assertEquals("https://media.example.com", MediaServer.siloAddressesToTry("media.example.com").first())
        assertEquals(listOf("http://192.168.1.20:8090", "http://192.168.1.20:8096"), MediaServer.siloAddressesToTry("192.168.1.20"))
        assertEquals(listOf("https://silo.example.com"), MediaServer.siloAddressesToTry("https://silo.example.com"))
    }

    @Test
    fun startAsksForWhatThisDevicePlays() {
        val b = SiloApi("dev", "Flicker on TV", "6.40.0", tv = true).startBody("inst", "42", "1", 90_500)
        for (k in listOf("installation_id", "protocol_version", "client_features", "file_id", "profile_id", "playback_attempt_id",
            "quality_preference", "subtitle_fidelity_preference", "client_capabilities", "client_playback_context")) assertTrue(k, b.has(k))
        assertEquals(3, b.getInt("protocol_version"))
        assertEquals("42", b.getString("file_id"))
        assertEquals(90.5, b.getDouble("start_position"), 0.001)
        val ctx = b.getJSONObject("client_playback_context")
        for (k in listOf("protocol_version", "form_factor", "app_version", "device", "output", "deliveries")) assertTrue(k, ctx.has(k))
        assertTrue(ctx.getJSONObject("deliveries").has("hls"))
        val caps = b.getJSONObject("client_capabilities")
        for (k in listOf("video_evidence", "audio_evidence", "codecs_video", "codecs_video_hardware", "codecs_audio", "containers", "hdr")) assertTrue(k, caps.has(k))
    }

    @Test
    fun timesWithoutJavaTime() {
        assertEquals(1_798_097_400_000L, SiloApi.parseTime("2026-12-24T07:30:00.123Z"))
        assertEquals(0L, SiloApi.parseTime(""))
    }
}
