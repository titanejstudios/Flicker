package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.NextUp
import com.titanejstudios.tuner.data.ShowCopies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An episode carried on with by itself: what plays after it. */
class NextUpTest {
    private fun ep(s: Int, e: Int, id: String = "p/e$s-$e") = Episode(id, s, e, "T$s-$e", "http://x", null, null, 0)
    private val key = { e: Episode -> ShowCopies.key(e.season, e.number) }
    private fun after(all: List<Episode>, id: String, place: Int? = null) = NextUp.after(all, id, place, { it.id }, key).map { "${it.season}-${it.number}" }

    private val show = listOf(ep(0, 1), ep(0, 2), ep(1, 1), ep(1, 2), ep(1, 3), ep(2, 1))

    @Test
    fun theRestOfTheShowFollowsIntoTheNextSeason() {
        assertEquals(listOf("1-3", "2-1"), after(show, "p/e1-2"))
        assertEquals(listOf("2-1"), after(show, "p/e1-3"))
        // The last one: nothing (specials listed first or last don't count).
        assertEquals(emptyList<String>(), after(show, "p/e2-1"))
        assertEquals(emptyList<String>(), after(show.drop(2) + show.take(2), "p/e2-1"))
        assertEquals(listOf("0-2"), after(show, "p/e0-1"))
    }

    @Test
    fun listedTwiceOrOutOfOrderPlaysOnceInOrder() {
        val messy = listOf(ep(2, 1), ep(1, 3), ep(1, 3, "p/again"), ep(1, 2), ep(1, 2, "p/copy"), ep(1, 1))
        assertEquals(listOf("1-2", "1-3", "2-1"), after(messy, "p/e1-1"))
        assertEquals(listOf("1-3", "2-1"), after(messy, "p/copy"))
    }

    @Test
    fun oneTheListDoesNotKnowGoesByItsSeasonAndNumber() {
        assertEquals(listOf("1-3", "2-1"), after(show, "gone", ShowCopies.keyIn("S1 E2  Pilot")))
        assertEquals(emptyList<String>(), after(show, "gone"))
    }

    @Test
    fun offlineAMissingDownloadIsNotSkippedOver() {
        val here = ShowCopies.key(1, 1)
        assertEquals(listOf(2, 3), NextUp.unbroken(listOf(ep(1, 2), ep(1, 3), ep(1, 5)), here, key).map { it.number })
        assertTrue(NextUp.unbroken(listOf(ep(1, 3)), here, key).isEmpty())
    }

    @Test
    fun theSeriesFromItsIdAndWhatIsOut() {
        val s = NextUp.seriesFrom("src/one/s123", "Show")!!
        assertEquals("src/one", s.sourceId)
        assertEquals("123", s.seriesId)
        assertNull(NextUp.seriesFrom("nonsense", "Show"))
        assertTrue(NextUp.isOut(null, "2026-12-26"))
        assertTrue(NextUp.isOut("2026-12-26", "2026-12-26"))
        assertFalse(NextUp.isOut("2027-01-02", "2026-12-26"))
    }
}
