package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.BrowseMemory
import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.VodCache
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.ui.newestFirst
import com.titanejstudios.tuner.ui.opensOnRows
import com.titanejstudios.tuner.ui.shownTitles
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** The Films and Series pages open without waiting for the whole list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FilmsSpeedTest {
    private fun film(n: Int, name: String = "Film $n", cat: String = "UK | Drama") = VodItem("src/m$n", name, null, cat, "http://x/$n.mkv", null)

    @Test
    fun rowsOpenBeforeTheListArrives() {
        assertTrue(opensOnRows(null))
        assertTrue(opensOnRows(listOf(film(1))))
        assertFalse(opensOnRows(emptyList<VodItem>()))
    }

    @Test
    fun savedListsReadBackTheSame() {
        val dir = Files.createTempDirectory("vod").toFile()
        val cache = VodCache(dir)
        val films = listOf(film(1, "Amélie \"FR\" [2001]\n"), VodItem("src/m2", "Heat", "http://p/2.jpg", "UK | Drama", "http://x/2.mkv", "8.3"))
        cache.saveMovies("s 1", films)
        val back = cache.loadMovies("s 1")!!.items
        assertEquals(films, back)
        assertSame(back[0].category, back[1].category)
        val shows = listOf(SeriesItem("src/s1", "src", "1", "Dark", null, "DE", "Plot", null), SeriesItem("src/s2", "src", "2", "Lost", "c", "US", null, "8"))
        cache.saveSeries("s", shows)
        assertEquals(shows, cache.loadSeries("s")!!.items)
        assertNull(cache.loadMovies("other"))
    }

    @Test
    fun listsSavedByTheLastVersionStillOpen() {
        val dir = Files.createTempDirectory("vod").toFile()
        val cache = VodCache(dir)
        val old = JSONArray().put(JSONArray().put("src/m1").put("Heat").put("").put("UK").put("http://x/1.mkv").put("8.3"))
        File(dir, "vod/films_s.json").writeText(old.toString())
        assertEquals(listOf(VodItem("src/m1", "Heat", null, "UK", "http://x/1.mkv", "8.3")), cache.loadMovies("s")!!.items)
        // Cut short part-way through saving: downloaded again rather than half a list.
        File(dir, "vod/films_s.json").writeText(old.toString().dropLast(8))
        assertNull(cache.loadMovies("s"))
    }

    @Test
    fun adultTitlesLeftOutBeforeAnythingShows() {
        val list = listOf(film(1), film(9), film(5, "Something", "XXX Adult"))
        assertEquals(listOf("src/m9", "src/m5", "src/m1"), newestFirst(list) { it.id }.map { it.id })
        val kids = shownTitles(list, true, { it.id }, { it.name }, { it.category })
        assertEquals(listOf("src/m1", "src/m9"), kids.all.map { it.id })
        assertEquals(listOf("src/m9", "src/m1"), kids.recent.map { it.id })
    }

    @Test
    fun rememberedOnlyForTheSameListProfileAndSettings() {
        val m = BrowseMemory()
        val list = listOf(film(1))
        val titles = shownTitles(list, false, { it.id }, { it.name }, { it.category })
        m.keepTitles(list, false, titles)
        assertSame(titles, m.titles(list, false))
        assertNull(m.titles(list, true))
        assertNull(m.titles(listOf(film(1)), false))
        assertNull(m.titles<VodItem>(null, false))
        val index = CatIndex<VodItem>(emptyList(), emptyMap(), emptyMap(), emptyList())
        m.keepIndex(list, "mark", listOf(1), emptyList(), index)
        assertNotNull(m.index(list, "mark"))
        assertNull(m.index(list, "emilia"))
        assertNull(m.index(list, "mark", listOf(2)))
        m.clear()
        assertNull(m.titles(list, false))
        assertNull(m.index(list, "mark"))
    }
}
