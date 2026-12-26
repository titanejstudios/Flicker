package com.titanejstudios.tuner.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.captureRoboImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.integrations.Tmdb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screens drawn at TV size (1920×1080 = 960×540 dp) on the build computer: buttons must be fully
 * on screen and rows mustn't be squashed. A picture of each is saved ("tv-screenshots" in the run).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class TvLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    /** Where things are drawn (for the failure message): visible bounds, then position and full size. */
    private fun where(vararg texts: String): String = texts.joinToString("\n") { t ->
        runCatching {
            val n = compose.onNodeWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNode()
            "  $t: visible ${n.boundsInRoot}, at ${n.positionInRoot}, size ${n.size}"
        }.getOrElse { "  $t: ${it.message?.lineSequence()?.firstOrNull()}" }
    }

    private var landmarks: Array<String> = emptyArray()

    /** The text is on the screen, whole, and not squashed flat. */
    private fun fullyOnScreen(text: String, minHeightPx: Float = 10f) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val b = compose.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot
        val detail = "screen $root\n" + where(*(landmarks + text))
        assertTrue("\"$text\" is cut off or off the screen: $b\n$detail", b.top >= root.top && b.bottom <= root.bottom + 0.5f && b.left >= root.left && b.right <= root.right + 0.5f)
        assertTrue("\"$text\" is squashed: ${b.height}px tall\n$detail", b.height >= minHeightPx)
    }

    private val longPlot = "Henry, son of Greg and Pam Focker, aims to marry Olivia, who appears to be his complete mismatch. " +
        "To Greg's shock, her unprecedented rise into his Circle of Trust sparks a battle of wills between the families. ".repeat(3)

    @Test
    fun filmInfoFitsATv() {
        val info = Tmdb.Info(
            "Focker In-Law", "2026", longPlot, 7.1, 105, null, null,
            listOf("Comedy", "Romance"), listOf("Robert De Niro", "Ben Stiller", "Ariana Grande", "Skyler Gisondo", "Owen Wilson"),
            trailerKey = "abc",
        )
        val parts = listOf("Meet the Parents", "Meet the Fockers", "Little Fockers", "Focker In-Law").mapIndexed { i, t ->
            TunerViewModel.SeriesPart(Tmdb.Part(t, (2000 + i * 4).toString(), null), null)
        }
        compose.setContent {
            FilmInfoCard(
                info = info, status = null, imdb = 6.4, collection = "Meet the Parents Collection" to parts,
                trailerAutoplay = false, thumb = 0,
                onClose = {}, onTrailer = { _, _ -> }, onThumb = {}, onWhereToWatch = {}, onPart = {},
            )
        }
        compose.waitForIdle()
        landmarks = arrayOf("Focker In-Law", "Henry, son", "With Robert", "Close", "Where to watch", "Meet the Parents Collection")
        shot("film_info")
        // The buttons are on screen without scrolling.
        fullyOnScreen("Trailer")
        fullyOnScreen("Close")
        fullyOnScreen("IMDb 6.4")
        // The collection can be scrolled to, at full size (it was squashed to a sliver).
        // (Down from the buttons on the remote does the same: the card scrolls.)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText("1. Meet the Parents", substring = true))
        compose.waitForIdle()
        compose.onNodeWithText("1. Meet the Parents").assertIsDisplayed()
        fullyOnScreen("1. Meet the Parents")
        shot("film_info_scrolled")
    }

    @Test
    fun filmInfoHasOnePlayButton() {
        val info = Tmdb.Info("Inception", "2010", longPlot, 8.8, 148, null, null, listOf("Action"), listOf("Leonardo DiCaprio"), trailerKey = "abc")
        compose.setContent {
            FilmInfoCard(
                info = info, status = null, imdb = 8.8, collection = null, trailerAutoplay = false, thumb = 0,
                onClose = {}, onTrailer = { _, _ -> }, onThumb = {}, onWhereToWatch = {}, onPart = {},
                play = com.titanejstudios.tuner.InfoPlay("▶ Play", {}, from = "Silo"), onChoose = {},
            )
        }
        compose.waitForIdle()
        landmarks = arrayOf("Inception", "Close", "Where to watch")
        shot("film_info_one_play")
        fullyOnScreen("Plays from Silo")
        fullyOnScreen("Close")
        compose.onNodeWithText("Play on Silo", substring = true).assertDoesNotExist()
    }

    @Test
    fun longReleaseNotesScrollAndTheButtonStaysVisible() {
        val notes = (1..40).joinToString("\n") { "• Change number $it, with a few words about what's different" }
        compose.setContent { WhatsNewCard("v6.6.9", notes) {} }
        compose.waitForIdle()
        shot("whats_new")
        fullyOnScreen("What's new in Flicker 6.6.9")
        fullyOnScreen("Got it")
    }

    @Test
    fun filmsFeatureFitsATv() {
        val part = Tmdb.Part(
            "The Extraordinarily Long-Titled Adventures of Someone Quite Important: Part Two", "2026", null,
            backdrop = null, overview = longPlot, rating = 7.8,
        )
        val pick = com.titanejstudios.tuner.LikePick(part, false, null, null, null)
        compose.setContent {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(horizontal = 40.dp, vertical = 20.dp)) {
                StreamHeroCard(listOf(HeroPick("Netflix", pick)), compact = false, onPrimary = {}, onInfo = {})
            }
        }
        shot("films-feature")
        landmarks = arrayOf("Popular on Netflix", "More info")
        fullyOnScreen("Popular on Netflix")
        fullyOnScreen("Extraordinarily")
        fullyOnScreen("2026")
        fullyOnScreen("Watch for")
        fullyOnScreen("More info")
    }

    @Test
    fun longMenusFitATv() {
        val items = (1..30).map { MenuItem("Channel $it HD", "UK | Sports · 20:00–22:00") {} }
        compose.setContent { MenuDialog(title = "Newcastle v Sunderland", subtitle = "On 30 of your channels – which one?", items = items, onDismiss = {}) }
        compose.waitForIdle()
        shot("menu_long")
        fullyOnScreen("Newcastle v Sunderland")
        fullyOnScreen("Channel 1 HD")
    }

    @Test
    fun homeRowTilesAreWholeAtTvSize() {
        val long = "Spider-Man: Brand New Day – The Extended Edition With a Very Long Name"
        val cards = (1..8).map { i ->
            HomeCard(
                key = "c$i", tag = "#$i TRENDING", tagBg = androidx.compose.ui.graphics.Color(0xFFE5A00D), tagFg = androidx.compose.ui.graphics.Color.Black,
                title = if (i == 1) long else "Film $i", line1 = "2026 · Film · IMDb 7.9", line2 = if (i == 1) "On your Plex · *Movies (4K)" else "On Plex",
                image = null, poster = false, channel = null, progress = 0.4f, progressColor = androidx.compose.ui.graphics.Color.Red,
                onClick = {}, onLongClick = null, hero = HeroInfo("Film $i", "2026", null, null, null),
            )
        }
        compose.setContent {
            HomeCardRail(cards, androidx.compose.ui.Modifier) {}
        }
        compose.waitForIdle()
        shot("home_rows")
        landmarks = arrayOf("#1 trending", "Film 2")
        fullyOnScreen("#1 trending")   // tags are plain words now
        fullyOnScreen("Spider-Man: Brand New Day")
        fullyOnScreen("On your Plex", minHeightPx = 10f)
    }

    @Test
    fun myTeamsRowsShowTimeMatchAndChannel() {
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                FixtureRow("ON NOW", true, "Cowboys v Eagles", "Regular Season  ·  CA: RDS + 3 more", narrow = false) {}
                FixtureRow("Sun 29 Nov  14:05", false, "Brighton & Hove Albion v Newcastle United", "English Premier League  ·  Sky Sports Main Event UHD + 2 more", narrow = false) {}
            }
        }
        compose.waitForIdle()
        shot("my_teams_rows")
        fullyOnScreen("ON NOW")
        fullyOnScreen("Cowboys v Eagles")
        fullyOnScreen("Sun 29 Nov")
        fullyOnScreen("Brighton & Hove Albion")
        fullyOnScreen("English Premier League")
    }

    @Test
    fun actorPageListsFilmsWhileStillChecking() {
        val films = listOf("First Film", "Second Film").map { com.titanejstudios.tuner.LikePick(Tmdb.Part(it, "2024", null), false, null, null, null) }
        compose.setContent {
            ActorCard(com.titanejstudios.tuner.ActorPage(1, "Some Actor", null, films, emptyList(), checking = true), androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }, {}) {}
        }
        compose.waitForIdle()
        shot("actor_page")
        fullyOnScreen("Some Actor")
        fullyOnScreen("checking which ones you can watch")
        fullyOnScreen("First Film")
        fullyOnScreen("Close")
    }

    @Test
    fun phoneSetupFitsATv() {
        compose.setContent { PhoneSetupContent("http://192.168.100.120:8765/?t=abcdefgh", isPhone = false) {} }
        compose.waitForIdle()
        shot("phone_setup")
        fullyOnScreen("Set up from your phone")
        fullyOnScreen("Or type this address")
        fullyOnScreen("8765")
        fullyOnScreen("Keep this screen open")
        fullyOnScreen("Done")
    }

    @Test
    fun fourKCheckButtonsFit() {
        compose.setContent {
            // As wide as the channel list beside the preview.
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(end = 430.dp, start = 48.dp)) {
                FourKCheckBar(scan = null, left = 32, total = 35, onCheck = {}, onStop = {})
            }
        }
        compose.waitForIdle()
        shot("four_k_check")
        fullyOnScreen("Check the 32 left")
        fullyOnScreen("Check all again")
        fullyOnScreen("Watching a channel checks it too")
    }

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Test
    fun aWholeRowOfPostersFitsUnderThePanel() {
        // What's left under the big panel on a 960×540 dp TV.
        val space = 252.dp
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                val w = browseTileWidth(space, androidx.compose.ui.platform.LocalDensity.current)
                assertTrue("posters are $w wide", w >= 90.dp && w <= 100.dp)
                androidx.compose.runtime.CompositionLocalProvider(LocalBrowseFocus provides BrowseFocus(false)) {
                    androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(ROW_GAP)) {
                        RowHeading("Carry on watching", 20.sp)
                        PosterRow(12.dp) {
                            item { PosterCard("A Film With Quite A Long Name (2026)", null, "Plex", 0.4f, {}, androidx.compose.ui.Modifier.width(w)) }
                            item { LikeTile(com.titanejstudios.tuner.LikePick(Tmdb.Part("Another", "2025", null), false, null, null, null), w) {} }
                            items(8) { PosterCard("Film $it", null, null, null, {}, androidx.compose.ui.Modifier.width(w)) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        shot("films-row")
        val h = compose.onRoot().fetchSemanticsNode().size.height
        val max = with(compose.density) { space.toPx() }
        assertTrue("a row is $h px tall, $max px to fit in", h <= max)
        // The line under the name (a name is on its blank poster too, so it's there twice).
        fullyOnScreen("Plex")
        compose.onAllNodesWithText("Film 5", substring = true).assertCountEquals(2)
    }

    @Test
    fun scrollingSettles() {
        // (offset, size, space): too tall, only just fitting, small; above, below and in view.
        for (size in listOf(40f, 480f, 503.5f, 504f, 580f, 1200f)) for (start in listOf(-900f, -3f, 0f, 60f, 300f, 2000f)) {
            var offset = start
            repeat(2) { offset -= tvScrollDistance(offset, size, 504f) }
            assertEquals("size $size from $start still moves", 0f, tvScrollDistance(offset, size, 504f), 0f)
            if (size >= 504f) assertEquals(0f, offset, 1f)
        }
    }

    @Test
    fun fourKCheckSaysWhyWhenSomethingsPlaying() {
        compose.setContent {
            // A phone's width.
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(380.dp).padding(horizontal = 14.dp)) {
                FourKCheckBar(scan = null, left = 32, total = 35, onCheck = {}, onStop = {}, busy = true)
            }
        }
        compose.waitForIdle()
        fullyOnScreen("Stop what's playing to check")
        compose.onAllNodesWithText("Check all again", substring = true).assertCountEquals(0)
    }

    @Test
    fun settingRowsKeepTheirValueOnScreen() {
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                SettingRow("💬 Live subtitles", subtitle = "Subtitles made from the sound as you watch, for channels with none · English · about 1–2 s behind · also in the player's Subtitles menu", detail = "Download (about 55 MB)") {}
                SettingRow("⬆ Update Flicker", subtitle = "Install a new version from your computer's browser, or from GitHub · this is 6.6.9") {}
                SettingRow("📅 Use extra guide sources", subtitle = "Personal use · fills channels with no listings, and gaps, from free guides (EPGTalk UK & US, Freeview-EPG, epg.pw Hong Kong)", detail = "Off") {}
            }
        }
        compose.waitForIdle()
        shot("setting_rows")
        fullyOnScreen("Live subtitles")
        fullyOnScreen("Download (about 55 MB)")
        fullyOnScreen("Update Flicker")
        fullyOnScreen("Use extra guide sources")
        fullyOnScreen("Off")
    }

    @Test
    fun aChildsSiloLibrariesCanBeTicked() {
        fun lib(key: String, name: String, shows: Boolean = false) = com.titanejstudios.tuner.features.MediaServerFeature.KidsChoice(key, name, shows)
        val pressed = ArrayList<String>()
        compose.setContent { KidsSiloLibraries("Sam", listOf(lib("s/1", "Kids Films"), lib("s/2", "Kids TV", true)), setOf("s/1"), null, onToggle = { pressed += it }, onRetry = {}) }
        compose.waitForIdle()
        shot("kids_silo_libraries")
        fullyOnScreen("Silo libraries for Sam")
        fullyOnScreen("Kids Films")
        fullyOnScreen("Allowed") // only the one that's ticked
        compose.onNodeWithText("Kids TV", substring = true).performClick()
        assertEquals(listOf("s/2"), pressed)
    }

    @Test
    fun kidsPlexLibrariesCanBeTicked() {
        fun server(n: String) = com.titanejstudios.tuner.integrations.Plex.Server(n, "id-$n", "", "")
        fun lib(key: String, title: String, type: String, on: String = "Attic") = com.titanejstudios.tuner.integrations.Plex.Section(key, title, type, server(on))
        val libs = listOf(lib("1", "Kids Films", "movie"), lib("2", "Kids TV", "show"), lib("3", "Films", "movie"), lib("3", "Films", "movie", on = "Shed"))
        val pressed = ArrayList<String>()
        compose.setContent { KidsPlexLibraries(libs, setOf("id-Attic/1"), null, onToggle = { pressed += it.id }, onRetry = {}) }
        compose.waitForIdle()
        shot("kids_plex_libraries")
        fullyOnScreen("Plex libraries for kids")
        fullyOnScreen("Kids Films")
        fullyOnScreen("Allowed") // only the one that's ticked
        fullyOnScreen("Films (Attic)")
        fullyOnScreen("Films (Shed)")
        compose.onNodeWithText("Kids TV", substring = true).performClick()
        assertEquals(listOf("id-Attic/2"), pressed)
    }
}
