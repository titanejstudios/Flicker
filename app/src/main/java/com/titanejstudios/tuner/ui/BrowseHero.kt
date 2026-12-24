@file:kotlin.OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.titanejstudios.tuner.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.heroInfo
import com.titanejstudios.tuner.heroRatingText
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.delay

/**
 * Films & TV on the TV: the poster you're on fills the top of the screen – its backdrop, logo,
 * details and quality – like the media servers' own apps. Posters say they're highlighted through
 * [LocalBrowseFocus]; the panel waits until you stop on one, so scrolling along a row stays quick.
 */
data class HeroTarget(
    val title: String,
    /** Its poster, shown until (or if there's no) backdrop. */
    val poster: String?,
    /** Null: whatever the screen shows (Films or Series). */
    val isSeries: Boolean? = null,
    /** "4K", "1080P", "5.1"… where the library says what the file is. */
    val badges: List<String> = emptyList(),
    /** A line of its own ("S4 E3 · 32 min left", "On Plex"). */
    val note: String? = null,
    /** In your library (Plex) – a badge of its own. */
    val yours: Boolean = false,
)

class BrowseFocus(
    val isSeries: Boolean,
    /** How each row scrolls sideways (the rows' own list scrolls differently, see TvBrowse). */
    val rowSpec: androidx.compose.foundation.gestures.BringIntoViewSpec? = null,
) {
    var target by mutableStateOf<HeroTarget?>(null)
}

/** Set on Films & TV on the TV, where posters tell the big panel they're highlighted. */
val LocalBrowseFocus = compositionLocalOf<BrowseFocus?> { null }

// A row on Films & TV: its title, then posters with a line of name and a line underneath.
private val HEADING_LINE = 22.sp
private val NAME_LINE = 18.sp
private val UNDER_LINE = 15.sp

/** Space a row's title takes, with the gap under it. */
internal fun browseHeadingHeight(density: Density): Dp = with(density) { HEADING_LINE.toDp() } + 6.dp + ROW_GAP

/** Gap between the list's items. */
internal val ROW_GAP = 4.dp

/** The poster width with which a whole row (title, poster and its two lines) fits in [height]. */
internal fun browseTileWidth(height: Dp, density: Density): Dp {
    val words = with(density) { NAME_LINE.toDp() + UNDER_LINE.toDp() } + 8.dp
    // (A little left over, so the next row's edge doesn't touch.)
    return ((height - browseHeadingHeight(density) - words - 8.dp) / 1.5f).coerceIn(72.dp, 100.dp)
}

