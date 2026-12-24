package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.Cell
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.buildCatIndex
import com.titanejstudios.tuner.data.tidyEpisodeTitle
import com.titanejstudios.tuner.data.isAdultTitle
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.data.WatchItem
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ALL_CATS = "All"
private const val MY_LIST = "★ My list"
private const val TOP10 = "top10"
private const val SHOW_HIDDEN = "show-hidden"

/** Film and series names without the provider's clutter ("EN - ", "[4K]"). */
private fun tidy(name: String): String = runCatching { FilmName.parse(name).first }.getOrDefault(name).ifBlank { name }

/** A line in the category list: a category, or a section's heading. */
private class CatRow(val id: String, val label: String, val header: Boolean = false)

@Composable
private fun CatalogueLayout(
    title: String,
    categories: List<CatRow>,
    category: String,
    onCategory: (String) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    loading: Boolean,
    content: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxSize().padding(top = 14.dp)) {
        Column(Modifier.width(230.dp).fillMaxHeight().padding(start = 12.dp)) {
            Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            OutlinedTextField(search, onSearch, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(categories, key = { it.id }) { g ->
                    if (g.header) {
                        Text(g.label, color = Gold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 2.dp))
                        return@items
                    }
                    val sel = g.id == category && search.isBlank()
                    Text(
                        g.label, color = if (sel) Color.White else Soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (sel) Sky.copy(alpha = 0.35f) else Color.Transparent)
                            .clickable { onCategory(g.id) }.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 14.dp)) {
            if (loading) Text("Loading…", color = Soft, fontSize = 15.sp, modifier = Modifier.padding(12.dp)) else content()
        }
    }
}

/**
 * The category list: All, My list, Netflix's Top 10, then Flicker's own categories by section
 * (worked out like the TV's – genres, new, by decade, languages, 4K, Christmas…) and your
 * provider's own lists last. Before they're worked out, your provider's.
 */
private fun <T> catRows(index: CatIndex<T>?, all: List<T>, categoryOf: (T) -> String, myList: Boolean, top10: Boolean, hidden: Int): List<CatRow> = buildList {
    add(CatRow(ALL_CATS, "All"))
    if (myList) add(CatRow(MY_LIST, MY_LIST))
    if (top10) add(CatRow(TOP10, "🔥 Netflix Top 10"))
    if (index == null) {
        all.map(categoryOf).distinct().forEach { add(CatRow(it, it)) }
        return@buildList
    }
    index.cats.groupBy { it.section }.forEach { (section, cats) ->
        if (section.isNotEmpty()) add(CatRow("§$section", section, header = true))
        cats.forEach { add(CatRow(it.id, it.label + "  ·  " + it.count)) }
    }
    if (hidden > 0) add(CatRow(SHOW_HIDDEN, "↺ Show $hidden hidden " + if (hidden == 1) "category" else "categories"))
}

/** Flicker's categories for [all], worked out in the background (again now and then as TMDB details arrive). */
@Composable
private fun <T> rememberIndex(app: AppState, all: List<T>, plex: List<com.titanejstudios.tuner.integrations.Plex.Entry>, isSeries: Boolean, nameOf: (T) -> String, categoryOf: (T) -> String): CatIndex<T>? {
    LaunchedEffect(app.mediaServers.size) { app.loadSiloTitles() }
    val silo = if (app.kids) com.titanejstudios.tuner.integrations.SiloTitles.NONE else app.siloTitles
    val facts = app.titleFacts
    LaunchedEffect(all, plex) {
        val names = all.map(nameOf) + plex.map { e -> e.title + (e.year?.let { " ($it)" } ?: "") }
        if (names.isNotEmpty()) facts.start(names, isSeries)
    }
    val step = facts.version / 25
    val hidden = app.config.vodHidden
    val index by produceState<CatIndex<T>?>(null, all, plex, silo, step, facts.progress == null, hidden) {
        if (all.isEmpty() && plex.isEmpty()) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching { buildCatIndex(all, plex, isSeries, nameOf, categoryOf, hidden, emptySet(), emptySet(), silo.of(isSeries)) { facts.byKey(it) } }.getOrNull()
        } ?: value
    }
    return index
}

