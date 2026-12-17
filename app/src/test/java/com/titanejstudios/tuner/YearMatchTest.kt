package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.Tmdb
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YearMatchTest {
    private fun film(title: String, date: String, popularity: Double) =
        JSONObject().put("title", title).put("original_title", title).put("release_date", date).put("popularity", popularity)

    private val oldboys = JSONArray(listOf(film("Oldboy", "2003-11-21", 40.0), film("Oldboy", "2013-11-27", 12.0)))

    @Test
    fun aRemakeIsTheRemake() {
        assertEquals("2013-11-27", Tmdb.bestMatch(oldboys, "Oldboy", false, 2013)?.optString("release_date"))
        assertEquals("2003-11-21", Tmdb.bestMatch(oldboys, "Oldboy", false, 2003)?.optString("release_date"))
        // No year in the name: the best-known one.
        assertEquals("2003-11-21", Tmdb.bestMatch(oldboys, "Oldboy", false)?.optString("release_date"))
        // A wrong year that matches neither: still the best-known one.
        assertEquals("2003-11-21", Tmdb.bestMatch(oldboys, "Oldboy", false, 1990)?.optString("release_date"))
    }

    @Test
    fun theNewestRatingWins() {
        val mine = JSONObject().put("f:Oldboy - 2013", JSONArray(listOf(8.2, "TMDB", 100L, "18")))
        val theirs = JSONObject()
            .put("f:Oldboy - 2013", JSONArray(listOf(5.7, "IMDb", 200L, "18")))
            .put("f:Parasite", JSONArray(listOf(8.5, "IMDb", 50L, "15")))
        assertTrue(LinkSync.mergeRatings(mine, theirs))
        assertEquals(5.7, mine.getJSONArray("f:Oldboy - 2013").getDouble(0), 0.01)
        assertEquals(8.5, mine.getJSONArray("f:Parasite").getDouble(0), 0.01)
        // Older than what's here: kept as it is.
        assertFalse(LinkSync.mergeRatings(mine, JSONObject().put("f:Parasite", JSONArray(listOf(1.0, "TMDB", 10L, "")))))
    }
}

class MemorySizesTest {
    private val mb = 1024L * 1024

    @org.junit.Test
    fun buffersFitTheHeap() {
        // Fire Stick 4K (384 MB): 64 MB, not 128.
        org.junit.Assert.assertEquals(64 * mb, com.titanejstudios.tuner.playback.PlaybackController.bufferFor(384 * mb, false).toLong())
        // Google TV Streamer (512 MB): 85 MB.
        org.junit.Assert.assertEquals(512 * mb / 6, com.titanejstudios.tuner.playback.PlaybackController.bufferFor(512 * mb, false).toLong())
        // Phones with plenty: 128 MB at most; Lite 48 MB at most; never under 24 MB.
        org.junit.Assert.assertEquals(128 * mb, com.titanejstudios.tuner.playback.PlaybackController.bufferFor(2048 * mb, false).toLong())
        org.junit.Assert.assertEquals(48 * mb, com.titanejstudios.tuner.playback.PlaybackController.bufferFor(512 * mb, true).toLong())
        org.junit.Assert.assertEquals(24 * mb, com.titanejstudios.tuner.playback.PlaybackController.bufferFor(96 * mb, false).toLong())
        org.junit.Assert.assertEquals(24 * mb, com.titanejstudios.tuner.playback.PlaybackController.standbyBufferFor(384 * mb, false).toLong())
    }

    @org.junit.Test
    fun sportAnswersAreKept() {
        val p = com.titanejstudios.tuner.data.Programme(0L, 1L, "Newcastle v Arsenal", null)
        val first = com.titanejstudios.tuner.data.Sports.classify(p, "UK Sports", "Sky Sports")
        org.junit.Assert.assertEquals(first, com.titanejstudios.tuner.data.Sports.classify(p, "UK Sports", "Sky Sports"))
        org.junit.Assert.assertEquals("Football", first)
        org.junit.Assert.assertNull(com.titanejstudios.tuner.data.Sports.classify(com.titanejstudios.tuner.data.Programme(0L, 1L, "Countryfile", null)))
    }
}