/** A row's title (smaller on Films & TV on the TV, where a whole row has to fit under the panel). */
@Composable
internal fun RowHeading(text: String, size: TextUnit) {
    if (LocalBrowseFocus.current != null) {
        Text(text, color = Color.White, fontSize = 17.sp, lineHeight = HEADING_LINE, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
    } else {
        Text(text, color = Color.White, fontSize = size, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
    }
}

/** The two lines under a poster on Films & TV on the TV: always the same height. */
@Composable
internal fun PosterWords(name: String, under: String, bright: Boolean, dim: Boolean = false) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
        Text(name, color = if (dim) TunerColors.TextSecondary else Color.White, fontSize = 13.sp, lineHeight = NAME_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(under, color = if (bright) Color.White else TunerColors.TextSecondary, fontSize = 11.sp, lineHeight = UNDER_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A sideways row of posters. */
@Composable
internal fun PosterRow(gap: Dp, content: LazyListScope.() -> Unit) {
    val spec = LocalBrowseFocus.current?.rowSpec ?: LocalBringIntoViewSpec.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap), content = content)
    }
}

/** How long you stay on a poster before the panel changes to it. */
private const val SETTLE_MS = 450L

/** What the panel shows: the settled poster and its TMDB details (looked up once, shared by both parts). */
class HeroShown(val target: HeroTarget?, val info: Tmdb.Info?)

@Composable
internal fun rememberHero(vm: TunerViewModel, focus: BrowseFocus): HeroShown {
    val shown = rememberSettled(focus)
    return HeroShown(shown, rememberHeroInfo(vm, focus, shown))
}

/** The backdrop behind the top of the screen (draw first, under everything). */
@Composable
internal fun BoxScope.HeroBackdrop(hero: HeroShown) {
    val shown = hero.target
    val info = hero.info
    val picture = info?.backdrop ?: shown?.poster
    val context = LocalContext.current
    Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(0.7f).fillMaxHeight(0.66f)) {
        Crossfade(targetState = picture, animationSpec = tween(350), label = "backdrop") { url ->
            if (url != null) {
                AsyncImage(
                    // Screen-sized at most, so a Fire Stick only ever holds one big picture.
                    model = ImageRequest.Builder(context).data(url).size(960, 540).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    // Faded into the page on the left and underneath, so the words and posters stay readable.
    val bg = TunerColors.BackgroundBottom
    Box(
        Modifier.fillMaxSize().background(
            Brush.horizontalGradient(0f to bg, 0.3f to bg, 0.5f to bg.copy(alpha = 0.75f), 0.75f to bg.copy(alpha = 0f)),
        ),
    )
    Box(
        Modifier.fillMaxSize().background(
            // (Darker at the very top, so the buttons show against a bright picture.)
            Brush.verticalGradient(0f to bg.copy(alpha = 0.85f), 0.12f to bg.copy(alpha = 0.6f), 0.2f to Color.Transparent, 0.42f to Color.Transparent, 0.66f to bg, 1f to bg),
        ),
    )
}

/** The words in the top left: logo or title, age rating · year · rating · genre, plot, cast, badges. */
@Composable
internal fun HeroDetails(vm: TunerViewModel, focus: BrowseFocus, hero: HeroShown, modifier: Modifier = Modifier) {
    val shown = hero.target ?: return
    val info = hero.info
    val isSeries = shown.isSeries ?: focus.isSeries
    val name = info?.title ?: Tmdb.cleanTitle(shown.title).first.ifBlank { shown.title }
    Column(modifier.widthIn(max = 540.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val logo = info?.logo
        if (logo != null) {
            AsyncImage(
                model = logo, contentDescription = name, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                modifier = Modifier.heightIn(max = 66.dp).widthIn(max = 340.dp),
            )
        } else {
            Text(name, color = Color.White, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (info != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                info.certificate?.let { Badge(it) }
                val line = listOfNotNull(
                    info.year,
                    vm.heroRatingText(shown.title, isSeries, info),
                    info.genres.take(2).joinToString(", ").ifBlank { null },
                    if (isSeries) info.seasons?.let { if (it == 1) "1 season" else "$it seasons" }
                    else info.runtimeMinutes?.let { "${it / 60}h ${it % 60}m" },
                ).joinToString(" · ")
                Text(line, color = Color(0xFFD6DEEF), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            info.overview?.let {
                Text(it, color = Color(0xFFC3CEE6), fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (info.cast.isNotEmpty()) {
                Text(info.cast.take(3).joinToString(", "), color = TunerColors.TextSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val badges = shown.badges + listOfNotNull(shown.note?.uppercase())
        if (badges.isNotEmpty() || shown.yours) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                badges.forEach { Badge(it) }
                if (shown.yours) Badge("IN LIBRARY", TunerColors.Gold)
            }
        }
    }
}

@Composable
private fun Badge(text: String, colour: Color = Color.White) {
    Text(
        text, color = colour, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.border(1.dp, colour.copy(alpha = 0.55f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** The highlighted poster once you've stayed on it a moment (the first one straight away). */
@Composable
private fun rememberSettled(focus: BrowseFocus): HeroTarget? {
    var settled by remember(focus) { mutableStateOf(focus.target) }
    val now = focus.target
    LaunchedEffect(now) {
        if (now == null) return@LaunchedEffect
        if (settled != null) delay(SETTLE_MS)
        settled = now
    }
    return settled
}

@Composable
private fun rememberHeroInfo(vm: TunerViewModel, focus: BrowseFocus, shown: HeroTarget?): Tmdb.Info? {
    var info by remember { mutableStateOf<Pair<HeroTarget, Tmdb.Info?>?>(null) }
    LaunchedEffect(shown) {
        val t = shown ?: return@LaunchedEffect
        info = t to vm.heroInfo(t.title, t.isSeries ?: focus.isSeries)
    }
    // (Not the last poster's details under the next one's name.)
    return info?.takeIf { it.first == shown }?.second
}

/** Tells the panel this poster's highlighted (on Films & TV on the TV; nothing elsewhere). */
@Composable
internal fun rememberHeroReporter(target: () -> HeroTarget): (() -> Unit)? {
    val focus = LocalBrowseFocus.current ?: return null
    return { focus.target = target() }
}
