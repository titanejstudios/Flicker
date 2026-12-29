package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.titanejstudios.tuner.LikePick
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.chooseLikePick
import com.titanejstudios.tuner.closeActor
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.data.tidyEpisodeTitle
import com.titanejstudios.tuner.episodePlace
import com.titanejstudios.tuner.heroInfo
import com.titanejstudios.tuner.heroRatingText
import com.titanejstudios.tuner.inMyList
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.loadShow
import com.titanejstudios.tuner.moreLikeThis
import com.titanejstudios.tuner.openActor
import com.titanejstudios.tuner.playShowEpisode
import com.titanejstudios.tuner.showWatched
import com.titanejstudios.tuner.toggleMyList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

// A show on Silo, Jellyfin or Emby: its artwork and details, what to play, and its episodes.

/** "27 min", "1 hr 5 min" ("27:00" looked like a time of day). */
internal fun minutesText(ms: Long): String {
    val m = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
    return if (m < 60) "$m min" else "${m / 60} hr" + (if (m % 60 > 0) " ${m % 60} min" else "")
}

/** "14 min left", or null when it isn't known (or hasn't been started). */
internal fun leftText(positionMs: Long, durationMs: Long): String? =
    if (positionMs <= 0 || durationMs <= positionMs) null else minutesText(durationMs - positionMs) + " left"

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "2026-11-03" → "3 Nov 2026" (null if it isn't a date). */
internal fun airedText(date: String?): String? {
    val p = date?.split('-')?.takeIf { it.size == 3 } ?: return null
    val month = p[1].toIntOrNull()?.let { MONTHS.getOrNull(it - 1) } ?: return null
    val day = p[2].toIntOrNull() ?: return null
    return if (p[0].length == 4 && p[0].all { it.isDigit() }) "$day $month ${p[0]}" else null
}

/** What the top of the page says about the show. */
internal class ShowFacts(
    val title: String,
    val certificate: String? = null,
    /** "2026 · IMDb 7.4 · Comedy, Travel". */
    val line: String = "",
    val overview: String? = null,
    val picture: String? = null,
    /** Keeps the picture under this name (Silo's links change). */
    val pictureKey: String? = null,
)

/** One episode's row. */
internal class ShowRow(
    val key: Int,
    val title: String,
    /** "27 min · 3 Nov 2026 · 14 min left". */
    val line: String,
    val overview: String?,
    val image: String?,
    val imageKey: String?,
    val done: Boolean,
    /** How far through it you are (null: not part-way). */
    val progress: Float?,
    val memoryKey: String,
    val onClick: () -> Unit,
    val onLongClick: (() -> Unit)?,
)

/** The show's own details, from its server first and TMDB for whatever's missing. */
private class ShowDetails(val server: MediaServer.Item?, val info: Tmdb.Info?, val ready: Boolean)

@Composable
private fun rememberShowDetails(vm: TunerViewModel, show: MediaServer.Item): ShowDetails {
    var details by remember(show.serverId, show.id) { mutableStateOf(ShowDetails(null, null, false)) }
    LaunchedEffect(show.serverId, show.id) {
        val server = vm.media.server(show.serverId)?.let { s ->
            withTimeoutOrNull(12_000) { withContext(Dispatchers.IO) { runCatching { vm.media.itemNow(s, show.id) }.getOrNull() } }
        }
        details = ShowDetails(server, null, false)
        // (The server's year, not the one on [show]: that can be the episode's you came from.)
        val info = withTimeoutOrNull(15_000) { vm.heroInfo(show.name + (server?.year?.let { " ($it)" } ?: ""), true) }
        details = ShowDetails(server, info, true)
    }
    return details
}

/** A series on Silo, Jellyfin or Emby. */
@Composable
fun MediaShowScreen(vm: TunerViewModel) {
    val media = vm.media
    val show = media.show ?: return CenterMessage("No series open")
    val eps = media.episodes
    val kids = vm.activeProfile.kids
    // The show wherever you have it, with your place in it.
    val page = rememberShowPage(vm, remember(eps) { eps.takeIf { it.isNotEmpty() }?.let { l -> ShowCopies(show.name, show.year?.toString(), null, null, listOf(show), serverEps = mapOf(show.serverId to l)) } },
        { c -> c.servers.any { it.serverId == show.serverId && it.id == show.id } }) {
        vm.loadShow(show.name, show.year?.toString(), server = show, keepFirst = true)
    }
    val copies = page.copies
    val details = rememberShowDetails(vm, show)
    val info = details.info

    val seasons = copies?.seasons.orEmpty()
    var picked by rememberSaveable(show.id) { mutableStateOf<Int?>(null) }
    val upTo = page.next?.key
    val season = picked?.takeIf { it in seasons } ?: upTo?.let { ShowCopies.seasonOf(it) } ?: seasons.firstOrNull() ?: 1

    // Dates, plots and pictures the server doesn't have.
    var tmdbEps by remember(info?.id, season) { mutableStateOf<Map<Int, Tmdb.EpisodeFacts>>(emptyMap()) }
    LaunchedEffect(info?.id, season) {
        val id = info?.id?.takeIf { it > 0 } ?: return@LaunchedEffect
        val key = vm.tmdbKey ?: return@LaunchedEffect
        tmdbEps = withContext(Dispatchers.IO) { runCatching { Tmdb.seasonEpisodes(key, id, season) }.getOrDefault(emptyMap()) }
    }
    // Silo gives an episode with no picture the show's poster: the same one on several of them.
    val posters = remember(eps, show.image) { eps.mapNotNull { it.image }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys + listOfNotNull(show.image) }

    var menuFor by remember { mutableStateOf<MediaServer.Item?>(null) }
    var watchedMenu by remember { mutableStateOf(false) }
    val restorer = rememberFocusRestorer()

    val rows = remember(page, season, tmdbEps, posters, vm.showCopies) {
        val c = copies ?: return@remember emptyList()
        c.keys.filter { ShowCopies.seasonOf(it) == season }.map { key ->
            val own = c.onServer(show.serverId, key)
            val any = own ?: c.servers.firstNotNullOfOrNull { c.onServer(it.serverId, key) }
            val mark = page.marks[key]
            val facts = tmdbEps[ShowCopies.episodeOf(key)]
            val done = mark?.done == true
            val at = mark?.takeIf { !it.done }?.positionMs ?: 0L
            val length = any?.durationMs?.takeIf { it > 0 } ?: mark?.durationMs ?: 0L
            val still = any?.image?.takeIf { it !in posters }
            val number = ShowCopies.episodeOf(key)
            ShowRow(
                key = key,
                title = "$number. ${tidyEpisodeTitle(c.titleOf(key), c.title, number)}",
                line = listOfNotNull(
                    length.takeIf { it > 0 }?.let { minutesText(it) },
                    airedText(any?.aired ?: facts?.aired),
                    when {
                        done -> "watched"
                        at > 0 -> leftText(at, length) ?: "started"
                        key == upTo && page.marks.isNotEmpty() -> "up next"
                        else -> null
                    },
                    // (Not in this page's place, so it says where it is.)
                    if (own == null) vm.episodePlace(c, key)?.let { "on $it" } else null,
                ).joinToString("  ·  "),
                overview = any?.overview ?: facts?.overview,
                image = still ?: facts?.still ?: any?.image ?: show.image,
                imageKey = any?.takeIf { still != null }?.let { "show-still:${it.serverId}|${it.id}" },
                done = done,
                progress = if (at > 0 && length > 0) at.toFloat() / length else null,
                memoryKey = "msep|${own?.id ?: key}",
                onClick = { vm.playShowEpisode(key, fromStart = done) },
                onLongClick = own?.let { { restorer.key = "ep$key"; menuFor = it } },
            )
        }
    }

    // The title's own rating and year where the server has them, else TMDB's.
    val s = details.server
    val facts = remember(s, info, details.ready, show) {
        val backdrop = s?.backdrop ?: show.backdrop
        ShowFacts(
            title = show.name,
            certificate = info?.certificate ?: Tmdb.ukCertificate(s?.rating ?: show.rating),
            line = listOfNotNull(
                s?.year?.toString() ?: info?.year,
                s?.scoreFrom?.let { from -> s.score?.let { String.format(Locale.UK, "%s %.1f", from, it) } } ?: info?.let { vm.heroRatingText(show.name, true, it) },
                (s?.genres?.ifEmpty { null } ?: info?.genres.orEmpty()).take(3).joinToString(", ").ifEmpty { null },
            ).joinToString("  ·  "),
            overview = s?.overview ?: show.overview ?: info?.overview,
            // (The poster only once both have been asked, so it doesn't swap under you.)
            picture = backdrop ?: info?.backdrop ?: if (details.ready) s?.image ?: show.image else null,
            pictureKey = backdrop?.let { "show-backdrop:${show.serverId}|${show.id}" },
        )
    }

    val real = remember(copies) { copies?.keys.orEmpty().let { k -> k.filter { ShowCopies.seasonOf(it) > 0 }.ifEmpty { k } } }
    val watched = real.count { page.marks[it]?.done == true }
    val next = page.next
    val main = next?.let { n ->
        val length = page.marks[n.key]?.durationMs?.takeIf { it > 0 } ?: copies?.onServer(show.serverId, n.key)?.durationMs ?: 0L
        n.label + (leftText(n.positionMs, length)?.let { " · $it" } ?: "")
    }

    // More like this: looked for once you're near the bottom of the page, not every time it opens.
    var likeWanted by remember(show.id) { mutableStateOf(false) }
    var like by remember(show.id) { mutableStateOf<List<LikePick>?>(null) }
    var likeChecking by remember(show.id) { mutableStateOf(false) }
    LaunchedEffect(likeWanted, info?.id) {
        val i = info
        if (!likeWanted || i == null || like != null) return@LaunchedEffect
        delay(600)
        val all = vm.moreLikeThis(i, true) { first -> like = first; likeChecking = true }
        like = all
        likeChecking = false
    }

    val list = rememberLazyListState()
    val mainFocus = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    // (Kept while you're watching an episode, so Back goes to the episode and not up here.)
    var opened by rememberSaveable(show.id) { mutableStateOf(false) }
    LaunchedEffect(show.id, rows.isNotEmpty()) {
        if (rows.isEmpty()) return@LaunchedEffect
        if (opened) {
            // PlaceMemory puts the highlight back; if that row's gone, the main button.
            delay(700)
            if (inside) return@LaunchedEffect
        }
        opened = true
        runCatching { list.scrollToItem(0) }
        delay(80)
        runCatching { mainFocus.requestFocus() }
    }

    ShowPageLayout(
        facts = facts,
        loading = rows.isEmpty(),
        status = when {
            real.isEmpty() -> ""
            watched >= real.size -> "✓ All ${real.size} watched"
            watched > 0 -> "$watched of ${real.size} watched"
            real.size == 1 -> "1 episode"
            else -> "${real.size} episodes"
        } + (if (copies != null && next != null) vm.episodePlace(copies, next.key)?.let { "  ·  from $it" }.orEmpty() else ""),
        progress = if (watched in 1 until real.size) watched.toFloat() / real.size else null,
        mainLabel = main,
        onMain = { next?.let { vm.playShowEpisode(it.key, fromStart = it.positionMs == 0L) } },
        onFromStart = page.veryFirst()?.let { k -> { vm.playShowEpisode(k, fromStart = true) } },
        // Not for kids' profiles (My list is the grown-ups' Home Assistant list).
        inMyList = if (kids) null else remember(vm.haPicks, vm.watchlist, show.name) { vm.inMyList(show.name) },
        onMyList = { vm.toggleMyList(show.name, s?.year?.toString() ?: info?.year, true) },
        onWatched = { restorer.key = "watched"; watchedMenu = true },
        onTrailer = info?.trailerKey?.let { k -> { vm.playTrailer(k, show.name) } },
        seasons = seasons,
        season = season,
        onSeason = { picked = it },
        rows = rows,
        upTo = upTo,
        list = list,
        mainFocus = mainFocus,
        restorer = restorer,
        modifier = Modifier.onFocusChanged { inside = it.hasFocus },
    ) {
        if (kids || info == null) return@ShowPageLayout
        if (info.castIds.isNotEmpty()) item(key = "cast") {
            Column {
                PageHeading("Cast")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(info.castIds.size) { i ->
                        val (id, name) = info.castIds[i]
                        Box(restorer.mod("actor$id")) {
                            ActorFace(name, info.castPhotos[id]) {
                                restorer.key = "actor$id"
                                vm.openActor(id, name, info.castPhotos[id], info.id to true)
                            }
                        }
                    }
                }
            }
        }
        if (like?.isEmpty() != true) item(key = "like") {
            LaunchedEffect(Unit) { likeWanted = true }
            val found = like
            if (found.isNullOrEmpty()) Column {
                PageHeading("More like this")
                Text("Looking for some…", color = TunerColors.TextSecondary, fontSize = 14.sp)
            } else Column { CreditRow("More like this", found, likeChecking) { vm.chooseFromShowPage(it) } }
        }
    }

    // (Over an info card, the card shows the actor itself.)
    val actor = vm.actorPage?.takeIf { !vm.filmInfoOpen }
    actor?.let { a ->
        val close = remember { FocusRequester() }
        LaunchedEffect(a.id) {
            delay(60)
            runCatching { close.requestFocus() }
        }
        ModalLayer(onDismiss = { vm.closeActor() }) {
            ActorCard(a, close, { vm.closeActor() }) { p ->
                vm.closeActor()
                vm.chooseFromShowPage(p)
            }
        }
    }
    menuFor?.let { MediaItemMenu(vm, it) { menuFor = null } }
    if (watchedMenu && copies != null) {
        fun mark(keys: List<Int>, on: Boolean) {
            val items = keys.flatMap { k -> copies.servers.mapNotNull { copies.onServer(it.serverId, k) } }
            vm.showNotice(if (on) "Marking as watched…" else "Marking as not watched…")
            media.markAllWatched(items, on) { vm.showWatched(keys.map { ShowCopies.seasonOf(it) to ShowCopies.episodeOf(it) }, on) }
        }
        val name = if (season == 0) "Specials" else "Season $season"
        val these = rows.map { it.key }
        MenuDialog(
            title = show.name,
            items = buildList {
                if (seasons.size > 1) {
                    add(MenuItem("✓ $name watched") { mark(these, true) })
                    add(MenuItem("↺ $name not watched") { mark(these, false) })
                }
                add(MenuItem("✓ Whole show watched") { mark(real, true) })
                add(MenuItem("↺ Whole show not watched") { mark(real, false) })
            },
            onDismiss = { watchedMenu = false },
        )
    }
    RestoreFocusWhenClosed(menuFor != null || watchedMenu || actor != null, restorer)
}

