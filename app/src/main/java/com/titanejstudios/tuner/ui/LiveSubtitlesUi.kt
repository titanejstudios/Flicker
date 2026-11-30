package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.subtitles.LiveSubtitles
import com.titanejstudios.tuner.subtitles.LiveSubtitles.Status
import kotlinx.coroutines.delay

/** The live subtitle words over the picture: lines that roll up (or whole sentences), gone after a quiet spell. */
@Composable
fun BoxScope.LiveCaptionOverlay() {
    if (!LiveSubtitles.on) return
    val text = LiveSubtitles.caption
    val at = LiveSubtitles.captionAt
    val hold = if (LiveSubtitles.style == "sentences") SENTENCE_HOLD_MS else HOLD_MS
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) {
        now = System.currentTimeMillis()
        delay(hold)
        now = System.currentTimeMillis()
    }
    if (text.isBlank() || now - at > hold) return
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 48.dp, start = 48.dp, end = 48.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            text,
            color = Color.White,
            fontSize = (26 * SubtitleLook.scale).sp,
            lineHeight = (32 * SubtitleLook.scale).sp,
            // Left-aligned, so words don't shuffle sideways as they arrive.
            textAlign = TextAlign.Start,
            maxLines = LiveSubtitles.lines,
            // The lines are already split (see LiveSubtitles.rollUp), so they don't jump about as words arrive.
            softWrap = false,
            modifier = Modifier.widthIn(max = 1100.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** How long the last words stay up once nothing more is said. */
private const val HOLD_MS = 10_000L
/** "Whole sentences": the last one stays a little longer still. */
private const val SENTENCE_HOLD_MS = 14_000L

/** Settings › Watching › Sound & subtitles. */
@Composable
fun LiveSubtitlesSetting(vm: TunerViewModel) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val about = "Subtitles made from the sound as you watch, for channels with none · English · about 1–2 s behind"
    when (val s = LiveSubtitles.status) {
        is Status.NotAvailable -> if (LiveSubtitles.googleAvailable) SettingRow(
            "💬 Live subtitles",
            subtitle = "Using Google's speech recognition (Flicker's own isn't available here – ${s.reason}) · English",
            detail = if (LiveSubtitles.on) "On" else "Off",
            onClick = { menu = true },
        ) else SettingRow(
            "💬 Live subtitles",
            subtitle = "Not available on this device – ${s.reason}",
            detail = "Not available",
            onClick = { vm.showNotice("Live subtitles aren't available on this device – ${s.reason}") },
        )
        Status.NotDownloaded -> if (LiveSubtitles.googleAvailable) SettingRow(
            "💬 Live subtitles",
            subtitle = about + if (LiveSubtitles.engine == "google") " · Google's speech" else " · Google's speech (no download) or Flicker's own",
            detail = if (LiveSubtitles.engine == "google") (if (LiveSubtitles.on) "On" else "Off") else "Choose",
            onClick = { menu = true },
        ) else SettingRow(
            "💬 Live subtitles",
            subtitle = about,
            detail = "Download (about ${LiveSubtitles.DOWNLOAD_MB} MB)",
            onClick = {
                LiveSubtitles.download(ctx) { vm.showNotice(it) }
                vm.showNotice("Downloading live subtitles (about ${LiveSubtitles.DOWNLOAD_MB} MB) – carry on watching meanwhile")
            },
        )
        is Status.Downloading -> SettingRow(
            "💬 Live subtitles",
            subtitle = "Downloading the ${s.step}…",
            detail = "${s.percent}%",
            onClick = { menu = true },
        )
        is Status.Failed -> SettingRow(
            "💬 Live subtitles",
            subtitle = "Didn't work: ${s.message}",
            detail = "Try again",
            onClick = {
                LiveSubtitles.remove(ctx)
                LiveSubtitles.download(ctx) { vm.showNotice(it) }
            },
        )
        Status.Ready -> SettingRow(
            "💬 Live subtitles",
            subtitle = about + " · " + (if (LiveSubtitles.engine == "google") "Google's speech" else if (LiveSubtitles.accuracy == "accurate" && LiveSubtitles.accurateOffered) "more accurate model" else "standard model") +
                " · also in the player's Subtitles menu",
            detail = if (LiveSubtitles.on) "On" else "Off",
            onClick = { menu = true },
        )
    }
    if (menu) {
        val downloading = LiveSubtitles.status is Status.Downloading
        MenuDialog(
            title = "💬 Live subtitles",
            subtitle = if (downloading || !LiveSubtitles.ready) null else "Using ${LiveSubtitles.sizeMb(ctx)} MB on this device",
            items = buildList {
                if (!downloading && LiveSubtitles.usable) add(MenuItem(if (LiveSubtitles.on) "Turn off" else "Turn on") { LiveSubtitles.setOn(ctx, !LiveSubtitles.on) })
                // Google's own speech recognition (Android 13+): try it and see.
                if (LiveSubtitles.googleAvailable) {
                    val google = LiveSubtitles.engine == "google"
                    add(MenuItem("Speech: Flicker's own", if (!google) "✓" else if (LiveSubtitles.ready) "works on any box, a little less accurate" else "needs the download") {
                        LiveSubtitles.setEngine(ctx, "flicker")
                    })
                    add(MenuItem("Speech: Google's (try it)", if (google) "✓" else LiveSubtitles.googleProblem?.let { "didn't work last time – $it" } ?: "better with British voices and names; uses no memory in Flicker") {
                        LiveSubtitles.setEngine(ctx, "google")
                        vm.showNotice("💬 Trying Google's speech – if it doesn't work on this box, Flicker goes back to its own")
                    })
                }
                // How the words are shown.
                if (LiveSubtitles.usable) {
                    val rolling = LiveSubtitles.style == "rolling"
                    add(MenuItem("Style: rolling", if (rolling) "✓" else "moves as words are said, like live TV subtitles") {
                        LiveSubtitles.setLook(ctx, style = "rolling")
                    })
                    add(MenuItem("Style: whole sentences", if (!rolling) "✓" else "each sentence stays up until the next – a moment behind, easier to read") {
                        LiveSubtitles.setLook(ctx, style = "sentences")
                    })
                    add(MenuItem("Lines: ${LiveSubtitles.lines}", "2, 3 or 4 – more lines stay up longer") {
                        LiveSubtitles.setLook(ctx, lines = if (LiveSubtitles.lines >= 4) 2 else LiveSubtitles.lines + 1)
                    })
                }
                // The bigger model: phones and other devices with plenty of memory.
                if (LiveSubtitles.accurateOffered && LiveSubtitles.status !is Status.NotAvailable && !downloading) {
                    val accurate = LiveSubtitles.accuracy == "accurate"
                    add(MenuItem("Model: standard", if (!accurate) "✓" else "about 55 MB, quickest") {
                        LiveSubtitles.setAccuracy(ctx, "standard") { vm.showNotice(it) }
                    })
                    add(MenuItem("Model: more accurate", if (accurate) "✓" else "about 135 MB download, needs more memory") {
                        LiveSubtitles.setAccuracy(ctx, "accurate") { vm.showNotice(it) }
                        if (LiveSubtitles.status is Status.Downloading) vm.showNotice("Downloading the more accurate model – carry on watching meanwhile")
                    })
                }
                if (LiveSubtitles.status == Status.NotDownloaded) {
                    add(MenuItem("Download Flicker's own speech model", "about ${LiveSubtitles.DOWNLOAD_MB} MB · works without Google") {
                        LiveSubtitles.download(ctx) { vm.showNotice(it) }
                        vm.showNotice("Downloading live subtitles (about ${LiveSubtitles.DOWNLOAD_MB} MB) – carry on watching meanwhile")
                    })
                }
                if (LiveSubtitles.status !is Status.NotAvailable && LiveSubtitles.status != Status.NotDownloaded) {
                    add(MenuItem(if (downloading) "Stop downloading" else "Remove Flicker's speech model", if (downloading) null else "you can download it again any time") {
                        LiveSubtitles.remove(ctx)
                        vm.showNotice(if (downloading) "Download stopped" else "Speech model removed")
                    })
                }
            },
            onDismiss = { menu = false },
        )
    }
}