/** A cell's name, for sorting and the TMDB look-ups. */
private fun <T> cellName(c: Cell<T>, nameOf: (T) -> String): String = when (c) {
    is Cell.Own -> nameOf(c.v)
    is Cell.Px -> c.e.title + (c.e.year?.let { " ($it)" } ?: "")
    is Cell.Ms -> c.i.name + (c.i.year?.let { " ($it)" } ?: "")
}

private fun <T> cellKey(c: Cell<T>, idOf: (T) -> String): String = when (c) {
    is Cell.Own -> "o" + idOf(c.v)
    is Cell.Px -> "p" + c.e.server.machineId + c.e.ratingKey
    is Cell.Ms -> "m" + c.i.serverId + c.i.id
}

/** Search results by where they are: On Plex, On Silo…, then only what your provider has that they don't. */
private fun <T> foundSections(
    app: AppState, search: String, own: List<T>, plex: List<com.titanejstudios.tuner.integrations.Plex.Entry>,
    titles: com.titanejstudios.tuner.integrations.SiloTitles, series: Boolean, nameOf: (T) -> String,
): List<Pair<String?, List<Cell<T>>>> {
    val q = search.trim().lowercase()
    val listed = com.titanejstudios.tuner.data.SearchPlaces.Listed()
    val onPlex = plex.filter { it.title.lowercase().contains(q) }.onEach { listed.add(it.title, it.year, series) }
    val found = own.filter { nameOf(it).lowercase().contains(q) }
    val servers = com.titanejstudios.tuner.data.SearchPlaces.servers(
        titles.search(q, series) + com.titanejstudios.tuner.data.SearchPlaces.copies(titles, found.map(nameOf), series), listed,
    ) { app.mediaServer(it.serverId)?.label ?: "your server" }
    val rest = found.filter { !listed.has(nameOf(it), null, series) }
    return buildList {
        if (onPlex.isNotEmpty()) add("On Plex" to onPlex.map { Cell.Px(it) })
        for ((place, items) in servers) add("On $place" to items.map { Cell.Ms(it) })
        if (rest.isNotEmpty()) add("Your provider" to rest.map { Cell.Own(it) })
    }
}

/** A Plex film or show in Flicker's categories: says it's on Plex, opens there. */
@Composable
private fun PlexCell(app: AppState, e: com.titanejstudios.tuner.integrations.Plex.Entry, isSeries: Boolean, facts: PcTitleFacts) {
    val name = e.title + (e.year?.let { " ($it)" } ?: "")
    WithMenu(app.fromProvider(e.title, e.year, isSeries)) {
        PosterTile(e.title, e.image, "Plex" + (pcRating(facts, name, isSeries, null)?.let { "  ·  $it" } ?: "")) { app.openPlexEntry(e) }
    }
}

/** "🙈 Hide this category" for Flicker's own categories (not All, My list or the Top 10). */
@Composable
private fun <T> HideCategory(app: AppState, index: CatIndex<T>?, category: String, onHidden: () -> Unit) {
    if (index?.cats?.any { it.id == category } == true && category != ALL_CATS) Pill("🙈 Hide this category") {
        app.hideVodCategory(category)
        onHidden()
    }
}

