package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.askChore
import com.titanejstudios.tuner.choresDoneToday
import com.titanejstudios.tuner.choresFor
import androidx.compose.foundation.gestures.detectTapGestures
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.unit.TextUnit
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.titanejstudios.tuner.PinPrompt
import com.titanejstudios.tuner.Screen
import com.titanejstudios.tuner.serversShown
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.Reminder
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Profile photos chosen on a phone (one small square JPEG per profile). */
object ProfilePhotos {
    @Volatile var dir: java.io.File? = null
    /** Bumped when a photo changes, so every avatar redraws. */
    var version by mutableStateOf(0); private set

    fun file(profileId: String): java.io.File? = dir?.let { java.io.File(it, profileId.filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' } + ".jpg") }

    fun changed() {
        version++
    }
}

object TunerColors {
    // Sky-style palette by default: deep navy, bright blue focus, white text. Changeable in Settings › Look.
    var Background by mutableStateOf(Color(0xFF07123A)); private set
    var BackgroundBottom by mutableStateOf(Color(0xFF030920)); private set
    var Panel by mutableStateOf(Color(0xFF10204F)); private set
    var PanelLight by mutableStateOf(Color(0xFF1A2A5E)); private set
    var Accent by mutableStateOf(Color(0xFF4D9BFF)); private set
    var AccentSoft by mutableStateOf(Color(0xFF1F3F8A)); private set
    var TextSecondary by mutableStateOf(Color(0xFFAAB6DA)); private set
    /** A soft glow of the highlight colour behind the top of every screen (Settings › Look). */
    var glow by mutableStateOf(false)

    /** A whole look: background, panels, highlight and the quieter text colour (the same as the PC app's). */
    class Theme(val key: String, val name: String, val bg: Long, val bgBottom: Long, val panel: Long, val panelLight: Long, val accent: Long, val soft: Long)

    val themes = listOf(
        Theme("evening", "Evening", 0xFF07123A, 0xFF030920, 0xFF10204F, 0xFF1A2A5E, 0xFF4D9BFF, 0xFFAAB6DA),
        Theme("sky", "Sky", 0xFF0A1030, 0xFF04071A, 0xFF141C45, 0xFF1E2A5E, 0xFF1F7BFF, 0xFFAAB6DA),
        Theme("midnight", "Midnight", 0xFF0B0B0F, 0xFF000000, 0xFF17171E, 0xFF24242E, 0xFF7C9CFF, 0xFFB4B4C4),
        Theme("ocean", "Ocean", 0xFF042A36, 0xFF01141B, 0xFF0A3B4A, 0xFF135467, 0xFF2FD4C7, 0xFFA6D4DC),
        Theme("plum", "Plum", 0xFF22103A, 0xFF10061E, 0xFF331A55, 0xFF472670, 0xFFC08BFF, 0xFFCDB8E6),
        Theme("forest", "Forest", 0xFF0E2416, 0xFF06120A, 0xFF173823, 0xFF214D31, 0xFF5FD38A, 0xFFB5D6C0),
        Theme("sunset", "Sunset", 0xFF2A1220, 0xFF140810, 0xFF3D1B2E, 0xFF55263F, 0xFFFF8A5B, 0xFFE2C1C9),
        Theme("slate", "Slate", 0xFF1B2128, 0xFF0D1014, 0xFF262E37, 0xFF333D49, 0xFF64B5F6, 0xFFB9C3CE),
        Theme("cinema", "Cinema", 0xFF140C0C, 0xFF060404, 0xFF241717, 0xFF332121, 0xFFE5173F, 0xFFD6C2C2),
        Theme("festive", "Festive", 0xFF0E2A1B, 0xFF06150D, 0xFF173D29, 0xFF22533A, 0xFFE8414F, 0xFFC9DCCF),
        Theme("contrast", "High contrast", 0xFF000000, 0xFF000000, 0xFF161616, 0xFF2A2A2A, 0xFF2E9BFF, 0xFFEDEDED),
        Theme("magpie", "Magpie", 0xFF0C0C0C, 0xFF000000, 0xFF1C1C1C, 0xFF2C2C2C, 0xFFA9B4C2, 0xFFBDBDBD),
        Theme("aurora", "Aurora", 0xFF061A2E, 0xFF020C17, 0xFF0C2840, 0xFF133756, 0xFF3BE8A0, 0xFFA8CFC9),
        Theme("neon", "Neon", 0xFF1A0B2E, 0xFF0B0418, 0xFF2A1248, 0xFF3A1B61, 0xFFFF3EA5, 0xFFD3B6E8),
        Theme("royal", "Royal", 0xFF0A1440, 0xFF040A22, 0xFF142257, 0xFF1D2F70, 0xFFE3B341, 0xFFBEC6E6),
        Theme("ember", "Ember", 0xFF1A1614, 0xFF0B0908, 0xFF29221E, 0xFF372D27, 0xFFFF9F1C, 0xFFD9C8B8),
        Theme("arctic", "Arctic", 0xFF1A2633, 0xFF0D141C, 0xFF243445, 0xFF2F4357, 0xFF7FD4FF, 0xFFC4D3E0),
        Theme("coffee", "Coffee", 0xFF221710, 0xFF110B07, 0xFF33241A, 0xFF453224, 0xFFD9A066, 0xFFDCC8B4),
        Theme("rose", "Rose", 0xFF2A1A24, 0xFF140C11, 0xFF3B2533, 0xFF4E3143, 0xFFE8A0A0, 0xFFE3C9D2),
        Theme("matrix", "Matrix", 0xFF050A05, 0xFF000000, 0xFF0E1A0E, 0xFF162816, 0xFF39FF6A, 0xFFA9D6B0),
        Theme("retro", "Retro TV", 0xFF1E140A, 0xFF0D0804, 0xFF2C1E10, 0xFF3B2916, 0xFFFFB000, 0xFFE0CDB0),
        Theme("pumpkin", "Pumpkin", 0xFF1C0F2A, 0xFF0C0614, 0xFF2B1840, 0xFF3A2155, 0xFFFF7A1A, 0xFFD8C2E4),
        Theme("mint", "Mint", 0xFF07241F, 0xFF03120F, 0xFF0E3630, 0xFF154840, 0xFF6FF0C4, 0xFFB2DCD2),
        Theme("lavender", "Lavender", 0xFF1D1830, 0xFF0E0B18, 0xFF2A2345, 0xFF372E5A, 0xFFB9A2FF, 0xFFD4CCEA),
        Theme("cherry", "Cherry", 0xFF1F0A0E, 0xFF0E0406, 0xFF311218, 0xFF431A22, 0xFFFF2E57, 0xFFE6C1C8),
        Theme("goldrush", "Gold rush", 0xFF0D0B06, 0xFF000000, 0xFF1C1810, 0xFF2A2418, 0xFFFFC928, 0xFFDCD2B8),
        Theme("deepsea", "Deep sea", 0xFF030B14, 0xFF00040A, 0xFF0A1826, 0xFF102335, 0xFF00E0FF, 0xFFA9C8D6),
        Theme("bubblegum", "Bubblegum (kids)", 0xFF2E0F3A, 0xFF16061E, 0xFF431856, 0xFF57216F, 0xFFFF6FC8, 0xFFEBC8F0),
        Theme("jungle", "Jungle (kids)", 0xFF0F2A10, 0xFF061507, 0xFF1A3F1B, 0xFF245426, 0xFFFFD23F, 0xFFCDE3B8),
    )

    /** A highlight colour of your own on top of the theme ("" = the theme's own). */
    val accents = listOf(
        "" to "The theme's own", "sky" to "Sky blue", "blue" to "Blue", "red" to "Red", "pink" to "Pink", "purple" to "Purple",
        "green" to "Green", "orange" to "Orange", "gold" to "Gold", "teal" to "Teal",
    )

    fun themeOf(key: String): Theme = themes.firstOrNull { it.key == key } ?: themes[0]

    /** Older versions saved a background and a highlight colour: the nearest theme. */
    fun themeForOldBackground(background: String): String = when (background) {
        "navy" -> "sky"
        "black" -> "midnight"
        "charcoal" -> "slate"
        "plum" -> "plum"
        else -> "evening"
    }

    private fun accentColour(accent: String): Color? = when (accent) {
        "red" -> Color(0xFFE5173F)
        "pink" -> Color(0xFFEC4899)
        "purple" -> Color(0xFF8A4FFF)
        "green" -> Color(0xFF17B26A)
        "orange" -> Color(0xFFFF7A1A)
        "gold" -> Color(0xFFE0A100)
        "teal" -> Color(0xFF14B8C4)
        "blue" -> Color(0xFF1F7BFF)
        "sky" -> Color(0xFF4D9BFF)
        else -> null
    }

    fun apply(theme: String, accent: String) {
        val t = themeOf(theme)
        Background = Color(t.bg)
        BackgroundBottom = Color(t.bgBottom)
        Panel = Color(t.panel)
        PanelLight = Color(t.panelLight)
        TextSecondary = Color(t.soft)
        val a = accentColour(accent) ?: Color(t.accent)
        Accent = a
        // The quieter version of the highlight: part-way from the panel to it.
        AccentSoft = androidx.compose.ui.graphics.lerp(Panel, a, 0.42f)
    }
    val TextPrimary = Color(0xFFFFFFFF)

    /** White or near-black, whichever reads better on [background] (white washes out on a pale highlight). */
    fun wordsOn(background: Color): Color {
        val l = background.luminance() + 0.05f
        return if (1.05f / l >= l / (DarkWords.luminance() + 0.05f)) Color.White else DarkWords
    }
    private val DarkWords = Color(0xFF050608)
    val Gold = Color(0xFFFFC94A)
    val Error = Color(0xFFFF6B6B)
    val NowLine = Color(0xFFFF3B5C)
    val Catchup = Color(0xFF3DDC97)
}

/** The navy gradient used behind every screen. */
// Flat: one colour, no wash from top to bottom (the new look). The glow, if on, is the only gradient.
fun Modifier.skyBackground(): Modifier = this.background(TunerColors.Background).then(
    if (!TunerColors.glow) Modifier else {
        val c = TunerColors.Accent
        Modifier.drawBehind {
            drawRect(
                Brush.radialGradient(
                    listOf(c.copy(alpha = 0.20f), c.copy(alpha = 0.06f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.5f, 0f),
                    radius = size.width * 0.65f,
                )
            )
        }
    }
)

/**
 * How lists scroll when focus moves with the remote: a short, linear animation (instead of the
 * default slow ease) and a margin so the next items are always visible. Holding ▲▼ stays smooth.
 */
@kotlin.OptIn(ExperimentalFoundationApi::class)
private val TvScrolling = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(durationMillis = 110, easing = LinearEasing)

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = tvScrollDistance(offset, size, containerSize)
}

/**
 * How far to scroll for an item at [offset]. One too tall (or wide) to fit lines up at its start and
 * stays there: showing its end cut off its start, and showing its start cut off its end, for ever.
 */
internal fun tvScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
    val distance = if (size >= containerSize) offset else {
        val margin = (containerSize * 0.18f).coerceAtMost((containerSize - size) / 2f)
        val trailing = offset + size
        when {
            offset >= margin && trailing <= containerSize - margin -> 0f
            offset < margin -> offset - margin
            else -> trailing - (containerSize - margin)
        }
    }
    // Less than a pixel is there already.
    return if (kotlin.math.abs(distance) < 1f) 0f else distance
}

/** Flicker's typeface (Manrope, SIL Open Font Licence – docs/licences). */
val FlickerFont = androidx.compose.ui.text.font.FontFamily(
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_400, FontWeight.Normal),
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_500, FontWeight.Medium),
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_600, FontWeight.SemiBold),
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_700, FontWeight.Bold),
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_800, FontWeight.ExtraBold),
    androidx.compose.ui.text.font.Font(com.titanejstudios.tuner.R.font.manrope_800, FontWeight.Black),
)