/** One you have opens or plays; anything else shows its info card (with when it's on TV, 🔎 Watch for…). */
private fun TunerViewModel.chooseFromShowPage(p: LikePick) = if (p.yours) chooseLikePick(p) else openFilmInfo(p.part.fullName, p.series)

@Composable
private fun PageHeading(text: String) {
    Text(text, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
}

/** The page itself (no view model, so the layout can be tested at TV size). */
@Composable
internal fun ShowPageLayout(
    facts: ShowFacts,
    loading: Boolean,
    status: String,
    /** How much of the show you've watched (null: none or all of it, so no bar). */
    progress: Float?,
    mainLabel: String?,
    onMain: () -> Unit,
    onFromStart: (() -> Unit)?,
    /** Null: not offered. */
    inMyList: Boolean?,
    onMyList: () -> Unit,
    onWatched: () -> Unit,
    onTrailer: (() -> Unit)?,
    seasons: List<Int>,
    season: Int,
    onSeason: (Int) -> Unit,
    rows: List<ShowRow>,
    /** The episode you're up to: ▼ from the top goes straight to it. */
    upTo: Int?,
    list: LazyListState,
    mainFocus: FocusRequester,
    restorer: FocusRestorer,
    modifier: Modifier = Modifier,
    more: LazyListScope.() -> Unit = {},
) {
    val narrow = narrowScreen()
    val scope = rememberCoroutineScope()
    val upToFocus = remember { FocusRequester() }
    val upToIndex = rows.indexOfFirst { it.key == upTo }
    // ▼ from the last buttons above the episodes: to the one you're up to, however far down it is.
    val toUpTo = Modifier.onPreviewKeyEvent { e ->
        if (e.key != Key.DirectionDown || e.type != KeyEventType.KeyDown || upToIndex <= 0) return@onPreviewKeyEvent false
        scope.launch {
            // (Two items come before the episodes: the top, and the seasons.)
            runCatching { list.scrollToItem((upToIndex + 1).coerceAtLeast(0)) }
            delay(50)
            runCatching { upToFocus.requestFocus() }
        }
        true
    }
    Box(modifier.fillMaxSize().background(TunerColors.BackgroundBottom)) {
        ShowBackdrop(facts, list, narrow)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = if (narrow) PaddingValues(horizontal = 14.dp, vertical = 12.dp) else PaddingValues(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "top") {
                Column(
                    // On the buttons: all of the top in view, not just them.
                    Modifier.fillMaxWidth().padding(top = if (narrow) 110.dp else 0.dp).onFocusChanged { f ->
                        if (f.hasFocus) scope.launch {
                            delay(140)
                            if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset > 0) list.animateScrollToItem(0)
                        }
                    },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        facts.title, color = Color.White, fontSize = if (narrow) 26.sp else 34.sp, lineHeight = if (narrow) 30.sp else 38.sp,
                        fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 560.dp),
                    )
                    if (facts.certificate != null || facts.line.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        facts.certificate?.let {
                            Text(
                                it, color = Color.White, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.border(1.dp, Color(0x8CFFFFFF), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                        Text(facts.line, color = Color(0xFFD6DEEF), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    facts.overview?.let {
                        Text(
                            it, color = Color(0xFFD5DCF2), fontSize = 15.sp, lineHeight = 21.sp, maxLines = if (narrow) 4 else 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 560.dp),
                        )
                    }
                    if (!loading) {
                        WrapRow(10.dp, Modifier.padding(top = 4.dp).then(if (seasons.size > 1) Modifier else toUpTo)) {
                            if (mainLabel != null) PillButton(mainLabel, onMain, Modifier.focusRequester(mainFocus), selected = true, readable = true)
                            if (onFromStart != null) PillButton("⏮ From the very start", onFromStart, readable = true)
                            if (inMyList != null) PillButton(if (inMyList) "✓ My list" else "＋ My list", onMyList, selected = inMyList, readable = true)
                            PillButton("✓ Watched…", onWatched, restorer.mod("watched"), readable = true)
                            if (onTrailer != null) PillButton("🎬 Trailer", onTrailer, readable = true)
                        }
                        Text(status, color = TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (progress != null) ProgressBar(progress, Modifier.fillMaxWidth(if (narrow) 1f else 0.5f))
                    }
                }
            }
            if (loading) {
                item(key = "loading") { Text("Loading episodes…", color = TunerColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.padding(top = 20.dp)) }
                return@LazyColumn
            }
            item(key = "seasons") {
                if (seasons.size > 1) {
                    val tabs = rememberLazyListState(initialFirstVisibleItemIndex = (seasons.indexOf(season) - 1).coerceAtLeast(0))
                    LazyRow(toUpTo.padding(top = 8.dp), state = tabs, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seasons.size, key = { seasons[it] }) { i ->
                            val n = seasons[i]
                            PillButton(if (n == 0) "Specials" else "Season $n", { onSeason(n) }, selected = n == season, compact = true, readable = true)
                        }
                    }
                } else PageHeading(if (season == 0) "Specials" else "Season $season")
            }
            items(rows.size, key = { "k${rows[it].key}" }) { i ->
                val r = rows[i]
                EpisodeRow(r, narrow, (if (r.key == upTo) Modifier.focusRequester(upToFocus) else Modifier).then(restorer.mod("ep${r.key}")))
            }
            more()
        }
    }
}

/** The show's picture on the right, faded into the page; it goes as you scroll down to the episodes. */
@Composable
private fun ShowBackdrop(facts: ShowFacts, list: LazyListState, narrow: Boolean) {
    val url = facts.picture ?: return
    val context = LocalContext.current
    val bg = TunerColors.BackgroundBottom
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = if (list.firstVisibleItemIndex > 0) 0f else (1f - list.firstVisibleItemScrollOffset / (size.height * 0.4f)).coerceIn(0f, 1f)
        },
    ) {
        Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(if (narrow) 1f else 0.7f).fillMaxHeight(if (narrow) 0.35f else 0.7f)) {
            AsyncImage(
                // Screen-sized at most, so a Fire Stick only ever holds one big picture. Plain fades, no blur.
                model = remember(url, facts.pictureKey) {
                    ImageRequest.Builder(context).data(url).size(960, 540).apply { facts.pictureKey?.let { diskCacheKey(it).memoryCacheKey(it) } }.build()
                },
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
            if (!narrow) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to bg, 0.25f to bg.copy(alpha = 0.8f), 0.65f to bg.copy(alpha = 0f))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to bg.copy(alpha = 0.25f), 0.4f to bg.copy(alpha = 0.1f), 1f to bg)))
        }
    }
}

