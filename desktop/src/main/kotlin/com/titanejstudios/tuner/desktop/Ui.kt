package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A colour theme (the same themes as the TV app's Settings › Look › Colour theme). */
class Theme(val name: String, val ink: Long, val inkBottom: Long, val panel: Long, val panelLight: Long, val sky: Long, val soft: Long)

val Themes = listOf(
    Theme("Evening", 0xFF07123A, 0xFF030920, 0xFF10204F, 0xFF1A2A5E, 0xFF4D9BFF, 0xFFAAB6DA),
    Theme("Sky", 0xFF0A1030, 0xFF04071A, 0xFF141C45, 0xFF1E2A5E, 0xFF1F7BFF, 0xFFAAB6DA),
    Theme("Midnight", 0xFF0B0B0F, 0xFF000000, 0xFF17171E, 0xFF24242E, 0xFF7C9CFF, 0xFFB4B4C4),
    Theme("Ocean", 0xFF042A36, 0xFF01141B, 0xFF0A3B4A, 0xFF135467, 0xFF2FD4C7, 0xFFA6D4DC),
    Theme("Plum", 0xFF22103A, 0xFF10061E, 0xFF331A55, 0xFF472670, 0xFFC08BFF, 0xFFCDB8E6),
    Theme("Forest", 0xFF0E2416, 0xFF06120A, 0xFF173823, 0xFF214D31, 0xFF5FD38A, 0xFFB5D6C0),
    Theme("Sunset", 0xFF2A1220, 0xFF140810, 0xFF3D1B2E, 0xFF55263F, 0xFFFF8A5B, 0xFFE2C1C9),
    Theme("Slate", 0xFF1B2128, 0xFF0D1014, 0xFF262E37, 0xFF333D49, 0xFF64B5F6, 0xFFB9C3CE),
    Theme("Cinema", 0xFF140C0C, 0xFF060404, 0xFF241717, 0xFF332121, 0xFFE5173F, 0xFFD6C2C2),
    Theme("Festive", 0xFF0E2A1B, 0xFF06150D, 0xFF173D29, 0xFF22533A, 0xFFE8414F, 0xFFC9DCCF),
    Theme("High contrast", 0xFF000000, 0xFF000000, 0xFF161616, 0xFF2A2A2A, 0xFF2E9BFF, 0xFFEDEDED),
    Theme("Magpie", 0xFF0C0C0C, 0xFF000000, 0xFF1C1C1C, 0xFF2C2C2C, 0xFFA9B4C2, 0xFFBDBDBD),
    Theme("Aurora", 0xFF061A2E, 0xFF020C17, 0xFF0C2840, 0xFF133756, 0xFF3BE8A0, 0xFFA8CFC9),
    Theme("Neon", 0xFF1A0B2E, 0xFF0B0418, 0xFF2A1248, 0xFF3A1B61, 0xFFFF3EA5, 0xFFD3B6E8),
    Theme("Royal", 0xFF0A1440, 0xFF040A22, 0xFF142257, 0xFF1D2F70, 0xFFE3B341, 0xFFBEC6E6),
    Theme("Ember", 0xFF1A1614, 0xFF0B0908, 0xFF29221E, 0xFF372D27, 0xFFFF9F1C, 0xFFD9C8B8),
    Theme("Arctic", 0xFF1A2633, 0xFF0D141C, 0xFF243445, 0xFF2F4357, 0xFF7FD4FF, 0xFFC4D3E0),
    Theme("Coffee", 0xFF221710, 0xFF110B07, 0xFF33241A, 0xFF453224, 0xFFD9A066, 0xFFDCC8B4),
    Theme("Rose", 0xFF2A1A24, 0xFF140C11, 0xFF3B2533, 0xFF4E3143, 0xFFE8A0A0, 0xFFE3C9D2),
)

/** The theme in use (Settings › This PC); every screen redraws when it changes. */
var currentTheme by androidx.compose.runtime.mutableStateOf(Themes[0])

/** A soft glow of the theme's colour behind the top of the window. */
var themeGlow by androidx.compose.runtime.mutableStateOf(false)

/** Text and everything else a bit bigger, for watching from further away (1 = normal). */
var uiScale by androidx.compose.runtime.mutableStateOf(1f)

val Ink: Color get() = Color(currentTheme.ink)
val InkBottom: Color get() = Color(currentTheme.inkBottom)
val Panel: Color get() = Color(currentTheme.panel)
val PanelLight: Color get() = Color(currentTheme.panelLight)
val Sky: Color get() = Color(currentTheme.sky)
val Soft: Color get() = Color(currentTheme.soft)
val Gold = Color(0xFFFFB648)
val LiveRed = Color(0xFFFF5252)

/** The profile colours and pictures from the TV. */
val AvatarColours = listOf(
    Color(0xFF1F7BFF), Color(0xFFE0567A), Color(0xFFFFB648), Color(0xFF2FBF71),
    Color(0xFF8A4FFF), Color(0xFF14B8C4), Color(0xFFFF7A1A), Color(0xFF64748B),
)
val AvatarIcons = listOf("", "🦊", "🐼", "🦁", "🐸", "🐶", "🐱", "🚀", "⚽", "🎸", "🌈", "🎮", "🧸")

private val hhmmFormat = SimpleDateFormat("HH:mm", Locale.UK)
fun time(t: Long): String = synchronized(hhmmFormat) { hhmmFormat.format(Date(t)) }

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.UK, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.UK, "%d:%02d", s / 60, s % 60)
}

