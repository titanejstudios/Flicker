package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.SmartCategories
import com.titanejstudios.tuner.data.TitleFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCategoriesTest {
    private fun item(name: String, cat: String? = null, facts: TitleFacts? = null, year: Int? = null, plexGenres: List<String> = emptyList(), lib: String? = null) =
        SmartCategories.Item(name, year, cat, facts, plexGenres, lib, SmartCategories.key(name, null, false))

    @Test
    fun providerCategoryNamesBecomeGenres() {
        assertEquals(listOf("Action"), SmartCategories.genresIn("EN | ACTION MOVIES"))
        assertEquals(listOf("Sci-Fi"), SmartCategories.genresIn("Sci-Fi"))
        assertEquals(listOf("Comedy"), SmartCategories.genresIn("Stand-Up Comedy"))
        assertTrue(SmartCategories.genresIn("2024 Releases").isEmpty())
        // "war" only as a word, not inside another one.
        assertTrue(SmartCategories.genresIn("Award Winners").isEmpty())
    }

    @Test
    fun tmdbFactsWinOverTheProvidersCategory() {
        val f = TitleFacts(listOf("Horror", "Thriller"), "en", 5000, 7.1, 2023)
        val tags = SmartCategories.tagsOf(item("Talk to Me", "ACTION MOVIES", f), 2026, emptySet(), emptySet())
        assertTrue("g:Horror" in tags)
        assertTrue("g:Thriller" in tags)
        assertFalse("g:Action" in tags)
        assertTrue("d:2020" in tags)
        assertTrue("l:en" in tags)
        assertTrue("p:ACTION MOVIES" in tags)
    }

    @Test
    fun newFourKFamilyAndChristmas() {
        val f = TitleFacts(listOf("Animation", "Family"), "en", 900, 7.0, 2026)
        val tags = SmartCategories.tagsOf(item("Elf Christmas Special 4K", "4K Movies", f), 2026, emptySet(), emptySet())
        assertTrue(SmartCategories.NEW in tags)
        assertTrue(SmartCategories.FOUR_K in tags)
        assertTrue(SmartCategories.FAMILY in tags)
        assertTrue(SmartCategories.CHRISTMAS in tags)
        // TMDB's Christmas keyword list catches ones without the word in the name.
        val elf = SmartCategories.tagsOf(item("Elf", year = 2003), 2026, setOf(SmartCategories.key("Elf", null, false)), emptySet())
        assertTrue(SmartCategories.CHRISTMAS in elf)
    }

    @Test
    fun plexLibrariesAndGenres() {
        val tags = SmartCategories.tagsOf(item("Heat", year = 1995, plexGenres = listOf("Crime", "Action"), lib = "Films 4K"), 2026, emptySet(), emptySet())
        assertTrue("g:Crime" in tags)
        assertTrue("pl:Films 4K" in tags)
        assertTrue(SmartCategories.FOUR_K in tags)
        assertTrue("d:1990" in tags)
    }

    @Test
    fun sectionsInOrderAndSeasonal() {
        val counts = mapOf("g:Comedy" to 10, "g:Action" to 3, SmartCategories.CHRISTMAS to 4, "d:1990" to 2, "d:2020" to 9,
            "l:fr" to 7, "l:de" to 2, "p:VOD | Misc" to 5, "pl:Films" to 40, SmartCategories.NEW to 6)
        val dec = SmartCategories.build(counts, 12, emptySet())
        assertEquals("🎄 Christmas", dec.first().label)
        assertEquals(listOf("Action", "Comedy"), dec.filter { it.section == SmartCategories.SEC_GENRES }.map { it.label })
        assertEquals(listOf("New releases", "2020s", "90s"), dec.filter { it.section == SmartCategories.SEC_YEARS }.map { it.label })
        assertEquals(listOf("French"), dec.filter { it.section == SmartCategories.SEC_LANG }.map { it.label })
        assertEquals(SmartCategories.SEC_PROVIDER, dec.last().section)
        // No Christmas in June, and hidden ones stay hidden.
        val june = SmartCategories.build(counts, 6, setOf("g:Action"))
        assertFalse(june.any { it.id == SmartCategories.CHRISTMAS || it.id == "g:Action" })
    }

    @Test
    fun highestRatedFavoursWellKnown() {
        val obscure = SmartCategories.wellKnown(8.8, 12)
        val famous = SmartCategories.wellKnown(8.3, 25000)
        assertTrue(famous > obscure)
        assertEquals(0.0, SmartCategories.wellKnown(0.0, 100), 0.0)
    }

    @Test
    fun normKeepsLettersAndDigits() {
        assertEquals("fastandfurious7", SmartCategories.norm("The Fast & Furious 7"))
        assertEquals("amélie", SmartCategories.norm("Amélie!"))
    }

    @Test
    fun keysIgnoreTagsAndThe() {
        assertEquals(SmartCategories.key("The Batman (2022)", false), SmartCategories.key("EN | Batman (2022) 4K", false))
    }
}