/** The sort buttons, and how far the TMDB look-ups have got. */
@Composable
private fun SortBar(app: AppState, sort: PcSort, onSort: (PcSort) -> Unit, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PcSort.entries.forEach { o -> Pill(o.label, selected = o == sort) { onSort(o) } }
        app.titleFacts.progress?.let { (done, of) ->
            Text(String.format(java.util.Locale.UK, "Sorting into categories… %,d of %,d", done, of), color = Soft, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
        }
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun FilmsPage(app: AppState) {
    LaunchedEffect(Unit) {
        app.loadVod()
        app.loadTop10()
    }
    var category by remember { mutableStateOf(ALL_CATS) }
    var search by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(PcSort.Usual) }
    var open by remember { mutableStateOf<VodItem?>(null) }
    var showEverything by remember { mutableStateOf(false) }
    // Adult titles stay out unless Hide adult is off (and always for kids).
    val hideAdult = app.config.hideAdult || app.kids
    val films = remember(app.movies, hideAdult) { app.movies.orEmpty().let { l -> if (hideAdult) l.filter { !isAdultTitle(it.name, it.category) } else l } }
    val facts = app.titleFacts
    LaunchedEffect(app.plexSections) { app.loadPlexLibraries() }
    // Opened from the player's "Go to film page", an actor's page or More like this.
    LaunchedEffect(app.openFilmId, films) {
        val id = app.openFilmId
        if (id != null && films.isNotEmpty()) {
            open = films.firstOrNull { it.id == id }
            app.openFilmId = null
        }
    }
    val index = rememberIndex(app, films, app.plexFilms, false, { it.name }, { it.category })
    val myList = remember(app.listsVersion) { app.watchlist.filter { !it.isSeries }.map { it.id }.toSet() }
    val top = remember(app.top10, films) { app.top10?.films?.let { pcTop10(it, films) { f -> f.name } }.orEmpty() }
    val ranks = remember(top) { top.associate { (r, m) -> m.id to r } }
    val categories = remember(index, films, myList, top, app.listsVersion) { catRows(index, films, { it.category }, myList.isNotEmpty(), top.isNotEmpty(), app.config.vodHidden.size) }
    val shown: List<Cell<VodItem>> = remember(films, index, category, search, myList, top, sort, facts.version / 25) {
        val q = search.trim().lowercase()
        val base: List<Cell<VodItem>> = when {
            q.isNotEmpty() -> emptyList()
            category == MY_LIST -> films.filter { it.id in myList }.map { Cell.Own(it) }
            category == TOP10 -> top.map { Cell.Own(it.second) }
            index != null -> index.cells(category, films)
            category == ALL_CATS -> films.map { Cell.Own(it) }
            else -> films.filter { it.category == category }.map { Cell.Own(it) }
        }
        (if (category == TOP10) base else pcSorted(base, sort, false, facts, { c -> cellName(c) { it.name } }) { c -> (c as? Cell.Own)?.v?.rating?.toDoubleOrNull() ?: 0.0 }).take(3000)
    }
    // 🔍 Under where they are, your provider's last (see SearchPlaces); otherwise the category, with no heading.
    val sections: List<Pair<String?, List<Cell<VodItem>>>> = remember(shown, search, films, app.plexFilms, app.siloTitles, sort, facts.version / 25) {
        if (search.isBlank()) listOf(null to shown)
        else foundSections(app, search, films, app.plexFilms, app.siloTitles, false) { it.name }.map { (h, cells) ->
            h to pcSorted(cells, sort, false, facts, { c -> cellName(c) { it.name } }) { c -> (c as? Cell.Own)?.v?.rating?.toDoubleOrNull() ?: 0.0 }.take(3000)
        }
    }
    val pick: (String) -> Unit = { id ->
        if (id == SHOW_HIDDEN) app.hideVodCategory(null) else category = id
        search = ""
    }
    CatalogueLayout("Films", categories, category, pick, search, { search = it }, app.movies == null) {
        if (films.isEmpty()) Text("No films from your provider (films need an Xtream login).", color = Soft, fontSize = 15.sp, modifier = Modifier.padding(12.dp))
        else Column {
            SortBar(app, sort, { sort = it }) {
                HideCategory(app, index, category) { category = ALL_CATS }
                if (app.plexLinked) Pill("Plex + provider") { showEverything = true }
                // 🎲 Surprise me: a well-rated film you haven't watched.
                Pill("🎲 Surprise me", selected = true) {
                    val pool = films.filter { ((facts.get(it.name, false)?.score ?: it.rating?.toDoubleOrNull()) ?: 0.0) >= 7.0 && it.id !in app.config.done && it.id !in app.config.resume && app.thumbOf(it.name) >= 0 }
                        .ifEmpty { films.filter { it.id !in app.config.done } }
                    pool.randomOrNull()?.let { open = it }
                }
            }
            LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                for ((heading, cells) in sections) {
                if (heading != null) item(key = "h$heading", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { SectionTitle(heading) }
                items(cells, key = { cellKey(it) { m -> m.id } }) { c ->
                    if (c is Cell.Px) {
                        PlexCell(app, c.e, false, facts)
                        return@items
                    }
                    if (c is Cell.Ms) {
                        WithMenu(app.fromProvider(c.i.name, c.i.year?.toString(), c.i.isSeries)) {
                            PosterTile(c.i.name, c.i.image, listOfNotNull(com.titanejstudios.tuner.data.RatingRules.text(c.i.score, c.i.scoreFrom), app.mediaServer(c.i.serverId)?.label).joinToString("  ·  ")) { app.openServerResult(c.i) }
                        }
                        return@items
                    }
                    val m = (c as Cell.Own<VodItem>).v
                    val r = app.config.resume[m.id]
                    WithMenu(
                        listOfNotNull(
                            "▶ Play" to { app.playBest(m) },
                            if (app.playsFrom(m) != null) "▶ Play from your provider" to { app.playFilm(m) } else null,
                            if (r != null) "⏮ Play from the start" to { app.playBest(m, fromStart = true) } else null,
                            (if (app.inWatchlist(m.id)) "✓ Remove from My list" else "+ Add to My list") to { app.toggleWatchlist(WatchItem.of(m, System.currentTimeMillis())) },
                            if (app.downloadFor(m.id) == null) "⤓ Download" to { app.download(m.id, tidy(m.name), m.category, m.poster, m.url) } else null,
                            "ⓘ Details" to { open = m },
                            "📚 Add to a collection…" to { app.collectingItem = WatchItem.of(m, System.currentTimeMillis()) },
                        ),
                    ) {
                        val caption = ranks[m.id]?.takeIf { category == TOP10 }?.let { "#$it in the UK" } ?: pcRating(facts, m.name, false, m.rating)
                        PosterTile(tidy(m.name), m.poster, caption, progress = r?.let { if (it.dur > 0) it.pos.toFloat() / it.dur else null }) { open = m }
                    }
                }
                }
            }
        }
    }
    open?.let { m -> FilmDetail(app, m, onOpen = { open = it }) { open = null } }
    if (showEverything) Everything(app, onOpen = { open = it }) { showEverything = false }
}

@Composable
private fun FilmDetail(app: AppState, m: VodItem, onOpen: (VodItem) -> Unit, onClose: () -> Unit) {
    var info by remember(m.id) { mutableStateOf<Tmdb.Info?>(null) }
    LaunchedEffect(m.id) {
        if (Keys.TMDB_KEY.isNotBlank()) info = withContext(Dispatchers.IO) { runCatching { Tmdb.lookup(Keys.TMDB_KEY, m.name, false) }.getOrNull() }
    }
    val r = app.config.resume[m.id]
    val inList = remember(app.listsVersion) { app.inWatchlist(m.id) }
    DetailOverlay(onClose) {
        Row {
            Box(Modifier.width(220.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(PanelLight)) {
                NetImage(info?.poster ?: m.poster, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(info?.title ?: tidy(m.name), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    listOfNotNull(
                        info?.year, info?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m" }, info?.certificate,
                        info?.rating?.let { String.format(java.util.Locale.UK, "★ %.1f", it) } ?: m.rating?.let { "★ $it" },
                        info?.genres?.take(3)?.joinToString(", ")?.ifEmpty { null },
                    ).joinToString("  ·  "),
                    color = Gold, fontSize = 14.sp,
                )
                info?.overview?.let { Text(it, color = Soft, fontSize = 15.sp) }
                if (info?.castIds.isNullOrEmpty()) info?.cast?.take(6)?.takeIf { it.isNotEmpty() }?.let { Text("With " + it.joinToString(", "), color = Soft, fontSize = 13.sp) }
                // The rest of its film series, in order (the ones you have can be played).
                val inf = info
                var parts by remember(m.id) { mutableStateOf<List<Pair<Tmdb.Part, VodItem?>>>(emptyList()) }
                LaunchedEffect(inf?.collectionId) {
                    val id = inf?.collectionId ?: return@LaunchedEffect
                    val films = app.movies.orEmpty()
                    parts = withContext(Dispatchers.IO) {
                        runCatching { Tmdb.collection(Keys.TMDB_KEY, id) }.getOrDefault(emptyList()).map { p ->
                            val want = p.title.lowercase().filter { it.isLetterOrDigit() }
                            p to films.firstOrNull { f ->
                                val (t, y) = FilmName.parse(f.name)
                                t.lowercase().filter { it.isLetterOrDigit() } == want && (y == null || p.year == null || y == p.year)
                            }
                        }
                    }
                }
                if (parts.size > 1) {
                    Text(inf?.collectionName ?: "The series", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(parts.size) { i ->
                            val (p, mine) = parts[i]
                            PosterTile("${i + 1}. ${p.title}", p.poster, if (mine != null) "In library" else p.year, width = 100.dp) {
                                if (mine != null) {
                                    onClose()
                                    app.playBest(mine)
                                } else app.say("${p.title} isn't in your films")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val from = remember(m.id, app.plexFilms, app.siloTitles) { app.playsFrom(m) }
                if (from != null) Text("Plays from $from", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (r != null && r.dur > 0) {
                        Pill("▶ Carry on from ${clock(r.pos)}", selected = true) { onClose(); app.playBest(m) }
                        Pill("From the start") { onClose(); app.playBest(m, fromStart = true) }
                    } else Pill("▶ Play", selected = true) { onClose(); app.playBest(m) }
                    Pill(if (inList) "✓ In My list" else "+ My list") { app.toggleWatchlist(WatchItem.of(m, System.currentTimeMillis())) }
                    info?.trailerKey?.let { k -> Pill("Trailer ↗") { openInBrowser("https://www.youtube.com/watch?v=$k") } }
                    DownloadPill(app, m.id, tidy(m.name), m.category, m.poster, m.url)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val t = remember(app.listsVersion) { app.thumbOf(m.name) }
                    Pill("👍", selected = t == 1) { app.thumb(m.name, true) }
                    Pill("👎", selected = t == -1) { app.thumb(m.name, false) }
                    if (!app.kids) Pill("👪 Recommend to the family") { app.recommendToFamily(WatchItem.of(m, System.currentTimeMillis())) }
                    Pill("📚 Collection…") { app.collectingItem = WatchItem.of(m, System.currentTimeMillis()) }
                }
                // More like this, and the cast (click someone for what else they've been in).
                info?.let { TmdbExtras(app, it, isSeries = false, onOpenFilm = onOpen) }
            }
        }
    }
}

/** A panel over the page, closed by clicking outside it or ✕. */
@Composable
fun DetailOverlay(onClose: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(0.8f).fillMaxHeight(0.8f).clip(RoundedCornerShape(18.dp)).background(Panel).clickable(enabled = false) {}.padding(28.dp)) {
            Row {
                Spacer(Modifier.weight(1f))
                Text("✕", color = Soft, fontSize = 22.sp, modifier = Modifier.clickable(onClick = onClose).padding(4.dp))
            }
            content()
        }
    }
}

@Composable
fun SeriesPage(app: AppState) {
    LaunchedEffect(Unit) {
        app.loadVod()
        app.loadTop10()
    }
    var category by remember { mutableStateOf(ALL_CATS) }
    var search by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(PcSort.Usual) }
    val hideAdult = app.config.hideAdult || app.kids
    val all = remember(app.series, hideAdult) { app.series.orEmpty().let { l -> if (hideAdult) l.filter { !isAdultTitle(it.name, it.category) } else l } }
    val facts = app.titleFacts
    LaunchedEffect(app.plexSections) { app.loadPlexLibraries() }
    // Opened from Home's My list, an actor's page or More like this.
    val requested = app.openSeriesId
    var open by remember { mutableStateOf<SeriesItem?>(null) }
    LaunchedEffect(requested, all) {
        if (requested != null && all.isNotEmpty()) {
            open = all.firstOrNull { it.id == requested }
            app.openSeriesId = null
        }
    }
    val index = rememberIndex(app, all, app.plexShows, true, { it.name }, { it.category })
    val myList = remember(app.listsVersion) { app.watchlist.filter { it.isSeries }.map { it.id }.toSet() }
    val top = remember(app.top10, all) { app.top10?.tv?.let { pcTop10(it, all) { s -> s.name } }.orEmpty() }
    val ranks = remember(top) { top.associate { (r, s) -> s.id to r } }
    val categories = remember(index, all, myList, top, app.listsVersion) { catRows(index, all, { it.category }, myList.isNotEmpty(), top.isNotEmpty(), app.config.vodHidden.size) }
    val shown: List<Cell<SeriesItem>> = remember(all, index, category, search, myList, top, sort, facts.version / 25) {
        val q = search.trim().lowercase()
        val base: List<Cell<SeriesItem>> = when {
            q.isNotEmpty() -> emptyList()
            category == MY_LIST -> all.filter { it.id in myList }.map { Cell.Own(it) }
            category == TOP10 -> top.map { Cell.Own(it.second) }
            index != null -> index.cells(category, all)
            category == ALL_CATS -> all.map { Cell.Own(it) }
            else -> all.filter { it.category == category }.map { Cell.Own(it) }
        }
        (if (category == TOP10) base else pcSorted(base, sort, true, facts, { c -> cellName(c) { it.name } }) { c -> (c as? Cell.Own)?.v?.rating?.toDoubleOrNull() ?: 0.0 }).take(3000)
    }
    // 🔍 Under where they are, your provider's last (see SearchPlaces); otherwise the category, with no heading.
    val sections: List<Pair<String?, List<Cell<SeriesItem>>>> = remember(shown, search, all, app.plexShows, app.siloTitles, sort, facts.version / 25) {
        if (search.isBlank()) listOf(null to shown)
        else foundSections(app, search, all, app.plexShows, app.siloTitles, true) { it.name }.map { (h, cells) ->
            h to pcSorted(cells, sort, true, facts, { c -> cellName(c) { it.name } }) { c -> (c as? Cell.Own)?.v?.rating?.toDoubleOrNull() ?: 0.0 }.take(3000)
        }
    }
    val pick: (String) -> Unit = { id ->
        if (id == SHOW_HIDDEN) app.hideVodCategory(null) else category = id
        search = ""
    }
    val o = open
    if (o != null) {
        SeriesDetail(app, o) { open = null }
        return
    }
    CatalogueLayout("Series", categories, category, pick, search, { search = it }, app.series == null) {
        if (all.isEmpty()) Text("No series from your provider (series need an Xtream login).", color = Soft, fontSize = 15.sp, modifier = Modifier.padding(12.dp))
        else Column {
            SortBar(app, sort, { sort = it }) { HideCategory(app, index, category) { category = ALL_CATS } }
            LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                for ((heading, cells) in sections) {
                if (heading != null) item(key = "h$heading", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { SectionTitle(heading) }
                items(cells, key = { cellKey(it) { x -> x.id } }) { c ->
                    if (c is Cell.Px) {
                        PlexCell(app, c.e, true, facts)
                        return@items
                    }
                    if (c is Cell.Ms) {
                        WithMenu(app.fromProvider(c.i.name, c.i.year?.toString(), c.i.isSeries)) {
                            PosterTile(c.i.name, c.i.image, listOfNotNull(com.titanejstudios.tuner.data.RatingRules.text(c.i.score, c.i.scoreFrom), app.mediaServer(c.i.serverId)?.label).joinToString("  ·  ")) { app.openServerResult(c.i) }
                        }
                        return@items
                    }
                    val s = (c as Cell.Own<SeriesItem>).v
                    val caption = ranks[s.id]?.takeIf { category == TOP10 }?.let { "#$it in the UK" } ?: pcRating(facts, s.name, true, s.rating)
                    WithMenu(listOf("Open from your provider" to { app.shows.pinProvider(); open = s })) { PosterTile(tidy(s.name), s.cover, caption) { if (!app.openElsewhere(s)) open = s } }
                }
                }
            }
        }
    }
}

@Composable
private fun SeriesDetail(app: AppState, s: SeriesItem, onBack: () -> Unit) {
    var episodes by remember(s.id) { mutableStateOf<List<Episode>?>(null) }
    var season by remember(s.id) { mutableStateOf<Int?>(null) }
    var pickedSeason by remember(s.id) { mutableStateOf(false) }
    LaunchedEffect(s.id) {
        val list = app.episodes(s).sortedWith(compareBy({ it.season }, { it.number }))
        episodes = list
        if (season == null) season = list.firstOrNull()?.season
    }
    val inList = remember(app.listsVersion) { app.inWatchlist(s.id) }
    val list = episodes
    // The show wherever you have it, with your place in it.
    LaunchedEffect(s.id) { com.titanejstudios.tuner.data.FilmName.parse(s.name).let { (t, y) -> app.shows.load(t, y, provider = s, fromProvider = app.shows.takePin()) } }
    val page = app.shows.page(remember(list) { list?.let { l -> com.titanejstudios.tuner.data.ShowCopies(s.name, null, s, null, emptyList(), providerEps = l) } }) { it.provider?.id == s.id }
    LaunchedEffect(page.next?.key) { page.next?.key?.let { if (!pickedSeason) season = com.titanejstudios.tuner.data.ShowCopies.seasonOf(it) } }
    // TMDB's details: the cast and More like this, under ℹ About it.
    var info by remember(s.id) { mutableStateOf<Tmdb.Info?>(null) }
    var about by remember(s.id) { mutableStateOf(false) }
    LaunchedEffect(s.id) {
        if (Keys.TMDB_KEY.isNotBlank()) info = withContext(Dispatchers.IO) { runCatching { Tmdb.lookup(Keys.TMDB_KEY, s.name, true) }.getOrNull() }
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.width(160.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(PanelLight)) {
                NetImage(s.cover, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Spacer(Modifier.width(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("‹ Back", onClick = onBack)
                Text(tidy(s.name), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                Text(listOfNotNull(s.category, s.rating?.let { "★ $it" }).joinToString("  ·  "), color = Gold, fontSize = 14.sp)
                s.plot?.let { Text(it, color = Soft, fontSize = 14.sp, maxLines = 5, overflow = TextOverflow.Ellipsis) }
                ShowMainButton(app, page)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (inList) "✓ In My list" else "+ My list") { app.toggleWatchlist(WatchItem.of(s, System.currentTimeMillis())) }
                    if (!list.isNullOrEmpty()) {
                        Pill("✓ Season $season watched") {
                            app.markEpisodesWatched(list.filter { it.season == season }.map { it.id })
                            app.say("Season $season marked watched")
                        }
                        Pill("✓ Whole series watched") {
                            app.markEpisodesWatched(list.map { it.id })
                            app.say("${tidy(s.name)} marked watched")
                        }
                    }
                    val following = remember(app.listsVersion, s.id) { app.isFollowing(s) }
                    Pill(if (following) "⭐ Following" else "⭐ Follow", selected = following) { app.toggleFollow(s) }
                    if (info != null) Pill("ℹ About it") { about = true }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (list == null) {
            Text("Loading episodes…", color = Soft, fontSize = 15.sp)
            return@Column
        }
        if (list.isEmpty()) {
            Text("No episodes found.", color = Soft, fontSize = 15.sp)
            return@Column
        }
        val seasons = page.copies?.seasons ?: list.map { it.season }.distinct()
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons, key = { it }) { n -> Pill("Season $n", selected = n == season) { pickedSeason = true; season = n } }
        }
        Spacer(Modifier.height(10.dp))
        val eps = list.filter { it.season == season }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(eps, key = { it.id }) { e ->
                val key = com.titanejstudios.tuner.data.ShowCopies.key(e.season, e.number)
                val r = page.marks[key]
                val done = r?.done == true
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Panel).clickable { app.shows.play(key, exact = e) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(160.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(PanelLight)) {
                        NetImage(e.image ?: s.cover, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (r != null && !r.done && r.durationMs > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((r.positionMs.toFloat() / r.durationMs).coerceIn(0f, 1f)).height(4.dp).background(Sky))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text((if (done) "✓ " else "") + "${e.number}. ${tidyEpisodeTitle(e.title, s.name, e.number)}", color = if (done) Soft else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        e.plot?.let { Text(it, color = Soft, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        if (e.durationSecs > 0) Text("${e.durationSecs / 60} min", color = Soft, fontSize = 12.sp)
                    }
                    DownloadPill(app, e.id, tidy(s.name), "S${e.season} E${e.number}  ${e.title}", e.image ?: s.cover, e.url, short = true)
                }
            }
            // (Ones your provider doesn't have, but somewhere else does.)
            val have = eps.map { com.titanejstudios.tuner.data.ShowCopies.key(it.season, it.number) }.toSet()
            items(page.copies?.keys.orEmpty().filter { com.titanejstudios.tuner.data.ShowCopies.seasonOf(it) == season && it !in have }, key = { "o$it" }) { k -> OtherEpisodeRow(app, page, k) }
        }
    }
    val inf = info
    if (about && inf != null) DetailOverlay({ about = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(inf.title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                listOfNotNull(
                    inf.year, inf.seasons?.let { if (it == 1) "1 season" else "$it seasons" }, inf.episodes?.let { "$it episodes" },
                    inf.rating?.let { String.format(java.util.Locale.UK, "★ %.1f", it) }, inf.genres.take(3).joinToString(", ").ifEmpty { null },
                ).joinToString("  ·  "),
                color = Gold, fontSize = 14.sp,
            )
            inf.overview?.let { Text(it, color = Soft, fontSize = 15.sp) }
            TmdbExtras(app, inf, isSeries = true, onOpenFilm = { about = false; app.showFilm(it) })
        }
    }
    }
}


/** "⤓ Download" (to watch without the internet), its progress, or "✓ Downloaded". */
@Composable
fun DownloadPill(app: AppState, id: String, title: String, sub: String?, poster: String?, url: String, short: Boolean = false) {
    val d = app.downloads.firstOrNull { it.id == id }
    val progress = app.downloadProgress[id]
    when {
        d == null -> Pill(if (short) "⤓" else "⤓ Download") { app.download(id, title, sub, poster, url) }
        d.state == "downloading" -> Pill(progress?.let { "⤓ ${(it * 100).toInt()}%" } ?: "⤓ …") { }
        d.state == "failed" -> Pill(if (short) "⚠" else "⚠ Download failed – remove") { app.deleteDownload(d) }
        else -> Pill(if (short) "✓" else "✓ Downloaded") { }
    }
}


/** Plex and your provider's films together: each once, saying where it is. */
@Composable
private fun Everything(app: AppState, onOpen: (VodItem) -> Unit, onClose: () -> Unit) {
    LaunchedEffect(Unit) { app.loadEverything() }
    var q by remember { mutableStateOf("") }
    var only by remember { mutableStateOf("All") }
    val all = app.everything
    DetailOverlay(onClose) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("All my films", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("Find a film") }, modifier = Modifier.width(240.dp))
            for (o in listOf("All", "Both", "Plex only", "Provider only")) Pill(o, selected = only == o) { only = o }
        }
        Spacer(Modifier.height(10.dp))
        if (all == null) Text("Putting Plex and your provider's films together…", color = Soft, fontSize = 15.sp)
        else {
            val t = q.trim().lowercase()
            val shown = all.filter { (title, f, p) ->
                (t.isEmpty() || title.lowercase().contains(t)) && when (only) {
                    "Both" -> f != null && p != null
                    "Plex only" -> f == null
                    "Provider only" -> p == null
                    else -> true
                }
            }
            Text("${shown.size} films", color = Soft, fontSize = 12.sp)
            LazyVerticalGrid(GridCells.Adaptive(140.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(shown.size) { i ->
                    val (title, f, p) = shown[i]
                    PosterTile(title, p?.image ?: f?.poster, if (f != null && p != null) "Plex + provider" else if (p != null) "Plex" else "Provider", width = 140.dp) {
                        when {
                            f != null -> { onClose(); onOpen(f) }
                            p != null -> { onClose(); app.playPlex(p.ratingKey, p.title, p.year, p.image, p.playUrl, p.server, p.viewOffsetMs) }
                        }
                    }
                }
            }
        }
    }
}
