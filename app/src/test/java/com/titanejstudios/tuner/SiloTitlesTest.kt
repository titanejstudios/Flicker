package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.Cell
import com.titanejstudios.tuner.data.VodCache
import com.titanejstudios.tuner.data.buildCatIndex
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloPosters
import com.titanejstudios.tuner.integrations.SiloTitles
import com.titanejstudios.tuner.ui.mixedRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** Silo's films and shows among the rest of Films & TV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SiloTitlesTest {
    private fun silo(id: String, name: String, year: Int?, type: String = "Movie", genres: List<String> = listOf("Drama"), added: Long = 0L) = MediaServer.Item(
        id = id, serverId = "srv", type = type, name = name, seriesName = null, seriesId = null, season = null, episode = null, year = year,
        overview = null, image = "https://pictures.example.com/$id.jpg?signature=secret", backdrop = null, positionMs = 0, durationMs = 0,
        played = false, lastPlayedMs = 0, rating = "15", genres = genres, score = 7.5, addedMs = added,
    )

    @Test
    fun findsTheRightCopy() {
        val t = SiloTitles(listOf(silo("a", "Oldboy", 2003), silo("b", "Oldboy", 2013), silo("c", "The Heat", null)), listOf(silo("d", "Dark", 2017, "Series")))
        assertEquals("a", t.find("Oldboy", "2003", false)?.id)
        assertEquals("b", t.find("UK | Oldboy (2013)", null, false)?.id)
        assertNull(t.find("Oldboy", "1990", false))
        assertEquals("c", t.find("The Heat", "2013", false)?.id)
        assertEquals("d", t.find("Dark", "2017", true)?.id)
        assertNull(t.find("Dark", "2017", false))
        assertEquals(listOf("a", "b"), t.search("old", false).map { it.id })
    }

    @Test
    fun onceOnlyWhenYouHaveItElsewhere() {
        val mine = listOf("Heat (1995)", "Alien (1979)")
        val silos = listOf(silo("h", "Heat", 1995), silo("n", "Ronin", 1998), silo("n2", "Ronin", 1998))
        val ix = buildCatIndex(mine, emptyList(), false, { it }, { "Films" }, emptySet(), emptySet(), emptySet(), silos) { null }
        val all = ix.cells(CatIndex.ALL_ID, mine)
        assertEquals(3, all.size)
        assertEquals(listOf("n"), all.filterIsInstance<Cell.Ms>().map { it.i.id })
        assertEquals(listOf("n"), ix.silo.getValue("g:Drama").map { it.id })
    }

    @Test
    fun siloShowsWithinARowNotAfterIt() {
        val own = (1..30).map<Int, Cell<Int>> { Cell.Own(it) }
        val row = mixedRow(own + (1..4).map<Int, Cell<Int>> { Cell.Ms(silo("s$it", "S$it", null)) })
        assertEquals(20, row.size)
        assertEquals(listOf(2, 5, 8, 11), row.indices.filter { row[it] is Cell.Ms })
        // Nothing from Silo, or nothing else: as it was.
        assertEquals(own.take(20), mixedRow(own))
        assertEquals(4, mixedRow((1..4).map<Int, Cell<Int>> { Cell.Ms(silo("s$it", "S$it", null)) }).size)
    }

    @Test
    fun savedWithoutItsPosterLinks() {
        val dir = Files.createTempDirectory("vod").toFile()
        val cache = VodCache(dir)
        val named = SiloPosters.named(silo("x|1", "Heat", 1995, genres = listOf("Crime", "Drama"), added = 42L))
        cache.saveSilo("k_films", listOf(named))
        assertEquals(listOf(named), cache.loadSilo("k_films")!!.items)
        assertFalse(File(dir, "vod/silo_k_films.json").readText().contains("secret"))
        assertTrue(SiloPosters.isLink(named.image))
        assertEquals("srv" to "x|1", SiloPosters.split(named.image!!))
        cache.forgetSilo()
        assertNull(cache.loadSilo("k_films"))
    }

    @Test
    fun aSiloCopyCountsAsYours() {
        val part = com.titanejstudios.tuner.integrations.Tmdb.Part("Heat", "1995", null)
        assertFalse(LikePick(part, false, null, null, null).yours)
        assertTrue(LikePick(part, false, null, null, null, silo = silo("h", "Heat", 1995)).yours)
    }
}
