package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.buildCatIndex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActorsTest {
    private fun credit(type: String, title: String, date: String, votes: Int, character: String = "Someone", genres: List<Int> = emptyList(), id: Long = title.hashCode().toLong(), episodes: Int = 0) =
        JSONObject().put("media_type", type).put("id", id).put(if (type == "movie") "title" else "name", title)
            .put(if (type == "movie") "release_date" else "first_air_date", date).put("vote_count", votes)
            .put("popularity", votes.toDouble()).put("character", character).put("genre_ids", JSONArray(genres))
            .put("episode_count", episodes)

    @Test
    fun filmsAndSeriesButNotChatShowsOrThemselves() {
        val o = JSONObject().put("cast", JSONArray(listOf(
            credit("movie", "Old Film", "1999-05-01", 900),
            credit("movie", "New Film", "2024-02-01", 400),
            credit("movie", "Obscure", "2010-01-01", 3),
            credit("tv", "Drama Series", "2016-07-15", 300),
            credit("tv", "Drama Series", "2016-07-15", 300, id = "Drama Series".hashCode().toLong()),
            credit("tv", "The Late Show", "2015-09-08", 500, genres = listOf(10767)),
            credit("tv", "Awards Night", "2020-01-01", 100, character = "Herself - Presenter"),
            credit("tv", "Selfridge", "2013-01-06", 200, character = "Selfridge"),
        )))
        val c = Tmdb.parseCredits(o)
        assertEquals(listOf("New Film", "Old Film"), c.films.map { it.title })
        assertEquals(listOf("Drama Series", "Selfridge"), c.shows.map { it.title })
        assertEquals("2016", c.shows.first().year)
    }

    @Test
    fun yoursComeFirstUntilYoureInTheRow() {
        val parts = listOf("New", "Middle", "Old").map { Tmdb.Part(it, "2020", null) }
        fun picks(mine: String?) = parts.map { p ->
            LikePick(p, false, if (p.title == mine) com.titanejstudios.tuner.data.VodItem("1", p.title, null, "Films", "", null) else null, null, null)
        }
        val before = picks(null).yoursFirst()
        assertEquals(listOf("New", "Middle", "Old"), before.map { it.part.title })
        val after = picks("Old").yoursFirst()
        assertEquals(listOf("Old", "New", "Middle"), after.map { it.part.title })
        // Already in the row: the same places, with the label added.
        val kept = keepOrder(before, after)
        assertEquals(listOf("New", "Middle", "Old"), kept.map { it.part.title })
        assertTrue(kept.last().yours)
    }

    @Test
    fun playingThemselves() {
        assertTrue(Tmdb.playsThemselves("Himself"))
        assertTrue(Tmdb.playsThemselves("Self - Guest"))
        assertTrue(Tmdb.playsThemselves("herself (archive footage)"))
        assertFalse(Tmdb.playsThemselves("Selfridge"))
        assertFalse(Tmdb.playsThemselves("Eleven"))
    }

    @Test
    fun aSecondCopyShowsOnce() {
        val all = listOf("Train to Busan - 2016", "F1 - 2025", "F1 - 2025", "F1 4K - 2025")
        val cat = mapOf(0 to "Action", 1 to "Action", 2 to "Recently added", 3 to "4K Films")
        val ix = buildCatIndex(all.indices.toList(), emptyList(), false, { all[it] }, { cat.getValue(it) }, emptySet(), emptySet(), emptySet()) { null }
        val names = ix.cells(CatIndex.ALL_ID, all.indices.toList()).map { c -> all[(c as com.titanejstudios.tuner.data.Cell.Own<Int>).v] }
        assertEquals(listOf("Train to Busan - 2016", "F1 - 2025", "F1 4K - 2025"), names)
        // Still in the provider's own categories it was listed in.
        assertEquals(listOf(2), ix.own["p:Recently added"])
        assertEquals(listOf(0, 1), ix.own["p:Action"])
    }

    @Test
    fun regularsAsThemselvesAndSmallerShowsCount() {
        val o = JSONObject().put("cast", JSONArray(listOf(
            credit("tv", "Would I Lie to You?", "2007-06-16", 120, character = "Self - Team Captain", episodes = 120),
            credit("tv", "Big Quiz Night", "2019-01-01", 80, character = "Himself", episodes = 1),
            credit("tv", "Chat Show", "2019-01-01", 80, character = "Self", genres = listOf(10767), episodes = 40),
            credit("tv", "Old Sketch Show", "1993-09-17", 6),
            credit("tv", "Nobody's Seen It", "2001-01-01", 1),
            credit("movie", "Small Film", "2020-03-01", 25),
        )))
        val c = Tmdb.parseCredits(o)
        assertEquals(listOf("Would I Lie to You?", "Old Sketch Show"), c.shows.map { it.title })
        assertEquals(listOf("Small Film"), c.films.map { it.title })
    }

    @Test
    fun theOneYouCameFromIsAlwaysThere() {
        val busy = (1..25).map { credit("tv", "Show $it", "20${10 + it % 10}-01-01", 1000 + it) }
        val o = JSONObject().put("cast", JSONArray(busy + listOf(
            credit("tv", "Nobody's Seen It", "1995-01-01", 0, id = 77L),
            credit("movie", "Same Id Film", "1995-01-01", 0, id = 77L),
        )))
        val c = Tmdb.parseCredits(o, 77L to true)
        assertEquals(21, c.shows.size)
        assertEquals("Nobody's Seen It", c.shows.last().title)
        // Only the series with that id, not a film that happens to share it.
        assertTrue(c.films.none { it.title == "Same Id Film" })
        assertFalse(Tmdb.parseCredits(o).shows.any { it.title == "Nobody's Seen It" })
    }
}