/** Material's text styles, all in Flicker's typeface. */
fun flickerTypography(): androidx.compose.material3.Typography {
    val t = androidx.compose.material3.Typography()
    fun f(s: androidx.compose.ui.text.TextStyle) = s.copy(fontFamily = FlickerFont)
    return t.copy(
        displayLarge = f(t.displayLarge), displayMedium = f(t.displayMedium), displaySmall = f(t.displaySmall),
        headlineLarge = f(t.headlineLarge), headlineMedium = f(t.headlineMedium), headlineSmall = f(t.headlineSmall),
        titleLarge = f(t.titleLarge), titleMedium = f(t.titleMedium), titleSmall = f(t.titleSmall),
        bodyLarge = f(t.bodyLarge), bodyMedium = f(t.bodyMedium), bodySmall = f(t.bodySmall),
        labelLarge = f(t.labelLarge), labelMedium = f(t.labelMedium), labelSmall = f(t.labelSmall),
    )
}

/** A label that may start with an emoji: shown as a line icon (or nothing) and the words. */
@Composable
fun GlyphLabel(
    label: String,
    color: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val (icon, words) = remember(label) { Glyphs.split(label) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            androidx.compose.material3.Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size((fontSize.value * 1.15f).dp))
            if (words.isNotEmpty()) Spacer(Modifier.width((fontSize.value * 0.45f).dp))
        }
        if (words.isNotEmpty()) Text(words, color = color, fontSize = fontSize, fontWeight = fontWeight, maxLines = maxLines, overflow = overflow)
    }
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun TunerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        typography = flickerTypography(),
        colorScheme = darkColorScheme(
            primary = TunerColors.Accent,
            background = TunerColors.Background,
            surface = TunerColors.Panel,
            onBackground = TunerColors.TextPrimary,
            onSurface = TunerColors.TextPrimary,
        ),
    ) {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides TvScrolling,
            // Material's default text style has a fixed 24sp line height, so big text that wraps onto a
            // second line overlapped the first. Let the line height follow the font size instead.
            LocalTextStyle provides LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified, fontFamily = FlickerFont),
            content = content,
        )
    }
}

