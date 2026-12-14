package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.moreLikeThis
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.features.LinkFeature
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * The phone's volume buttons while the remote is open: they change the TV's volume instead
 * (MainActivity hands them here).
 */
object PhoneVolume {
    @Volatile var target: ((Int) -> Unit)? = null
}

/** Phones: a remote control for a linked TV running Flicker – buttons, and its channels with what's on. */
@Composable
fun RemoteScreen(vm: TunerViewModel) {
    val link = vm.link
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Opened from the phone's "On the TV" card: that TV, on its "About" tab.
    val openAbout = remember { vm.remoteOpenAbout.also { vm.remoteOpenAbout = null } }
    var tvId by remember { mutableStateOf(openAbout) }
    val tv: LinkFeature.Peer? = link.tvs.firstOrNull { it.id == tvId } ?: link.tvs.firstOrNull()
    var tab by remember { mutableStateOf(if (openAbout != null) "about" else "buttons") }
    var state by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var stateAt by remember { mutableLongStateOf(0L) }
    var channels by remember { mutableStateOf<List<org.json.JSONObject>?>(null) }
    var filter by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    var typeOnTv by remember { mutableStateOf(false) }
    val prefs = remember { ctx.getSharedPreferences("remote_ui", Context.MODE_PRIVATE) }
    var swipe by remember { mutableStateOf(prefs.getBoolean("swipe", false)) }

    LaunchedEffect(Unit) { if (link.linked && link.tvs.isEmpty()) link.search() }
    // What the TV is showing, every few seconds.
    LaunchedEffect(tv?.id) {
        val t = tv ?: return@LaunchedEffect
        while (true) {
            link.remoteState(t)?.let {
                state = it
                stateAt = System.currentTimeMillis()
            }
            delay(3_000)
        }
    }
    // The TV's channels: for the Channels tab, and the favourites strip under the buttons.
    LaunchedEffect(tv?.id) {
        val t = tv ?: return@LaunchedEffect
        if (channels == null) {
            val arr = link.remoteChannels(t)
            channels = arr?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
        }
    }
    fun press(code: Int) {
        tv?.let { link.remoteKey(it, code) }
        // A press makes the "now playing" card catch up sooner.
        stateAt = 0L
    }
    // The phone's own volume buttons work the TV's volume while this is open.
    DisposableEffect(tv?.id) {
        PhoneVolume.target = if (tv != null) { code -> press(code) } else null
        onDispose { PhoneVolume.target = null }
    }
    fun sendText(text: String, voice: Boolean) {
        val t = tv ?: return
        scope.launch {
            if (!link.remoteText(t, text, voice)) vm.showNotice("${t.name} didn't take it – update Flicker on the TV to type and talk from here")
            else if (!voice) {
                // Like pressing Enter after typing: searches, or finishes the box on the TV.
                delay(400)
                link.remoteKey(t, KeyEvent.KEYCODE_ENTER)
            }
        }
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { sendText(it, voice = true) }
    }
    fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a channel, or what you'd like to watch")
        try {
            voice.launch(intent)
        } catch (e: ActivityNotFoundException) {
            vm.showNotice("This phone has no voice typing")
        }
    }

    Column(Modifier.fillMaxSize().skyBackground().padding(screenPadding(64.dp, 20.dp))) {
        Text("📺 TV remote", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
        when {
            !link.linked -> {
                Text("Link this phone with your TV first: Settings › Linked devices.", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(vertical = 10.dp))
                return@Column
            }
            tv == null -> {
                Text(
                    if (link.searching) "Looking for your TV…" else "No TV found. Open Flicker on the TV (it can be in the background) and look again.",
                    color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(vertical = 10.dp),
                )
                PillButton("↻ Look again", { link.search() }, compact = true)
                return@Column
            }
        }
        val t = tv ?: return@Column
        // Which TV (when there's more than one).
        if (link.tvs.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                items(link.tvs.size, key = { link.tvs[it].id }) { i ->
                    val p = link.tvs[i]
                    PillButton(p.name, { tvId = p.id; channels = null; state = null }, compact = true, selected = p.id == t.id)
                }
            }
        } else Text(t.name, color = TunerColors.TextSecondary, fontSize = 14.sp)

        NowPlayingCard(state, stateAt, onInfo = { tab = if (tab == "about") "buttons" else "about" }, infoOpen = tab == "about")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            PillButton("Remote", { tab = "buttons" }, compact = true, selected = tab == "buttons")
            PillButton("Channels", { tab = "channels" }, compact = true, selected = tab == "channels")
            // Take over what the TV is playing: it starts here and stops on the TV.
            state?.takeIf { it.optJSONObject("hand") != null }?.let { st ->
                PillButton("📱 Watch on here", { vm.watchHereFrom(t, st) }, compact = true)
            }
        }

        when (tab) {
            "about" -> AboutTvPanel(
                vm, t, state?.optString("what")?.takeIf { it.isNotBlank() }, state?.optBoolean("series", true) ?: true,
                state?.optString("desc")?.takeIf { it.isNotBlank() },
            )
            "buttons" -> Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Back, Home and Guide (and the menu) together at the top.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RemoteButton(Modifier.weight(1f), { press(KeyEvent.KEYCODE_BACK) }) { RemoteLabel("← Back") }
                    RemoteButton(Modifier.weight(1f), { press(-1) }) { RemoteLabel("⌂ Home") }
                    RemoteButton(Modifier.weight(1f), { press(KeyEvent.KEYCODE_GUIDE) }) { RemoteLabel("☰ Guide") }
                    RemoteButton(Modifier.width(56.dp), { press(KeyEvent.KEYCODE_MENU) }) { RemoteLabel("⋮") }
                }
                // Volume on the left, the pad in the middle, channels on the right – like a real remote.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Rocker("VOL", { press(KeyEvent.KEYCODE_VOLUME_UP) }, { press(KeyEvent.KEYCODE_VOLUME_DOWN) })
                    if (swipe) SwipePad(Modifier.weight(1f).padding(horizontal = 12.dp)) { press(it) }
                    else Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { DPad(220.dp) { press(it) } }
                    Rocker("CH", { press(KeyEvent.KEYCODE_CHANNEL_UP) }, { press(KeyEvent.KEYCODE_CHANNEL_DOWN) })
                }
                Text(
                    if (swipe) "Swipe to move · tap for OK · ✥ for buttons" else "✥ Use a swipe pad instead",
                    color = TunerColors.TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).pointerInput(Unit) {
                        detectTapGestures {
                            swipe = !swipe
                            prefs.edit().putBoolean("swipe", swipe).apply()
                        }
                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                )
                // Playback together.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RemoteButton(Modifier.weight(1f), { press(KeyEvent.KEYCODE_MEDIA_REWIND) }) { MediaGlyph(Glyph.Rewind) }
                    RemoteButton(Modifier.weight(1.3f), { press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }, accent = true) {
                        MediaGlyph(if (state?.optBoolean("paused") == true) Glyph.Play else Glyph.PlayPause)
                    }
                    RemoteButton(Modifier.weight(1f), { press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) }) { MediaGlyph(Glyph.FastForward) }
                }
                // Say it or type it on the phone – much quicker than the TV's keyboard.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RemoteButton(Modifier.weight(1f), { startVoice() }) { RemoteLabel("🎤 Say it") }
                    RemoteButton(Modifier.weight(1f), { typeOnTv = true }) { RemoteLabel("⌨ Type on TV") }
                }
                // Favourite channels, one tap away.
                val favs = channels.orEmpty().filter { it.optBoolean("fav") }.distinctBy { it.optString("id") }
                if (favs.isNotEmpty()) {
                    Text("Favourites", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
                    LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(favs.size, key = { favs[it].optString("id") }) { i ->
                            val c = favs[i]
                            FavouriteChip(c) { link.remotePlay(t, c.optString("id")); stateAt = 0L }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton(if (filter.isBlank()) "🔍 Find a channel" else "🔍 $filter", { typing = true }, compact = true)
                    if (filter.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        PillButton("✕", { filter = "" }, compact = true)
                    }
                }
                Spacer(Modifier.height(8.dp))
                val all = channels
                if (all == null) {
                    CenterMessage("Getting the TV's channels…")
                } else {
                    val q = filter.trim().lowercase()
                    val shown = (if (q.isEmpty()) all else all.filter {
                        it.optString("name").lowercase().contains(q) || it.optString("now").lowercase().contains(q)
                    }).distinctBy { it.optString("id") }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(shown.size, key = { shown[it].optString("id") }) { i ->
                            val c = shown[i]
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(TunerColors.Panel)
                                    .tvClickable({ link.remotePlay(t, c.optString("id")); stateAt = 0L }).padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(c.optString("n"), color = TunerColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.width(40.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.optString("name"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val now = c.optString("now").takeIf { it.isNotBlank() && it != "null" }
                                    if (now != null) Text(now, color = TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (c.optBoolean("fav")) Text("★ ", color = TunerColors.Gold, fontSize = 14.sp)
                                Text("▶", color = TunerColors.Accent, fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        }
    }
    if (typing) {
        TextInputDialog(
            title = "Find a channel or programme",
            initial = filter,
            label = "Search",
            onDismiss = { typing = false },
        ) {
            filter = it
            typing = false
        }
    }
    if (typeOnTv) {
        TextInputDialog(
            title = "Type on the TV",
            hint = "Goes into the box you're typing in on the TV – or searches, if there isn't one",
            label = "Text",
            onDismiss = { typeOnTv = false },
        ) {
            typeOnTv = false
            if (it.isNotBlank()) sendText(it, voice = false)
        }
    }
}

/** What the TV's showing: logo or poster, title, how far through, and what's next. ⓘ opens the cast and details. */
@Composable
private fun NowPlayingCard(s: org.json.JSONObject?, at: Long, onInfo: () -> Unit, infoOpen: Boolean) {
    // Ticks along between updates so the bar moves smoothly.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val progress = s?.let { remoteProgress(it, now, at) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val logo = s?.optString("logo")?.takeIf { it.isNotBlank() }
        Box(Modifier.size(width = 64.dp, height = 48.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)), contentAlignment = Alignment.Center) {
            if (logo != null) coil.compose.AsyncImage(model = logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(4.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            else Text("📺", fontSize = 22.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s?.optString("title") ?: "…", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            s?.optString("detail")?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = TunerColors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (progress != null) {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(TunerColors.Accent))
                }
            }
            s?.optString("next")?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text("Next: " + it.replace(Regex("^(\\d{1,2}:\\d{2}\\s+)next\\s*:\\s*", RegexOption.IGNORE_CASE), "$1"), color = TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (s?.optString("what")?.isNotBlank() == true) {
            Spacer(Modifier.width(8.dp))
            RemoteButton(Modifier.size(44.dp), onInfo, accent = infoOpen, round = true) { RemoteLabel(if (infoOpen) "✕" else "ⓘ") }
        }
    }
}

/** How far through (0–1): a live programme by the clock, a film or recording by its position. */
fun remoteProgress(s: org.json.JSONObject, now: Long, at: Long): Float? {
    val start = s.optLong("start")
    val stop = s.optLong("stop")
    if (start > 0 && stop > start) return ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
    val dur = s.optLong("dur")
    if (dur <= 0) return null
    val moving = if (s.optBoolean("paused") || at <= 0) 0L else (now - at).coerceAtLeast(0L)
    return ((s.optLong("pos") + moving).toFloat() / dur).coerceIn(0f, 1f)
}

/** A remote button: grows a little and buzzes when pressed, so you know it registered. */
@Composable
private fun RemoteButton(
    modifier: Modifier,
    onClick: () -> Unit,
    accent: Boolean = false,
    round: Boolean = false,
    height: Dp = 56.dp,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val click by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, label = "press")
    Box(
        modifier.height(height).scale(scale)
            .clip(if (round) CircleShape else RoundedCornerShape(18.dp))
            .background(if (accent) TunerColors.Accent else if (pressed) Color(0x44FFFFFF) else Color(0x26FFFFFF))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { click() },
                )
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun RemoteLabel(text: String) {
    Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

/** An up/down rocker (volume or channels) down the side, like a real remote. */
@Composable
private fun Rocker(label: String, up: () -> Unit, down: () -> Unit) {
    Column(
        Modifier.width(64.dp).clip(RoundedCornerShape(32.dp)).background(Color(0x1AFFFFFF)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RemoteButton(Modifier.width(64.dp), up, height = 76.dp, round = true) { RemoteLabel("+") }
        Text(label, color = TunerColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
        RemoteButton(Modifier.width(64.dp), down, height = 76.dp, round = true) { RemoteLabel("−") }
    }
}

/**
 * One round pad, like a real remote: press the top, bottom or sides of the ring to move, the
 * middle for OK. Holding a direction keeps moving.
 */
@Composable
private fun DPad(diameter: Dp, onKey: (Int) -> Unit) {
    val view = LocalView.current
    val send by rememberUpdatedState(onKey)
    val scope = rememberCoroutineScope()
    var pressedKey by remember { mutableStateOf<Int?>(null) }
    val ring = Color(0x26FFFFFF)
    val lit = Color(0x55FFFFFF)
    val accent = TunerColors.Accent
    Box(
        Modifier.size(diameter).clip(CircleShape).background(ring).pointerInput(Unit) {
            val halfW = size.width / 2f
            val halfH = size.height / 2f
            detectTapGestures(onPress = { pos ->
                val key = padKey(pos.x - halfW, pos.y - halfH, halfW)
                pressedKey = key
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                send(key)
                // Held down: keep moving (not for OK).
                val repeat: Job? = if (key != KeyEvent.KEYCODE_DPAD_CENTER) scope.launch {
                    delay(450)
                    while (true) {
                        send(key)
                        delay(120)
                    }
                } else null
                tryAwaitRelease()
                repeat?.cancel()
                pressedKey = null
            })
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2f
            val c = center
            // The pressed side lights up.
            val sweep = when (pressedKey) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> -45f
                KeyEvent.KEYCODE_DPAD_DOWN -> 45f
                KeyEvent.KEYCODE_DPAD_LEFT -> 135f
                KeyEvent.KEYCODE_DPAD_UP -> 225f
                else -> null
            }
            if (sweep != null) drawArc(lit, sweep, 90f, useCenter = true, topLeft = Offset.Zero, size = this.size)
            // Chevrons on each side.
            for ((angle, _) in listOf(0f to 0, 90f to 1, 180f to 2, 270f to 3)) {
                rotate(angle, c) { chevron(Offset(c.x + r * 0.72f, c.y), r * 0.09f) }
            }
            // OK in the middle.
            drawCircle(if (pressedKey == KeyEvent.KEYCODE_DPAD_CENTER) accent.copy(alpha = 0.7f) else accent, radius = r * 0.36f, center = c)
            drawCircle(Color(0x33000000), radius = r * 0.36f, center = c, style = Stroke(width = 2f))
        }
        Text("OK", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

/** Which button a touch at (dx, dy) from the middle of a pad of [radius] is. */
fun padKey(dx: Float, dy: Float, radius: Float): Int {
    if (hypot(dx, dy) < radius * 0.38f) return KeyEvent.KEYCODE_DPAD_CENTER
    val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
    return when {
        deg >= -45 && deg < 45 -> KeyEvent.KEYCODE_DPAD_RIGHT
        deg >= 45 && deg < 135 -> KeyEvent.KEYCODE_DPAD_DOWN
        deg >= -135 && deg < -45 -> KeyEvent.KEYCODE_DPAD_UP
        else -> KeyEvent.KEYCODE_DPAD_LEFT
    }
}

/** A right-pointing chevron centred on [at] (rotated into place by the caller). */
private fun DrawScope.chevron(at: Offset, half: Float) {
    val p = Path().apply {
        moveTo(at.x - half * 0.6f, at.y - half)
        lineTo(at.x + half * 0.6f, at.y)
        lineTo(at.x - half * 0.6f, at.y + half)
    }
    drawPath(p, Color.White, style = Stroke(width = half * 0.5f, cap = StrokeCap.Round))
}

/**
 * Google-TV-remote style: swipe in any direction to move (a long swipe moves further), tap for OK.
 */
@Composable
private fun SwipePad(modifier: Modifier, onKey: (Int) -> Unit) {
    val view = LocalView.current
    val send by rememberUpdatedState(onKey)
    val step = with(LocalDensity.current) { 44.dp.toPx() }
    var glow by remember { mutableStateOf<Offset?>(null) }
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(28.dp)).background(Color(0x26FFFFFF))
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    send(KeyEvent.KEYCODE_DPAD_CENTER)
                })
            }
            .pointerInput(Unit) {
                var acc = Offset.Zero
                detectDragGestures(
                    onDragStart = { acc = Offset.Zero; glow = it },
                    onDragEnd = { glow = null },
                    onDragCancel = { glow = null },
                ) { change, drag ->
                    change.consume()
                    glow = change.position
                    acc += drag
                    val key = swipeKey(acc.x, acc.y, step)
                    if (key != null) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        send(key)
                        acc = Offset.Zero
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            glow?.let { drawCircle(Color(0x33FFFFFF), radius = this.size.minDimension * 0.16f, center = it) }
        }
        Text("Swipe · tap for OK", color = TunerColors.TextSecondary, fontSize = 13.sp)
    }
}

/** A swipe of ([dx], [dy]) so far: a direction once it's gone [step] one way, otherwise null. */
fun swipeKey(dx: Float, dy: Float, step: Float): Int? = when {
    abs(dx) >= step && abs(dx) > abs(dy) -> if (dx > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
    abs(dy) >= step && abs(dy) >= abs(dx) -> if (dy > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
    else -> null
}

private enum class Glyph { Play, PlayPause, Rewind, FastForward }

/** Drawn playback symbols, all white (the emoji versions came out orange on some phones). */
@Composable
private fun MediaGlyph(g: Glyph) {
    Canvas(Modifier.size(width = 30.dp, height = 22.dp)) {
        val w = this.size.width
        val h = this.size.height
        fun tri(left: Float, right: Float, pointRight: Boolean) {
            val p = Path().apply {
                if (pointRight) { moveTo(left, 0f); lineTo(right, h / 2f); lineTo(left, h) } else { moveTo(right, 0f); lineTo(left, h / 2f); lineTo(right, h) }
                close()
            }
            drawPath(p, Color.White)
        }
        when (g) {
            Glyph.Play -> tri(w * 0.3f, w * 0.75f, true)
            Glyph.PlayPause -> {
                tri(w * 0.05f, w * 0.45f, true)
                drawRect(Color.White, Offset(w * 0.58f, 0f), Size(w * 0.13f, h))
                drawRect(Color.White, Offset(w * 0.82f, 0f), Size(w * 0.13f, h))
            }
            Glyph.Rewind -> { tri(w * 0.02f, w * 0.5f, false); tri(w * 0.48f, w * 0.96f, false) }
            Glyph.FastForward -> { tri(w * 0.04f, w * 0.52f, true); tri(w * 0.5f, w * 0.98f, true) }
        }
    }
}

/** A favourite channel: logo (or name) – tap to put it on the TV. */
@Composable
private fun FavouriteChip(c: org.json.JSONObject, onClick: () -> Unit) {
    val logo = c.optString("logo").takeIf { it.isNotBlank() && it != "null" }
    RemoteButton(Modifier.width(92.dp), onClick, height = 64.dp) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(6.dp)) {
            if (logo != null) coil.compose.AsyncImage(model = logo, contentDescription = c.optString("name"), modifier = Modifier.size(width = 64.dp, height = 30.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            Text(c.optString("name"), color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}


/**
 * The phone as a second screen: cast, rating and plot for what the TV is showing, and what else
 * the actors are in (with any you have, ready to send to the TV).
 */
@Composable
private fun AboutTvPanel(vm: TunerViewModel, tv: LinkFeature.Peer, what: String?, series: Boolean, desc: String?) {
    var info by remember { mutableStateOf<com.titanejstudios.tuner.integrations.Tmdb.Info?>(null) }
    var looking by remember { mutableStateOf(false) }
    var actor by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var films by remember { mutableStateOf<List<TunerViewModel.SeriesPart>?>(null) }
    var shows by remember { mutableStateOf<List<com.titanejstudios.tuner.integrations.Tmdb.Part>>(emptyList()) }
    var likes by remember { mutableStateOf<List<com.titanejstudios.tuner.LikePick>>(emptyList()) }
    LaunchedEffect(what, series) {
        info = null
        actor = null
        likes = emptyList()
        if (what == null) return@LaunchedEffect
        looking = true
        info = vm.aboutTv(what, series)
        looking = false
        info?.let { likes = vm.moreLikeThis(it, series) }
    }
    LaunchedEffect(actor) {
        films = null
        shows = emptyList()
        val a = actor ?: return@LaunchedEffect
        val (f, sh) = vm.actorCredits(a.first)
        shows = sh
        films = f
    }
    androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            what == null -> item { Text("Nothing to look up – the TV isn't playing a programme or film.", color = Color.White, fontSize = 15.sp) }
            vm.tmdbKey == null -> item { Text("Add a TMDB key on this phone (Settings › Films & series) to see the cast and details.", color = Color.White, fontSize = 15.sp) }
            looking -> item { Text("Looking up $what…", color = TunerColors.TextSecondary, fontSize = 15.sp) }
            info == null -> item {
                Column {
                    Text(what, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    desc?.let { Text(it, color = TunerColors.TextSecondary, fontSize = 14.sp) }
                    Text("No more details found.", color = TunerColors.TextSecondary, fontSize = 13.sp)
                }
            }
        }
        val i = info ?: return@LazyColumn
        item {
            Row {
                i.poster?.let {
                    coil.compose.AsyncImage(model = it, contentDescription = null, modifier = Modifier.width(96.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(i.title + (i.year?.let { " ($it)" } ?: ""), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        listOfNotNull(
                            vm.ratingLabelFor(what ?: i.title, series, null),
                            i.runtimeMinutes?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
                            i.genres.take(2).joinToString(", ").ifEmpty { null },
                        ).joinToString("  ·  "),
                        color = TunerColors.Gold, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(desc ?: i.overview ?: "", color = Color(0xFFD5DCF2), fontSize = 14.sp)
                }
            }
        }
        if (i.castIds.isNotEmpty()) {
            item { Text("Cast – tap someone for what else they're in", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(i.castIds.size) { k ->
                        val c = i.castIds[k]
                        CastFace(c.second, i.castPhotos[c.first], actor == c) { actor = if (actor == c) null else c }
                    }
                }
            }
        }
        actor?.let { a ->
            item { Text("${a.second} is also in", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            val list = films
            if (list == null) item { Text("…", color = TunerColors.TextSecondary) }
            else if (list.isEmpty() && shows.isEmpty()) item { Text("Nothing found", color = TunerColors.TextSecondary, fontSize = 14.sp) }
            else items(list.size) { k ->
                val p = list[k]
                val mine = p.film
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(TunerColors.Panel).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(p.part.title + (p.part.year?.let { " ($it)" } ?: ""), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (mine != null) PillButton("▶ On TV", { vm.playFilmOnTv(tv, mine) }, compact = true)
                }
            }
            // Their series too (find them on the TV's Films & TV).
            if (list != null && shows.isNotEmpty()) {
                item { Text("Series", color = TunerColors.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                items(shows.size) { k ->
                    val p = shows[k]
                    Text(
                        "📺 " + p.title + (p.year?.let { " ($it)" } ?: ""), color = Color.White, fontSize = 15.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(TunerColors.Panel).padding(10.dp),
                    )
                }
            }
        }
        // More like this: tap one you've got (or that's on now) to put it on the TV.
        if (likes.isNotEmpty()) {
            item { Text("More like this", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            item {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(likes.size) { k ->
                        val p = likes[k]
                        LikeTile(p, 92.dp) {
                            val tvNow = p.onTv?.takeIf { it.second.start <= System.currentTimeMillis() }
                            when {
                                p.film != null -> vm.playFilmOnTv(tv, p.film)
                                tvNow != null -> vm.watchOnTv(vm.liveJson(tvNow.first))
                                p.onTv != null -> vm.showNotice("${p.part.title}: ${p.onTv.first.name}, ${dayLabel(p.onTv.second.start)} ${hhmm(p.onTv.second.start)}")
                                p.show != null -> vm.showNotice("${p.part.title} is in your series – find it on the TV")
                                else -> vm.showNotice("${p.part.title} isn't in your playlists or on TV this week")
                            }
                        }
                    }
                }
            }
        }
        item { Text("Details from TMDB", color = TunerColors.TextSecondary, fontSize = 12.sp) }
    }
}


/** One cast member: round headshot (or their initials) with the name underneath. Tap for what else they're in. */
@Composable
private fun CastFace(name: String, photo: String?, selected: Boolean, onTap: () -> Unit) {
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(8.dp)).pointerInput(name) { detectTapGestures { onTap() } },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(68.dp).clip(CircleShape)
                .background(if (selected) TunerColors.Accent else TunerColors.Panel)
                .padding(if (selected) 3.dp else 0.dp)
                .clip(CircleShape).background(TunerColors.Panel),
            contentAlignment = Alignment.Center,
        ) {
            val initials = name.split(' ').filter { it.isNotBlank() }.let { w -> (w.firstOrNull()?.take(1).orEmpty() + (if (w.size > 1) w.last().take(1) else "")).uppercase() }
            Text(initials, color = TunerColors.TextSecondary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (photo != null) coil.compose.AsyncImage(
                model = photo, contentDescription = name,
                modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            name, color = if (selected) Color.White else Color(0xFFD5DCF2), fontSize = 12.sp, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
