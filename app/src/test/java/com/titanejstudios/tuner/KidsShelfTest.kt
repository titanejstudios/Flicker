package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.KidsShelf
import com.titanejstudios.tuner.integrations.MediaServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kids' Home rows from their own libraries, and "Learn something". */
class KidsShelfTest {
    private fun item(
        id: String, name: String, type: String = "Movie", genres: List<String> = emptyList(), score: Double? = null, added: Long = 0L,
        series: String? = null, played: Long = 0L,
    ) = MediaServer.Item(
        id = id, serverId = "srv", type = type, name = name, seriesName = series, seriesId = null, season = null, episode = null,
        year = null, overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 0, played = false, lastPlayedMs = played, rating = null,
        genres = genres, score = score, addedMs = added,
    )

    private val numberblocks = KidsShelf.STARTERS.first { it.name == "Numberblocks" }
    private val maddie = KidsShelf.STARTERS.first { it.name.startsWith("Maddie") }

    @Test
    fun aShowMatchesItsOwnTitlesOnly() {
        assertTrue(KidsShelf.matches(numberblocks, "Numberblocks"))
        assertTrue(KidsShelf.matches(numberblocks, "Numberblocks: Series 2"))
        assertTrue(KidsShelf.matches(numberblocks, "New: Numberblocks"))
        assertFalse(KidsShelf.matches(numberblocks, "Numberblockstars"))
        assertFalse(KidsShelf.matches(numberblocks, "Alphablocks"))
        assertTrue(KidsShelf.matches(maddie, "Maddies Do You Know?"))
        assertTrue(KidsShelf.matches(KidsShelf.STARTERS.first { it.name == "StoryBots" }, "Ask the StoryBots"))
    }

    @Test
    fun aProfilesListOrTheStarters() {
        assertEquals(KidsShelf.STARTERS.map { it.name }, KidsShelf.learnShows(null).map { it.name })
        val mine = KidsShelf.learnShows(listOf("numberblocks", "Bluey", " "))
        assertEquals(listOf("Numberblocks", "Bluey"), mine.map { it.name })
        // A starter keeps its YouTube channel; one typed in has none.
        assertEquals("@Numberblocks", mine[0].youtube)
        assertNull(mine[1].youtube)
    }

    @Test
    fun onlyTheShowsOwnChannelCounts() {
        assertTrue(KidsShelf.officialName(numberblocks, "Numberblocks"))
        assertTrue(KidsShelf.officialName(numberblocks, "Numberblocks - Official Channel"))
        assertFalse(KidsShelf.officialName(numberblocks, "Fun Maths Songs"))
        assertEquals("UCn", KidsShelf.approvedChannel(numberblocks, listOf("UCa\tAlphablocks", "UCn\tNumberblocks")))
        assertNull(KidsShelf.approvedChannel(numberblocks, listOf("UCa\tAlphablocks")))
    }

    @Test
    fun rowsFromTheirLibraries() {
        val all = listOf(
            item("a", "Adult Drama", score = 9.0, added = 1),
            item("b", "Bluey", type = "Series", genres = listOf("Animation"), score = 9.5, added = 3),
            item("c", "Cars", genres = listOf("Family"), score = 7.0, added = 2),
            item("d", "Documentary", type = "Series", score = 8.0),
        )
        assertEquals(listOf("b", "c", "a"), KidsShelf.newest(all).map { it.id })
        assertEquals(listOf("b", "d"), KidsShelf.shows(all).map { it.id })
        // Family films first, then by score.
        assertEquals(listOf("c", "a"), KidsShelf.films(all).map { it.id })
        assertEquals(listOf("b", "c", "a", "d"), KidsShelf.topRated(all, emptySet()).map { it.id })
        assertEquals(listOf("c", "a", "d"), KidsShelf.topRated(all, setOf("b")).map { it.id })
    }

    @Test
    fun whatTheyWatchedIsTheShowNotTheEpisode() {
        val watched = listOf(
            item("e1", "The Big Race", type = "Episode", series = "Bluey", played = 30),
            item("e2", "Another one", type = "Episode", series = "Bluey", played = 20),
            item("f", "Trolls", played = 25),
        )
        assertEquals(listOf("Bluey", "Trolls"), KidsShelf.watchedNames(watched))
    }
}
