package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.MediaWho
import com.titanejstudios.tuner.integrations.SiloApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each of Flicker's profiles is its own person on Silo, Jellyfin and Emby. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MediaWhoTest {
    private fun silo(access: String, profile: String) =
        MediaServer.Server("s", SiloApi.KIND, "Home", "http://x", "1", "account · Mark", SiloApi.Auth(access, "r$access", profile, null).encode())

    private val film = MediaServer.Item(
        id = "f", serverId = "s", type = "Movie", name = "Heat", seriesName = null, seriesId = null, season = null, episode = null, year = 1995,
        overview = null, image = "x", backdrop = null, positionMs = 0, durationMs = 100 * 60_000L, played = false, lastPlayedMs = 0, rating = null,
    )

    @Test
    fun theOldSignInStaysWithItsOwner() {
        val s = silo("a", "p1")
        assertEquals("m", MediaWho.ownerOf(s, listOf("h" to "Hannah", "m" to "mark ")))
        // The only grown-up, whatever it's called; nobody when it can't be told.
        assertEquals("e", MediaWho.ownerOf(s, listOf("e" to "Everyone")))
        assertNull(MediaWho.ownerOf(s, listOf("a" to "Ann", "b" to "Bob")))
    }

    @Test
    fun aRenewedKeyKeepsEachProfile() {
        val hannah = MediaWho.of(silo("old", "p2").copy(userName = "account · Hannah"))
        val now = MediaWho.asProfile(silo("new", "p1"), MediaWho.parse(MediaWho.toJson(mapOf("k" to hannah)))["k"])
        assertEquals(SiloApi.Auth("new", "rnew", "p2", null), SiloApi.Auth.decode(now.token))
        assertEquals("Hannah", MediaWho.personOf(now.userName))
        assertTrue(now.own)
        assertFalse(MediaWho.asProfile(silo("new", "p1"), null).own)
    }

    @Test
    fun nobodysPlayIsntSavedOnSilo() {
        val api = SiloApi("dev", "TV", "1", tv = true)
        assertEquals("client", api.startBody("i", "1", "p", 5_000, keep = false).getString("progress_persistence"))
        assertEquals("server", api.startBody("i", "1", "p", 5_000).getString("progress_persistence"))
    }

    @Test
    fun placesAreKeptHere() {
        var l = MediaWho.mark(emptyMap(), film, 10_000, 0, 1)
        assertTrue("a quick look", l.isEmpty())
        l = MediaWho.placesFrom(MediaWho.placesToJson(MediaWho.mark(l, film, 50 * 60_000L, 0, 2)))
        assertEquals(50 * 60_000L, MediaWho.mine(l, film).positionMs)
        assertEquals("Heat", MediaWho.going(l, "s").single().name)
        assertTrue(MediaWho.going(l, "other").isEmpty())
        l = MediaWho.mark(l, film, 98 * 60_000L, 0, 3)
        assertTrue(MediaWho.mine(l, film).played)
        assertTrue(MediaWho.going(l, "s").isEmpty())
        assertFalse(MediaWho.mine(MediaWho.watched(l, film, false, 4), film).played)
    }
}
