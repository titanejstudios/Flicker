package com.titanejstudios.tuner.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.github.takahirom.roborazzi.captureRoboImage
import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Tmdb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A show's page (Silo, Jellyfin, Emby): what it says, and that it fits a TV and a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class ShowPageTest {
    @get:Rule
    val compose = createComposeRule()

    @After
    fun themeBack() = TunerColors.apply("evening", "")

    private fun onScreen(text: String) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val b = compose.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue("\"$text\" is cut off: $b of $root", b.height >= 10f && b.top >= root.top && b.bottom <= root.bottom + 0.5f && b.right <= root.right + 0.5f)
    }

    private fun row(n: Int, title: String, line: String, done: Boolean = false, progress: Float? = null) = ShowRow(
        ShowCopies.key(1, n), "$n. $title", line, "Something happens in this one, and then something else does, at some length. ".repeat(3),
        null, null, done, progress, "msep|$n", {}, null,
    )

    private val main = FocusRequester()

    private fun page(started: Boolean, seasons: List<Int> = listOf(1), rows: List<ShowRow>? = null, upTo: Int = if (started) 2 else 1) {
        compose.setContent { Page(started, seasons, rows, upTo) }
        compose.waitForIdle()
        // (As the app does: once the page has been drawn.)
        compose.runOnIdle { main.requestFocus() }
        compose.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun Page(started: Boolean, seasons: List<Int>, rows: List<ShowRow>?, upTo: Int) {
        ShowPageLayout(
            facts = ShowFacts("A Great Big Show", "15", "2026  ·  IMDb 7.4  ·  Comedy, Travel", "Two friends set off round the world with a very long list. ".repeat(5)),
            loading = false, status = if (started) "1 of 4 watched  ·  from Silo" else "4 episodes  ·  from Silo", progress = if (started) 0.25f else null,
            mainLabel = if (started) "▶ Resume S1 E2 · 14 min left" else "▶ Play S1 E1", onMain = {}, onFromStart = if (started) ({}) else null,
            inMyList = false, onMyList = {}, onWatched = {}, onTrailer = {}, seasons = seasons, season = 1, onSeason = {},
            rows = rows ?: listOf(
                row(1, "The first one", "27 min  ·  3 Nov 2026", done = started),
                row(2, "The second one", "33 min  ·  10 Nov 2026", progress = if (started) 0.6f else null),
                row(3, "The third one", "29 min"), row(4, "The fourth one", "37 min"),
            ),
            upTo = ShowCopies.key(1, upTo), list = rememberLazyListState(), mainFocus = main, restorer = rememberFocusRestorer(),
        )
    }

    @Test
    fun notStartedFitsATv() {
        TunerColors.apply("bubblegum", "")
        page(started = false)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/show_page_new.png")
        for (t in listOf("A Great Big Show", "IMDb 7.4", "Play S1 E1", "My list", "Trailer", "Season 1", "1. The first one", "27 min")) onScreen(t)
        compose.onNodeWithText("From the very start", substring = true).assertDoesNotExist()
    }

    @Test
    fun startedFitsATv() {
        page(started = true, seasons = listOf(1, 2, 3))
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/show_page_started.png")
        for (t in listOf("14 min left", "From the very start", "Trailer", "1 of 4 watched", "Season 3", "1. The first one")) onScreen(t)
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-port-xhdpi")
    fun fitsAPhone() {
        page(started = true)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/show_page_phone.png")
        for (t in listOf("A Great Big Show", "14 min left", "From the very start", "Trailer", "1. The first one")) onScreen(t)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun downGoesToTheEpisodeYoureUpTo() {
        page(started = true, rows = (1..20).map { row(it, "Number $it", "30 min") }, upTo = 16)
        compose.onNodeWithText("16. Number 16").assertDoesNotExist()
        compose.onNode(androidx.compose.ui.test.isFocused()).performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/show_page_up_to.png")
        onScreen("16. Number 16")
        val row = compose.onNode(androidx.compose.ui.test.isFocused()).fetchSemanticsNode().boundsInRoot
        val name = compose.onNodeWithText("16. Number 16", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the highlight is at $row, episode 16 at $name", name.top >= row.top && name.bottom <= row.bottom)
    }

    @Test
    fun wordsReadOnEveryThemesHighlight() {
        for (t in TunerColors.themes) {
            val a = Color(t.accent)
            val w = TunerColors.wordsOn(a)
            val (hi, lo) = listOf(a.luminance(), w.luminance()).sortedDescending()
            assertTrue("${t.name}: ${(hi + 0.05f) / (lo + 0.05f)}", (hi + 0.05f) / (lo + 0.05f) >= 4.4f)
        }
        assertEquals(Color.White, TunerColors.wordsOn(Color(0xFF07123A)))
    }

    @Test
    fun startUpBarOnlyGoesForwardAndEndsFull() {
        val steps = (0..4).flatMap { listOf(splashTarget(it, 0f), splashTarget(it, 1f)) }
        assertEquals(steps.sorted(), steps)
        assertEquals(1f, steps.last(), 0f)
        assertTrue(splashTarget(3, 1f) < 1f)
    }

    @Test
    fun timesAndDatesInWords() {
        assertEquals("27 min", minutesText(27 * 60_000L))
        assertEquals("1 hr", minutesText(60 * 60_000L))
        assertEquals("1 hr 5 min", minutesText(65 * 60_000L))
        assertEquals("14 min left", leftText(19 * 60_000L, 33 * 60_000L))
        assertNull(leftText(0L, 33 * 60_000L))
        assertNull(leftText(5_000L, 0L))
        assertEquals("3 Nov 2026", airedText("2026-11-03"))
        assertNull(airedText("null"))
        assertNull(airedText(null))
    }

    @Test
    fun fromTheVeryStartOnlyWhenItsDifferent() {
        val eps = (1..3).map { MediaServer.Item("$it", "silo", "Episode", "E$it", "Show", "show", 1, it, null, null, null, null, 0, 100, false, 0, null) }
        val c = ShowCopies("Show", null, null, null, listOf(eps[0].copy(id = "show", type = "Series")), serverEps = mapOf("silo" to eps))
        fun first(marks: Map<Int, EpMark>) = ShowPage(c, marks, c.next(marks)).veryFirst()
        val one = ShowCopies.key(1, 1)
        assertNull(first(emptyMap()))
        assertEquals(one, first(mapOf(one to EpMark(40, 100, false, 1))))
        assertEquals(one, first(mapOf(one to EpMark(0, 100, true, 1))))
    }

    @Test
    fun tmdbSeasonGivesDatesPlotsAndPictures() {
        val m = Tmdb.parseSeason(org.json.JSONObject("""{"episodes":[{"episode_number":1,"air_date":"2026-11-03","overview":"Off they go.","still_path":"/a.jpg"},{"episode_number":2,"air_date":null,"overview":"","still_path":null}]}"""))
        assertEquals("2026-11-03", m[1]?.aired)
        assertEquals("https://image.tmdb.org/t/p/w300/a.jpg", m[1]?.still)
        assertNull(m[2]?.aired)
        assertNull(m[2]?.overview)
        assertNull(m[2]?.still)
    }
}
