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
