package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.integrations.YouTube
import com.titanejstudios.tuner.integrations.YouTubeLike
import com.titanejstudios.tuner.openYouTubeMenu
import kotlinx.coroutines.delay

// ---------------- Under the player's buttons (▼ ▼): videos to watch next, while this one plays ----------------

/** A titled row of videos. */
internal class MoreRow(val title: String, val videos: List<YouTube.Video>)

/**
 * The player's rows: like this one, more from its channel, and your recommendations. A kids' profile
 * on "only channels I pick" gets videos from those channels, and nothing that's searched for.
 */
@Composable
internal fun PlayerMoreVideos(
    vm: TunerViewModel,
    video: YouTube.Video,
    browsing: Boolean,
    restorer: FocusRestorer,
    onBrowsing: (Boolean) -> Unit,
    onPlay: (YouTube.Video, List<YouTube.Video>) -> Unit,
) {
    val yt = vm.youtube
    val kids = vm.activeProfile.kids
    val pickedOnly = vm.youTubeApprovedOnly
    // null: not looked for yet. Looked for only once you move down to them (each look is a YouTube search).
    var related by remember(video.id) { mutableStateOf(if (pickedOnly) emptyList() else yt.cachedRelated(video.id, kids)) }
    var channel by remember(video.id) { mutableStateOf<List<YouTube.Video>>(emptyList()) }
    LaunchedEffect(video.id) {
        if (!pickedOnly || video.channelId in vm.activeProfile.ytChannelIds) channel = yt.fromChannelOf(video)
    }
    // On a phone there's no "moving down": opening the rows is asking for them.
    val wanted = browsing || vm.isPhone
    // What sort of video this is: your recommendations are kept to the same sort while it plays.
    var of by remember(video.id) { mutableStateOf(video) }
    LaunchedEffect(video.id) { if (!pickedOnly) of = yt.withKind(video) }
    LaunchedEffect(video.id, wanted) {
        if (wanted && related == null) related = yt.relatedTo(video, kids)
    }
    val seen = yt.history.map { it.video.id }.toSet()
    fun fit(l: List<YouTube.Video>) = l.filter { it.id != video.id && yt.keep(it) }
    val rows = buildList {
        related?.let { add(MoreRow("Related videos", fit(it))) }
        add(MoreRow("More from ${video.channel}", YouTubeLike.withoutSameSong(fit(channel), of)))
        if (pickedOnly) add(MoreRow("More to watch", fit(yt.approvedFeed)))
        else add(MoreRow("Recommended for you", YouTubeLike.sameKind(fit(yt.recommended), of).filter { it.id !in seen }))
    }.filter { it.videos.isNotEmpty() }
    MoreVideos(rows, finding = related == null, browsing, tall = !vm.isPhone, restorer, onBrowsing, onPlay) { vm.openYouTubeMenu(it, true) }
}

/**
 * The rows themselves. Closed up, the top of them shows under the buttons; they open when the
 * highlight moves in. While [finding], a "Related videos" bar holds the place (moving onto it is
 * what starts the search), and the highlight goes on to the first video once they're in.
 */
@Composable
internal fun MoreVideos(
    rows: List<MoreRow>,
    finding: Boolean,
    browsing: Boolean,
    tall: Boolean,
    restorer: FocusRestorer,
    onBrowsing: (Boolean) -> Unit,
    onPlay: (YouTube.Video, List<YouTube.Video>) -> Unit,
    onMenu: (YouTube.Video) -> Unit,
) {
    val first = remember { FocusRequester() }
    var onBar by remember { mutableStateOf(false) }
    // The bar stays for a moment after they're found, so the highlight has somewhere to come from.
    var bar by remember { mutableStateOf(finding) }
    LaunchedEffect(finding) {
        if (finding) {
            bar = true
            return@LaunchedEffect
        }
        if (onBar && rows.isNotEmpty()) {
            delay(120)
            runCatching { first.requestFocus() }
            delay(60)
        }
        // Nothing at all found: the bar says so (and keeps the highlight).
        if (rows.isNotEmpty()) bar = false
    }
    if (rows.isEmpty() && !bar) return
    LazyColumn(
        Modifier.fillMaxWidth().padding(top = 12.dp)
            .height(if (!tall) 190.dp else if (browsing) 330.dp else 84.dp)
            .onFocusChanged { onBrowsing(it.hasFocus) },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (bar) item(key = "bar") {
            FocusSurface(
                onClick = {}, onFocused = { onBar = true }, baseColor = TunerColors.Panel,
                modifier = Modifier.onFocusChanged { if (!it.hasFocus) onBar = false }.focusProperties { canFocus = finding || rows.isEmpty() || onBar },
            ) {
                Text(
                    if (finding && browsing) "Finding related videos…" else if (!finding && rows.isEmpty()) "Nothing similar found" else "▼ Related videos",
                    color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        items(rows.size, key = { rows[it].title }) { r ->
            val row = rows[r]
            Column {
                Text(row.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(row.videos.size, key = { row.videos[it].id }) { i ->
                        val v = row.videos[i]
                        val key = "${row.title}|${v.id}"
                        val mod = (if (r == 0 && i == 0) Modifier.focusRequester(first) else Modifier).then(restorer.mod(key))
                        MoreCard(v, 200.dp, mod, { restorer.key = key; onMenu(v) }) { onPlay(v, row.videos) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreCard(v: YouTube.Video, width: Dp, modifier: Modifier, onMenu: () -> Unit, onPlay: () -> Unit) {
    FocusSurface(onClick = onPlay, onLongClick = onMenu, baseColor = TunerColors.Panel, modifier = modifier.width(width)) { focused ->
        // (White washes out on a pale highlight.)
        val ink = if (focused) TunerColors.wordsOn(TunerColors.Accent) else Color.White
        Column(Modifier.fillMaxWidth().padding(if (focused) 4.dp else 0.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0E12))) {
                if (v.thumb != null) AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                val corner = if (v.live == "live") "● LIVE" else if (v.seconds > 0) clock(v.seconds * 1000L) else null
                if (corner != null) Text(
                    corner, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).clip(RoundedCornerShape(4.dp))
                        .background(if (v.live == "live") Color(0xFFE5243B) else Color(0xCC000000)).padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            Text(v.title, color = ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
            Text(v.channel, color = if (focused) ink else TunerColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp))
        }
    }
}

/** One comment on a video's page: OK shows all of a long one. */
@Composable
internal fun CommentCard(c: YouTube.Comment, modifier: Modifier = Modifier) {
    var full by remember(c) { mutableStateOf(false) }
    FocusSurface(onClick = { full = !full }, baseColor = TunerColors.Panel, modifier = modifier.fillMaxWidth()) { focused ->
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(
                listOf(c.author, YouTube.age(c.at), if (c.likes > 0) "👍 " + YouTube.viewsLabel(c.likes).removeSuffix(" views") else "", if (c.replies > 0) "${c.replies} ${if (c.replies == 1) "reply" else "replies"}" else "")
                    .filter { it.isNotBlank() }.joinToString("  ·  "),
                color = if (focused) TunerColors.wordsOn(TunerColors.Accent) else TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(c.text, color = if (focused) TunerColors.wordsOn(TunerColors.Accent) else Color.White, fontSize = 14.sp, maxLines = if (full) 40 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
    }
}
