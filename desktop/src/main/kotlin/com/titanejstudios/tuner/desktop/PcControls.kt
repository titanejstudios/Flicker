package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** What's on screen, for the pause screen and the controls bar: (title, detail). */
fun nowShowing(app: AppState): Pair<String, String?> {
    app.watching?.let { return it.title to it.subtitle }
    val c = app.timeshift?.channel ?: app.playingChannel ?: return "Flicker" to null
    app.catchupOf?.let { return it.title to "Catch-up · ${c.name}" }
    val now = System.currentTimeMillis()
    val p = app.guide[c.id]?.firstOrNull { it.start <= now && it.stop > now }
    return c.name to p?.let { "${time(it.start)}–${time(it.stop)}  ${it.title}" }
}

/** How far through: (position, length) in ms, or null for live TV. */
private fun progressOf(app: AppState): Pair<Long, Long>? {
    val d = app.player.durationMs
    return if (d > 0) app.player.positionMs to d else null
}

/**
 * Over the paused picture: the big play button, what it is, how far through, and skipping. On
 * live TV it's recording while paused, so there's "Back to live" too.
 */
@Composable
fun BoxScope.PauseScreen(app: AppState) {
    val (title, detail) = nowShowing(app)
    val liveTs = app.timeshift != null
    // Ticks once a second, so "behind live" counts up while you're paused.
    var tick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(liveTs) {
        while (liveTs) {
            kotlinx.coroutines.delay(1000)
            tick++
        }
    }
    // Pressed play: the paused picture stays until the video's really moving again.
    if (app.player.resuming) {
        Box(Modifier.matchParentSize().background(Color(0x55000000)))
        Box(Modifier.align(Alignment.Center).clip(RoundedCornerShape(24.dp)).background(Color(0xCC000000)).padding(horizontal = 22.dp, vertical = 12.dp)) {
            Text("Resuming…", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        return
    }
    Box(
        Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0x22000000), Color(0xCC000000))))
            .clickable { app.togglePauseAny() },
    )
    // The big ▶ in the middle.
    Box(
        Modifier.align(Alignment.Center).size(96.dp).clip(CircleShape).background(Color(0xCC000000)).clickable { app.togglePauseAny() },
        contentAlignment = Alignment.Center,
    ) { Text("▶", color = Color.White, fontSize = 44.sp) }
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(24.dp)) {
        Text("⏸ Paused", color = Gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail?.let { Text(it, color = Color(0xDDFFFFFF), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (liveTs) Text("Recording while paused · ${clock(tick.let { app.behindLiveMs() })} behind live", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        progressOf(app)?.let { (pos, len) -> ProgressLine(app, pos, len, Modifier.padding(top = 10.dp)) }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("▶ Play") { app.togglePauseAny() }
            if (progressOf(app) != null) {
                Pill("⏪ 10 s") { app.player.resume(); app.player.skip(-10_000) }
                Pill("⏩ 30 s") { app.player.resume(); app.player.skip(30_000) }
            }
            if (liveTs) Pill("● Back to live") { app.goLive() }
            Text("Space to carry on", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** A thin bar showing how far through, with the times; click to jump there. */
@Composable
private fun ProgressLine(app: AppState, pos: Long, len: Long, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(pos), color = Color.White, fontSize = 13.sp)
        Spacer(Modifier.width(10.dp))
        var width by remember { mutableStateOf(1) }
        Box(
            Modifier.weight(1f).height(16.dp)
                .onSizeChanged { width = it.width }
                .pointerInput(len) {
                    detectTapGestures { o ->
                        val f = (o.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        app.player.resume()
                        app.player.seekTo((len * f).toLong())
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x55FFFFFF)))
            Box(Modifier.fillMaxWidth((pos.toFloat() / len).coerceIn(0f, 1f)).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Sky))
        }
        Spacer(Modifier.width(10.dp))
        Text(clock(len), color = Color.White, fontSize = 13.sp)
    }
}

/**
 * On-screen controls over the moving video. VLC draws in its own window, which Flicker's normal
 * screens can't draw on top of; so the bar is a small window of its own, kept exactly over the
 * bottom of the video. It appears when the mouse moves over the picture and goes after 3 seconds.
 */
class ControlsBar(private val app: AppState, private val fullScreen: () -> Unit) {
    private var window: javax.swing.JWindow? = null
    private var owner: java.awt.Window? = null
    private var shownAt = 0L
    private val barHeight = 92
    private val timer = javax.swing.Timer(250) { tick() }
    private var installedOn: java.awt.Component? = null

    /** Starts watching the mouse over the video (call once the video exists; safe to call again). */
    fun install() {
        val surface = app.player.component?.videoSurfaceComponent() ?: return
        if (installedOn === surface) return
        installedOn = surface
        surface.addMouseMotionListener(object : java.awt.event.MouseMotionAdapter() {
            override fun mouseMoved(e: java.awt.event.MouseEvent) = show()
        })
        surface.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 1) show()
            }
        })
        if (!timer.isRunning) timer.start()
    }

    /** Shows the bar (a key press or mouse movement), and keeps it a few more seconds. */
    fun show() {
        shownAt = System.currentTimeMillis()
        place()
    }

    private fun tick() {
        val w = window ?: return
        if (!w.isVisible) return
        // Kept while the mouse is over the bar itself.
        val over = runCatching { java.awt.MouseInfo.getPointerInfo().location.let { w.bounds.contains(it) } }.getOrDefault(false)
        if (over) shownAt = System.currentTimeMillis()
        if (System.currentTimeMillis() - shownAt > 3_000 || !videoShowing()) w.isVisible = false else place()
    }

    private fun videoShowing(): Boolean {
        val s = app.player.component?.videoSurfaceComponent() ?: return false
        // Not over the small previews (Home, the Live TV page's corner): only a proper-sized picture.
        return s.isShowing && s.width >= 400 && s.height >= 240 && app.player.frozenFrame == null && app.player.lastUrl != null
    }

    /** Puts the bar over the bottom of the video, wherever that is now (window moved, full screen…). */
    private fun place() {
        if (!videoShowing()) {
            window?.isVisible = false
            return
        }
        val s = app.player.component?.videoSurfaceComponent() ?: return
        val top = javax.swing.SwingUtilities.getWindowAncestor(s) ?: return
        if (top !== owner) {
            window?.dispose()
            window = null
            owner = top
        }
        val w = window ?: make(top).also { window = it }
        val loc = s.locationOnScreen
        val h = barHeight.coerceAtMost(s.height)
        w.setBounds(loc.x, loc.y + s.height - h, s.width, h)
        if (!w.isVisible) w.isVisible = true
    }

    private fun make(top: java.awt.Window): javax.swing.JWindow = javax.swing.JWindow(top).apply {
        focusableWindowState = false
        val panel = androidx.compose.ui.awt.ComposePanel()
        panel.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Sky, background = Ink, surface = Panel), typography = flickerTypography()) {
                BarContent(app, fullScreen) { shownAt = System.currentTimeMillis() }
            }
        }
        contentPane.add(panel)
    }

    fun dispose() {
        timer.stop()
        window?.dispose()
        window = null
    }
}

