package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.SpeedTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The speed test on the PC: your internet, your TV provider and Plex (same as the TV's). */
@Composable
fun PcSpeedTestDialog(app: AppState, onClose: () -> Unit) {
    var lines by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var running by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableStateOf(0) }
    LaunchedEffect(round) {
        val out = ArrayList<Triple<String, String, String>>()
        lines = emptyList()
        running = "Ping…"
        withContext(Dispatchers.IO) { SpeedTest.ping() }.let { ms -> out += Triple("Ping", ms?.let { "$it ms" } ?: "—", ms?.let { SpeedTest.pingVerdict(it) } ?: "No answer – is the internet working?") }
        lines = out.toList()
        running = "Download speed…"
        val down = withContext(Dispatchers.IO) { SpeedTest.download() }
        out += Triple("Download", down?.let { SpeedTest.mbps(it) } ?: "—", down?.let { SpeedTest.verdict(it) } ?: "Couldn't measure it")
        lines = out.toList()
        running = "Upload speed…"
        val up = withContext(Dispatchers.IO) { SpeedTest.upload() }
        out += Triple("Upload", up?.let { SpeedTest.mbps(it) } ?: "—", "only matters for backups and the phone remote away from home")
        lines = out.toList()
        // Your TV provider: a film (its real speed), else a channel. What's playing stops first.
        val film = app.movies?.firstOrNull { it.url.startsWith("http") }
        val channel = app.playingChannel ?: app.channels.firstOrNull()
        val target = film?.url ?: channel?.url
        var provider: Double? = null
        if (target != null) {
            val was = app.playingChannel
            if (was != null) {
                app.player.stop()
                app.playingChannel = null
            }
            running = if (film != null) "Your TV provider (a film)…" else "Your TV provider (${channel?.name})…"
            provider = withContext(Dispatchers.IO) { SpeedTest.stream(target, "VLC/3.0.21 LibVLC/3.0.21") }
            out += Triple(
                "TV provider", provider?.let { SpeedTest.mbps(it) } ?: "—",
                when {
                    provider == null -> "It didn't send anything – it may be busy, or your account is in use elsewhere"
                    film != null -> SpeedTest.verdict(provider)
                    else -> "${channel?.name} arrived at this speed (a channel only comes as fast as it plays)"
                },
            )
            lines = out.toList()
            if (was != null) app.playChannel(was)
        }
        // Plex: the first film on Continue on Plex.
        app.plexDeck.firstOrNull()?.let { p ->
            running = "Plex (${p.server.name})…"
            val url = p.playUrl ?: withContext(Dispatchers.IO) { runCatching { app.plex.playUrlFor(p.server, p.ratingKey) }.getOrNull() }
            val rate = url?.let { withContext(Dispatchers.IO) { SpeedTest.stream(it) } }
            out += Triple(
                "Plex", rate?.let { SpeedTest.mbps(it) } ?: "—",
                when {
                    rate == null -> "Couldn't reach ${p.server.name}"
                    p.server.relay -> "through Plex's relay (about 2 Mbps at most) – turn on Remote Access on the server"
                    else -> (if (p.server.local) "on your home network – " else "over the internet – ") + SpeedTest.verdict(rate)
                },
            )
            lines = out.toList()
        }
        running = null
        com.titanejstudios.tuner.data.AppLog.info("Speed test: " + out.joinToString(" · ") { "${it.first} ${it.second}" })
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(760.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("⚡ Speed test", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Your internet, your TV provider and Plex. Uses about 100–200 MB. A channel playing here stops for the provider test and starts again after.", color = Soft, fontSize = 13.sp)
            for ((label, value, verdict) in lines) Row(Modifier.fillMaxWidth()) {
                Text(label, color = Soft, fontSize = 15.sp, modifier = Modifier.width(120.dp))
                Text(value, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
                Text(verdict, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
            }
            running?.let { Text("⟳  $it", color = Gold, fontSize = 15.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(if (running != null) "Testing…" else "↻ Test again", selected = true) { if (running == null) round++ }
                Pill("Close", onClick = onClose)
            }
        }
    }
}
