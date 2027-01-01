package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.SearchPlaces
import com.titanejstudios.tuner.integrations.KidsSilo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a child's search says when their libraries were only partly read, and the read's report. */
class KidsSiloReportTest {
    @Test
    fun aPartReadSaysSomeMayBeMissing() {
        val said = SearchPlaces.partly(setOf("Silo"))
        assertTrue(said.startsWith("Couldn't read all of Silo"))
        assertTrue("some titles may be missing" in said)
    }

    @Test
    fun eachLibrarysReadIsDescribed() {
        assertEquals("films: 1520 titles", KidsSilo.LibraryRead("s", "films", 1520, emptyMap(), false).toString())
        assertEquals(
            "films: 200 titles, skipped 3 collection, STOPPED EARLY",
            KidsSilo.LibraryRead("s", "films", 200, mapOf("collection" to 3), true).toString(),
        )
    }

    @Test
    fun aReadIsCompleteUnlessSaidOtherwise() {
        val r = KidsSilo.Read(KidsSilo.NONE, true)
        assertTrue(r.complete)
        assertTrue(r.libraries.isEmpty())
    }
}