/** Opens a web page in the PC's browser. */
fun openInBrowser(url: String) {
    runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
}

@Composable
fun Pill(text: String, selected: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        text, color = if (selected) Color.White else Soft, fontSize = 14.sp, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(50)).background(if (selected) Sky.copy(alpha = 0.55f) else Panel)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = modifier.padding(top = 14.dp, bottom = 8.dp))
}

/** A poster (2:3) with its title underneath, and an optional progress bar. */
@Composable
fun PosterTile(title: String, image: String?, caption: String? = null, progress: Float? = null, width: Dp = 150.dp, onClick: () -> Unit) {
    Column(Modifier.width(width).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(PanelLight), contentAlignment = Alignment.Center) {
            if (image.isNullOrBlank()) Text(title.take(2).uppercase(), color = Soft, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            else NetImage(image, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (progress != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(Sky))
            }
        }
        Text(title, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp))
        caption?.let { Text(it, color = Soft, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp)) }
    }
}

/** A wide 16:9 tile (channels, Plex, YouTube). */
@Composable
fun WideTile(title: String, image: String?, caption: String? = null, progress: Float? = null, width: Dp = 240.dp, onClick: () -> Unit) {
    Column(Modifier.width(width).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(PanelLight), contentAlignment = Alignment.Center) {
            if (image.isNullOrBlank()) Text(title.take(24), color = Soft, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(8.dp))
            else NetImage(image, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (progress != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(Sky))
            }
        }
        Text(title, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp))
        caption?.let { Text(it, color = Soft, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp)) }
    }
}

/** The video (VLC). Only one of these is on screen at a time (in the mini player when that's open). */
@Composable
fun VideoBox(app: AppState, modifier: Modifier, inMini: Boolean = false) {
    val player = app.player
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val video = if (player.ready) player.component else null
        if (app.videoElsewhere && !inMini) Text(
            if (app.fullHere) "⛶ Full screen\nClick (or Esc) to come back" else if (app.secondScreen != null) "🖥 Playing on your other screen\nClick to bring it back here" else "▣ Playing in the mini player\nClick to bring it back here",
            color = Soft, fontSize = 15.sp,
            modifier = Modifier.clickable { if (app.secondScreen != null) app.toggleSecondScreen() else app.toggleMini() }.padding(24.dp),
        )
        else if (video != null) {
            val frozen = player.frozenFrame
            // Paused: the picture as it was, with the pause screen over it. VLC's window stays (shrunk
            // out of sight) so the video carries on in the same place when you press play.
            SwingPanel(factory = { video }, modifier = if (frozen != null) Modifier.size(1.dp).align(Alignment.TopStart) else Modifier.fillMaxSize())
            if (frozen != null) {
                androidx.compose.foundation.Image(frozen, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                PauseScreen(app)
            }
        }
        else if (!player.ready) Text("Starting the video player…", color = Soft, fontSize = 15.sp)
        else Text(
            "Flicker couldn't start its video player.\nInstall VLC (64-bit) from videolan.org, then open Flicker again.",
            color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(24.dp),
        )
    }
}


/** Right-click menu around [content] (nothing extra when [items] is empty). */
@Composable
fun WithMenu(items: List<Pair<String, () -> Unit>>, content: @Composable () -> Unit) {
    if (items.isEmpty()) content()
    else androidx.compose.foundation.ContextMenuArea(items = { items.map { (label, action) -> androidx.compose.foundation.ContextMenuItem(label, action) } }) { content() }
}
