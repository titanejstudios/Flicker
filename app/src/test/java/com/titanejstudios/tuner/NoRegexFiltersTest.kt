package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Languages
import com.titanejstudios.tuner.data.isAdultTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The language and adult checks, now read by hand instead of with regex, still find the same things. */
class NoRegexFiltersTest {
    @Test
    fun languageTags() {
        assertEquals("UK", Languages.tagOf("UK | Sport")?.code)
        assertEquals("AR", Languages.tagOf("|AR| MBC 1")?.code)
        assertEquals("FR", Languages.tagOf("[FR] Films")?.code)
        assertEquals("DE", Languages.tagOf("DE ▎ Sport")?.code)
        assertEquals("UK", Languages.tagOf("VIP | UK Sport")?.code)
        assertEquals("AR", Languages.tagOf("Arabic Movies")?.code)
        assertEquals("FR", Languages.tagOf("Amélie (FR)")?.code)
        assertNull(Languages.tagOf("The African Queen (1951)", useWords = false))
        assertNull(Languages.tagOf("Heat (1995)"))
    }

    @Test
    fun filmsUseTheCategoryThenALeadingTag() {
        assertEquals("FR", Languages.tagOfItem("FR | Films", "Amélie")?.code)
        assertEquals("DE", Languages.tagOfItem("Movies", "DE - Das Boot")?.code)
        assertNull(Languages.tagOfItem("Movies", "The African Queen"))
    }

    @Test
    fun adultWordsAreWholeWords() {
        assertTrue(isAdultTitle("Something XXX", "Movies"))
        assertTrue(isAdultTitle("Film", "Adult 18+"))
        assertFalse(isAdultTitle("Essex Boys", "Movies"))
        assertFalse(isAdultTitle("Sextuplets", "Comedy"))
    }

    @Test
    fun showOrFilm() {
        // "Severance": the show (exact, well known) beats a 2006 film of the same name.
        assertTrue(filmOrShow("Severance", "Severance", 900, "Severance", 3000))
        assertFalse(filmOrShow("Heat", "Heat", 7000, "Heat Wave", 40))
        assertTrue(filmOrShow("Slow Horses", "Slow", 30, "Slow Horses", 800))
        assertFalse(filmOrShow("The Invite", "The Invite", 100, null, 0))
    }
}

class EpisodeTitleTest {
    @org.junit.Test
    fun providerClutterComesOff() {
        val t = com.titanejstudios.tuner.data.tidyEpisodeTitle("History 101 - S01E03 - The Rise of China", "History 101", 3)
        org.junit.Assert.assertEquals("The Rise of China", t)
        org.junit.Assert.assertEquals("Plastics", com.titanejstudios.tuner.data.tidyEpisodeTitle("History 101 - S01E04 - Plastics", "History 101 (2020)", 4))
        org.junit.Assert.assertEquals("Pilot", com.titanejstudios.tuner.data.tidyEpisodeTitle("S1 E1 - Pilot", "Lost", 1))
        org.junit.Assert.assertEquals("Episode 5", com.titanejstudios.tuner.data.tidyEpisodeTitle("Lost - S01E05", "Lost", 5))
        org.junit.Assert.assertEquals("The Long Night", com.titanejstudios.tuner.data.tidyEpisodeTitle("The Long Night", "Game of Thrones", 3))
    }
}
