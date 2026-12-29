package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.titanejstudios.tuner.integrations.YouTube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The YouTube player's ▼ rows, driven with a remote. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class YouTubeMoreTest {
    @get:Rule
    val compose = createComposeRule()

    private fun video(id: String, title: String = "Video $id") = YouTube.Video(id, title, "A channel", null, 0L, "UC$id", 754)
    private fun row(title: String, p: String) = MoreRow(title, (1..12).map { video("$p$it", "$title number $it, with quite a long name to it") })

    private var rows by mutableStateOf(listOf(row("More from A channel", "c"), row("Recommended for you", "r")))
    private var finding by mutableStateOf(true)
    private var browsing by mutableStateOf(false)
    private val played = ArrayList<String>()
    private val button = FocusRequester()

    private fun show(tall: Boolean = true) {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF203040)), contentAlignment = Alignment.BottomStart) {
                Column(Modifier.padding(horizontal = if (tall) 48.dp else 16.dp, vertical = 28.dp)) {
                    PillButton("Pause", {}, Modifier.focusRequester(button), compact = true)
                    MoreVideos(rows, finding, browsing, tall, rememberFocusRestorer(), { browsing = it }, { v, _ -> played += v.id }) {}
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { button.requestFocus() }
        settle()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun press(k: Key) {
        compose.onNode(isFocused()).performKeyInput { pressKey(k) }
        settle()
    }

    private fun highlighted(text: String) =
        compose.onNode(isFocused()).assert(hasText(text, substring = true).or(hasAnyDescendant(hasText(text, substring = true))))

    private fun words(n: androidx.compose.ui.semantics.SemanticsNode): String = n.config.toString() + n.children.joinToString { words(it) }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assert(m: androidx.compose.ui.test.SemanticsMatcher) {
        val on = compose.onAllNodes(isFocused()).fetchSemanticsNodes().map { words(it) }
        assertTrue("The highlight isn't on ${m.description}, but on $on; browsing $browsing", m.matches(fetchSemanticsNode()))
    }

    @Test
    fun downDownIntoTheVideosAndBackUp() {
        show()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/yt_more_closed.png")
        assertFalse(browsing)
        // Onto the bar: that's what asks for them.
        press(Key.DirectionDown)
        assertTrue(browsing)
        highlighted("Finding related videos")
        // They arrive: straight on to the first one.
        rows = listOf(row("Related videos", "x")) + rows
        finding = false
        settle()
        highlighted("Related videos number 1,")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/yt_more_open.png")
        press(Key.DirectionRight)
        highlighted("Related videos number 2,")
        press(Key.DirectionCenter)
        assertEquals(listOf("x2"), played)
        // Down through every row.
        press(Key.DirectionDown)
        highlighted("More from A channel number")
        press(Key.DirectionDown)
        highlighted("Recommended for you number")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/yt_more_last.png")
        // And all the way back to the buttons.
        repeat(3) { press(Key.DirectionUp) }
        highlighted("Pause")
        assertFalse(browsing)
    }

    @Test
    fun alreadyFoundNeedsNoBar() {
        rows = listOf(row("Related videos", "x")) + rows
        finding = false
        show()
        press(Key.DirectionDown)
        highlighted("Related videos number")
    }

    @Test
    fun nothingFoundStillLeavesTheRemoteSomewhere() {
        rows = emptyList()
        show()
        press(Key.DirectionDown)
        finding = false
        settle()
        highlighted("Nothing similar found")
        press(Key.DirectionUp)
        highlighted("Pause")
    }

    @Test
    fun relatedAloneNothingFoundGoesToTheOtherRows() {
        show()
        press(Key.DirectionDown)
        finding = false
        settle()
        highlighted("More from A channel number 1,")
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun fitsAPhoneOnItsSide() {
        rows = listOf(row("Related videos", "x")) + rows
        finding = false
        show(tall = false)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/yt_more_phone.png")
        val b = compose.onNodeWithText("Pause").fetchSemanticsNode().boundsInRoot
        assertTrue("The buttons are off the top: $b", b.top >= 0f)
    }

    @Test
    fun commentsReadWell() {
        val c = listOf(
            YouTube.Comment("someone", "Short and sweet.", 1234, System.currentTimeMillis() - 86_400_000L * 3, 12),
            YouTube.Comment("another", "A much longer comment that goes on for a while. ".repeat(12), 0, 0L, 1),
        )
        compose.setContent { Column(Modifier.fillMaxSize().background(Color(0xFF203040)).padding(40.dp)) { c.forEach { CommentCard(it, Modifier.padding(vertical = 6.dp)) } } }
        settle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/yt_comments.png")
        compose.onNodeWithText("someone  ·  3 days ago  ·  👍 1.2K  ·  12 replies").assertExists()
        compose.onNodeWithText("another  ·  1 reply").assertExists()
    }
}
