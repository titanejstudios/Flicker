package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.integrations.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * YouTube on the PC, laid out like the TV's: Home (live on your channels, new from your
 * subscriptions, trending in the UK by topic), Subscriptions (your channels – a dot on any with
 * something new since you last looked), Library (liked videos and playlists), and a page for each
 * video. Uses the YouTube sign-in from your TV for this profile, or the built-in key. Videos play in
 * your browser: YouTube doesn't allow playing them inside other apps on a PC.
 */
@Composable
fun YouTubePage(app: AppState) {
    val scope = rememberCoroutineScope()
    val profileName = app.profile?.name?.lowercase()?.trim()
    val token = app.config.youtubeTokens[profileName]
    val key = Keys.YOUTUBE_KEY.ifBlank { null }
    val kids = app.kids
    var tab by remember { mutableStateOf("home") }
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var results by remember { mutableStateOf<List<YouTube.Video>?>(null) }
    var resultsTitle by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var subs by remember(profileName) { mutableStateOf<List<YouTube.Channel>>(emptyList()) }
    var feed by remember(profileName) { mutableStateOf<List<YouTube.Video>?>(null) }
    var live by remember(profileName) { mutableStateOf<List<YouTube.Video>>(emptyList()) }
    var topic by remember { mutableStateOf("") }
    var trending by remember { mutableStateOf<List<YouTube.Video>?>(null) }
    var liked by remember(profileName) { mutableStateOf<List<YouTube.Video>?>(null) }
    var playlists by remember(profileName) { mutableStateOf<List<YouTube.Playlist>?>(null) }
    var open by remember { mutableStateOf<YouTube.Video?>(null) }
    var resultsOpen by remember { mutableStateOf(false) }

    suspend fun access(): String? = token?.let { t -> withContext(Dispatchers.IO) { runCatching { app.sync.drive.refresh(t).access }.getOrNull() } }
    fun watch(v: YouTube.Video) = openInBrowser("https://www.youtube.com/watch?v=${v.id}")

    LaunchedEffect(token, profileName) {
        val a = access() ?: run {
            feed = emptyList()
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            runCatching { YouTube.subscriptionsFeed(a) }.onSuccess { (c, v) ->
                subs = c
                feed = v
            }.onFailure {
                problem = it.message
                feed = emptyList()
            }
        }
        if (subs.isNotEmpty()) live = withContext(Dispatchers.IO) { runCatching { YouTube.liveNow(subs.map { it.id }.take(30), null, a) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(topic) {
        trending = null
        val a = if (key == null) access() else null
        if (key == null && a == null) {
            trending = emptyList()
            return@LaunchedEffect
        }
        trending = withContext(Dispatchers.IO) { runCatching { YouTube.trending(topic, key, a) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(tab, token) {
        if (tab != "library" || liked != null) return@LaunchedEffect
        val a = access() ?: run {
            liked = emptyList()
            playlists = emptyList()
            return@LaunchedEffect
        }
        liked = withContext(Dispatchers.IO) { runCatching { YouTube.liked(a) }.getOrDefault(emptyList()) }
        playlists = withContext(Dispatchers.IO) { runCatching { YouTube.myPlaylists(a) }.getOrDefault(emptyList()) }
    }
    // Suggestions as you type (Google's, for YouTube).
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300)
        suggestions = withContext(Dispatchers.IO) { runCatching { YouTube.suggestions(q) }.getOrDefault(emptyList()) }
    }
    fun search(q0: String = query) {
        val q = q0.trim()
        if (q.isEmpty()) return
        query = q
        suggestions = emptyList()
        resultsTitle = "Results for \"$q\""
        results = null
        resultsOpen = true
        scope.launch {
            val a = if (key == null) access() else null
            results = withContext(Dispatchers.IO) {
                runCatching { YouTube.withoutShorts(YouTube.search(q, key, a, strict = kids), key, a) }.onFailure { problem = it.message }.getOrDefault(emptyList())
            }
        }
    }
    fun showChannel(c: YouTube.Channel) {
        app.config.youtubeSeen = app.config.youtubeSeen + ("$profileName|${c.id}" to System.currentTimeMillis())
        app.config.save()
        resultsTitle = c.title
        results = null
        resultsOpen = true
        scope.launch {
            val a = if (key == null) access() else null
            results = withContext(Dispatchers.IO) { runCatching { YouTube.channelVideos(c.id, false, key, a, kids) }.getOrDefault(emptyList()) }
        }
    }
    fun hasNew(cid: String): Boolean {
        val since = app.config.youtubeSeen["$profileName|$cid"] ?: app.config.youtubeSeenBase.takeIf { it > 0 } ?: return false
        return feed.orEmpty().any { it.channelId == cid && it.publishedAt > since }
    }
    LaunchedEffect(feed) {
        if (feed?.isNotEmpty() == true && app.config.youtubeSeenBase == 0L) {
            app.config.youtubeSeenBase = System.currentTimeMillis()
            app.config.save()
        }
    }

    open?.let { v ->
        YouTubeVideoPage(app, v, key, ::access, onBack = { open = null }, onOpen = { open = it })
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("YouTube", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(20.dp))
                OutlinedTextField(
                    query, { query = it }, singleLine = true, placeholder = { Text("Search YouTube") },
                    modifier = Modifier.width(420.dp).onKeyEvent { e -> if (e.key == Key.Enter) { search(); true } else false },
                )
                Spacer(Modifier.width(10.dp))
                Pill("Search", selected = true) { search() }
                if (resultsOpen || query.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Pill("✕ Clear") {
                        query = ""
                        results = null
                        resultsOpen = false
                    }
                }
            }
            if (suggestions.isNotEmpty() && !resultsOpen) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    items(suggestions, key = { "sg$it" }) { s -> Pill("🔍 $s") { search(s) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                listOf("home" to "🏠 Home", "subs" to "📺 Subscriptions", "library" to "📚 Library").forEach { (k, label) ->
                    Pill(label, selected = tab == k && !resultsOpen) {
                        results = null
                        resultsOpen = false
                        tab = k
                    }
                }
            }
            if (token == null) {
                Text(
                    "Sign in to YouTube in Flicker on your TV (on this profile) – after the next sync, your subscriptions, live streams, liked videos and playlists show here." +
                        if (key == null) " Until then there's no search either." else "",
                    color = Soft, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp),
                )
            }
            problem?.let { Text(it, color = Gold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        }

        val shown = results
        if (resultsOpen) {
            item { SectionTitle(resultsTitle) }
            if (shown == null) item { Text("Loading…", color = Soft, fontSize = 15.sp) } else videoGrid(shown, "r") { open = it }
            return@LazyColumn
        }

        when (tab) {
            "subs" -> {
                if (subs.isNotEmpty()) item {
                    SectionTitle("Your channels")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(subs.sortedByDescending { hasNew(it.id) }, key = { "c" + it.id }) { c ->
                            Column(Modifier.width(92.dp).clip(RoundedCornerShape(12.dp)).clickable { showChannel(c) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box {
                                    Box(Modifier.size(72.dp).clip(CircleShape).background(PanelLight)) {
                                        if (c.thumb != null) NetImage(c.thumb!!, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    }
                                    if (hasNew(c.id)) Box(Modifier.align(Alignment.TopEnd).size(14.dp).clip(CircleShape).background(Color(0xFFFF0033)).border(2.dp, Color.Black, CircleShape))
                                }
                                Text(c.title, color = if (hasNew(c.id)) Color.White else Soft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
                if (live.isNotEmpty()) item { VideoRowPc("● Live now", live) { watch(it) } }
                item { SectionTitle("Newest from your subscriptions") }
                val f = feed
                if (f == null) item { Text("Loading…", color = Soft, fontSize = 15.sp) } else videoGrid(f, "f") { open = it }
            }
            "library" -> {
                val l = liked
                val p = playlists
                if (l == null) item { Text("Loading…", color = Soft, fontSize = 15.sp) }
                if (!l.isNullOrEmpty()) item { VideoRowPc("Liked videos", l) { open = it } }
                if (!p.isNullOrEmpty()) item {
                    SectionTitle("Your playlists")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(p, key = { "p" + it.id }) { pl ->
                            WideTile(pl.title, pl.thumb, "${pl.count} videos", width = 260.dp) {
                                resultsTitle = pl.title
                                results = null
                                resultsOpen = true
                                scope.launch {
                                    val a = if (key == null) access() else null
                                    results = withContext(Dispatchers.IO) { runCatching { YouTube.playlistVideos(pl.id, key, a ?: access()) }.getOrDefault(emptyList()) }
                                }
                            }
                        }
                    }
                }
                if (l != null && l.isEmpty() && p.isNullOrEmpty()) item { Text("Nothing here yet – liked videos and playlists come from the YouTube sign-in on your TV.", color = Soft, fontSize = 14.sp) }
            }
            else -> {
                val now = System.currentTimeMillis()
                val featured = live.firstOrNull() ?: feed?.firstOrNull { now - it.publishedAt < 3 * 86_400_000L } ?: trending?.firstOrNull()
                featured?.let { v -> item { Featured(v, if (v.live == "live") "● LIVE NOW" else if (feed?.contains(v) == true) "NEW FROM YOUR SUBSCRIPTIONS" else "TRENDING IN THE UK", onPlay = { watch(v) }, onAbout = { open = v }) } }
                if (live.isNotEmpty()) item { VideoRowPc("● Live now on your channels", live) { watch(it) } }
                feed?.takeIf { it.isNotEmpty() }?.let { f -> item { VideoRowPc("New from your subscriptions", f.take(20)) { open = it } } }
                item {
                    SectionTitle("Trending in the UK")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(YouTube.TOPICS.filter { !kids || it.first != "25" }, key = { "t" + it.first }) { (id, label) -> Pill(label, selected = topic == id) { topic = id } }
                    }
                    Spacer(Modifier.height(10.dp))
                    val t = trending
                    when {
                        t == null -> Text("Loading…", color = Soft, fontSize = 15.sp)
                        t.isEmpty() -> Text("Nothing here right now", color = Soft, fontSize = 14.sp)
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(t, key = { "tr" + it.id }) { v -> WideTile(v.title, v.thumb, caption(v), width = 260.dp) { open = v } }
                        }
                    }
                }
            }
        }
    }
}

private fun caption(v: YouTube.Video): String =
    listOf(v.channel, YouTube.viewsLabel(v.views), YouTube.age(v.publishedAt)).filter { it.isNotBlank() }.joinToString(" · ")

@Composable
private fun VideoRowPc(title: String, videos: List<YouTube.Video>, onClick: (YouTube.Video) -> Unit) {
    Column {
        SectionTitle(title)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(videos, key = { title + it.id }) { v -> WideTile(v.title, v.thumb, caption(v), width = 260.dp) { onClick(v) } }
        }
    }
}

/** Videos in rows of four. */
private fun androidx.compose.foundation.lazy.LazyListScope.videoGrid(videos: List<YouTube.Video>, prefix: String, onClick: (YouTube.Video) -> Unit) {
    if (videos.isEmpty()) {
        item(key = prefix + "none") { Text("Nothing here", color = Soft, fontSize = 14.sp) }
        return
    }
    val rows = videos.distinctBy { it.id }.chunked(4)
    items(rows.size, key = { prefix + rows[it].first().id }) { r ->
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            for (v in rows[r]) WideTile(v.title, v.thumb, caption(v), width = 260.dp) { onClick(v) }
        }
    }
}

@Composable
private fun Featured(v: YouTube.Video, label: String, onPlay: () -> Unit, onAbout: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(480.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(PanelLight).clickable(onClick = onPlay)) {
            v.thumb?.let { NetImage(it, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Spacer(Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xE6FF0033)).padding(horizontal = 8.dp, vertical = 2.dp))
            Spacer(Modifier.height(8.dp))
            Text(v.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(caption(v), color = Soft, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                Pill("▶ Watch on YouTube", selected = true, onClick = onPlay)
                if (v.live != "live") Pill("ℹ About", onClick = onAbout)
            }
        }
    }
}

/** One video's page: description, views and likes, more from its channel, and more like it (when asked). */
@Composable
private fun YouTubeVideoPage(
    app: AppState,
    v0: YouTube.Video,
    key: String?,
    access: suspend () -> String?,
    onBack: () -> Unit,
    onOpen: (YouTube.Video) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var details by remember(v0.id) { mutableStateOf<YouTube.Details?>(null) }
    var more by remember(v0.id) { mutableStateOf<List<YouTube.Video>>(emptyList()) }
    var like by remember(v0.id) { mutableStateOf<List<YouTube.Video>?>(null) }
    var looking by remember(v0.id) { mutableStateOf(false) }
    LaunchedEffect(v0.id) {
        val a = if (key == null) access() else null
        details = withContext(Dispatchers.IO) { runCatching { YouTube.details(v0.id, key, a) }.getOrNull() }
        val cid = v0.channelId ?: details?.video?.channelId
        if (cid != null) more = withContext(Dispatchers.IO) { runCatching { YouTube.uploads(listOf(cid), 12, key, a) }.getOrDefault(emptyList()) }.filter { it.id != v0.id }
    }
    val v = details?.video ?: v0
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Pill("← Back to YouTube", onClick = onBack) }
        item {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.width(520.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(PanelLight).clickable { openInBrowser("https://www.youtube.com/watch?v=${v.id}") }) {
                    v.thumb?.let { NetImage(it, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
                Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f)) {
                    Text(v.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    val d = details
                    Text(
                        listOf(v.channel, YouTube.viewsLabel(d?.views ?: v.views), YouTube.age(v.publishedAt), if ((d?.likes ?: 0) > 0) "👍 " + YouTube.viewsLabel(d!!.likes).removeSuffix(" views") else "")
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        color = Soft, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                        Pill("▶ Watch on YouTube", selected = true) { openInBrowser("https://www.youtube.com/watch?v=${v.id}") }
                        v.channelId?.let { cid -> Pill("📺 ${v.channel.take(28)}") { openInBrowser("https://www.youtube.com/channel/$cid") } }
                    }
                    d?.description?.takeIf { it.isNotBlank() }?.let {
                        Text(it.trim(), color = Color.White, fontSize = 14.sp, maxLines = 14, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp))
                    }
                }
            }
        }
        if (more.isNotEmpty()) item { VideoRowPc("More from ${v.channel}", more, onOpen) }
        item {
            val l = like
            if (l == null) {
                // A search uses 100 of the day's 10,000 YouTube units, so only when asked.
                Pill(if (looking) "Looking…" else "🔍 Find more like this") {
                    if (looking) return@Pill
                    looking = true
                    scope.launch {
                        val a = if (key == null) access() else null
                        val words = YouTube.keyWords(v.title)
                        like = withContext(Dispatchers.IO) { runCatching { YouTube.search(words, key, a, strict = app.kids) }.getOrDefault(emptyList()) }
                            .filter { it.id != v.id && it.channelId != v.channelId }.take(20)
                        looking = false
                    }
                }
            } else if (l.isEmpty()) Text("Nothing similar found", color = Soft, fontSize = 14.sp)
            else VideoRowPc("More like this", l, onOpen)
        }
    }
}