// ---------- Time helpers ----------

private val hourMinute = SimpleDateFormat("HH:mm", Locale.getDefault())
private val dayFormat = SimpleDateFormat("EEE d MMM", Locale.getDefault())

fun hhmm(t: Long): String = hourMinute.format(Date(t))
fun dayLabel(t: Long): String = dayFormat.format(Date(t))

fun progressOf(p: Programme, now: Long): Float =
    ((now - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1L)).coerceIn(0f, 1f)

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// ---------- Remote-friendly click handling ----------

/**
 * Focusable + OK/Enter on the remote (fires on key-up so the release doesn't leak into the next
 * screen) + hold OK for a long-click.
 */
fun Modifier.tvClickable(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier = composed {
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    var downSeen by remember { mutableStateOf(false) }
    var longFired by remember { mutableStateOf(false) }
    this
        .onPreviewKeyEvent { e ->
            val isSelect = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
            if (!isSelect) return@onPreviewKeyEvent false
            when (e.type) {
                KeyEventType.KeyDown -> {
                    val repeat = e.nativeKeyEvent.repeatCount
                    if (repeat == 0) {
                        downSeen = true
                        longFired = false
                    } else if (repeat == 1 && downSeen && !longFired) {
                        val lc = longClick
                        if (lc != null) {
                            longFired = true
                            lc()
                        }
                    }
                    true
                }
                KeyEventType.KeyUp -> {
                    if (downSeen && !longFired) click()
                    downSeen = false
                    longFired = false
                    true
                }
                else -> false
            }
        }
        .focusable()
        // Phones and tablets: tap = OK, press and hold = hold OK.
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { click() },
                onLongPress = { longClick?.invoke() ?: click() },
            )
        }
}