@Composable
private fun EpisodeRow(r: ShowRow, narrow: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    FocusSurface(
        memoryKey = r.memoryKey,
        onClick = r.onClick,
        onLongClick = r.onLongClick,
        baseColor = TunerColors.Panel.copy(alpha = 0.85f),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 96.dp),
    ) { focused ->
        val words = if (focused) TunerColors.wordsOn(TunerColors.Accent) else Color.White
        val quiet = if (focused) words.copy(alpha = 0.85f) else TunerColors.TextSecondary
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(width = if (narrow) 108.dp else 136.dp, height = if (narrow) 61.dp else 76.dp).clip(RoundedCornerShape(6.dp)).background(TunerColors.PanelLight),
                contentAlignment = Alignment.Center,
            ) {
                // (Underneath: it shows if there's no picture, or it won't load.)
                Text("${ShowCopies.episodeOf(r.key)}", color = TunerColors.TextSecondary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (r.image != null) AsyncImage(
                    model = remember(r.image, r.imageKey) {
                        ImageRequest.Builder(context).data(r.image).size(272, 152).apply { r.imageKey?.let { diskCacheKey(it).memoryCacheKey(it) } }.build()
                    },
                    contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
                if (r.done) GlyphLabel(
                    "✓", color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB3000000)).padding(3.dp),
                )
                if (r.progress != null) ProgressBar(r.progress, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(5.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, color = words, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (r.line.isNotEmpty()) Text(r.line, color = quiet, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                r.overview?.let { Text(it, color = quiet, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
