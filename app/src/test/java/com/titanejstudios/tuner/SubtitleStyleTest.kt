package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.ui.nextSubtitleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStyleTest {
    @Test
    fun outlineThenDarkThenLightThenOutline() {
        assertEquals(true to false, nextSubtitleStyle(false, false))
        assertEquals(true to true, nextSubtitleStyle(true, false))
        assertEquals(false to false, nextSubtitleStyle(true, true))
        // An old "light" with no box (can't be chosen) goes to the dark box, like outline does.
        assertEquals(true to false, nextSubtitleStyle(false, true))
    }

    @Test
    fun lightBoxSyncsWithTheRest() {
        assertTrue("subtitle_box" in Store.SYNCED_PREFS)
        assertTrue("subtitle_light" in Store.SYNCED_PREFS)
    }
}
