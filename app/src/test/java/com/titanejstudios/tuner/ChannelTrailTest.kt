package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.ChannelTrail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ▶ goes back to what you were watching, not to a channel you surfed past. */
class ChannelTrailTest {
    private fun back(trail: List<String>, recents: List<String>, on: String) = ChannelTrail.previous(trail, recents) { it != on }

    @Test
    fun surfedPastChannelsAreSkipped() {
        // BBC One watched, then Two and Three passed on the way to Four.
        val recents = listOf("four", "two", "one")
        assertEquals("one", back(listOf("one"), recents, on = "four"))
        assertEquals("one", back(ChannelTrail.add(listOf("one"), "four"), recents, on = "four"))
    }

    @Test
    fun flipsBackAndForth() {
        var trail = ChannelTrail.add(ChannelTrail.add(emptyList(), "one"), "itv")
        assertEquals("one", back(trail, emptyList(), on = "itv"))
        assertEquals("itv", back(trail, emptyList(), on = "one"))
        trail = ChannelTrail.add(trail, "one")
        assertEquals(listOf("one", "itv"), trail)
        assertEquals("itv", back(trail, emptyList(), on = "one"))
    }

    @Test
    fun recentsHelpOnlyWhenNothingWasSettledOn() {
        assertEquals("two", back(emptyList(), listOf("one", "two"), on = "one"))
        assertNull(back(listOf("one"), listOf("one"), on = "one"))
    }

    @Test
    fun lockedChannelsDontUseUpTheStrip() {
        var trail = emptyList<String>()
        for (i in 1..30) trail = ChannelTrail.add(trail, "c$i")
        assertEquals(20, trail.size)
        val shown = ChannelTrail.shown(trail) { it != "c30" && it != "c28" }
        assertEquals(listOf("c29", "c27", "c26", "c25", "c24", "c23", "c22", "c21"), shown)
    }
}
