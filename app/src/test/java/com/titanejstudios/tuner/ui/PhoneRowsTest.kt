package com.titanejstudios.tuner.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.titanejstudios.tuner.data.KidsRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A row of choices (a profile's bedtimes): every one reachable on a phone, and one line on a TV. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneRowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val labels = KidsRules.bedtimeChoices.map { KidsRules.label(it) }

    private fun show() = compose.setContent {
        WrapRow(8.dp, Modifier.padding(horizontal = 14.dp)) { labels.forEach { PillButton(it, {}, compact = true) } }
    }

    private fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h780dp-port-xhdpi", application = android.app.Application::class)
    fun allOnAPhone() {
        show()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (l in labels) {
            val b = bounds(l)
            assertTrue("$l is off the edge: $b of $root", b.left >= root.left && b.right <= root.right && b.width > 60f)
        }
        assertTrue("Should carry on underneath", bounds(labels.last()).top > bounds(labels.first()).top)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
    fun oneLineOnATv() {
        show()
        assertEquals(bounds(labels.first()).top, bounds(labels.last()).top, 0.5f)
    }
}