/** A focusable tile that turns accent-blue when focused. */
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    selected: Boolean = false,
    baseColor: Color = Color.Transparent,
    shape: Shape = RoundedCornerShape(8.dp),
    zoom: Boolean = false,
    /** Names this item so Back can put the highlight back on it (see PlaceMemory). */
    memoryKey: String? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val place = if (memoryKey != null) LocalPlaceMemory.current else null
    val restore = remember { FocusRequester() }
    if (place != null && memoryKey != null && place.shouldRestore(memoryKey)) {
        LaunchedEffect(memoryKey) {
            // After the screen's own "highlight the first item".
            kotlinx.coroutines.delay(220)
            if (place.shouldRestore(memoryKey)) {
                place.restored()
                runCatching { restore.requestFocus() }
            }
        }
    }
    val target = when {
        focused -> TunerColors.Accent
        selected -> TunerColors.AccentSoft
        else -> baseColor
    }
    // The highlight glides on and off rather than jumping (instant in lite mode).
    val bg = if (com.titanejstudios.tuner.data.Lite.on) target
    else androidx.compose.animation.animateColorAsState(target, tween(110), label = "focus").value
    val scale = if (zoom) animateFloatAsState(if (focused) 1.07f else 1f, tween(120), label = "zoom").value else 1f
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(if (place != null) Modifier.focusRequester(restore) else Modifier)
            .onFocusChanged {
                val f = it.isFocused
                if (f && !focused) onFocused?.invoke()
                if (f && memoryKey != null) place?.note(memoryKey)
                focused = f
            }
            .tvClickable(onClick, onLongClick)
            .clip(shape)
            .background(bg)
            // A white outline on whatever's highlighted, so it shows even when a picture covers the whole tile.
            .then(if (focused) Modifier.border(3.dp, Color.White, shape) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        content(focused)
    }
}

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    compact: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    /** Dark words when the highlight's a pale colour (the show page). */
    readable: Boolean = false,
) {
    FocusSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.height(if (compact) 42.dp else 48.dp),
        selected = selected,
        memoryKey = "pill|$text",
        // Frosted, so the picture behind shows through.
        baseColor = Color(0x24FFFFFF),
        shape = RoundedCornerShape(24.dp),
    ) { focused ->
        GlyphLabel(
            text,
            modifier = Modifier.padding(horizontal = if (compact) 15.dp else 22.dp),
            color = when {
                readable && focused -> TunerColors.wordsOn(TunerColors.Accent)
                readable && selected -> TunerColors.wordsOn(TunerColors.AccentSoft)
                focused || selected -> Color.White
                else -> TunerColors.TextSecondary
            },
            fontSize = if (compact) 15.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ---------- Genres ----------

/** Colour for a programme's XMLTV category (null = no colour). */
fun genreColor(category: String?): Color? {
    val c = category?.lowercase() ?: return null
    return when {
        "sport" in c || "football" in c || "soccer" in c -> Color(0xFF22C55E)
        "film" in c || "movie" in c || "cinema" in c -> Color(0xFFA855F7)
        "news" in c || "weather" in c -> Color(0xFF60A5FA)
        "child" in c || "kid" in c || "animation" in c || "cartoon" in c -> Color(0xFFFACC15)
        "doc" in c || "factual" in c || "nature" in c || "history" in c || "science" in c -> Color(0xFF14B8A6)
        "music" in c -> Color(0xFFEC4899)
        "comedy" in c || "entertainment" in c || "game show" in c || "reality" in c -> Color(0xFFFB923C)
        "drama" in c || "series" in c || "soap" in c || "crime" in c -> Color(0xFFF87171)
        else -> null
    }
}

val genreLegend = listOf(
    "Sport" to Color(0xFF22C55E),
    "Film" to Color(0xFFA855F7),
    "News" to Color(0xFF60A5FA),
    "Kids" to Color(0xFFFACC15),
    "Factual" to Color(0xFF14B8A6),
    "Entertainment" to Color(0xFFFB923C),
    "Drama" to Color(0xFFF87171),
)

@Composable
fun GenreChip(category: String?) {
    val color = genreColor(category) ?: return
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.25f))
            .padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(category ?: "", color = color, fontSize = 13.sp, maxLines = 1)
    }
}

/** Shown when a kids profile has used up today's TV time. */
@Composable
fun TimesUpDialog(vm: TunerViewModel) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss = { vm.dismissTimesUp() }) {
        Column(
            Modifier
                .fillMaxWidth(0.94f).widthIn(max = 620.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TunerColors.Panel)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val bedtime = vm.isBedtimeNow()
            Text(if (bedtime) "🌙" else "⏰", fontSize = 48.sp)
            Text(
                if (bedtime) "It's bedtime, ${vm.activeProfile.name}! Night night." else "That's all the TV for today, ${vm.activeProfile.name}!",
                color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (bedtime) "TV is back at 6am. A grown-up can allow a bit longer with the PIN." else "A grown-up can add more time with the PIN.",
                color = TunerColors.TextSecondary, fontSize = 17.sp,
            )
            // Chores: earn more time (not at bedtime).
            val kid = vm.activeProfile
            @Suppress("UNUSED_VARIABLE") val v = vm.choresVersion
            val chores = if (bedtime) emptyList() else vm.choresFor(kid)
            if (chores.isNotEmpty()) {
                val done = vm.choresDoneToday(kid)
                val left = chores.filter { it.name !in done }
                Spacer(Modifier.height(16.dp))
                Text(if (left.isEmpty()) "⭐ All your chores are done today – brilliant!" else "⭐ Earn more TV – done one of these?", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(left.size) { i -> val c = left[i]; PillButton("${c.name} +${c.minutes}", { vm.askChore(c) }, compact = true) }
                }
            }
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("OK", { vm.dismissTimesUp() }, Modifier.focusRequester(first))
                PillButton("+30 minutes (PIN)", { vm.grantExtraTime(30) })
                if (vm.link.linked) PillButton("📱 Ask a grown-up", { vm.askForMoreTime() })
                PillButton("Switch profile", {
                    vm.dismissTimesUp()
                    vm.navigate(Screen.ProfilePicker)
                })
            }
        }
    }
}

@Composable
fun ChannelLogo(url: String?, name: String, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x1FFFFFFF)),
        contentAlignment = Alignment.Center,
    ) {
        // A broken logo link falls back to the channel's initials instead of an empty box.
        var failed by remember(url) { mutableStateOf(false) }
        if (url.isNullOrBlank() || failed) {
            Text(
                name.filter { it.isLetterOrDigit() }.take(3).uppercase(),
                color = TunerColors.TextSecondary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        } else {
            val context = LocalContext.current
            // Decode logos at the small size they're shown at – provider logos can be huge PNGs.
            val request = remember(url) {
                ImageRequest.Builder(context).data(url).size(160, 100).crossfade(false).build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize().padding(4.dp),
            )
        }
    }
}

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, color: Color = TunerColors.Accent) {
    Box(
        modifier
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0x33FFFFFF)),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(color),
        )
    }
}

