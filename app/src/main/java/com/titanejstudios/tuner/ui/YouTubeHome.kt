package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.sendYouTubeToTv
import com.titanejstudios.tuner.toggleYouTubeLater
import com.titanejstudios.tuner.openYouTubeChannel
import com.titanejstudios.tuner.openYouTubeLater
import com.titanejstudios.tuner.openYouTubeVideo
import com.titanejstudios.tuner.openYouTubeSubscription
import com.titanejstudios.tuner.likeYouTube
import com.titanejstudios.tuner.subscribeYouTube
import com.titanejstudios.tuner.searchInYouTubeApp
import com.titanejstudios.tuner.integrations.YouTubeExplore
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.integrations.YouTube
import kotlinx.coroutines.delay

// ---------------- The YouTube section: Home, Subscriptions and Library ----------------

/**
 * YouTube in Flicker, laid out like the YouTube app: a featured video, then rows you scroll
 * sideways. Four tabs – Home (live, picks, new, trending, pinned categories), Explore (categories
 * to browse), Subscriptions (your channels, with a dot on any that have uploaded since you looked)
 * and Library (history, Watch later, liked, playlists, settings).
 */
@Composable
fun YouTubeScreen(vm: TunerViewModel) {
    val yt = vm.youtube
    var typing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!vm.youTubeAllowed) {
            vm.back()
            return@LaunchedEffect
        }
        vm.refreshYouTube()
        delay(80)
        runCatching { first.requestFocus() }
    }
    val narrow = narrowScreen()
    if (vm.youTubeApprovedOnly) {
        KidsApprovedYouTube(vm, first, narrow)
        return
    }
    val kids = vm.activeProfile.kids
    val code = yt.code
    val side = if (narrow) 10.dp else 56.dp
    val cardW = if (narrow) 210.dp else 290.dp
    val cols = ((LocalConfiguration.current.screenWidthDp - 2 * side.value) / (cardW.value + 12f)).toInt().coerceAtLeast(2)
    // Explore's category tiles, and where the highlight goes when one's opened or closed.
    val tileCols = ((LocalConfiguration.current.screenWidthDp - 2 * side.value) / ((if (narrow) 150f else 220f) + 12f)).toInt().coerceAtLeast(2)
    val tileFocus = remember { HashMap<String, FocusRequester>() }
    val categoryBack = remember { FocusRequester() }
    var lastCategory by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(yt.exploreOpen?.id) {
        delay(120)
        if (yt.exploreOpen != null) runCatching { categoryBack.requestFocus() }
        else lastCategory?.let { id -> runCatching { tileFocus[id]?.requestFocus() } }
    }

    LazyColumn(
        Modifier.fillMaxSize().skyBackground(),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "top") {
            Column(Modifier.padding(start = side, end = side, top = if (narrow) 12.dp else 28.dp)) {
                Text("▶ YouTube", fontSize = if (narrow) 26.sp else 32.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "search") { PillButton(if (yt.query.isBlank()) "🔍 Search" else "🔍 ${yt.query.take(24)}", { typing = true }, Modifier.focusRequester(first), compact = true) }
                    item(key = "voice") { VoiceButton(vm) { yt.search(it, kids) } }
                    if (yt.query.isNotBlank() || yt.results.isNotEmpty()) item(key = "clear") { PillButton("✕ Clear search", { yt.clearSearch() }, compact = true) }
                    val tabs = listOf("home" to "🏠 Home", "explore" to "🧭 Explore", "subs" to "📺 Subscriptions", "library" to "📚 Library")
                    tabs.forEach { (k, label) ->
                        item(key = "tab$k") {
                            PillButton(label, {
                                yt.clearSearch()
                                // Explore again from inside a category: back to all of them.
                                if (k == "explore" && yt.tab == "explore") yt.closeCategory()
                                yt.tab = k
                            }, selected = yt.tab == k && yt.results.isEmpty(), compact = true)
                        }
                    }
                    when {
                        // A sign-in from before liking and subscribing: once more, to allow them.
                        yt.signedIn && yt.canChange == false && !kids && code == null -> {
                            item(key = "allow") { PillButton("👍 Allow likes & subscribing", { yt.signIn() }, compact = true) }
                            item(key = "out") { PillButton("Sign out", { yt.signOut() }, compact = true) }
                        }
                        yt.signedIn -> item(key = "out") { PillButton("Sign out", { yt.signOut() }, compact = true) }
                        yt.canSignIn && code == null -> item(key = "in") { PillButton("Sign in to YouTube", { yt.signIn() }, compact = true) }
                        else -> Unit
                    }
                }
                Text(
                    if (yt.signedIn) "${vm.activeProfile.name}'s YouTube" + (yt.email?.let { " · $it" } ?: "") else "Each profile signs in to their own YouTube",
                    color = TunerColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
                )
                yt.status?.let { Text(it, color = if (it.startsWith("✓")) TunerColors.Accent else TunerColors.Gold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
                if (!yt.canSearch && !yt.signedIn) {
                    Text("YouTube search needs the YOUTUBE_KEY secret (see README › YouTube), or sign in to YouTube.", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                }
                if (code != null) {
                    Spacer(Modifier.height(10.dp))
                    YouTubeSignInCode(code.url, code.userCode, narrow) { yt.cancelSignIn() }
                }
            }
        }

        // ---- Search results take over the page ----
        if (yt.searching || yt.results.isNotEmpty() || yt.query.isNotBlank()) {
            item(key = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = side)) {
                    val filters = listOf("" to "Any", "long" to "Long videos", "live" to "● Live now", "week" to "This week")
                    filters.forEach { (f, label) -> item(key = "flt$f") { PillButton(label, { yt.setFilterAndSearch(f) }, selected = yt.searchFilter == f, compact = true) } }
                }
            }
            item(key = "res-title") { SectionTitle(if (yt.searching) "Searching…" else "Results for \"${yt.query}\"", side) }
            // The day's searches are used up: the YouTube app can still search (not from kids' profiles).
            if (yt.usedUp && !yt.searching && yt.results.isEmpty() && yt.query.isNotBlank() && !kids) item(key = "res-app") {
                Row(Modifier.padding(horizontal = side)) { PillButton("▶ Search for it in the YouTube app", { vm.searchInYouTubeApp(yt.query) }, compact = true) }
            }
            videoGrid(vm, "r", yt.results, cols, side, narrow)
            return@LazyColumn
        }

        when (yt.tab) {
            "subs" -> {
                if (!yt.signedIn) {
                    item(key = "subs-out") {
                        Column(Modifier.padding(horizontal = side)) {
                            Text("Sign in to YouTube to see the channels you subscribe to and their newest videos.", color = TunerColors.TextSecondary, fontSize = 15.sp)
                            Spacer(Modifier.height(8.dp))
                            if (yt.canSignIn && code == null) PillButton("Sign in to YouTube", { yt.signIn() }, compact = true)
                        }
                    }
                } else {
                    if (yt.subs.isNotEmpty()) item(key = "bubbles") { ChannelBubbles(vm, side, "Your channels (most watched first)") }
                    if (yt.live.isNotEmpty()) item(key = "s-live") { VideoRow(vm, "● Live now", yt.live, side, cardW, narrow) }
                    item(key = "s-title") {
                        Row(Modifier.padding(horizontal = side), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Header(if (yt.feed.isEmpty() && yt.loadingFeed) "Loading your subscriptions…" else "Newest from your subscriptions", narrow)
                            PillButton(if (yt.loadingFeed) "Updating…" else "↻ Update", { yt.loadFeed(force = true) }, compact = true)
                            PillButton(if (yt.hideWatched) "✓ Hiding watched" else "Hide watched", { yt.toggleHideWatched() }, selected = yt.hideWatched, compact = true)
                        }
                    }
                    val shown = if (yt.hideWatched) yt.feed.filter { !yt.isWatched(it.id) } else yt.feed
                    if (shown.isEmpty() && yt.feed.isNotEmpty()) item(key = "s-all-seen") {
                        Text("You've watched everything new – nice.", color = TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = side))
                    }
                    videoGrid(vm, "f", shown, cols, side, narrow)
                }
            }
            "library" -> {
                val watched = yt.history.take(30).map { it.video }
                if (yt.queue.isNotEmpty()) item(key = "l-queue") { QueueRow(vm, side, cardW, narrow) }
                if (watched.isNotEmpty()) item(key = "l-hist") { VideoRow(vm, "Recently watched", watched, side, cardW, narrow, details = false) }
                if (yt.later.isNotEmpty()) item(key = "l-later") {
                    VideoRow(vm, "Watch later (${yt.later.size})", yt.later.take(30), side, cardW, narrow) {
                        PillButton("▶ Play all", { yt.later.firstOrNull()?.let { vm.playYouTube(it, yt.later) } }, compact = true)
                        PillButton("See all", { vm.openYouTubeLater() }, compact = true)
                    }
                }
                if (yt.liked.isNotEmpty()) item(key = "l-liked") {
                    VideoRow(vm, "Liked videos", yt.liked, side, cardW, narrow) {
                        PillButton("▶ Play all", { yt.liked.firstOrNull()?.let { vm.playYouTube(it, yt.liked) } }, compact = true)
                    }
                }
                if (yt.playlists.isNotEmpty()) item(key = "l-pl") {
                    Column {
                        SectionTitle("Your playlists", side)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = side)) {
                            items(yt.playlists.size, key = { "pl" + yt.playlists[it].id }) { i ->
                                Box(Modifier.width(cardW)) { PlaylistCard(vm, yt.playlists[i], narrow) }
                            }
                        }
                    }
                }
                if (yt.recentSearches.isNotEmpty()) item(key = "l-recent") {
                    Column {
                        SectionTitle("Recent searches", side)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = side)) {
                            items(yt.recentSearches.size, key = { "rs" + yt.recentSearches[it] }) { i ->
                                val q = yt.recentSearches[i]
                                PillButton("🕘 $q", { yt.search(q, kids) }, compact = true)
                            }
                            item(key = "rs-clear") { PillButton("Clear", { yt.clearRecentSearches() }, compact = true) }
                        }
                    }
                }
                item(key = "l-settings") {
                    Column {
                        SectionTitle("Settings", side)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = side)) {
                            item { PillButton("Play in: " + vm.ytPlayInLabel, { vm.cycleYtPlayIn() }, compact = true) }
                            item { PillButton("Quality: " + qualityLabel(yt.quality), { yt.cycleQuality() }, compact = true) }
                            item { PillButton(if (yt.autoplay) "Autoplay: on" else "Autoplay: off", { yt.toggleAutoplay() }, selected = yt.autoplay, compact = true) }
                            item { PillButton(if (yt.skipSponsors) "Skip sponsors: on" else "Skip sponsors: off", { yt.toggleSkipSponsors() }, selected = yt.skipSponsors, compact = true) }
                            item { PillButton(if (vm.ytCaptions) "CC Subtitles: on" else "CC Subtitles: off", { vm.toggleYouTubeCaptions() }, selected = vm.ytCaptions, compact = true) }
                        }
                        // YouTube's free daily allowance: each search is 1% of it (see YouTubeBudget).
                        if (yt.canSearch) Text(
                            yt.budgetLabel(), color = TunerColors.TextSecondary, fontSize = 13.sp,
                            modifier = Modifier.padding(start = side, end = side, top = 8.dp),
                        )
                    }
                }
            }
            "explore" -> {
                val open = yt.exploreOpen
                when {
                    !yt.canSearch -> item(key = "ex-none") {
                        Text("Exploring YouTube needs the YOUTUBE_KEY secret (see README › YouTube), or sign in to YouTube.", color = TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = side))
                    }
                    open == null -> {
                        val cats = yt.exploreCategories(kids)
                        item(key = "ex-title") { SectionTitle(if (yt.history.isEmpty()) "Explore" else "Explore – the kinds of video you watch most come first", side) }
                        val rows = cats.chunked(tileCols)
                        items(rows.size, key = { "exr" + rows[it].first().id }) { r ->
                            Row(Modifier.padding(horizontal = side), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (c in rows[r]) Box(Modifier.weight(1f)) {
                                    CategoryTile(c, yt.isPinned(c), tileFocus.getOrPut(c.id) { FocusRequester() }, narrow) {
                                        lastCategory = c.id
                                        yt.openCategory(c, kids)
                                    }
                                }
                                repeat(tileCols - rows[r].size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    else -> {
                        item(key = "ex-head-" + open.id) { CategoryHeader(vm, open, side, categoryBack, narrow) }
                        yt.exploreRowsFor(open, kids).forEach { (row, title) ->
                            item(key = "ex-" + open.id + "-" + row) { ExploreRowView(vm, open, row, title, kids, side, cardW, narrow) }
                        }
                    }
                }
            }
            else -> {
                val carryOn = yt.history.filter { it.unfinished }.take(10).map { it.video }
                val watchedIds = yt.history.map { it.video.id }.toSet()
                val now = System.currentTimeMillis()
                val featured: Pair<YouTube.Video, String>? = yt.live.firstOrNull()?.let { it to "● LIVE NOW" }
                    ?: yt.feed.firstOrNull { it.id !in watchedIds && now - it.publishedAt < 3 * 86_400_000L }?.let { it to "NEW FROM YOUR SUBSCRIPTIONS" }
                    ?: yt.recommended.firstOrNull { it.id !in watchedIds }?.let { it to "RECOMMENDED FOR YOU" }
                    ?: yt.trending.firstOrNull()?.let { it to "TRENDING IN THE UK" }
                featured?.let { (v, label) -> item(key = "hero") { FeaturedVideo(vm, v, label, side, narrow) } }
                if (yt.live.isNotEmpty()) item(key = "h-live") { VideoRow(vm, "● Live now on your channels", yt.live, side, cardW, narrow) }
                if (yt.queue.isNotEmpty()) item(key = "h-queue") { QueueRow(vm, side, cardW, narrow) }
                if (carryOn.isNotEmpty()) item(key = "h-carry") { VideoRow(vm, "Carry on watching", carryOn, side, cardW, narrow, details = false) }
                // The channels you watch most, straight to their videos.
                if (yt.signedIn && yt.subs.isNotEmpty() && yt.knowsFavourites) item(key = "h-yours") { ChannelBubbles(vm, side, "Your channels", max = 20) }
                if (yt.recommended.isNotEmpty()) item(key = "h-recs") { VideoRow(vm, "Recommended for you", yt.recommended, side, cardW, narrow, recommended = true) }
                yt.because.forEach { b ->
                    val videos = b.videos.filter { yt.keep(it) && it.id !in watchedIds }
                    if (videos.size >= 3) item(key = "h-bec" + b.of.id) { VideoRow(vm, "Because you watched ${b.of.title.take(50).trim()}${if (b.of.title.length > 50) "…" else ""}", videos, side, cardW, narrow, recommended = true) }
                }
                if (yt.signedIn && yt.feed.isNotEmpty()) item(key = "h-feed") {
                    VideoRow(vm, "New from your subscriptions", yt.feed.take(20), side, cardW, narrow) {
                        PillButton("See all", { yt.tab = "subs" }, compact = true)
                    }
                }
                if (yt.canSearch) item(key = "h-trend") {
                    Column {
                        SectionTitle("Trending in the UK", side)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = side)) {
                            val topics = YouTube.TOPICS.filter { !kids || it.first != "25" }
                            items(topics.size, key = { "tp" + topics[it].first }) { i ->
                                val (id, label) = topics[i]
                                PillButton(label, { yt.loadTrending(id, kids) }, selected = yt.trendingTopic == id, compact = true)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (yt.trending.isEmpty()) {
                            Text(if (yt.loadingTrending) "Loading…" else "Nothing here right now", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = side))
                        } else VideoCards(vm, yt.trending, side, cardW, narrow, "t")
                    }
                }
                // Categories pinned from Explore: each one's trending (or most popular) row.
                if (yt.canSearch) YouTubeExplore.forProfile(kids).filter { yt.isPinned(it) }.forEach { c ->
                    item(key = "h-pin" + c.id) {
                        ExploreRowView(vm, c, "trend", c.label, kids, side, cardW, narrow) {
                            PillButton("More ›", {
                                lastCategory = c.id
                                yt.tab = "explore"
                                yt.openCategory(c, kids)
                            }, compact = true)
                        }
                    }
                }
                if (yt.later.isNotEmpty()) item(key = "h-later") {
                    VideoRow(vm, "Watch later", yt.later.take(20), side, cardW, narrow) {
                        PillButton("▶ Play all", { yt.later.firstOrNull()?.let { vm.playYouTube(it, yt.later) } }, compact = true)
                    }
                }
                if (!yt.signedIn) item(key = "h-hint") {
                    Text(
                        "Sign in to YouTube to see your subscriptions, what's live on your channels, liked videos and playlists. Hold OK on a video for Watch later, its channel and more.",
                        color = TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = side),
                    )
                }
            }
        }
    }

    // BACK inside a category: back to all of them (not out of YouTube).
    androidx.activity.compose.BackHandler(enabled = yt.tab == "explore" && yt.exploreOpen != null && yt.query.isBlank() && yt.results.isEmpty()) {
        yt.closeCategory()
    }
    if (typing) {
        TextInputDialog(
            title = "Search YouTube",
            initial = yt.query,
            label = "Search",
            suggest = { yt.suggest(it) },
            onDismiss = { typing = false },
        ) {
            typing = false
            yt.search(it, kids)
        }
    }
    YouTubeVideoMenu(vm)
}

