package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.TitlePicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitlePickerTest {
    private val names = listOf(
        "EN - Home Alone (1990) 4K", "Home Alone (2021)", "Home Alone 2 (1992)", "|UK| The Lion King [1994] FHD",
        "Elf (2003) Extended", "Elf", "Shelf Life (2005)", "1917 (2019)", "1917", "Blade Runner 2049 (2017)",
        "Amélie (2001)", "FR - Léon 1994", "WALL·E (2008) HD", "A Quiet Place 2018 UHD", "Se7en", "Москва (1980)",
        "Tom & Jerry", "The (2020)", "[EN] An Education (2009) MULTI SUB", "2012 (2009)", "Elf 2003 Extended", "The (2003)", "",
    )
    private val titles = listOf(
        "Home Alone", "The Lion King", "Elf", "Elf Extended", "1917", "Blade Runner 2049", "Amélie", "Léon", "WALL·E",
        "A Quiet Place", "Se7en", "Москва", "Tom & Jerry", "An Education", "2012", "The", "Not There", "!!!",
    )

    /** How it was done before: every name tidied up with regexes. */
    private fun oldKey(s: String) = s.lowercase().replace(Regex("^(the|a|an) "), "").replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun picker() = TitlePicker<Int>(titles).also { p -> names.forEachIndexed { i, n -> p.offer(n, i) } }

    @Test
    fun findsWhatListingEverythingDid() {
        val p = picker()
        val old = names.indices.groupBy { oldKey(FilmName.parse(names[it]).first) }
        for (t in titles) {
            // A title with no letters or numbers in it can't be matched to anything.
            val expected = if (oldKey(t).isEmpty()) emptyList() else old[oldKey(t)].orEmpty()
            assertEquals(t, expected, p.of(t).map { it.item })
        }
    }

    @Test
    fun keepsTheYear() {
        assertEquals(listOf("1990", "2021"), picker().of("Home Alone").map { it.year })
        assertEquals(listOf("2019", null), picker().of("1917").map { it.year })
    }

    @Test
    fun aYearInTheMiddleIsStillFound() {
        assertEquals(listOf("2003"), picker().of("Elf Extended").map { it.year })
    }

    @Test
    fun nothingToLookFor() {
        assertTrue(TitlePicker<Int>(listOf("", "!!!")).isEmpty)
    }
}
