package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.RatingQueue
import com.titanejstudios.tuner.data.RatingRules
import com.titanejstudios.tuner.integrations.Omdb
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingsTest {
    private val day = 86_400_000L
    private fun films(vararg names: String) = names.map { RatingQueue.Ask(it, false) }

    @Test
    fun onlyTheCategoryYouAreInIsWaiting() {
        val q = RatingQueue()
        q.sort(films("Alien", "Jaws", "Heat"), 0L)
        q.sort(films("Elf", "Scrooged"), 0L)
        assertEquals(2, q.sortLeft)
        assertEquals("Elf", q.next()?.name)
        // Asked for again while it's being looked up: not looked up twice.
        q.sort(films("Elf", "Scrooged"), 0L)
        assertEquals(1, q.sortLeft)
        q.sort(emptyList(), 0L)
        assertEquals(0, q.sortLeft)
        assertNull(q.next())
    }

    @Test
    fun whatIsOnScreenComesFirstAndIsNotCounted() {
        val q = RatingQueue()
        q.sort(films("Elf", "Scrooged"), 0L)
        q.ask(films("Alien", "Jaws"), 0L)
        q.ask(films("Heat"), 0L)
        assertEquals(2, q.sortLeft)
        assertEquals(listOf("Heat", "Alien", "Jaws", "Elf", "Scrooged"), generateSequence { q.next()?.name }.toList())
    }

    @Test
    fun aRatingIsOnlyLookedUpAgainWhenItIsDue() {
        val q = RatingQueue()
        q.goodUntil("f:Elf", 100L)
        q.sort(films("Elf"), 50L)
        assertEquals(0, q.sortLeft)
        q.sort(films("Elf"), 100L)
        assertEquals(1, q.sortLeft)
        // A film and a series of the same name are separate.
        q.ask(listOf(RatingQueue.Ask("Elf", true)), 50L)
        assertEquals("s:Elf", q.next()?.key)
    }

    @Test
    fun olderTitlesKeepTheirRatingLonger() {
        assertEquals(180 * day, RatingRules.until(0L, true, 1965, 2026))
        assertEquals(180 * day, RatingRules.until(0L, true, 2024, 2026))
        assertEquals(30 * day, RatingRules.until(0L, true, 2025, 2026))
        assertEquals(30 * day, RatingRules.until(0L, true, null, 2026))
        assertEquals(30 * day, RatingRules.until(0L, false, 1965, 2026))
    }

    @Test
    fun ratingsSavedBeforeThisStillCount() {
        val at = System.currentTimeMillis() - 40 * day
        val old = JSONArray(listOf(8.3, "IMDb", at, "U"))
        assertEquals(at + 180 * day, RatingRules.until(old, 2026) { 1965 })
        assertEquals(at + 30 * day, RatingRules.until(old, 2026) { null })
        assertEquals(123L, RatingRules.until(JSONArray(listOf(8.3, "IMDb", at, "U", 123L)), 2026) { 1965 })
    }

    @Test
    fun aStopgapNeverReplacesImdb() {
        val imdb = JSONArray(listOf(8.3, "IMDb", 100L, "U", 100L + 180 * day))
        val stopgap = JSONArray(listOf(7.9, "TMDB", 200L, "U", 200L + day))
        assertFalse(RatingRules.better(imdb, stopgap))
        assertTrue(RatingRules.better(stopgap, imdb))
        assertTrue(RatingRules.better(null, stopgap))
        assertTrue(RatingRules.better(imdb, JSONArray(listOf(8.2, "IMDb", 300L, "U"))))
    }

    @Test
    fun highestRatedGoesByTheRatingShown() {
        fun order(vararg films: Triple<String, Double, Int?>) =
            films.sortedByDescending { RatingRules.order(it.second, it.third) }.map { it.first }
        // Few votes or many, 7.5 comes before 7.3.
        assertEquals(
            listOf("Shop", "Boiling Point", "Carol", "Batman", "Unrated"),
            order(
                Triple("Carol", 7.3, 3500), Triple("Batman", 7.1, 7000), Triple("Unrated", 0.0, 9000),
                Triple("Boiling Point", 7.5, 600), Triple("Shop", 8.0, null),
            ),
        )
        // Both shown as 8.3: the one more people have rated first.
        assertEquals(listOf("B", "A"), order(Triple("A", 8.34, 20), Triple("B", 8.26, 25000)))
    }

    @Test
    fun knowsTheDailyLimit() {
        assertTrue(Omdb.limitReached("{\"Response\":\"False\",\"Error\":\"Request limit reached!\"}"))
        assertFalse(Omdb.limitReached("{\"Response\":\"False\",\"Error\":\"Invalid API key!\"}"))
    }
}