/** One of Explore's categories: its icon and name (📌 when it's pinned to Home). */
@Composable
private fun CategoryTile(c: YouTubeExplore.Category, pinned: Boolean, focus: FocusRequester, narrow: Boolean, onClick: () -> Unit) {
    val icon = remember(c.icon) { Glyphs.split(c.icon).first }
    FocusSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(if (narrow) 72.dp else 92.dp).focusRequester(focus),
        baseColor = TunerColors.Panel,
        shape = RoundedCornerShape(14.dp),
    ) { focused ->
        Row(Modifier.fillMaxSize().padding(horizontal = if (narrow) 12.dp else 18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) androidx.compose.material3.Icon(
                icon, contentDescription = null, tint = if (focused) Color.White else Color(0xFFFF4D5E), modifier = Modifier.size(if (narrow) 26.dp else 34.dp),
            )
            Spacer(Modifier.width(if (narrow) 10.dp else 14.dp))
            Text(c.label, color = Color.White, fontSize = if (narrow) 15.sp else 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (pinned) Text("📌", fontSize = 14.sp)
        }
    }
}

/** The top of a category's page: its name, back to all of them, Long videos, and pinning it to Home. */
@Composable
private fun CategoryHeader(vm: TunerViewModel, c: YouTubeExplore.Category, side: Dp, back: FocusRequester, narrow: Boolean) {
    val yt = vm.youtube
    Column(Modifier.padding(horizontal = side)) {
        Text(c.label, color = Color.White, fontSize = if (narrow) 22.sp else 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "back") { PillButton("◀ All categories", { yt.closeCategory() }, Modifier.focusRequester(back), compact = true) }
            if (!c.long) item(key = "long") { PillButton(if (yt.exploreLong) "✓ Long videos" else "Long videos", { yt.toggleExploreLong() }, selected = yt.exploreLong, compact = true) }
            item(key = "pin") { PillButton(if (yt.isPinned(c)) "📌 On YouTube's Home" else "📌 Pin to Home", { yt.togglePin(c) }, selected = yt.isPinned(c), compact = true) }
        }
        Text(
            "Rows further down each use one YouTube search the first time today (about 1% of the day's allowance), then they're kept.",
            color = TunerColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * One row of a category (or a category pinned to Home). It asks YouTube only once it's on screen,
 * so rows you don't scroll down to cost nothing; "yours" never asks.
 */
@Composable
private fun ExploreRowView(
    vm: TunerViewModel,
    c: YouTubeExplore.Category,
    row: String,
    title: String,
    kids: Boolean,
    side: Dp,
    cardW: Dp,
    narrow: Boolean,
    buttons: (@Composable () -> Unit)? = null,
) {
    val yt = vm.youtube
    LaunchedEffect(c.id, row, kids) { yt.loadExploreRow(c, row, kids) }
    val found = yt.exploreRows[yt.exploreKey(c, row, kids)]
    val all = if (row == "yours") remember(c.id, yt.feed, yt.liked, yt.later, yt.history, yt.recommended) { yt.exploreFromYours(c) } else found?.videos.orEmpty()
    val videos = if (yt.exploreLong && yt.exploreOpen?.id == c.id) YouTubeExplore.longOnly(all) else all
    when {
        videos.isNotEmpty() -> VideoRow(vm, title, videos, side, cardW, narrow) {
            PillButton("▶ Play all", { vm.playYouTube(videos.first(), videos) }, compact = true)
            buttons?.invoke()
        }
        // Nothing of yours in it: no row at all.
        row == "yours" -> Unit
        else -> Column {
            Row(Modifier.padding(start = side, end = side, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                buttons?.invoke()
            }
            Text(
                found?.failed ?: when {
                    found == null || found.loading -> "Loading…"
                    all.isNotEmpty() -> "No long videos here"
                    else -> "Nothing here right now"
                },
                color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = side),
            )
        }
    }
}

internal fun qualityLabel(q: String): String = when (q) {
    "1080" -> "1080p"
    "720" -> "720p"
    else -> "Auto"
}

@Composable
private fun SectionTitle(text: String, side: Dp) {
    Text(text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = side, end = side, top = 6.dp, bottom = 8.dp))
}

/** A row of videos you scroll sideways, with its title (and any buttons beside it). */
@Composable
internal fun VideoRow(
    vm: TunerViewModel,
    title: String,
    videos: List<YouTube.Video>,
    side: Dp,
    cardW: Dp,
    narrow: Boolean,
    details: Boolean = true,
    recommended: Boolean = false,
    buttons: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(Modifier.padding(start = side, end = side, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            buttons?.invoke()
        }
        VideoCards(vm, videos, side, cardW, narrow, title, details, recommended)
    }
}

@Composable
private fun VideoCards(
    vm: TunerViewModel,
    videos: List<YouTube.Video>,
    side: Dp,
    cardW: Dp,
    narrow: Boolean,
    keyPrefix: String,
    details: Boolean = true,
    recommended: Boolean = false,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = side)) {
        items(videos.size, key = { keyPrefix + videos[it].id }) { i ->
            VideoCard(vm, videos[i], narrow, videos, recommended = recommended, details = details, modifier = Modifier.width(cardW))
        }
    }
}

