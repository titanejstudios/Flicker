package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Cell
import com.titanejstudios.tuner.data.ChannelSearch
import com.titanejstudios.tuner.data.RatingRules
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.ui.namesToRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Search puts films and shows first unless it's a channel you're after; ratings on Silo's posters. */
class SearchOrderTest {
    @Test
    fun filmsAndShowsComeFirst() {
        val paw = listOf("24-7 Paw Patrol" to 9848, "Kids OnePlay Paw Patrol HD" to 10283)
        assertFalse(ChannelSearch.channelsFirst("paw patrol", paw, listOf("PAW Patrol: The Mighty Movie (2023)")))
        assertFalse(ChannelSearch.channelsFirst("the grinch", listOf("24-7 The Grinch" to 9887), listOf("How the Grinch Stole Christmas (2000)")))
    }

    @Test
    fun channelsComeFirstWhenItsAChannel() {
        assertTrue(ChannelSearch.channelsFirst("bbc", listOf("UK | BBC One HD" to 1), listOf("BBC Proms (2024)")))
        assertTrue(ChannelSearch.channelsFirst("sky sports", listOf("UK | Sky Sports Main Event" to 20), listOf("Sky Sports Story")))
        assertTrue(ChannelSearch.channelsFirst("101", listOf("Something" to 101), listOf("101 Dalmatians")))
        assertTrue(ChannelSearch.channelsFirst("4k", listOf("UK | Sports UHD" to 5), listOf("4K Nature")))
        // Nothing to watch by that name (near misses don't count).
        assertTrue(ChannelSearch.channelsFirst("paw patrol", listOf("24-7 Paw Patrol" to 9848), emptyList()))
        assertTrue(ChannelSearch.channelsFirst("paw patrol", listOf("24-7 Paw Patrol" to 9848), listOf("Dawn Patrol")))
        assertFalse(ChannelSearch.channelsFirst("paw patrol", emptyList(), emptyList()))
    }

    @Test
    fun siloRatings() {
        assertEquals("IMDb 7.5", RatingRules.text(7.5, "IMDb"))
        assertEquals("★ 8.0", RatingRules.text(8.0, null))
        assertNull(RatingRules.text(null, "IMDb"))
        assertNull(RatingRules.text(0.0, "IMDb"))
        fun silo(name: String, score: Double?) = MediaServer.Item(
            id = name, serverId = "srv", type = "Movie", name = name, seriesName = null, seriesId = null, season = null, episode = null, year = 1995,
            overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 0, played = false, lastPlayedMs = 0, rating = null, score = score,
        )
        // Only the ones without a score of their own are looked up.
        assertEquals(listOf("Alien (1979)", "Ronin (1995)"), namesToRate(listOf(Cell.Own("Alien (1979)"), Cell.Ms(silo("Heat", 8.3)), Cell.Ms(silo("Ronin", null)))) { it })
    }
}
