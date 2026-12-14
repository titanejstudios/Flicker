package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.NetflixTop10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetflixTop10Test {
    private val head = "country_name\tcountry_iso2\tweek\tcategory\tweekly_rank\tshow_title\tseason_title\tcumulative_weeks_in_top_10"

    @Test
    fun keepsTheUksNewestWeek() {
        val lines = sequenceOf(
            head,
            "France\tFR\t2026-12-06\tFilms\t1\tFrench Film\tN/A\t1",
            "United Kingdom\tGB\t2026-11-29\tFilms\t1\tOld Film\tN/A\t3",
            "United Kingdom\tGB\t2026-12-06\tFilms\t2\tDr. Seuss' The Grinch\tN/A\t2",
            "United Kingdom\tGB\t2026-12-06\tFilms\t1\tIn a Holidaze\tN/A\t1",
            "United Kingdom\tGB\t2026-12-06\tTV\t1\tSome Show\tSome Show: Season 2\t1",
            "United Kingdom\tGB\t2026-11-29\tTV\t1\tOlder Show\tN/A\t4",
        )
        val c = NetflixTop10.parse(lines)!!
        assertEquals("2026-12-06", c.week)
        assertEquals(listOf("In a Holidaze", "Dr. Seuss' The Grinch"), c.films.map { it.title })
        assertEquals(listOf("Some Show"), c.tv.map { it.title })
    }

    @Test
    fun nothingForTheUkMeansNoChart() {
        assertNull(NetflixTop10.parse(sequenceOf(head, "France\tFR\t2026-12-06\tFilms\t1\tFrench Film\tN/A\t1")))
        assertNull(NetflixTop10.parse(sequenceOf("something\telse")))
    }
}

class TmdbBestMatchTest {
    private fun r(title: String, pop: Double) = org.json.JSONObject().put("id", title.length.toLong()).put("title", title).put("original_title", title).put("popularity", pop)

    @Test
    fun theGrinchIsTheFilmNotTheMusical() {
        val results = org.json.JSONArray().put(r("Dr. Seuss' The Grinch Musical!", 4.0)).put(r("The Grinch", 90.0)).put(r("How the Grinch Stole Christmas", 40.0))
        assertEquals("The Grinch", com.titanejstudios.tuner.integrations.Tmdb.bestMatch(results, "Dr. Seuss' The Grinch", false)?.optString("title"))
    }

    @Test
    fun anExactNameWins() {
        val results = org.json.JSONArray().put(r("In a Holidaze", 20.0)).put(r("Holidaze", 60.0))
        assertEquals("In a Holidaze", com.titanejstudios.tuner.integrations.Tmdb.bestMatch(results, "In a Holidaze", false)?.optString("title"))
    }
}

class ChartNamesTest {
    @org.junit.Test
    fun netflixExtrasComeOff() {
        org.junit.Assert.assertEquals("Pride and Prejudice", com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle("Pride and Prejudice: Limited Series"))
        org.junit.Assert.assertEquals("Wednesday", com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle("Wednesday: Season 2"))
        org.junit.Assert.assertEquals("Stranger Things", com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle("Stranger Things: Part 2"))
        org.junit.Assert.assertEquals("Mission: Impossible", com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle("Mission: Impossible"))
    }

    @org.junit.Test
    fun chartPrefersTheNewSeries() {
        val results = org.json.JSONArray(
            """[{"id":1,"name":"Pride and Prejudice","first_air_date":"1995-09-24","popularity":50.0},
                {"id":2,"name":"Pride and Prejudice","first_air_date":"2026-12-01","popularity":20.0}]"""
        )
        org.junit.Assert.assertEquals(2L, com.titanejstudios.tuner.integrations.Tmdb.newestMatch(results, "Pride and Prejudice", true, 2026)?.optLong("id"))
        val old = org.json.JSONArray("""[{"id":1,"name":"Pride and Prejudice","first_air_date":"1995-09-24"}]""")
        org.junit.Assert.assertNull(com.titanejstudios.tuner.integrations.Tmdb.newestMatch(old, "Pride and Prejudice", true, 2026))
    }

    @org.junit.Test
    fun yourCopyMustBeTheSameOne() {
        val copies = listOf("Pride and Prejudice (1995)")
        val year = { s: String -> com.titanejstudios.tuner.data.FilmName.parse(s).second }
        org.junit.Assert.assertNull(com.titanejstudios.tuner.sameYear(copies, "2026", year))
        org.junit.Assert.assertEquals("Pride and Prejudice (1995)", com.titanejstudios.tuner.sameYear(copies, "1995", year))
        org.junit.Assert.assertEquals("Pride and Prejudice", com.titanejstudios.tuner.sameYear(listOf("Pride and Prejudice"), "2026", year))
    }
}
