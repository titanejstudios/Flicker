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