@Composable
fun CenterMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = TunerColors.TextSecondary, fontSize = 20.sp, textAlign = TextAlign.Center)
    }
}

// ---------- Focus restore after a dialog closes ----------

/** Remembers which list item opened a dialog so focus can go back to it afterwards. */
@Stable
class FocusRestorer {
    val requester = FocusRequester()
    var key by mutableStateOf<String?>(null)
    fun mod(itemKey: String): Modifier = if (itemKey == key) Modifier.focusRequester(requester) else Modifier
    fun restore() {
        runCatching { requester.requestFocus() }
    }
}

@Composable
fun rememberFocusRestorer(): FocusRestorer = remember { FocusRestorer() }

/** Puts focus back on the remembered item whenever [dialogOpen] goes from true to false. */
@Composable
fun RestoreFocusWhenClosed(dialogOpen: Boolean, restorer: FocusRestorer) {
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(dialogOpen) {
        if (wasOpen && !dialogOpen) {
            delay(40)
            restorer.restore()
        }
        wasOpen = dialogOpen
    }
}

// ---------- Dialogs ----------

/** Keeps D-pad focus inside this container (used by dialogs and overlays). */
@kotlin.OptIn(ExperimentalComposeUiApi::class)
fun Modifier.trapFocus(): Modifier = this
    .focusProperties { exit = { FocusRequester.Cancel } }
    .focusGroup()

/** The dialogs open now, oldest first (the last is on top). */
private val openLayers = androidx.compose.runtime.mutableStateListOf<Any>()

