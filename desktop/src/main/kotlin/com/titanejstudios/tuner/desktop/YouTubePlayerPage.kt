package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.integrations.YouTube
import com.titanejstudios.tuner.integrations.YouTubeLike
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A YouTube video playing inside Flicker (YouTube's own player), with what to watch next beside it. */
@Composable
fun YouTubePlayerPage(app: AppState, v: YouTube.Video, recommended: List<YouTube.Video>, watchedIds: Set<String>, access: suspend () -> String?, onAbout: () -> Unit) {
    val scope = rememberCoroutineScope()
    val key = Keys.YOUTUBE_KEY.ifBlank { null }
    val state = YouTubeBrowser.state
    LaunchedEffect(Unit) { YouTubeBrowser.prepare() }

    val player = if (state is YouTubeBrowser.State.Ready) remember {
        YouTubePcPlayer(
            onFull = { app.ytFull = it },
            onEscape = { app.escapeYouTube() },
            onF11 = { app.toggleYouTubeFull() },
        )
    } else null
    val current by rememberUpdatedState(v)
    fun save() { player?.let { app.noteYouTube(current, it.position, it.length) } }
    DisposableEffect(player) {
        app.ytPlayer = player
        onDispose {
            save()
            app.ytPlayer = null
            player?.close()
        }
    }
    // Leaving the page (not just the player arriving, which the one above also hears about).
    DisposableEffect(Unit) {
        onDispose {
            app.ytFull = false
            app.ytPlaying = null
        }
    }
    LaunchedEffect(player, v.id) {
        player ?: return@LaunchedEffect
        player.play(v.id, app.youTubeResume(v.id))
        while (true) {
            delay(15_000)
            save()
        }
    }
    LaunchedEffect(app.ytFull) {
        if (!app.ytFull) player?.leaveFull()
    }

    var channel by remember(v.id) { mutableStateOf<List<YouTube.Video>>(emptyList()) }
    var related by remember(v.id) { mutableStateOf<List<YouTube.Video>?>(null) }
    var looking by remember(v.id) { mutableStateOf(false) }
    LaunchedEffect(v.id) {
        val cid = v.channelId ?: return@LaunchedEffect
        val a = if (key == null) access() else null
        channel = withContext(Dispatchers.IO) { runCatching { YouTube.uploads(listOf(cid), 12, key, a) }.getOrDefault(emptyList()) }.filter { it.id != v.id }
    }
    // What sort of video this is: recommendations beside it are kept to the same sort.
    var of by remember(v.id) { mutableStateOf(v) }
    var recs by remember(v.id) { mutableStateOf<List<YouTube.Video>>(emptyList()) }
    LaunchedEffect(v.id, recommended) {
        val a = if (key == null) access() else null
        val all = withContext(Dispatchers.IO) { YouTube.withKinds(listOf(of) + recommended.take(49), key, a) }
        of = all.first()
        recs = YouTubeLike.sameKind(all.drop(1), of).filter { it.id !in watchedIds && it.id != v.id }
    }
    fun go(next: YouTube.Video) {
        save()
        app.ytPlaying = next
    }
    // The end: the next one, after a few seconds to change your mind.
    val next = YouTube.upNextMix(
        YouTubeLike.withoutSameSong(channel, of).filter { it.id !in watchedIds }, related.orEmpty().filter { it.id !in watchedIds },
        recs.ifEmpty { recommended.filter { it.id !in watchedIds && it.id != v.id } },
    ).firstOrNull()
    val ended = player?.ended == true
    var left by remember(v.id) { mutableIntStateOf(-1) }
    LaunchedEffect(ended, next?.id) {
        left = -1
        if (!ended || next == null || !app.config.ytAutoplay) return@LaunchedEffect
        app.ytFull = false
        left = 8
        while (left > 0) {
            delay(1_000)
            // (Cancel makes it -1.)
            if (left > 0) left--
        }
        if (left == 0) go(next)
    }

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight().padding(16.dp)) {
            Pill("← Back to YouTube") { app.ytPlaying = null }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
                val error = player?.error
                when {
                    error != null -> Problem(YouTubePcPlayer.reason(error), v)
                    player != null && app.ytFull -> Text("Playing full screen – Esc to come back", color = Soft, fontSize = 15.sp)
                    player != null -> SwingPanel(background = Color.Black, factory = { player.panel }, modifier = Modifier.fillMaxSize())
                    state is YouTubeBrowser.State.Failed -> Problem(state.why, v) { YouTubeBrowser.prepare() }
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val pc = (state as? YouTubeBrowser.State.Getting)?.percent
                        Text(if (pc != null) "Getting YouTube's player… $pc%" else "Starting YouTube's player…", color = Color.White, fontSize = 18.sp)
                        if (pc != null) Text("Just this once – about 100 MB", color = Soft, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            Text(v.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
            Text(listOf(v.channel, YouTube.age(v.publishedAt)).filter { it.isNotBlank() }.joinToString(" · "), color = Soft, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            WrapRow(8.dp) {
                Pill("⛶ Full screen (F11)", selected = true) { app.ytFull = true }
                Pill("ℹ About this video") { onAbout() }
                Pill(if (app.config.ytAutoplay) "Autoplay: on" else "Autoplay: off", selected = app.config.ytAutoplay) {
                    app.config.ytAutoplay = !app.config.ytAutoplay
                    app.listsVersion++
                    app.saveSoon()
                }
                Pill("Open in my browser") { openInBrowser("https://www.youtube.com/watch?v=${v.id}") }
            }
        }
        LazyColumn(Modifier.width(300.dp).fillMaxHeight().padding(top = 16.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (ended && next != null) item(key = "next") {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (left > 0) "Up next in $left" else "Up next", color = Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    SideVideo(next) { go(next) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("▶ Play", selected = true) { go(next) }
                        if (left > 0) Pill("Cancel") { left = -1 }
                    }
                }
            }
            item(key = "rel-t") {
                Text("Related", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                val r = related
                if (r == null) Box(Modifier.padding(top = 6.dp)) {
                    // A search uses 100 of the day's 10,000 YouTube units, so only when asked.
                    Pill(if (looking) "Looking…" else "🔍 Find related videos") {
                        if (looking) return@Pill
                        looking = true
                        scope.launch {
                            val a = if (key == null) access() else null
                            related = withContext(Dispatchers.IO) { runCatching { YouTubeLike.find(of, key, a, strict = app.kids).videos }.getOrDefault(emptyList()) }
                            looking = false
                        }
                    }
                } else if (r.isEmpty()) Text("Nothing similar found", color = Soft, fontSize = 13.sp)
            }
            items(related.orEmpty(), key = { "r" + it.id }) { SideVideo(it) { go(it) } }
            val theirs = YouTubeLike.withoutSameSong(channel, of)
            if (theirs.isNotEmpty()) item(key = "ch-t") { Text("More from ${v.channel}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            items(theirs, key = { "c" + it.id }) { SideVideo(it) { go(it) } }
            if (recs.isNotEmpty()) item(key = "rec-t") { Text("Recommended for you", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            items(recs.take(20), key = { "p" + it.id }) { SideVideo(it) { go(it) } }
        }
    }
}

@Composable
private fun Problem(why: String, v: YouTube.Video, again: (() -> Unit)? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Text(why, color = Color.White, fontSize = 17.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 14.dp)) {
            if (again != null) Pill("Try again", selected = true) { again() }
            Pill("Watch it in my browser", selected = again == null) { openInBrowser("https://www.youtube.com/watch?v=${v.id}") }
        }
    }
}

@Composable
private fun SideVideo(v: YouTube.Video, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(4.dp)) {
        Box(Modifier.width(124.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(PanelLight)) {
            v.thumb?.let { NetImage(it, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(v.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(v.channel, color = Soft, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