/** Videos in rows of [cols] (search results, your subscriptions' feed). */
private fun androidx.compose.foundation.lazy.LazyListScope.videoGrid(
    vm: TunerViewModel,
    prefix: String,
    videos: List<YouTube.Video>,
    cols: Int,
    side: Dp,
    narrow: Boolean,
) {
    val rows = videos.chunked(cols)
    items(rows.size, key = { prefix + "row" + rows[it].first().id }) { r ->
        Row(Modifier.padding(horizontal = side), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (v in rows[r]) Box(Modifier.weight(1f)) { VideoCard(vm, v, narrow, videos, details = true) }
            repeat(cols - rows[r].size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** The big video at the top of Home: picture, title, and Play / About / Watch later. */
@Composable
private fun FeaturedVideo(vm: TunerViewModel, v: YouTube.Video, label: String, side: Dp, narrow: Boolean) {
    val yt = vm.youtube
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(m.aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF0B0E12))) {
            val big = v.thumb?.replace("hqdefault", "maxresdefault")?.replace("mqdefault", "maxresdefault")
            AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (!com.titanejstudios.tuner.data.Lite.on && big != null && big != v.thumb) {
                AsyncImage(model = big, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
    val words: @Composable () -> Unit = {
        Column {
            Text(
                label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xE6FF0033)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(v.title, color = Color.White, fontSize = if (narrow) 20.sp else 26.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                listOf(v.channel, YouTube.viewsLabel(v.views), YouTube.age(v.publishedAt), if (v.seconds > 0) clock(v.seconds * 1000L) else "").filter { it.isNotBlank() }.joinToString("  ·  "),
                color = TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { PillButton("▶ Play", { vm.playYouTube(v, listOf(v)) }) }
                if (v.live != "live") item { PillButton("ℹ About", { vm.openYouTubeVideo(v) }) }
                item { PillButton(if (yt.isLater(v.id)) "🕘 In Watch later" else "🕘 Watch later", { vm.toggleYouTubeLater(v) }, selected = yt.isLater(v.id)) }
            }
        }
    }
    if (narrow) {
        Column(Modifier.padding(horizontal = side)) {
            picture(Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            words()
        }
    } else {
        Row(Modifier.padding(horizontal = side).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            picture(Modifier.fillMaxWidth(0.48f))
            Spacer(Modifier.width(28.dp))
            words()
        }
    }
}

/** Your queue ("Play next"): plays after whatever you're watching, or from here. */
@Composable
private fun QueueRow(vm: TunerViewModel, side: Dp, cardW: Dp, narrow: Boolean) {
    val yt = vm.youtube
    VideoRow(vm, "Your queue (${yt.queue.size})", yt.queue, side, cardW, narrow) {
        PillButton("▶ Play queue", { yt.queue.firstOrNull()?.let { vm.playYouTube(it, yt.queue) } }, compact = true)
        PillButton("Clear", { yt.clearQueue() }, compact = true)
    }
}

/**
 * Your subscribed channels' pictures, the ones you watch most first; a red dot on any that have
 * uploaded since you last looked.
 */
@Composable
private fun ChannelBubbles(vm: TunerViewModel, side: Dp, title: String, max: Int = Int.MAX_VALUE) {
    val yt = vm.youtube
    val list = remember(yt.subs, yt.feed, yt.history) { yt.favouriteChannels().take(max) }
    Column {
        SectionTitle(title, side)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = side)) {
            items(list.size, key = { "sub" + list[it].id }) { i ->
                val c = list[i]
                val fresh = yt.hasNew(c.id)
                FocusSurface(onClick = { vm.openYouTubeSubscription(c) }, memoryKey = "ytsub|${c.id}", shape = RoundedCornerShape(14.dp)) { focused ->
                    Column(Modifier.width(96.dp).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Box(
                                Modifier.size(76.dp).clip(CircleShape).background(TunerColors.Panel)
                                    .then(if (focused) Modifier.border(3.dp, Color.White, CircleShape) else Modifier),
                            ) {
                                if (c.thumb != null) AsyncImage(model = c.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                            if (fresh) Box(Modifier.align(Alignment.TopEnd).size(16.dp).clip(CircleShape).background(Color(0xFFFF0033)).border(2.dp, Color.Black, CircleShape))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            c.title, color = if (focused || fresh) Color.White else TunerColors.TextSecondary, fontSize = 12.sp,
                            fontWeight = if (fresh) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// ---------------- A video's own page ----------------

/** What a video is about (description, views), with Play, Watch later, its channel, and videos like it. */
@Composable
fun YouTubeVideoScreen(vm: TunerViewModel) {
    val yt = vm.youtube
    val d = yt.details
    if (d == null) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val v = d.video
    val narrow = narrowScreen()
    val side = if (narrow) 10.dp else 56.dp
    val cardW = if (narrow) 210.dp else 290.dp
    val playFocus = remember { FocusRequester() }
    var full by remember(v.id) { mutableStateOf(false) }
    var allComments by remember(v.id) { mutableStateOf(false) }
    LaunchedEffect(v.id) {
        delay(80)
        runCatching { playFocus.requestFocus() }
    }
    val resume = yt.resumeAt(v.id)
    val queue = listOf(v) + yt.moreFromChannel
    LazyColumn(
        Modifier.fillMaxSize().skyBackground(),
        contentPadding = PaddingValues(top = if (narrow) 12.dp else 28.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "top") {
            val picture: @Composable (Modifier) -> Unit = { m ->
                Box(m.aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF0B0E12))) {
                    if (v.thumb != null) AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (v.seconds > 0) Text(
                        clock(v.seconds * 1000L), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            val words: @Composable () -> Unit = {
                Column {
                    Text(v.title, color = Color.White, fontSize = if (narrow) 20.sp else 26.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOf(v.channel, YouTube.viewsLabel(d.views), YouTube.age(v.publishedAt), if (d.likes > 0) "👍 " + YouTube.viewsLabel(d.likes).removeSuffix(" views") else "")
                            .filter { it.isNotBlank() }.joinToString("  ·  "),
                        color = TunerColors.TextSecondary, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { PillButton(if (resume > 0f) "▶ Carry on from ${clock((resume * 1000).toLong())}" else "▶ Play", { vm.playYouTube(v, queue) }, Modifier.focusRequester(playFocus)) }
                        item { PillButton(if (yt.isLater(v.id)) "🕘 In Watch later" else "🕘 Watch later", { vm.toggleYouTubeLater(v) }, selected = yt.isLater(v.id)) }
                        if (yt.canSignIn && !vm.activeProfile.kids) {
                            val rated = yt.ratedVideo?.takeIf { it.video == v.id }
                            item { PillButton(if (rated?.liked == true) "👍 Liked" else "👍 Like", { vm.likeYouTube(v) }, selected = rated?.liked == true) }
                            if (v.channelId != null) item { PillButton(if (rated?.subscribed == true) "✓ Subscribed" else "➕ Subscribe", { vm.subscribeYouTube(v) }, selected = rated?.subscribed == true) }
                        }
                        if (v.channel.isNotBlank()) item { PillButton("📺 ${v.channel.take(24)}", { vm.openYouTubeChannel(v) }) }
                        if (vm.isPhone && vm.link.linked) item { PillButton("📺 Watch on TV", { vm.sendYouTubeToTv(v) }) }
                        if (!vm.activeProfile.kids) item { PillButton("Open in YouTube app", { vm.watchInYouTubeApp(v.id) }) }
                    }
                }
            }
            if (narrow) {
                Column(Modifier.padding(horizontal = side)) {
                    picture(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    words()
                }
            } else {
                Row(Modifier.padding(horizontal = side).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    picture(Modifier.fillMaxWidth(0.42f))
                    Spacer(Modifier.width(28.dp))
                    words()
                }
            }
        }
        item(key = "about") {
            val text = d.description.trim()
            when {
                yt.detailsLoading && text.isEmpty() -> Text("Loading…", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = side))
                text.isNotEmpty() -> FocusSurface(onClick = { full = !full }, baseColor = TunerColors.Panel, modifier = Modifier.padding(horizontal = side).fillMaxWidth()) { focused ->
                    Column(Modifier.padding(16.dp)) {
                        Text(text, color = Color.White, fontSize = 14.sp, maxLines = if (full) 60 else 5, overflow = TextOverflow.Ellipsis)
                        Text(if (full) "OK: show less" else "OK: show the whole description", color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                else -> Unit
            }
        }
        if (yt.moreFromChannel.isNotEmpty()) {
            item(key = "more") { VideoRow(vm, "More from ${v.channel}", yt.moreFromChannel, side, cardW, narrow) }
            if (v.channelId != null && !vm.youTubeApprovedOnly) item(key = "more-all") {
                Row(Modifier.padding(horizontal = side)) {
                    PillButton("See all from ${v.channel} ›", { vm.openYouTubeChannel(v) }, compact = true)
                }
            }
        }
        if (yt.related.isNotEmpty()) item(key = "like") { VideoRow(vm, "More like this", yt.related, side, cardW, narrow) }
        else if (yt.canSearch) item(key = "like-ask") {
            Row(Modifier.padding(horizontal = side), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(if (yt.loadingRelated) "Looking…" else "🔍 Find more like this", { yt.loadRelated(vm.activeProfile.kids) }, compact = true)
                if (yt.relatedNone) Text("Nothing similar found", color = TunerColors.TextSecondary, fontSize = 14.sp)
            }
        }
        // Top comments (never for kids: they aren't even fetched).
        val comments = if (vm.activeProfile.kids) null else yt.comments
        if (comments != null) {
            item(key = "c-title") { SectionTitle(if (comments.isEmpty()) "No comments (or they're turned off)" else "Top comments", side) }
            val shown = comments.take(if (allComments) comments.size else 5)
            items(shown.size, key = { "c$it" }) { i -> CommentCard(shown[i], Modifier.padding(horizontal = side)) }
            if (comments.size > shown.size) item(key = "c-more") {
                Row(Modifier.padding(horizontal = side)) { PillButton("Show ${comments.size - shown.size} more comments", { allComments = true }, compact = true) }
            }
        }
    }
    YouTubeVideoMenu(vm)
}
