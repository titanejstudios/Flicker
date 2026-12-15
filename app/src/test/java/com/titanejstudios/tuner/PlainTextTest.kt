package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.PlainText
import com.titanejstudios.tuner.data.SportFollow
import com.titanejstudios.tuner.data.Taste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The letter-by-letter versions give the same answers as the patterns they replaced. */
class PlainTextTest {
    private val titles = listOf(
        "Tom & Jerry: The Movie", "WALL·E", "Amélie (2001)", "  The   Lord of the Rings – Part 1 ", "", "&", "M*A*S*H", "Pokémon 4Ever",
        "Live: Newcastle v Arsenal (S2 E3) – New", "New: Doctor Who S01E05 Boom", "News at Ten", "Newcastle2 v Spurs", "Newcastleton Show",
        "[Repeat] EastEnders", "Match of the Day Series 12, Episode 4", "Ⅳ ½ x²", "Матч дня", "日本 2024", "premiere - Dune", "A Quiet Place", "an Ape", "Spider-Man\tNo Way Home",
        "Live at the Apollo", "A.N.T. Farm", "Café & Bar – 24/7",
    )

    @Test
    fun sameAsThePatterns() {
        for (t in titles) {
            assertEquals(t, t.lowercase().replace("&", "and").replace(Regex("[^a-z0-9]"), ""), PlainText.letters(t))
            assertEquals(t, t.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim(), PlainText.words(t))
            assertEquals(t, t.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim(), PlainText.asciiWords(t))
            assertEquals(t, t.replace(Regex("^(the|a|an) ", RegexOption.IGNORE_CASE), ""), PlainText.withoutArticle(t))
            val oldKey = t.lowercase().replace(Regex("^(live|new|premiere)\\s*[:\\-–]\\s*"), "")
                .replace(Regex("\\(.*?\\)|\\[.*?]"), "")
                .replace(Regex("\\b(s\\d+\\s*e\\d+|series \\d+|episode \\d+)\\b.*$"), "")
                .replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
            assertEquals(t, oldKey, Taste.key(t))
            for (w in listOf("Newcastle", "the", "New", "Part 1", "дня", "M*A*S*H", "Café")) {
                val team = Regex("(^|[^\\p{L}])" + Regex.escape(w) + "($|[^\\p{L}])", RegexOption.IGNORE_CASE).containsMatchIn(t)
                assertEquals("$w in $t", team, SportFollow.mentions(t, w))
                val whole = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w.lowercase()) + "(?![\\p{L}\\p{N}])").containsMatchIn(t.lowercase())
                assertEquals("$w in $t", whole, PlainText.mentions(t, w))
            }
        }
    }

    @Test
    fun wholeWordsOnly() {
        assertTrue(PlainText.mentions("Newcastleton and Newcastle", "newcastle"))
        assertFalse(PlainText.mentions("Newcastleton", "Newcastle"))
        assertFalse(PlainText.mentions("Anything", ""))
    }

    @Test
    fun aBigGuideIsQuick() {
        val start = System.nanoTime()
        var n = 0
        repeat(10_000) { for (t in titles) n += PlainText.letters(t).length }
        assertTrue(n > 0)
        assertTrue("250,000 titles took too long", System.nanoTime() - start < 5_000_000_000L)
    }
}
