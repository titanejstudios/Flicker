package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.ChannelLooks
import kotlinx.coroutines.delay

/** "✏ Rename or change logo": a tidied name, your own name, a logo from another playlist or a web address. */
@Composable
fun ChannelLookDialog(vm: TunerViewModel, ch: Channel) {
    var naming by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    val close = { vm.channelLookFor = null }
    if (naming) {
        TextInputDialog(title = "Name for this channel", initial = ch.name, label = "Name", onDismiss = { naming = false }) {
            naming = false
            if (it.isNotBlank()) vm.setChannelLook(ch, it.trim(), null)
            close()
        }
        return
    }
    if (linking) {
        TextInputDialog(title = "Logo's web address", hint = "https://… (a .png or .jpg)", label = "Address", onDismiss = { linking = false }) {
            linking = false
            val u = it.trim()
            if (u.startsWith("http")) vm.setChannelLook(ch, null, u) else vm.showNotice("That doesn't look like a web address")
            close()
        }
        return
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    val tidy = ChannelLooks.tidy(ch.name)
    val logos = remember(ch.id) { vm.otherLogos(ch) }
    ModalLayer(close) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 620.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogoBox(ch.logo, Modifier.size(64.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(ch.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(ch.group, color = TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Name", color = TunerColors.TextSecondary, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tidy != ch.name) PillButton("Use \"$tidy\"", { vm.setChannelLook(ch, tidy, null); close() }, Modifier.focusRequester(first), compact = true)
                PillButton("Type a name…", { naming = true }, if (tidy == ch.name) Modifier.focusRequester(first) else Modifier, compact = true)
            }
            Spacer(Modifier.height(16.dp))
            Text(if (logos.isEmpty()) "Logo" else "Logo – the same channel's logos from your playlists", color = TunerColors.TextSecondary, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            if (logos.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(logos.size) { i ->
                        FocusSurface(onClick = { vm.setChannelLook(ch, null, logos[i]); close() }, shape = RoundedCornerShape(10.dp)) {
                            ChannelLogoBox(logos[i], Modifier.size(width = 96.dp, height = 64.dp).padding(6.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("From a web address…", { linking = true }, compact = true)
                if (vm.hasChannelLook(ch)) PillButton("Back to the playlist's own", { vm.resetChannelLook(ch); close() }, compact = true)
                PillButton("Cancel", close, compact = true)
            }
        }
    }
}

@Composable
private fun ChannelLogoBox(url: String?, modifier: Modifier) {
    if (url == null) {
        androidx.compose.foundation.layout.Box(modifier.clip(RoundedCornerShape(8.dp)).background(TunerColors.PanelLight), contentAlignment = Alignment.Center) {
            Text("?", color = TunerColors.TextSecondary, fontSize = 20.sp)
        }
    } else {
        AsyncImage(url, null, contentScale = ContentScale.Fit, modifier = modifier.clip(RoundedCornerShape(8.dp)))
    }
}
