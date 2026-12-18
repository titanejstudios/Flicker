package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.Tmdb
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendingTest {
    private val film = JSONObject().put("media_type", "movie").put("title", "Elf").put("release_date", "2003-10-09")
    private val show = JSONObject().put("media_type", "tv").put("name", "Tantara").put("first_air_date", "2026-12-01")
    private val person = JSONObject().put("media_type", "person").put("name", "Someone")

    @Test
    fun theMixedListHasFilmsAndSeries() {
        val list = Tmdb.trends(JSONArray(listOf(film, person, show)), "all")
        assertEquals(listOf("Elf", "Tantara"), list.map { it.title })
        assertEquals(listOf(1, 2), list.map { it.rank })
        assertEquals(listOf(false, true), list.map { it.isTv })
    }

    @Test
    fun aSeriesListIsAllSeries() {
        // TMDB doesn't have to say what each one is when only series were asked for.
        val list = Tmdb.trends(JSONArray(listOf(JSONObject().put("name", "Tantara").put("first_air_date", "2026-12-01"))), "tv")
        assertEquals("Tantara", list.single().title)
        assertEquals("2026", list.single().year)
        assertTrue(list.single().isTv)
    }
}
