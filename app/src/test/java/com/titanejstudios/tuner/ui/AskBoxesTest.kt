package com.titanejstudios.tuner.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.titanejstudios.tuner.TunerViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Picking an answer gives that answer once, and never "no" as well. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class AskBoxesTest {
    @get:Rule
    val compose = createComposeRule()

    private val said = ArrayList<String>()

    private fun press(text: String, box: @Composable () -> Unit) {
        compose.setContent { box() }
        compose.onNodeWithText(text, substring = true).performClick()
        compose.waitForIdle()
    }

    @Test
    fun moreTimeGivesTheMinutes() {
        press("+30 minutes") { TimeRequestBox(TunerViewModel.TimeRequest("Kids' TV", "p", "Sam"), needsPin = false) { said += "$it" } }
        assertEquals(listOf("30"), said)
    }

    @Test
    fun aChoreGivesItsMinutes() {
        press("give the minutes") { TimeRequestBox(TunerViewModel.TimeRequest("Kids' TV", "p", "Sam", "Tidy room", 20), needsPin = true) { said += "$it" } }
        assertEquals(listOf("20"), said)
    }

    @Test
    fun notNowIsSaidOnce() {
        press("Not now") { TimeRequestBox(TunerViewModel.TimeRequest("Kids' TV", "p", "Sam"), needsPin = false) { said += "$it" } }
        assertEquals(listOf("0"), said)
    }

    @Test
    fun nextInTheSeriesPlays() {
        press("Play it now") { NextInSeriesBox("Paddington 2", { said += "play" }, { said += "no" }) }
        assertEquals(listOf("play"), said)
    }

    @Test
    fun playlistsAreImported() {
        press("your channels, favourites") { PlaylistFoundBox(listOf("Home"), null, { said += "import" }, { said += "no" }) }
        assertEquals(listOf("import"), said)
    }

    @Test
    fun theVpnIsUsed() {
        press("the same servers, chosen server") { VpnFoundBox("Living room", { said += "use" }, { said += "no" }) }
        assertEquals(listOf("use"), said)
    }
}
