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
    fun aChartNeverPicksAnObscureNamesake() {
        val nativities = JSONArray(listOf(film("Nativity", "2023-05-01", 0.4), film("Nativity!", "2009-11-27", 9.0)))
        // The recent one is hardly known: the chart means the Christmas film.
        assertEquals(null, Tmdb.newestMatch(nativities, "Nativity", false, 2026))
        assertEquals("2009-11-27", Tmdb.bestMatch(nativities, "Nativity", false)?.optString("release_date"))
        // Opened with its year, the documentary is still the documentary.
        assertEquals("2023-05-01", Tmdb.bestMatch(nativities, "Nativity", false, 2023)?.optString("release_date"))
        // A new version people are watching still beats the old favourite.
        val emmas = JSONArray(listOf(film("Emma", "1996-08-02", 30.0), film("Emma", "2026-11-20", 12.0)))
        assertEquals("2026-11-20", Tmdb.newestMatch(emmas, "Emma", false, 2026)?.optString("release_date"))
        // One that isn't out yet can't be in a chart.
        val soon = JSONArray(listOf(film("Emma", "1996-08-02", 30.0), film("Emma", "2027-11-20", 28.0)))
        assertEquals(null, Tmdb.newestMatch(soon, "Emma", false, 2026))
        // The only one of its name needn't be well known.
        assertEquals("2026-01-01", Tmdb.newestMatch(JSONArray(listOf(film("Proxies", "2026-01-01", 0.0))), "Proxies", false, 2026)?.optString("release_date"))
    }

    @Test
    fun aTitleKeepsItsYear() {
        assertEquals("Nativity (2023)", Tmdb.Part("Nativity", "2023", null).fullName)
        assertEquals("Nativity", Tmdb.Part("Nativity", "", null).fullName)
        assertEquals("Nativity", Tmdb.Part("Nativity", null, null).fullName)
        assertEquals("Blade Runner 2049" to 2017, Tmdb.cleanTitle(Tmdb.Part("Blade Runner 2049", "2017", null).fullName))
        // Your 2009 copy isn't the 2023 one.
        assertEquals(null, sameYear(listOf("2009"), "2023") { it })
    }

    @Test
    fun theGuidesYearIsChecked() {
        assertFalse(couldBeFrom("2023", "Nativity!", "Festive comedy with Martin Freeman. (2009)"))
        assertTrue(couldBeFrom("2009", "Nativity!", "Festive comedy with Martin Freeman. (2009)"))
        assertTrue(couldBeFrom("2010", "Nativity!", "Festive comedy (2009)"))
        // No year in the guide, or none for the film: can't tell, so it's shown.
        assertTrue(couldBeFrom("2023", "Nativity!", "Festive comedy with Martin Freeman."))
        assertTrue(couldBeFrom("2023", "Nativity!", null))
        assertTrue(couldBeFrom(null, "Nativity!", "(2009)"))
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