/** The controls bar itself. */
@Composable
private fun BarContent(app: AppState, fullScreen: () -> Unit, touched: () -> Unit) {
    // The bar is its own little window, so it reads the clock itself.
    var tickMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            tickMs = System.currentTimeMillis()
        }
    }
    @Suppress("UNUSED_VARIABLE") val refresh = tickMs
    val (title, detail) = nowShowing(app)
    val prog = progressOf(app)
    Column(Modifier.fillMaxSize().background(Color(0xE6101418)).padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (prog != null) ProgressLine(app, prog.first, prog.second)
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun act(block: () -> Unit) { touched(); block() }
            Pill("⏸") { act { app.togglePauseAny() } }
            if (prog != null) {
                Pill("⏪ 10") { act { app.player.skip(-10_000) } }
                Pill("⏩ 30") { act { app.player.skip(30_000) } }
            } else if (app.watching == null && app.catchupOf == null) {
                Pill("▲") { act { app.zapBy(-1) } }
                Pill("▼") { act { app.zapBy(1) } }
            }
            if (app.timeshift != null) Pill("● Live") { act { app.goLive() } }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, color = Soft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Pill("🔉") { act { app.setVolume(app.config.volume - 10) } }
            Text("${app.config.volume}", color = Soft, fontSize = 12.sp, modifier = Modifier.width(28.dp))
            Pill("🔊") { act { app.setVolume(app.config.volume + 10) } }
            Pill("Audio") { act { cycle(app.player.audioTracks().filter { it.first >= 0 }, app.player.audioTrack) { app.player.setAudioTrack(it) } } }
            Pill("CC") { act { cycle(listOf(-1 to "Off") + app.player.subtitleTracks().filter { it.first >= 0 }, app.player.subtitleTrack) { app.player.setSubtitleTrack(it) } } }
            Pill(if (app.player.audioOnly) "🖼" else "🎧") { act { app.toggleListenOnly() } }
            Pill("⛶") { act(fullScreen) }
        }
    }
}

/** Moves to the next of [tracks] after [current] (round to the first). */
private fun cycle(tracks: List<Pair<Int, String>>, current: Int, set: (Int) -> Unit) {
    if (tracks.isEmpty()) return
    val i = tracks.indexOfFirst { it.first == current }
    set(tracks[(i + 1).mod(tracks.size)].first)
}