/** Dims the screen, keeps D-pad focus inside, and closes on BACK. */
@Composable
fun ModalLayer(onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    val me = remember { Any() }
    androidx.compose.runtime.DisposableEffect(me) {
        openLayers.add(me)
        onDispose { openLayers.remove(me) }
    }
    // The top dialog takes the highlight back if the screen behind grabs it (Home finishing loading
    // as the VPN question opened left the remote moving the menu underneath).
    var inside by remember { androidx.compose.runtime.mutableStateOf(false) }
    val claim = remember { FocusRequester() }
    val onTop = openLayers.lastOrNull() === me
    LaunchedEffect(inside, onTop) {
        if (inside || !onTop) return@LaunchedEffect
        delay(300)
        if (!inside && openLayers.lastOrNull() === me) runCatching { claim.requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            // BACK closes the dialog straight from the remote's key press as well, so it still works
            // when something else (like the player underneath) would otherwise get the back press.
            .onPreviewKeyEvent { e ->
                if (e.nativeKeyEvent.keyCode != android.view.KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyUp) onDismiss()
                true
            }
            .background(Color(0xB3000000))
            .onFocusChanged { inside = it.hasFocus }
            .focusRequester(claim)
            .trapFocus(),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

class MenuItem(val label: String, val detail: String? = null, val onClick: () -> Unit)

@Composable
fun MenuDialog(
    title: String,
    items: List<MenuItem>,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    /** False where [onDismiss] means "no" (Back): picking something only does what was picked. */
    closeOnPick: Boolean = true,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss) {
        Column(
            Modifier
                .fillMaxWidth(0.94f).widthIn(max = 560.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TunerColors.Panel)
                .padding(24.dp)
        ) {
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, fontSize = 15.sp, color = TunerColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(16.dp))
            val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(items) { i, item ->
                    FocusSurface(
                        onClick = {
                            if (closeOnPick) onDismiss()
                            item.onClick()
                        },
                        baseColor = TunerColors.PanelLight,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    ) { focused ->
                        val detail = item.detail
                        // On a phone a long note beside the name squeezed the name off the button: put it underneath.
                        if (detail != null && (narrow || detail.length > 24)) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                                GlyphLabel(item.label, color = Color.White, fontSize = 18.sp)
                                Text(detail, color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 14.sp)
                            }
                        } else {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                GlyphLabel(item.label, color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f))
                                detail?.let { Text(it, color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 15.sp, maxLines = 1) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 4-digit PIN pad. Works with the on-screen keys or the remote's number buttons. */
@Composable
fun PinDialog(prompt: PinPrompt, onCancel: () -> Unit) {
    var digits by remember(prompt) { mutableStateOf("") }
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(prompt) {
        delay(40)
        runCatching { firstKey.requestFocus() }
    }
    fun press(d: String) {
        if (digits.length >= 4) return
        digits += d
        if (digits.length == 4) {
            val entered = digits
            digits = ""
            prompt.onEntered(entered)
        }
    }
    ModalLayer(onCancel) {
        Column(
            Modifier
                .fillMaxWidth(0.94f).widthIn(max = 420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TunerColors.Panel)
                .onPreviewKeyEvent { e ->
                    val code = e.nativeKeyEvent.keyCode
                    if (code in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9) {
                        if (e.type == KeyEventType.KeyDown) press((code - android.view.KeyEvent.KEYCODE_0).toString())
                        true
                    } else false
                }
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(prompt.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(4) { i ->
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (i < digits.length) TunerColors.Accent else Color(0x33FFFFFF))
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("✕", "0", "⌫"))
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                    row.forEach { label ->
                        FocusSurface(
                            onClick = {
                                when (label) {
                                    "✕" -> onCancel()
                                    "⌫" -> digits = digits.dropLast(1)
                                    else -> press(label)
                                }
                            },
                            baseColor = TunerColors.PanelLight,
                            modifier = Modifier
                                .size(width = 96.dp, height = 60.dp)
                                .then(if (label == "1") Modifier.focusRequester(firstKey) else Modifier),
                        ) {
                            Text(
                                label,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                fontSize = 24.sp,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "Starting now" pop-up for a reminder; switches automatically after a countdown. */
@Composable
fun ReminderPopup(reminder: Reminder, onWatch: () -> Unit, onDismiss: () -> Unit) {
    var seconds by remember(reminder) { mutableIntStateOf(15) }
    val watchFocus = remember { FocusRequester() }
    LaunchedEffect(reminder) {
        delay(40)
        runCatching { watchFocus.requestFocus() }
        while (seconds > 0) {
            delay(1_000)
            seconds--
        }
        onWatch()
    }
    ModalLayer(onDismiss) {
        Column(
            Modifier
                .fillMaxWidth(0.94f).widthIn(max = 600.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TunerColors.Panel)
                .padding(28.dp)
        ) {
            Text("⏰  Starting now", color = TunerColors.Gold, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(reminder.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${hhmm(reminder.start)} on ${reminder.channelName}", color = TunerColors.TextSecondary, fontSize = 18.sp)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("Watch now ($seconds)", onWatch, Modifier.focusRequester(watchFocus))
                PillButton("Dismiss", onDismiss)
            }
        }
    }
}

@Composable
fun NoticeToast(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(bottom = 40.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xEE1F2630))
            .padding(horizontal = 26.dp, vertical = 14.dp)
    ) {
        GlyphLabel(text, color = Color.White, fontSize = 17.sp, maxLines = 4)
    }
}

// ---------- Video ----------

/** A PlayerView showing the shared player. Several can exist; the newest one gets the picture. */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    exo: Player,
    modifier: Modifier = Modifier,
    showSubtitles: Boolean = true,
    /** AspectRatioFrameLayout.RESIZE_MODE_FIT (normal), _ZOOM (fill, crop edges) or _FILL (stretch). */
    resizeMode: Int = 0,
    /** Keep the last picture on screen while the next channel loads, instead of going black. */
    keepLastFrame: Boolean = false,
) {
    val subSize = SubtitleLook.scale
    val subBox = SubtitleLook.background
    val subLight = SubtitleLook.light
    // (Read here so a change redraws the subtitles.)
    val subExtras = listOf(SubtitleLook.yellow, SubtitleLook.bold, SubtitleLook.raised || SubtitleLook.lift)
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                player = exo
                keepScreenOn = true
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setKeepContentOnPlayerReset(keepLastFrame)
                if (!showSubtitles) subtitleView?.visibility = View.GONE
            }
        },
        // The shared player can change (fast channel switching swaps in the standby player).
        update = { view ->
            if (view.player !== exo) view.player = exo
            if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
            view.setKeepContentOnPlayerReset(keepLastFrame)
            if (showSubtitles) SubtitleLook.applyTo(view, subSize, subBox, subLight, subExtras[0], subExtras[1], subExtras[2])
        },
        onRelease = { view -> view.player = null },
        modifier = modifier,
    )
}

/** Subtitle style after (box, light): outline → dark box → light box → outline. */
internal fun nextSubtitleStyle(box: Boolean, light: Boolean): Pair<Boolean, Boolean> = when {
    !box -> true to false
    !light -> true to true
    else -> false to false
}

/** Subtitle size and background chosen in Settings (read by every video surface). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object SubtitleLook {
    var scale by mutableStateOf(1f)
    var background by mutableStateOf(false)
    /** With [background]: a pale box and dark text. */
    var light by mutableStateOf(false)
    /** Yellow text (not with the light box). */
    var yellow by mutableStateOf(false)
    var bold by mutableStateOf(false)
    /** Always higher up the picture. */
    var raised by mutableStateOf(false)
    /** Lifted while the player's bar is showing, so it doesn't cover them. */
    var lift by mutableStateOf(false)

    fun applyTo(
        view: PlayerView,
        scale: Float,
        box: Boolean,
        light: Boolean = false,
        yellow: Boolean = false,
        bold: Boolean = false,
        high: Boolean = false,
    ) {
        val pale = box && light
        val sv = view.subtitleView ?: return
        sv.setBottomPaddingFraction(if (high) 0.26f else androidx.media3.ui.SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        sv.setApplyEmbeddedFontSizes(false)
        // The file's own colours would undo a box or yellow text.
        sv.setApplyEmbeddedStyles(!box && !yellow)
        sv.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        sv.setStyle(
            androidx.media3.ui.CaptionStyleCompat(
                when {
                    pale -> 0xFF111111.toInt()
                    yellow -> 0xFFFFE14D.toInt()
                    else -> android.graphics.Color.WHITE
                },
                when {
                    pale -> 0xE6F0F0F0.toInt()
                    box -> 0xCC000000.toInt()
                    else -> android.graphics.Color.TRANSPARENT
                },
                android.graphics.Color.TRANSPARENT,
                if (box) androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE else androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                android.graphics.Color.BLACK,
                if (bold) android.graphics.Typeface.DEFAULT_BOLD else null,
            )
        )
    }
}

/** Small live preview (Channels and Guide screens). OK goes back to full screen. */
@Composable
fun MiniPreview(vm: TunerViewModel, modifier: Modifier = Modifier, focusable: Boolean = true) {
    if (vm.mode == null) return
    // Just the picture (What's On: the remote shouldn't stop on it on the way up to the buttons).
    if (!focusable) {
        Box(modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
            VideoSurface(vm.playback.player, Modifier.fillMaxSize(), showSubtitles = false)
        }
        return
    }
    FocusSurface(
        onClick = { vm.navigate(Screen.Player) },
        baseColor = Color.Black,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) { focused ->
        VideoSurface(
            vm.playback.player,
            Modifier.fillMaxSize().padding(if (focused) 4.dp else 0.dp),
            showSubtitles = false,
        )
    }
}


// ---------- Sky-style top menu ----------

/** The menu bar along the top of the main screens. */
@Composable
fun TopNav(vm: TunerViewModel, current: Screen, modifier: Modifier = Modifier) {
    // Phones get a menu bar along the bottom instead (MainActivity).
    if (vm.isPhone) return
    val items = buildList {
        add("Home" to Screen.Home)
        add("TV Guide" to Screen.Channels)
        // Films & TV third, straight after the guide.
        if (vm.hasVod) add("Films & TV" to Screen.Movies)
        else if (vm.plexLinked && (!vm.activeProfile.kids || vm.kidsHavePlex)) add("Plex" to Screen.PlexLibrary)
        else if (vm.media.linked && !vm.activeProfile.kids) add(vm.media.label to Screen.MediaLibrary)
        // Kids: Silo too, once a library's ticked for them.
        if (vm.activeProfile.kids && vm.serversShown.isNotEmpty()) add("Silo" to Screen.MediaLibrary)
        add("What's On" to Screen.WhatsOn)
        if (vm.hasCatchupChannels) add("Catch-up" to Screen.Catchup)
        add("Sports" to Screen.Sports)
        if (!vm.activeProfile.kids) add("Recordings" to Screen.Recordings)
        if (!vm.activeProfile.kids) add("Apps" to Screen.Apps)
        add("Search" to Screen.Search)
        add("Settings" to Screen.Settings)
    }
    Row(modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        // The menu scrolls sideways if it doesn't fit, so the profile and clock always stay in view.
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        items.forEach { (label, target) ->
            val selected = target == current
            FocusSurface(
                onClick = {
                    when {
                        target == Screen.Home -> vm.goHome()
                        selected -> Unit
                        target == Screen.WhatsOn -> vm.openWhatsOn(vm.whatsOnGenre)
                        target == Screen.PlexLibrary -> vm.openPlexLibrary()
                        target == Screen.MediaLibrary -> vm.serversShown.firstOrNull()?.let { vm.openMediaLibrary(it) }
                        else -> vm.navigate(target)
                    }
                },
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.height(44.dp).padding(end = 2.dp),
            ) { focused ->
                Column(Modifier.padding(horizontal = 11.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        label,
                        color = if (focused || selected) Color.White else TunerColors.TextSecondary,
                        fontSize = 16.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (selected && !focused) {
                        Box(Modifier.padding(top = 3.dp).width(22.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(TunerColors.Accent))
                    }
                }
            }
        }
        }
        Spacer(Modifier.width(12.dp))
        if (vm.profiles.size > 1 || vm.activeProfile.kids) {
            FocusSurface(
                onClick = { vm.navigate(Screen.ProfilePicker) },
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.height(44.dp),
            ) { focused ->
                Row(Modifier.padding(start = 4.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatar(vm.activeProfile, 34.dp, vm.profiles.indexOfFirst { it.id == vm.activeProfile.id })
                    Spacer(Modifier.width(8.dp))
                    Text(
                        vm.activeProfile.name,
                        color = if (focused) Color.White else TunerColors.TextSecondary,
                        fontSize = 16.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
        }
        if (vm.vpn.connected) {
            GlyphLabel("🔒", color = TunerColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.padding(end = 10.dp))
        }
        Text(hhmm(vm.now), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

/** A 16:9 tile for a channel: logo, what's on and a progress bar. */
@Composable
fun ChannelTile(
    vm: TunerViewModel,
    channel: Channel,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
) {
    val (current, _) = vm.nowNext(channel.id, vm.now)
    FocusSurface(
        memoryKey = "ch|${channel.id}",
        onClick = onClick,
        onFocused = onFocused,
        baseColor = TunerColors.Panel,
        shape = RoundedCornerShape(12.dp),
        zoom = true,
        modifier = modifier.size(width = 232.dp, height = 132.dp),
    ) { focused ->
        val picture = current?.image
        if (picture != null) {
            // Programme picture from the guide, with the channel logo small in the corner.
            AsyncImage(model = picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Transparent, if (focused) Color(0x66000000) else Color(0xCC050816)))
            )
        )
        if (picture != null) {
            ChannelLogo(
                channel.logo,
                channel.name,
                Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color(0x99050816), RoundedCornerShape(6.dp)).padding(3.dp).size(width = 56.dp, height = 32.dp),
            )
        } else {
            ChannelLogo(channel.logo, channel.name, Modifier.align(Alignment.TopCenter).padding(top = 14.dp).size(width = 110.dp, height = 60.dp))
        }
        if (badge != null) {
            Text(
                badge,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                color = TunerColors.NowLine,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                current?.title ?: channel.name,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (current != null) {
                ProgressBar(progressOf(current, vm.now), Modifier.padding(top = 4.dp).fillMaxWidth(), color = if (focused) Color.White else TunerColors.Accent)
            } else {
                Text(channel.name, color = TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

/**
 * Text that slowly scrolls itself up when it's too long for its space, so you can read all of it
 * without pressing anything: waits a few seconds, scrolls to the end, pauses, then starts again.
 */
@Composable
fun AutoScrollText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFFD5DCF2),
    fontSize: androidx.compose.ui.unit.TextUnit = 15.sp,
) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    LaunchedEffect(text) {
        scroll.scrollTo(0)
        delay(3_000)
        while (true) {
            val max = scroll.maxValue
            if (max <= 0) {
                delay(1_000)
                continue
            }
            // About a line every two seconds – comfortable reading speed from the sofa.
            val duration = (max * 55).coerceIn(2_000, 60_000)
            scroll.animateScrollTo(max, androidx.compose.animation.core.tween(durationMillis = duration, easing = LinearEasing))
            delay(4_000)
            scroll.animateScrollTo(0, androidx.compose.animation.core.tween(durationMillis = 700))
            delay(3_000)
        }
    }
    Box(modifier.clipToBounds().verticalScroll(scroll, enabled = false)) {
        Text(text, color = color, fontSize = fontSize)
    }
}


// ---------- Profile pictures ----------

val AvatarColours = listOf(
    Color(0xFF1F7BFF), Color(0xFFE0567A), Color(0xFFFFB648), Color(0xFF2FBF71),
    Color(0xFF8A4FFF), Color(0xFF14B8C4), Color(0xFFFF7A1A), Color(0xFF64748B),
)
val AvatarIcons = listOf("", "🦊", "🐼", "🦁", "🐸", "🐶", "🐱", "🚀", "⚽", "🎸", "🌈", "🎮", "🧸", "🐵", "👸")

/** A profile's round picture: its colour, with its icon or first letter. */
@Composable
fun ProfileAvatar(p: com.titanejstudios.tuner.data.Profile, size: androidx.compose.ui.unit.Dp, index: Int = 0) {
    val colour = AvatarColours[(if (p.colour >= 0) p.colour else if (p.kids) 2 else index.coerceAtLeast(0)) % AvatarColours.size]
    // A photo chosen from a phone, when there is one.
    val version = ProfilePhotos.version
    val photo = remember(p.id, version) { ProfilePhotos.file(p.id)?.takeIf { it.exists() } }
    if (photo != null) {
        AsyncImage(
            model = photo, contentDescription = p.name, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(colour),
        )
        return
    }
    Box(Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(colour), contentAlignment = Alignment.Center) {
        Text(
            p.icon.ifEmpty { if (p.kids) "🧸" else p.name.take(1).uppercase() },
            color = Color.White,
            fontSize = (size.value * 0.42f).sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}


// ---------- Colours from the picture ----------

/**
 * A dark background colour taken from a picture (its average hue, kept dark so text stays
 * readable), or null if the picture can't be read.
 */
suspend fun pictureTint(context: android.content.Context, url: String): Color? {
    val request = coil.request.ImageRequest.Builder(context).data(url).size(40).allowHardware(false).build()
    val result = coil.Coil.imageLoader(context).execute(request) as? coil.request.SuccessResult ?: return null
    val bmp = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        var x = 0.0
        var y = 0.0
        var sat = 0.0
        var n = 0
        val hsv = FloatArray(3)
        val step = maxOf(1, bmp.width * bmp.height / 900)
        var i = 0
        while (i < bmp.width * bmp.height) {
            val px = bmp.getPixel(i % bmp.width, i / bmp.width)
            android.graphics.Color.colorToHSV(px, hsv)
            // Colourful, mid-bright pixels say most about the picture's mood.
            val w = hsv[1] * (1f - kotlin.math.abs(hsv[2] - 0.6f))
            val a = Math.toRadians(hsv[0].toDouble())
            x += kotlin.math.cos(a) * w
            y += kotlin.math.sin(a) * w
            sat += hsv[1] * w
            n++
            i += step
        }
        val weight = kotlin.math.sqrt(x * x + y * y)
        if (n == 0 || weight < 0.5) return@withContext null
        val hue = ((Math.toDegrees(kotlin.math.atan2(y, x)) + 360) % 360).toFloat()
        val s = (sat / maxOf(weight, 1e-6)).toFloat().coerceIn(0.35f, 0.75f)
        Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, s, 0.24f)))
    }
}

/**
 * The background colour for a screen whose highlighted item has [image]: the theme's colour,
 * gently tinted towards the picture's colours when "Colours follow the picture" is on.
 */
@Composable
fun rememberPictureTint(image: String?, enabled: Boolean): Color {
    val context = androidx.compose.ui.platform.LocalContext.current
    var tint by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(image, enabled) {
        // Lite mode: no extra picture decoding just for the background colour.
        if (!enabled || image == null || com.titanejstudios.tuner.data.Lite.on) {
            tint = null
            return@LaunchedEffect
        }
        delay(250)
        tint = runCatching { pictureTint(context, image) }.getOrNull()
    }
    val target = tint?.let { androidx.compose.ui.graphics.lerp(TunerColors.Background, it, 0.55f) } ?: TunerColors.Background
    return androidx.compose.animation.animateColorAsState(target, androidx.compose.animation.core.tween(700), label = "tint").value
}

/** The highlighted film or show above a poster grid: its whole poster, title and details. */
@Composable
fun FocusStrip(title: String?, details: String?, image: String?, hint: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(96.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 64.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF))) {
            if (image != null) coil.compose.AsyncImage(model = image, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title ?: "", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            details?.let { Text(it, color = Color(0xFFD4DDF5), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            // Remote-control hints ("OK to watch · hold OK for more") are left off: the new look keeps it to the facts.
            if (hint.isNotBlank() && !hint.contains("OK")) Text(hint, color = Color(0xFF8FA3D4), fontSize = 13.sp, maxLines = 1)
        }
    }
}


/** On a grown-up's device: a child is asking for more TV. */
@Composable
fun TimeRequestDialog(vm: TunerViewModel, r: TunerViewModel.TimeRequest) = TimeRequestBox(r, needsPin = vm.pin != null) { vm.answerTimeRequest(it) }

/** A small card with a spinner: "Finding Ipswich v Aston Villa on your channels…". */
@Composable
fun WorkingCard(text: String, onDismiss: () -> Unit) {
    ModalLayer(onDismiss = onDismiss) {
        Row(
            Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(horizontal = 32.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), color = TunerColors.Accent, strokeWidth = 3.dp)
            Spacer(Modifier.width(18.dp))
            Text(text, color = Color.White, fontSize = 20.sp)
        }
    }
}

