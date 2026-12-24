package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.Cell
import com.titanejstudios.tuner.data.browseRows
import com.titanejstudios.tuner.data.tidyEpisodeTitle
import com.titanejstudios.tuner.data.isAdultTitle
import com.titanejstudios.tuner.openPlexItemInfo
import com.titanejstudios.tuner.openMovieInfo
import com.titanejstudios.tuner.openLikePickInfo
import com.titanejstudios.tuner.openPlexEntryInfo
import com.titanejstudios.tuner.clearMood
import com.titanejstudios.tuner.chooseLikePickFromBrowse
import com.titanejstudios.tuner.addWatchFor
import com.titanejstudios.tuner.trailerKeyFor
import com.titanejstudios.tuner.loadStreamingRows
import com.titanejstudios.tuner.openSeriesBest
import com.titanejstudios.tuner.openSiloGoing
import com.titanejstudios.tuner.serverLabel
import com.titanejstudios.tuner.siloCopy
import com.titanejstudios.tuner.withSilo
import com.titanejstudios.tuner.haTickOff
import com.titanejstudios.tuner.refreshHaWatchlist
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.ResumeEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "★ 6.5" from a provider's rating ("6.5", "3.497", "0" → none). */
internal fun ratingLabel(raw: String?): String? {
    val r = com.titanejstudios.tuner.data.Num.parse(raw) ?: return null
    if (r <= 0.0) return null
    // Some panels use 0–5 stars; most use 0–10.
    return "★ " + String.format(java.util.Locale.UK, "%.1f", r)
}

private fun ratingOf(raw: String?): Double = com.titanejstudios.tuner.data.Num.parse(raw) ?: 0.0

/**
 * Highest first, by a number worked out once per item (a rating that changes while sorting –
 * one arriving from IMDb, say – made Android's sort give up and close the app).
 */
internal fun <T> byKey(list: List<T>, key: (T) -> Double): List<T> {
    val keyed = list.map { it to key(it).let { k -> if (k.isNaN()) 0.0 else k } }
    return keyed.sortedWith { a, b -> java.lang.Double.compare(b.second, a.second) }.map { it.first }
}

/** The provider's number for an item ("…/m12345" → 12345): bigger is newer, so it sorts by recently added. */
internal fun addedOrder(id: String): Long = id.substringAfterLast('/').trimStart('m', 's').toLongOrNull() ?: 0L

/** Sort choices on the film and series pages (the ⇅ button cycles through them). */
internal val VOD_SORTS = listOf("default" to "Usual order", "new" to "Recently added", "rating" to "Highest rated", "year" to "Newest", "az" to "A–Z")

private const val CONTINUE = "▶ Continue watching"
private const val MY_LIST = "★ My list"
private const val ALL_ITEMS = "All"

/** Poster tile used for films and series. */
@Composable
internal fun PosterCard(
    title: String,
    image: String?,
    caption: String?,
    progress: Float?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** What the file is ("4K", "1080P", "5.1"), shown in its corner – Plex's, where the library says. */
    badges: List<String> = emptyList(),
    /** For Films & TV's big panel: a line of its own, and whether it's in your library. */
    heroNote: String? = null,
    yours: Boolean = false,
) {
    // Films & TV on the TV: highlighting this shows it in the big panel at the top.
    val report = rememberHeroReporter { HeroTarget(title, image, badges = badges, note = heroNote, yours = yours) }
    FocusSurface(
        memoryKey = "poster|$title",
        onClick = onClick,
        onLongClick = onLongClick,
        onFocused = report,
        baseColor = TunerColors.Panel,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) { focused ->
        // "#1 Cheerleader Camp - 2010" → "#1 Cheerleader Camp", with 2010 underneath.
        val (clean, year) = remember(title) { com.titanejstudios.tuner.integrations.Tmdb.cleanTitle(title).let { (t, y) -> t.trim('"', '\'', ' ').ifBlank { title } to y } }
        // On Films & TV on the TV every card's the same height, highlighted or not (see BrowseHero).
        val compact = report != null
        Column(Modifier.fillMaxWidth().padding(if (compact) 3.dp else if (focused) 4.dp else 0.dp)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF26335C), Color(0xFF0B0E12)))),
                contentAlignment = Alignment.Center,
            ) {
                // A title card underneath: it shows if there's no poster, or the poster won't load.
                Text(clean, color = Color(0xFFDDE4FA), fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp))
                if (image != null) {
                    AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (badges.isNotEmpty()) {
                    Column(Modifier.align(Alignment.TopStart).padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        badges.forEach { b ->
                            Text(
                                b, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1,
                                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xA6000000)).padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                if (progress != null) {
                    ProgressBar(progress, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp))
                }
            }
            val line = listOfNotNull(year?.toString(), caption).joinToString("  ·  ")
            if (compact) PosterWords(clean, line, bright = focused)
            else Text(
                clean,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            )
            if (!compact && line.isNotEmpty()) {
                Text(line, color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
            }
        }
    }
}

/** Shared layout: categories on the left, a poster grid on the right. */
@Composable
private fun <T> CatalogueScreen(
    title: String,
    items: List<T>?,
    status: String?,
    categoryOf: (T) -> String,
    nameOf: (T) -> String,
    continueEntries: List<ResumeEntry>,
    onReload: () -> Unit,
    switchLabel: String,
    onSwitch: () -> Unit,
    tile: @Composable (T, Modifier) -> Unit,
    onResume: (ResumeEntry) -> Unit,
    /** Your saved films/series (shown as "★ My list"). */
    myList: List<T> = emptyList(),
    /** True while a saved list is being refreshed in the background. */
    updating: Boolean = false,
    /** "Plex ›" button, when Plex is linked. */
    onPlex: (() -> Unit)? = null,
    /** "Emby ›" / "Jellyfin ›" button, when one is signed in to. */
    onServer: (() -> Unit)? = null,
    serverLabel: String = "",
    /** 🎲 Surprise me (films). */
    onSurprise: (() -> Unit)? = null,
    /** Everything you have, Plex and your provider together. */
    onEverything: (() -> Unit)? = null,
    /** Poster and details for the strip above the grid. */
    imageOf: (T) -> String? = { null },
    detailsOf: (T) -> String? = { null },
    tintOn: Boolean = true,
    /** Phone held upright: categories as chips along the top. */
    compact: Boolean = false,
    /** Phones: the Netflix-style layout (rows, tabs, search, sort). */
    phone: PhoneCatalogueInfo<T>? = null,
    /** Films | Series switch top left (the combined library keeps its title and switch button). */
    filmsSeries: Boolean = true,
) {
    if (compact && phone != null) {
        PhoneCatalogue(phone, title, items, status, categoryOf, nameOf, continueEntries, onReload, onSwitch, tile, onResume, myList, updating, onPlex, onEverything, onServer, serverLabel)
        return
    }
    // TVs open on the Netflix-style rows; "☰ Categories" shows the list-and-grid (Back returns).
    var browse by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    val shownTitles = if (phone != null) rememberShownTitles(phone, items, nameOf, categoryOf) else null
    // Straight away, before the list's ready: Carry on watching, Trending and My list don't need it.
    if (!compact && phone != null && browse && opensOnRows(items)) {
        TvBrowse(
            phone, title, shownTitles?.all.orEmpty(), shownTitles?.recent.orEmpty(),
            if (shownTitles == null) status ?: "Getting your ${if (phone.isSeries) "series" else "films"} ready…" else null, categoryOf, nameOf, continueEntries, tile, onResume, myList, updating,
            onCategories = { browse = false }, switchLabel = switchLabel, onSwitch = onSwitch, onSurprise = onSurprise,
            onPlex = onPlex, onServer = onServer, serverLabel = serverLabel, onEverything = onEverything,
            filmsSeries = filmsSeries,
        )
        return
    }
    androidx.activity.compose.BackHandler(enabled = !compact && phone != null && !browse) { browse = true }
    var focusedItem by remember { mutableStateOf<T?>(null) }
    // Saved with the screen, so Back from a film lands on the same category.
    var category by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(if (continueEntries.isNotEmpty()) CONTINUE else ALL_ITEMS) }
    val vm = phone?.vm
    val sort = vm?.vodSort ?: "default"
    val allItems = shownTitles?.all.orEmpty()
    // Flicker's own categories (TMDB's genres and so on, with your Plex), in sections.
    val index = if (phone != null) rememberCatIndex(phone, allItems, nameOf, categoryOf) else null
    var hideAsk by remember { mutableStateOf<com.titanejstudios.tuner.data.SmartCategories.Cat?>(null) }
    /** (id, label, the section heading above it). */
    val entries = remember(index, continueEntries.isNotEmpty(), myList.isNotEmpty()) {
        buildList {
            if (continueEntries.isNotEmpty()) add(Triple(CONTINUE, CONTINUE, null as String?))
            if (myList.isNotEmpty()) add(Triple(MY_LIST, MY_LIST, null))
            add(Triple(ALL_ITEMS, ALL_ITEMS, null))
            var section = com.titanejstudios.tuner.data.SmartCategories.SEC_TOP
            index?.cats?.forEach { c ->
                val head = if (c.section != section) c.section else null
                section = c.section
                add(Triple(c.id, c.label, head))
            }
        }
    }
    // ⇅ Highest rated: look up every title in this category first, and sort again as they arrive.
    LaunchedEffect(sort, category, index, allItems, myList) {
        if (phone == null) return@LaunchedEffect
        if (sort != "rating") {
            phone.vm.requestSortRatings(emptyList())
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(RATING_SORT_WAIT_MS)
        val names = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                when (category) {
                    CONTINUE -> emptyList()
                    MY_LIST -> myList.map(nameOf)
                    ALL_ITEMS -> index?.let { namesToRate(it.cells(CatIndex.ALL_ID, allItems), nameOf) } ?: allItems.map(nameOf)
                    // Not worked out yet: this runs again when it is.
                    else -> index?.let { namesToRate(it.cells(category, allItems), nameOf) }.orEmpty()
                }
            }.getOrDefault(emptyList())
        }
        requestRatingsForSort(phone.vm, names, phone.isSeries)
    }
    val ratingsTick = if (vm != null) rememberRatingsTick(vm, sort == "rating") else 0
    // Worked out in the background: sorting thousands of titles on the screen's own thread froze it.
    val shown: List<Cell<T>> = rememberInBackground(allItems, index, category, myList, sort, ratingsTick, initial = emptyList<Cell<T>>()) {
        val az = { allItems.sortedBy { nameOf(it).lowercase() } }
        val base: List<Cell<T>> = when (category) {
            CONTINUE -> emptyList()
            MY_LIST -> myList.map<T, Cell<T>> { Cell.Own(it) }
            ALL_ITEMS -> index?.cells(CatIndex.ALL_ID, az()) ?: az().map<T, Cell<T>> { Cell.Own(it) }
            else -> index?.cells(category, allItems).orEmpty()
        }
        // ⇅ Sort: newest added, best rated (well-known first), newest year or A–Z.
        if (phone != null) sortCells(base, sort, phone, nameOf) else base
    }
    val firstCategory = remember { FocusRequester() }
    LaunchedEffect(items != null) {
        delay(60)
        runCatching { firstCategory.requestFocus() }
    }

    val tint = rememberPictureTint(focusedItem?.let(imageOf), tintOn)
    Column(
        Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint, TunerColors.BackgroundBottom)))
            .padding(horizontal = if (compact) 12.dp else 40.dp, vertical = if (compact) 10.dp else 24.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (compact) Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()) else Modifier,
        ) {
            if (filmsSeries) FilmsSeriesSwitch(isSeries = phone?.isSeries ?: (title == "Series"), onSwitch = onSwitch)
            else Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.width(16.dp))
            Text(index?.label(category)?.takeIf { category !in listOf(CONTINUE, MY_LIST, ALL_ITEMS) } ?: category, fontSize = 18.sp, color = TunerColors.TextSecondary, maxLines = 1)
            Spacer(Modifier.width(16.dp))
            Text(
                if (updating) "Updating the list…" else vm?.let { ratingsProgressText(it, sort) ?: factsProgressText(it) ?: imdbLimitText(it) } ?: "",
                fontSize = 14.sp,
                color = TunerColors.TextSecondary,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            if (onSurprise != null) {
                PillButton("🎲 Surprise me", onSurprise, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onPlex != null) {
                PillButton("Plex ›", onPlex, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onServer != null) {
                PillButton("$serverLabel ›", onServer, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onEverything != null) {
                PillButton("Plex + provider ›", onEverything, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (vm != null) {
                PillButton("⇅ " + (VOD_SORTS.firstOrNull { it.first == sort }?.second ?: "Sort"), { vm.nextVodSort() }, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (!filmsSeries) {
                PillButton(switchLabel, onSwitch, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            PillButton("Reload", onReload, compact = true)
        }
        Spacer(Modifier.height(10.dp))
        if (!compact) focusedItem?.let { f ->
            FocusStrip(nameOf(f), detailsOf(f), imageOf(f), "OK to watch  ·  hold OK for info, trailer and My list")
            Spacer(Modifier.height(10.dp))
        }
        if (compact && items != null && status == null && items.isNotEmpty()) {
            CategoryChips(entries.map { it.first }, category, label = { id -> entries.firstOrNull { it.first == id }?.second ?: id }) { category = it }
            Spacer(Modifier.height(10.dp))
        }
        if (items == null || status != null) {
            CenterMessage(status ?: "Loading…")
        } else if (items.isEmpty()) {
            CenterMessage("Nothing here – your provider may not include $title.")
        } else {
            Row(Modifier.weight(1f)) {
                if (!compact) LazyColumn(Modifier.width(260.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(entries, key = { it.first }) { (c, label, head) ->
                        val selected = c == category
                        val smart = index?.cats?.firstOrNull { it.id == c }
                        Column {
                            if (head != null) {
                                Text(head, color = TunerColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp, top = 14.dp, bottom = 4.dp))
                            }
                            FocusSurface(
                                memoryKey = "cat|$c",
                                onClick = { category = c },
                                onLongClick = smart?.let { cat -> { hideAsk = cat } },
                                onFocused = { category = c },
                                selected = selected,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .then(if (c == entries.first().first) Modifier.focusRequester(firstCategory) else Modifier),
                            ) { focused ->
                                Text(
                                    label,
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = if (focused || selected) Color.White else TunerColors.TextSecondary,
                                    fontSize = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (vm != null && vm.vodHiddenCats.isNotEmpty()) item(key = "unhide") {
                        FocusSurface(onClick = { vm.showHiddenVodCategories() }, modifier = Modifier.fillMaxWidth().height(46.dp).padding(top = 8.dp)) { focused ->
                            Text("↺ Show ${vm.vodHiddenCats.size} hidden", modifier = Modifier.padding(horizontal = 14.dp), color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 15.sp)
                        }
                    }
                    if (index == null) item(key = "sorting") {
                        Text("Sorting into categories…", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(14.dp))
                    }
                }
                if (!compact) Spacer(Modifier.width(20.dp))
                if (category == CONTINUE) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(if (compact) 104.dp else 124.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(continueEntries, key = { it.contentId }) { e ->
                            PosterCard(
                                title = e.title,
                                image = e.poster,
                                caption = e.subtitle ?: "${clock(e.positionMs)} of ${clock(e.durationMs)}",
                                progress = if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else null,
                                onClick = { onResume(e) },
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(if (compact) 104.dp else 124.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(shown.size) { i ->
                            val cell = shown[i]
                            CellTile(cell, vm, tile, Modifier.onFocusChanged { if (it.hasFocus) focusedItem = (cell as? Cell.Own<T>)?.v })
                        }
                    }
                }
            }
        }
    }
    hideAsk?.let { c ->
        MenuDialog(
            title = c.label,
            subtitle = "${c.count} titles",
            items = listOf(MenuItem("Hide this category", "↺ at the bottom of the list brings it back") {
                vm?.hideVodCategory(c.id)
                if (category == c.id) category = ALL_ITEMS
            }),
            onDismiss = { hideAsk = null },
        )
    }
}

/** The rows open while the list's still coming; only an empty one (no films from your provider) has nothing to show. */
internal fun opensOnRows(items: List<*>?): Boolean = items == null || items.isNotEmpty()

/** Top rated: 7+ and well-known first (a film rated by thousands beats one rated by twenty). */
internal fun <T> topRated(info: PhoneCatalogueInfo<T>, all: List<T>, nameOf: (T) -> String): List<T> =
    byKey(all.filter { info.ratingValue(it) >= 7.0 }) {
        com.titanejstudios.tuner.data.SmartCategories.wellKnown(info.ratingValue(it), info.vm.titleFacts.get(nameOf(it), info.isSeries)?.votes)
    }.take(30)

/** Films | Series, top left: which you're on, and OK on the other to switch. */
@Composable
internal fun FilmsSeriesSwitch(isSeries: Boolean, onSwitch: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton("Films", { if (isSeries) onSwitch() }, selected = !isSeries)
        PillButton("Series", { if (!isSeries) onSwitch() }, selected = isSeries)
    }
}

@Composable
fun MoviesScreen(vm: TunerViewModel) {
    LaunchedEffect(Unit) { vm.loadMovies() }
    LaunchedEffect(vm.movies != null) { if (vm.movies != null) vm.loadStreamingRows(isSeries = false) }
    var resumeAsk by remember { mutableStateOf<com.titanejstudios.tuner.data.VodItem?>(null) }
    var menuFor by remember { mutableStateOf<com.titanejstudios.tuner.data.VodItem?>(null) }
    val continueEntries = remember(vm.resume, vm.started, vm.activeProfile.id) {
        vm.myResume.values.filter { it.seriesId == null }.sortedByDescending { it.updatedAt }
    }
    CatalogueScreen(
        title = "Films",
        items = vm.movies,
        status = vm.vodStatus,
        categoryOf = { it.category },
        nameOf = { it.name },
        imageOf = { it.poster },
        detailsOf = { m -> listOfNotNull(m.category, vm.ratingLabelFor(m.name, false, m.rating)).joinToString("  ·  ") },
        continueEntries = continueEntries,
        onReload = { vm.loadMovies(force = true) },
        switchLabel = "Series ›",
        onSwitch = { vm.navigate(com.titanejstudios.tuner.Screen.Series) },
        onResume = { vm.playResume(it) },
        tile = { m, mod ->
            // Its IMDb rating, looked up the first time it's on screen.
            LaunchedEffect(m.id) { vm.requestRatings(listOf(m.name), isSeries = false) }
            val r = vm.resume[m.id]
            PosterCard(
                title = m.name,
                image = m.poster,
                caption = listOfNotNull(vm.ratingLabelFor(m.name, false, m.rating), if (vm.inWatchlist(m.id)) "✓ My list" else null)
                    .joinToString("  ·  ").ifEmpty { null },
                progress = r?.let { if (it.durationMs > 0) it.positionMs.toFloat() / it.durationMs else null },
                onClick = { vm.openMovieInfo(m) },
                onLongClick = { menuFor = m },
                modifier = mod,
            )
        },
        myList = remember(vm.watchlist) { vm.watchlist.filter { !it.isSeries }.mapNotNull { it.toVod() } },
        updating = vm.vodUpdating,
        onSurprise = { vm.surpriseMe() },
        // Kids have no other way in: the menu says Films & TV, and they don't get Settings › Plex.
        onPlex = if (vm.activeProfile.kids && vm.kidsHavePlex) ({ vm.openPlexLibrary() }) else null,
        onServer = if (vm.media.linked && !vm.activeProfile.kids) ({ vm.openMediaLibrary(vm.media.servers.first()) }) else null,
        serverLabel = vm.media.label,
        tintOn = vm.tintFromPicture,
        compact = compactLayout(vm),
        phone = PhoneCatalogueInfo(vm, { it.id }, { vm.ratingValueFor(it.name, false, it.rating) }, { it.rating }, isSeries = false),
    )
    menuFor?.let { m ->
        MenuDialog(
            title = m.name,
            items = buildList {
                add(MenuItem("ℹ Film info & trailer") { vm.openFilmInfo(m.name, isSeries = false) })
                add(MenuItem(if (vm.inWatchlist(m.id)) "Remove from My list" else "＋ Add to My list") { vm.toggleWatchlist(m) })
                add(MenuItem("Play from the beginning") { vm.playMovie(m, fromStart = true) })
                add(MenuItem("📚 Add to a collection…") { vm.collectingItem = com.titanejstudios.tuner.data.WatchItem.of(m, System.currentTimeMillis()) })
                if ((vm.plexLinked || vm.media.linked) && vm.preferPlexFilms) add(MenuItem("Play the IPTV copy", "your provider's") { vm.playMovie(m, fromStart = false, viaPlex = false) })
                if (vm.isPhone && vm.link.linked) add(MenuItem("📺 Watch on TV") { vm.watchOnTv(vm.filmJson(m)) })
                if (vm.isPhone) addAll(downloadItems(vm, m.id) { vm.downloadMovie(m) })
            },
            onDismiss = { menuFor = null },
        )
    }
    resumeAsk?.let { m ->
        val r = vm.resume[m.id]
        MenuDialog(
            title = m.name,
            items = listOf(
                MenuItem("Resume", r?.let { clock(it.positionMs) }) { vm.playMovie(m, fromStart = false) },
                MenuItem("Start from the beginning") { vm.playMovie(m, fromStart = true) },
            ),
            onDismiss = { resumeAsk = null },
        )
    }
}

@Composable
fun SeriesScreen(vm: TunerViewModel) {
    LaunchedEffect(Unit) { vm.loadSeries() }
    LaunchedEffect(vm.series != null) { if (vm.series != null) vm.loadStreamingRows(isSeries = true) }
    var menuFor by remember { mutableStateOf<com.titanejstudios.tuner.data.SeriesItem?>(null) }
    val continueEntries = remember(vm.resume, vm.started, vm.activeProfile.id) {
        vm.myResume.values.filter { it.seriesId != null }.sortedByDescending { it.updatedAt }
    }
    CatalogueScreen(
        title = "Series",
        items = vm.series,
        status = vm.vodStatus,
        categoryOf = { it.category },
        nameOf = { it.name },
        imageOf = { it.cover },
        detailsOf = { s -> listOfNotNull(s.category, vm.ratingLabelFor(s.name, true, s.rating), s.plot).joinToString("  ·  ") },
        continueEntries = continueEntries,
        onReload = { vm.loadSeries(force = true) },
        switchLabel = "Films ›",
        onSwitch = { vm.back() },
        onResume = { vm.playResume(it) },
        tile = { s, mod ->
            LaunchedEffect(s.id) { vm.requestRatings(listOf(s.name), isSeries = true) }
            PosterCard(
                title = s.name,
                image = s.cover,
                caption = listOfNotNull(
                    vm.followedSeries.firstOrNull { it.series.id == s.id && it.newEpisodes > 0 }?.let { "🆕 ${it.newEpisodes} new episode" + if (it.newEpisodes > 1) "s" else "" },
                    vm.ratingLabelFor(s.name, true, s.rating),
                    if (vm.inWatchlist(s.id)) "✓ My list" else null,
                )
                    .joinToString("  ·  ").ifEmpty { null },
                progress = null,
                onClick = { vm.openSeriesBest(s) },
                onLongClick = { menuFor = s },
                modifier = mod,
            )
        },
        myList = remember(vm.watchlist) { vm.watchlist.filter { it.isSeries }.mapNotNull { it.toSeries() } },
        updating = vm.vodUpdating,
        // Kids have no other way in: the menu says Films & TV, and they don't get Settings › Plex.
        onPlex = if (vm.activeProfile.kids && vm.kidsHavePlex) ({ vm.openPlexLibrary() }) else null,
        onServer = if (vm.media.linked && !vm.activeProfile.kids) ({ vm.openMediaLibrary(vm.media.servers.first()) }) else null,
        serverLabel = vm.media.label,
        tintOn = vm.tintFromPicture,
        compact = compactLayout(vm),
        phone = PhoneCatalogueInfo(vm, { it.id }, { vm.ratingValueFor(it.name, true, it.rating) }, { it.rating }, isSeries = true),
    )
    menuFor?.let { s ->
        MenuDialog(
            title = s.name,
            items = listOf(
                MenuItem("Open", if (vm.plexLinked || vm.media.linked) "from your provider" else null) { vm.openSeriesDetail(s) },
                MenuItem("ℹ Series info & trailer") { vm.openFilmInfo(s.name, isSeries = true) },
                MenuItem(if (vm.inWatchlist(s.id)) "Remove from My list" else "＋ Add to My list") { vm.toggleWatchlist(s) },
                MenuItem("📚 Add to a collection…") { vm.collectingItem = com.titanejstudios.tuner.data.WatchItem.of(s, System.currentTimeMillis()) },
            ),
            onDismiss = { menuFor = null },
        )
    }
}

@Composable
fun SeriesDetailScreen(vm: TunerViewModel) {
    val s = vm.openSeries ?: return
    val eps = vm.episodes
    val seasons = remember(eps) { eps.orEmpty().map { it.season }.distinct().sorted() }
    // Start on the season of the episode you were last watching
    val lastWatched = remember(eps, vm.resume) {
        eps.orEmpty().filter { vm.resume.containsKey(it.id) }.maxByOrNull { vm.resume[it.id]?.updatedAt ?: 0L }
    }
    // The episode you're up to: the last one watched, or the next one if you'd nearly finished it.
    val upTo = remember(eps, lastWatched) {
        val list = eps.orEmpty()
        val r = lastWatched?.let { vm.resume[it.id] }
        if (lastWatched == null || r == null) null
        else if (r.durationMs > 0 && r.positionMs >= r.durationMs * 0.9) list.getOrNull(list.indexOf(lastWatched) + 1) ?: lastWatched
        else lastWatched
    }
    var season by remember(seasons) { mutableStateOf(upTo?.season ?: seasons.firstOrNull() ?: 1) }
    val shown = remember(eps, season) { eps.orEmpty().filter { it.season == season }.distinctBy { it.id } }
    var resumeAsk by remember { mutableStateOf<Episode?>(null) }
    var episodeMenu by remember { mutableStateOf<Episode?>(null) }
    var seriesMenu by remember { mutableStateOf(false) }
    val firstFocus = remember { FocusRequester() }
    val episodeFocus = remember { FocusRequester() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val target = remember(shown, upTo) { shown.indexOfFirst { it.id == upTo?.id } }
    LaunchedEffect(eps != null) {
        delay(60)
        if (target >= 0) {
            // Straight to the episode you're up to.
            runCatching { listState.scrollToItem(target) }
            delay(40)
            runCatching { episodeFocus.requestFocus() }
        } else runCatching { firstFocus.requestFocus() }
    }

val paneA: @Composable (Modifier) -> Unit = { pane ->
        Column(pane.fillMaxHeight()) {
            // The poster gives way so the name and buttons always fit on screen.
            Box(Modifier.weight(1f, fill = false).aspectRatio(2f / 3f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(10.dp)).background(TunerColors.Panel)) {
                if (s.cover != null) AsyncImage(model = s.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(12.dp))
            Text(s.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            s.rating?.let { Text("★ $it", color = TunerColors.Gold, fontSize = 15.sp) }
            s.plot?.let { Text(it, color = TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) }
            Spacer(Modifier.height(12.dp))
            SeriesButtons(vm, s, eps, season) { seriesMenu = true }
        }
    }
    val paneB: @Composable (Modifier) -> Unit = { pane ->
        Column(pane) {
            if (eps == null) {
                CenterMessage("Loading episodes…")
                return@Column
            }
            if (eps.isEmpty()) {
                val problem = vm.episodesError
                if (problem == null) CenterMessage("No episodes found")
                else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(problem, color = TunerColors.TextPrimary, fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    Spacer(Modifier.height(14.dp))
                    PillButton("↻ Try again", { vm.retryEpisodes() }, selected = true)
                }
                return@Column
            }
            // How far through the whole series, and a way back to the very first episode.
            val done = remember(eps, vm.resume) { vm.finishedIds() }
            val unique = remember(eps) { eps.distinctBy { it.id } }
            val watchedCount = remember(unique, vm.resume, done) {
                unique.count { e -> e.id in done || vm.resume[e.id]?.let { r -> r.durationMs > 0 && r.positionMs >= r.durationMs * 0.9 } == true }
            }
            val firstEp = remember(unique) { unique.filter { it.season > 0 }.minWithOrNull(compareBy({ it.season }, { it.number })) ?: unique.first() }
            val carryOn: (() -> Unit)? = upTo?.let { u -> { vm.playEpisode(u, eps, fromStart = vm.resume[u.id] == null) } }
            SeriesProgress(
                watched = watchedCount, total = unique.size,
                upToLabel = upTo?.let { "S${it.season} E${it.number}" }, onCarryOn = carryOn,
                onFromStart = { vm.playEpisode(firstEp, eps, fromStart = true) },
            )
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons, key = { it }) { n ->
                    PillButton(
                        "Season $n",
                        { season = n },
                        selected = n == season,
                        modifier = if (n == season) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(shown, key = { it.id }) { e ->
                    val r = vm.resume[e.id]
                    FocusSurface(
                        memoryKey = "ep|${e.id}",
                        onClick = { if (r != null) resumeAsk = e else vm.playEpisode(e, eps, fromStart = true) },
                        onLongClick = { episodeMenu = e },
                        baseColor = TunerColors.Panel,
                        modifier = Modifier.fillMaxWidth().height(96.dp)
                            .then(if (e.id == upTo?.id) Modifier.focusRequester(episodeFocus) else Modifier),
                    ) { focused ->
                        Row(Modifier.fillMaxSize().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(width = 136.dp, height = 76.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF0B0E12))) {
                                val img = e.image ?: s.cover
                                if (img != null) AsyncImage(model = img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                if (r != null && r.durationMs > 0) {
                                    ProgressBar(r.positionMs.toFloat() / r.durationMs, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(4.dp))
                                }
                            }
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                val finished = e.id in done || (r != null && r.durationMs > 0 && r.positionMs >= r.durationMs * 0.9)
                                Text(
                                    (if (finished) "✓ " else "") + "${e.number}. ${tidyEpisodeTitle(e.title, s.name, e.number)}" +
                                        (if (vm.downloads.any { it.contentId == e.id }) "  ⬇" else ""),
                                    color = if (finished && !focused) Color(0xFFB8C4E6) else Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                e.plot?.let {
                                    Text(it, color = if (focused) Color(0xDDFFFFFF) else TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (e.durationSecs > 0) {
                                Text("${e.durationSecs / 60} min", color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }
    }
    // Phones held upright: one above the other instead of side by side.
    if (narrowScreen()) {
        Column(Modifier.fillMaxSize().skyBackground().padding(14.dp)) {
            // A small header instead of the big poster.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 70.dp, height = 105.dp).clip(RoundedCornerShape(8.dp)).background(TunerColors.Panel)) {
                    if (s.cover != null) AsyncImage(model = s.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.padding(top = 6.dp)) { SeriesButtons(vm, s, eps, season) { seriesMenu = true } }
                }
            }
            Spacer(Modifier.height(14.dp))
            paneB(Modifier.fillMaxWidth().weight(1f))
        }
    } else {
        Row(
        Modifier
            .fillMaxSize()
            .skyBackground()
            .padding(horizontal = 40.dp, vertical = 28.dp)
    ) {
            paneA(Modifier.width(300.dp))
            paneB(Modifier.weight(1f))
        }
    }

    episodeMenu?.let { e ->
        MenuDialog(
            title = "S${e.season} E${e.number}  ${tidyEpisodeTitle(e.title, s.name, e.number)}",
            items = buildList {
                add(MenuItem("▶ Play") { vm.playEpisode(e, eps.orEmpty(), fromStart = vm.resume[e.id] == null) })
                add(MenuItem("Start from the beginning") { vm.playEpisode(e, eps.orEmpty(), fromStart = true) })
                add(MenuItem("✓ Mark watched") { vm.markEpisodesWatched(listOf(e), "S${e.season} E${e.number}") })
                if (vm.isPhone && vm.link.linked) add(MenuItem("📺 Watch on TV") { vm.watchOnTv(vm.episodeJson(e)) })
                if (vm.isPhone) addAll(downloadItems(vm, e.id) { vm.downloadEpisode(e) })
            },
            onDismiss = { episodeMenu = null },
        )
    }
    if (seriesMenu) {
        val all = eps.orEmpty().distinctBy { it.id }
        MenuDialog(
            title = "Mark as watched",
            items = buildList {
                val inSeason = all.filter { it.season == season }
                if (inSeason.isNotEmpty()) add(MenuItem("✓ Season $season watched", "${inSeason.size} episodes") { vm.markEpisodesWatched(inSeason, "${s.name} season $season") })
                add(MenuItem("✓ Whole series watched", "${all.size} episodes") { vm.markEpisodesWatched(all, s.name) })
            },
            onDismiss = { seriesMenu = false },
        )
    }
    resumeAsk?.let { e ->
        val r = vm.resume[e.id]
        MenuDialog(
            title = "S${e.season} E${e.number}  ${tidyEpisodeTitle(e.title, s.name, e.number)}",
            items = listOf(
                MenuItem("Resume", r?.let { clock(it.positionMs) }) { vm.playEpisode(e, eps.orEmpty(), fromStart = false) },
                MenuItem("Start from the beginning") { vm.playEpisode(e, eps.orEmpty(), fromStart = true) },
            ),
            onDismiss = { resumeAsk = null },
        )
    }
}

/** The series page's buttons: My list, ⭐ Follow, ✓ Watched…, and ℹ About it (the info card). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SeriesButtons(vm: TunerViewModel, s: SeriesItem, eps: List<Episode>?, season: Int, onWatched: () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PillButton(if (vm.inWatchlist(s.id)) "✓ My list" else "＋ My list", { vm.toggleWatchlist(s) }, compact = true)
        val following = vm.isFollowing(s)
        PillButton(if (following) "⭐ Following" else "⭐ Follow", { vm.toggleFollowSeries(s) }, compact = true, selected = following)
        if (!eps.isNullOrEmpty()) PillButton("✓ Watched…", onWatched, compact = true)
        PillButton("ℹ About it", { vm.openFilmInfo(s.name, isSeries = true) }, compact = true)
    }
}

/** Menu items for saving a film or episode on a phone, or playing and deleting the saved copy. */
internal fun downloadItems(vm: TunerViewModel, contentId: String, start: () -> Unit): List<MenuItem> {
    val d = vm.downloads.firstOrNull { it.contentId == contentId }
    return when {
        d == null -> listOf(MenuItem("⬇ Download", "watch it offline") { start() })
        vm.downloader.isReady(contentId) -> listOf(
            MenuItem("▶ Play the download") { vm.playDownload(d) },
            MenuItem("🗑 Delete the download") { vm.removeDownload(contentId) },
        )
        else -> listOf(MenuItem("⬇ Downloading…", "cancel") { vm.removeDownload(contentId) })
    }
}


/** What the phone layout needs to know about each item. */
internal class PhoneCatalogueInfo<T>(
    val vm: TunerViewModel,
    val idOf: (T) -> String,
    /** The best known rating out of 10 (IMDb, TMDB, or the provider's). */
    val ratingValue: (T) -> Double,
    /** The provider's own rating (to pick which titles to look up first). */
    val providerRating: (T) -> String?,
    val isSeries: Boolean,
    /** Silo's titles among them (not on a mood's page, which has its own pick of titles). */
    val withSilo: Boolean = true,
)

private const val BROWSE = "Browse"

/**
 * Phones: Films | Series | Plex tabs, a search box, then rows like Netflix – Carry on watching,
 * My list, Recently added, Top rated and one per category ("See all ›" opens a grid with sorting).
 */
@Composable
private fun <T> PhoneCatalogue(
    info: PhoneCatalogueInfo<T>,
    title: String,
    items: List<T>?,
    status: String?,
    categoryOf: (T) -> String,
    nameOf: (T) -> String,
    continueEntries: List<ResumeEntry>,
    onReload: () -> Unit,
    onSwitch: () -> Unit,
    tile: @Composable (T, Modifier) -> Unit,
    onResume: (ResumeEntry) -> Unit,
    myList: List<T>,
    updating: Boolean,
    onPlex: (() -> Unit)?,
    onEverything: (() -> Unit)? = null,
    onServer: (() -> Unit)? = null,
    serverLabel: String = "",
) {
    val vm = info.vm
    var haHold by remember { mutableStateOf<com.titanejstudios.tuner.LikePick?>(null) }
    LaunchedEffect(Unit) { vm.refreshHaWatchlist() }
    LaunchedEffect(Unit) { vm.loadTrending() }
    var category by remember { mutableStateOf(BROWSE) }
    var sort by remember { mutableStateOf("new") }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val shownTitles = rememberShownTitles(info, items, nameOf, categoryOf)
    val all = shownTitles?.all.orEmpty()
    // Flicker's own categories (TMDB's genres and so on, with your Plex).
    val index = rememberCatIndex(info, all, nameOf, categoryOf)
    val plexFound = rememberPlexMatches(vm, query, info.isSeries)
    val inGrid = query.isNotBlank() || category != BROWSE
    // ⇅ Highest rated: look up every title in this category first, and sort again as they arrive.
    LaunchedEffect(sort, category, index, all) {
        if (sort != "rating" || category == BROWSE) {
            vm.requestSortRatings(emptyList())
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(RATING_SORT_WAIT_MS)
        val names = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { index?.let { namesToRate(it.cells(if (category == ALL_ITEMS) CatIndex.ALL_ID else category, all), nameOf) } ?: if (category == ALL_ITEMS) all.map(nameOf) else emptyList() }.getOrDefault(emptyList())
        }
        requestRatingsForSort(vm, names, info.isSeries)
    }
    val ratingsTick = rememberRatingsTick(vm, sort == "rating" && category != BROWSE)
    // Sorted in the background (on the screen's own thread it froze a TV).
    val gridCalc: List<Cell<T>>? = rememberInBackground(all, category, sort, query, index, ratingsTick, initial = null as List<Cell<T>>?) {
        when {
            query.isNotBlank() -> searchRank(all.filter { nameOf(it).contains(query.trim(), ignoreCase = true) }, query, nameOf).map<T, Cell<T>> { Cell.Own(it) }
            category == BROWSE -> null
            category == ALL_ITEMS -> sortCells(index?.cells(CatIndex.ALL_ID, all) ?: all.map<T, Cell<T>> { Cell.Own(it) }, sort, info, nameOf)
            else -> sortCells(index?.cells(category, all).orEmpty(), sort, info, nameOf)
        }
    }
    val grid: List<Cell<T>>? = if (!inGrid) null else gridCalc ?: emptyList()
    Column(Modifier.fillMaxSize().background(TunerColors.BackgroundBottom).padding(horizontal = 10.dp, vertical = 8.dp)) {
        // Films | Series | Plex, 🔍 and ⋯
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillButton("Films", { if (info.isSeries) onSwitch() }, selected = !info.isSeries, compact = true)
                PillButton("Series", { if (!info.isSeries) onSwitch() }, selected = info.isSeries, compact = true)
                if (onPlex != null) PillButton("Plex", onPlex, compact = true)
                if (onServer != null) PillButton(serverLabel, onServer, compact = true)
                if (onEverything != null) PillButton("Plex + provider", onEverything, compact = true)
            }
            // A gap, so a half-scrolled button doesn't butt up against 🎲.
            Spacer(Modifier.width(8.dp))
            if (!info.isSeries) {
                PillButton("🎲", { vm.surpriseMe() }, compact = true)
                Spacer(Modifier.width(6.dp))
            }
            PillButton("🔍", { searching = true }, selected = query.isNotBlank(), compact = true)
            Spacer(Modifier.width(6.dp))
            PillButton("⋯", { menu = true }, compact = true)
        }
        if (updating) Text("⟳ Updating the list…", color = TunerColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(8.dp))
        when {
            shownTitles == null -> CenterMessage(status ?: "Loading…")
            all.isEmpty() -> CenterMessage("Nothing here – your provider may not include $title.")
            grid != null -> {
                // A category (or search results): chips, sorting and a grid.
                Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillButton(if (query.isNotBlank()) "✕ \"$query\"" else "‹ All", {
                        query = ""
                        category = BROWSE
                    }, compact = true)
                    listOf("new" to "Recently added", "rating" to "Rating", "year" to "Year", "az" to "A–Z").forEach { (k, label) ->
                        PillButton(label, { sort = k }, selected = sort == k, compact = true)
                    }
                }
                if (query.isBlank()) {
                    Spacer(Modifier.height(6.dp))
                    CategoryChips(listOf(ALL_ITEMS) + index?.cats?.map { it.id }.orEmpty(), category, label = { id -> if (id == ALL_ITEMS) id else index?.label(id) ?: id }) { category = it }
                }
                Spacer(Modifier.height(8.dp))
                val plexExtra = if (query.isBlank()) emptyList() else plexOnly(plexFound.orEmpty(), grid.mapNotNull { (it as? Cell.Own<T>)?.v }.map(nameOf))
                val siloExtra = remember(vm.media.titles, query, grid, plexExtra) {
                    if (query.isBlank()) emptyList() else siloOnly(vm, query, info.isSeries, grid.mapNotNull { (it as? Cell.Own<T>)?.v }.map(nameOf) + plexExtra.map { it.title })
                }
                if (grid.isEmpty() && plexExtra.isEmpty() && siloExtra.isEmpty()) CenterMessage(if (gridCalc == null) "Sorting…" else if (query.isNotBlank() && plexFound == null) "Searching…" else "Nothing found")
                else LazyVerticalGrid(
                    columns = GridCells.Adaptive(104.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(grid.size) { i -> CellTile(grid[i], vm, tile, Modifier) }
                    if (plexExtra.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Text("On your Plex", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                        items(plexExtra.size) { i -> PlexResultTile(vm, plexExtra[i], Modifier) }
                    }
                    if (siloExtra.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Text("On ${vm.media.label}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                        items(siloExtra.size) { i -> SiloTile(vm, siloExtra[i], Modifier) }
                    }
                }
            }
            else -> {
                // Browse: rows.
                val recent = shownTitles.recent
                // Top rated: real ratings (IMDb/TMDB) as they arrive – the provider's best-scored first in line.
                LaunchedEffect(all) {
                    val candidates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { byKey(all) { ratingOf(info.providerRating(it)) }.take(120) }.getOrDefault(emptyList()) } + recent
                    vm.requestRatings(candidates.map(nameOf), info.isSeries)
                }
                val top = rememberTopRated(info, all, nameOf)
                val rowCells = rememberBrowseRows(index, all, info, nameOf)
                val rowsMap = rememberStreamRows(vm, info.isSeries)
                val hero = remember(rowsMap) { heroPicks(rowsMap) }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp)) {
                    if (hero.isNotEmpty()) item(key = "hero") { StreamHero(vm, hero, compact = true) }
                    val plexGoing = vm.myPlexItems.filter { (it.subtitle?.let { t -> Regex("^S\\d+ E\\d+").containsMatchIn(t) } == true) == info.isSeries }
                    val siloGoing = siloCarryOn(vm, info.isSeries)
                    if (continueEntries.isNotEmpty() || plexGoing.isNotEmpty() || siloGoing.isNotEmpty()) {
                        item(key = "h-cont") { RowTitle("Carry on watching", null) }
                        item(key = "r-cont") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(plexGoing.size) { pi -> val it = plexGoing[pi]
                                    PosterCard(
                                        title = it.title, image = it.image,
                                        caption = listOfNotNull(it.subtitle?.substringBefore("  "), "Plex").joinToString(" · "),
                                        progress = if (it.durationMs > 0) it.viewOffsetMs.toFloat() / it.durationMs else null,
                                        onClick = { vm.openPlexItemInfo(it) }, modifier = Modifier.width(112.dp),
                                    )
                                }
                                items(siloGoing.size) { si -> SiloGoingTile(vm, siloGoing[si], Modifier.width(112.dp)) }
                                items(continueEntries.size) { ci -> val e = continueEntries[ci]
                                    PosterCard(
                                        title = e.title, image = e.poster,
                                        caption = e.subtitle ?: "${clock(e.positionMs)} of ${clock(e.durationMs)}",
                                        progress = if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else null,
                                        onClick = { onResume(e) }, modifier = Modifier.width(112.dp),
                                    )
                                }
                            }
                        }
                    }
                    // Keys by position: a provider category called "Top rated" (say) mustn't clash.
                    var rowNo = 0
                    fun row(name: String, list: List<T>, seeAll: (() -> Unit)?) {
                        if (list.isEmpty()) return
                        val n = rowNo++
                        item(key = "h$n") { RowTitle(name, seeAll) }
                        item(key = "r$n") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(list.size) { i -> tile(list[i], Modifier.width(112.dp)) }
                            }
                        }
                    }
                    trendingRow(vm, info.isSeries, 112.dp, 18.sp)
                    myListRow(vm, info.isSeries, myList, tile, 112.dp, 18.sp) { haHold = it }
                    streamRows(vm, rowsMap, if (info.isSeries) vm.streamBusySeries else vm.streamBusyFilms, 112.dp, 18.sp)
                    // Christmas (in season) first, then Recently added, Top rated, New releases and the genres.
                    val smartRows = index?.let { browseRows(it.cats) }.orEmpty()
                    fun cellRow(id: String, label: String) {
                        val cells = rowCells[id].orEmpty()
                        if (cells.isEmpty()) return
                        val n = rowNo++
                        item(key = "h$n") { RowTitle(label) { sort = "new"; category = id } }
                        item(key = "r$n") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(cells.size) { i -> CellTile(cells[i], vm, tile, Modifier.width(112.dp)) }
                            }
                        }
                    }
                    smartRows.filter { it.section == com.titanejstudios.tuner.data.SmartCategories.SEC_TOP }.forEach { cellRow(it.id, it.label) }
                    val newest = recentCells(recent, index)
                    if (newest.isNotEmpty()) {
                        val n = rowNo++
                        item(key = "h$n") { RowTitle("Recently added") { sort = "new"; category = ALL_ITEMS } }
                        item(key = "r$n") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(newest.size) { i -> CellTile(newest[i], vm, tile, Modifier.width(112.dp)) }
                            }
                        }
                    }
                    row("Top rated", top) { sort = "rating"; category = ALL_ITEMS }
                    smartRows.filter { it.section != com.titanejstudios.tuner.data.SmartCategories.SEC_TOP }.forEach { cellRow(it.id, it.label) }
                }
            }
        }
    }
    if (searching) {
        TextInputDialog(title = "Search $title", initial = query, label = "Title", onDismiss = { searching = false }) {
            searching = false
            query = it.trim()
        }
    }
    if (menu) {
        MenuDialog(
            title,
            buildList {
                add(MenuItem("↻ Reload the list") { onReload() })
                if (!vm.activeProfile.kids) add(MenuItem(if (vm.hideAdult) "Show adult titles" else "Hide adult titles", if (vm.hideAdult) "hidden now" else "shown now") { vm.toggleHideAdult() })
            },
            onDismiss = { menu = false },
        )
    }
    haHold?.let { HaHoldMenu(vm, it) { haHold = null } }
}

@Composable
private fun RowTitle(text: String, seeAll: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (seeAll != null) Text("See all ›", color = TunerColors.Accent, fontSize = 14.sp, modifier = Modifier.clickableNoFocus(seeAll).padding(6.dp))
    }
}

/** A tap target for phones (no TV focus). */
private fun Modifier.clickableNoFocus(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)


/** Plex and your provider in one list: each title once, saying where you have it. */
@Composable
fun LibraryScreen(vm: TunerViewModel) {
    val shows = vm.libraryShows
    LaunchedEffect(shows) { vm.loadLibrary() }
    val mood = vm.libraryMood?.let { com.titanejstudios.tuner.data.Moods.byKey(it) }
    CatalogueScreen(
        title = mood?.let { "${it.emoji} ${it.label}" } ?: if (shows) "All my series" else "All my films",
        items = vm.library,
        status = vm.libraryStatus,
        categoryOf = { it.where },
        nameOf = { it.title },
        imageOf = { it.poster },
        detailsOf = { t -> listOfNotNull(t.year, t.rating, t.where).joinToString("  ·  ") },
        continueEntries = emptyList(),
        onReload = { vm.loadLibrary(force = true) },
        switchLabel = if (mood != null) "All films ›" else if (shows) "Films ›" else "Series ›",
        onSwitch = { if (mood != null) vm.clearMood() else vm.switchLibrary() },
        onResume = {},
        tile = { t, mod ->
            PosterCard(
                title = t.title,
                image = t.poster,
                caption = when {
                    t.plex != null && (t.film != null || t.series != null) -> "Plex + provider"
                    t.plex != null -> "Plex"
                    else -> "Provider"
                },
                progress = null,
                onClick = { vm.openLibraryTitle(t) },
                onLongClick = { vm.openFilmInfo(t.title + (t.year?.let { " ($it)" } ?: ""), isSeries = shows) },
                modifier = mod,
            )
        },
        tintOn = vm.tintFromPicture,
        compact = compactLayout(vm),
        // Highest rated: IMDb/TMDB only (Plex's, or looked up) – never a Rotten Tomatoes percentage.
        phone = PhoneCatalogueInfo(vm, { it.key }, { t -> t.plex?.score ?: vm.ratingValueFor(t.title, shows, t.film?.rating ?: t.series?.rating) }, { null }, isSeries = shows, withSilo = vm.libraryMood == null),
        filmsSeries = false,
    )
}


/** 📚 Add to a collection: pick one, or start a new one. */
@Composable
fun CollectionPicker(vm: TunerViewModel, item: com.titanejstudios.tuner.data.WatchItem) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        TextInputDialog(title = "New collection", hint = "Christmas films, Friday film night…", label = "Name", onDismiss = { naming = false; vm.collectingItem = null }) { name ->
            vm.addToCollection(name, item)
            vm.collectingItem = null
        }
        return
    }
    MenuDialog(
        title = "Add ${item.name} to…",
        items = vm.collections.keys.map { name -> MenuItem("📚 $name", "${vm.collections[name]?.size ?: 0}") { vm.addToCollection(name, item); vm.collectingItem = null } } +
            MenuItem("＋ A new collection…") { naming = true; vm.collectingItem = item },
        onDismiss = { if (!naming) vm.collectingItem = null },
    )
}

/** Your collections: one at a time, with everything in it. */
@Composable
fun CollectionsScreen(vm: TunerViewModel) {
    val names = vm.collections.keys.toList()
    var current by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(vm.openCollection ?: names.firstOrNull()) }
    var menuFor by remember { mutableStateOf<com.titanejstudios.tuner.data.WatchItem?>(null) }
    val raw = current?.let { vm.collections[it] }.orEmpty()
    // ⇅ the same sort as the film and series pages ("Usual order" = the order you added them).
    // ⇅ Highest rated: look every title up first, and sort again as the ratings arrive.
    LaunchedEffect(raw, vm.vodSort) {
        if (vm.vodSort != "rating") {
            vm.requestSortRatings(emptyList())
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(RATING_SORT_WAIT_MS)
        vm.requestSortRatings(raw.map { it.name to it.isSeries }.distinct().take(RATING_SORT_MAX))
    }
    val ratingsTick = rememberRatingsTick(vm, vm.vodSort == "rating")
    val list = remember(raw, vm.vodSort, ratingsTick) {
        when (vm.vodSort) {
            "new" -> raw.sortedByDescending { it.added }
            "year" -> raw.sortedByDescending { com.titanejstudios.tuner.integrations.Tmdb.cleanTitle(it.name).second ?: 0 }
            "az" -> raw.sortedBy { com.titanejstudios.tuner.integrations.Tmdb.cleanTitle(it.name).first.lowercase() }
            "rating" -> byKey(raw) { vm.ratingValueFor(it.name, it.isSeries, it.rating) }
            else -> raw
        }
    }
    Column(Modifier.fillMaxSize().background(TunerColors.BackgroundBottom).padding(horizontal = 32.dp, vertical = 20.dp)) {
        Text("Your collections", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEach { n -> PillButton(n, { current = n }, selected = n == current, compact = true) }
            PillButton("⇅ " + (VOD_SORTS.firstOrNull { it.first == vm.vodSort }?.second ?: "Sort"), { vm.nextVodSort() }, compact = true)
            current?.let { c -> PillButton("🗑 Delete \"$c\"", { vm.deleteCollection(c) }, compact = true) }
        }
        Spacer(Modifier.height(14.dp))
        if (names.isEmpty()) CenterMessage("No collections yet. Hold OK on a film or series › Add to a collection.")
        else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(list.size, key = { list[it].id }) { i ->
                val w = list[i]
                PosterCard(
                    title = w.name, image = w.image, caption = if (w.isSeries) "Series" else "Film", progress = null,
                    onClick = { vm.openWatchItem(w) }, onLongClick = { menuFor = w },
                )
            }
        }
    }
    menuFor?.let { w ->
        MenuDialog(
            title = w.name,
            items = listOf(
                MenuItem("▶ Open") { vm.openWatchItem(w) },
                MenuItem("Remove from \"$current\"") { current?.let { vm.removeFromCollection(it, w.id) } },
            ),
            onDismiss = { menuFor = null },
        )
    }
}


// ---------------- Films & TV, Netflix-style: a feature at the top, then rows ----------------

/** A title for the feature at the top: "Popular on Netflix", the pick, and whether it's yours. */
internal class HeroPick(val service: String, val pick: com.titanejstudios.tuner.LikePick)

/** The feature candidates: popular titles you have first (then any with a picture), one per title. */
internal fun heroPicks(rows: Map<com.titanejstudios.tuner.integrations.Tmdb.Service, com.titanejstudios.tuner.StreamRow>): List<HeroPick> {
    val all = com.titanejstudios.tuner.integrations.Tmdb.SERVICES.mapNotNull { svc -> rows[svc]?.let { svc to it } }
        .flatMap { (svc, r) -> (r.top + r.rest).map { HeroPick(svc.name, it) } }.filter { it.pick.part.backdrop != null }
    val yours = all.filter { it.pick.yours }
    return (yours.ifEmpty { all.take(6) }).distinctBy { it.pick.part.title.lowercase() }.take(8)
}

/** The big picture at the top: backdrop, title, a few words, ▶ Play (or Open) and More info. Changes every 10 seconds. */
@Composable
internal fun StreamHero(vm: TunerViewModel, picks: List<HeroPick>, compact: Boolean, playFocus: FocusRequester? = null, onButtonsFocused: () -> Unit = {}) {
    StreamHeroCard(
        picks, compact, playFocus,
        onButtonsFocused = onButtonsFocused,
        onPrimary = { p -> if (p.yours) vm.chooseLikePickFromBrowse(p) else vm.addWatchFor(p.part.title) },
        onInfo = { p -> vm.openFilmInfo(p.part.title, p.series) },
        // Its trailer, silently behind it (the "Trailers play silently" setting; never in Lite mode).
        trailerFor = if (vm.trailerAutoplay) ({ p -> vm.trailerKeyFor(p.part.title, p.series) }) else null,
    )
}

/** The feature itself (no view model, so it can be drawn in the layout tests). */
@Composable
internal fun StreamHeroCard(
    picks: List<HeroPick>,
    compact: Boolean,
    playFocus: FocusRequester? = null,
    onPrimary: (com.titanejstudios.tuner.LikePick) -> Unit,
    onInfo: (com.titanejstudios.tuner.LikePick) -> Unit,
    /** Looks up a title's trailer (YouTube id), or null for no trailers. */
    trailerFor: (suspend (com.titanejstudios.tuner.LikePick) -> String?)? = null,
    /** Its buttons got the focus (TVs scroll right to the top, so the whole feature shows). */
    onButtonsFocused: () -> Unit = {},
) {
    if (picks.isEmpty()) return
    var index by remember(picks) { mutableStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    // The trailer showing now (it starts a few seconds after each title appears).
    var trailer by remember { mutableStateOf<String?>(null) }
    // Next title every 10 seconds – 45 while a trailer plays – but never while you're on its buttons.
    LaunchedEffect(picks) {
        var seconds = 0
        while (picks.size > 1) {
            delay(1_000L)
            seconds++
            if (!focused && seconds >= (if (trailer != null) 45 else 10)) {
                index = (index + 1) % picks.size
                seconds = 0
            }
        }
    }
    val h = picks[index % picks.size]
    val p = h.pick
    LaunchedEffect(h) {
        trailer = null
        if (trailerFor == null) return@LaunchedEffect
        val key = runCatching { trailerFor(p) }.getOrNull() ?: return@LaunchedEffect
        delay(3_000L)
        trailer = key
    }
    val yours = p.yours
    // At least this tall, and taller when a long title needs it (it used to clip the top off).
    Box(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 210.dp else 300.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel),
    ) {
        AsyncImage(model = p.part.backdrop, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        // The trailer over the picture: the whole card on a phone, the right-hand 16:9 on a TV (the words stay on the left).
        trailer?.let { id ->
            androidx.compose.runtime.key(id) {
                Box(Modifier.matchParentSize()) {
                    MutedTrailer(
                        id,
                        if (compact) Modifier.fillMaxSize()
                        else Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(16f / 9f),
                    )
                }
            }
        }
        Box(
            Modifier.matchParentSize().background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xEE000000), Color(0x99000000), Color(0x00000000))),
            ),
        )
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth(if (compact) 0.85f else 0.55f).padding(if (compact) 14.dp else 24.dp),
        ) {
            Text("Popular on ${h.service}" + if (yours) "  ·  In library" else "", color = TunerColors.Accent, fontSize = if (compact) 12.sp else 15.sp, fontWeight = FontWeight.Bold)
            Text(p.part.title, color = Color.White, fontSize = if (compact) 22.sp else 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = if (compact) 26.sp else 34.sp)
            Text(
                listOfNotNull(p.part.year, p.part.rating?.let { "★ " + String.format(java.util.Locale.UK, "%.1f", it) }).joinToString("  ·  "),
                color = Color(0xFFD5DCF2), fontSize = if (compact) 12.sp else 15.sp,
            )
            p.part.overview?.let {
                Text(it, color = Color(0xFFD5DCF2), fontSize = if (compact) 12.sp else 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.onFocusChanged {
                    focused = it.hasFocus
                    if (it.hasFocus) onButtonsFocused()
                },
            ) {
                PillButton(
                    if (yours) (if (p.show != null || p.plex?.isShow == true || p.silo?.isSeries == true) "▶ Open" else "▶ Play") else "🔎 Watch for",
                    { onPrimary(p) },
                    if (playFocus != null) Modifier.focusRequester(playFocus) else Modifier,
                    compact = true, selected = true,
                )
                PillButton("ℹ More info", { onInfo(p) }, compact = true)
            }
        }
    }
}

/** Each service's Top 10 (big numbers, like Netflix) then the rest of what's popular on it; your copies marked In library. */
internal fun androidx.compose.foundation.lazy.LazyListScope.streamRows(
    vm: TunerViewModel,
    rows: Map<com.titanejstudios.tuner.integrations.Tmdb.Service, com.titanejstudios.tuner.StreamRow>,
    busy: Boolean,
    tileWidth: androidx.compose.ui.unit.Dp,
    titleSize: androidx.compose.ui.unit.TextUnit,
) {
    if (rows.isEmpty() && busy) {
        item(key = "s-loading") { Text("Loading what's popular…", color = TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(vertical = 10.dp)) }
        return
    }
    for (svc in com.titanejstudios.tuner.integrations.Tmdb.SERVICES) {
        val r = rows[svc] ?: continue
        if (r.top.isNotEmpty()) {
            item(key = "th-" + svc.key) {
                RowHeading(r.topLabel, titleSize)
            }
            item(key = "tr-" + svc.key) {
                PosterRow(6.dp) {
                    items(r.top.size) { i -> RankedTile(i + 1, r.top[i], tileWidth) { vm.openLikePickInfo(r.top[i]) } }
                }
            }
        }
        if (r.rest.isNotEmpty()) {
            item(key = "sh-" + svc.key) {
                RowHeading("Popular on ${svc.name}", titleSize)
            }
            item(key = "sr-" + svc.key) {
                PosterRow(10.dp) {
                    items(r.rest.size) { i -> LikeTile(r.rest[i], tileWidth) { vm.openLikePickInfo(r.rest[i]) } }
                }
            }
        }
    }
}

/** A Top 10 tile: the big number behind, the poster in front (like Netflix's Top 10 rows). */
@Composable
internal fun RankedTile(rank: Int, pick: com.titanejstudios.tuner.LikePick, width: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Box(Modifier.width(width * 1.5f)) {
        Text(
            rank.toString(),
            color = Color(0x55FFFFFF),
            fontSize = (width.value * if (rank >= 10) 0.62f else 0.9f).sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 24.dp),
        )
        Box(Modifier.align(Alignment.TopEnd)) { LikeTile(pick, width, onClick = onClick) }
    }
}

/**
 * TVs: Films or Series like Netflix – the feature at the top, then rows: Carry on watching, My list,
 * Recently added, Popular on Netflix / Apple TV+ / …, Top rated and your provider's categories.
 * "☰ Categories" opens the old list-and-grid view.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun <T> TvBrowse(
    info: PhoneCatalogueInfo<T>,
    title: String,
    all: List<T>,
    recent: List<T>,
    /** What it's waiting for, while [all] isn't ready yet. */
    loading: String?,
    categoryOf: (T) -> String,
    nameOf: (T) -> String,
    continueEntries: List<ResumeEntry>,
    tile: @Composable (T, Modifier) -> Unit,
    onResume: (ResumeEntry) -> Unit,
    myList: List<T>,
    updating: Boolean,
    onCategories: () -> Unit,
    switchLabel: String,
    onSwitch: () -> Unit,
    onSurprise: (() -> Unit)?,
    onPlex: (() -> Unit)?,
    onServer: (() -> Unit)?,
    serverLabel: String,
    onEverything: (() -> Unit)?,
    filmsSeries: Boolean = true,
) {
    val vm = info.vm
    var haHold by remember { mutableStateOf<com.titanejstudios.tuner.LikePick?>(null) }
    LaunchedEffect(Unit) { vm.refreshHaWatchlist() }
    LaunchedEffect(Unit) { vm.loadTrending() }
    val rowsMap = rememberStreamRows(vm, info.isSeries)
    val hero = remember(rowsMap) { heroPicks(rowsMap) }
    LaunchedEffect(all) {
        if (all.isEmpty()) return@LaunchedEffect
        val candidates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { byKey(all) { ratingOf(info.providerRating(it)) }.take(120) }.getOrDefault(emptyList()) } + recent
        vm.requestRatings(candidates.map(nameOf), info.isSeries)
    }
    val top = rememberTopRated(info, all, nameOf)
    val index = rememberCatIndex(info, all, nameOf, categoryOf)
    val rowCells = rememberBrowseRows(index, all, info, nameOf)
    val first = remember { FocusRequester() }
    val rowsFocus = remember { FocusRequester() }
    // The big panel at the top follows the highlighted poster (BrowseHero); until one's highlighted,
    // one of the popular titles you have.
    val rowSpec = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
    val browseFocus = remember(info.isSeries, rowSpec) { BrowseFocus(info.isSeries, rowSpec) }
    LaunchedEffect(hero.firstOrNull()?.pick?.part?.title) {
        val p = hero.firstOrNull()?.pick ?: return@LaunchedEffect
        if (browseFocus.target == null) {
            browseFocus.target = HeroTarget(p.part.title + (p.part.year?.let { " ($it)" } ?: ""), p.part.poster, isSeries = p.series, yours = p.yours)
        }
    }
    val heroShown = rememberHero(vm, browseFocus)
    // 🔍 Search: your provider's and your Plex's, in place of the rows (Back clears it).
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = query.isNotBlank()) { query = "" }
    val plexFound = rememberPlexMatches(vm, query, info.isSeries)
    val found = rememberInBackground(all, query, initial = emptyList<T>()) { if (query.isBlank()) emptyList() else searchRank(all.filter { nameOf(it).contains(query.trim(), ignoreCase = true) }, query, nameOf) }
    var screenHasFocus by remember { mutableStateOf(false) }
    val waiting by androidx.compose.runtime.rememberUpdatedState(loading != null)
    LaunchedEffect(Unit) {
        // The first poster (the rows' first focusable, once they've arrived); else ☰ Categories.
        for (go in 0 until 32) {
            if (go >= 16 && !waiting) break
            delay(150)
            if (screenHasFocus) return@LaunchedEffect
            runCatching { rowsFocus.requestFocus() }
        }
        if (!screenHasFocus) runCatching { first.requestFocus() }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalBrowseFocus provides browseFocus) {
    Box(Modifier.fillMaxSize().background(TunerColors.BackgroundBottom)) {
    if (query.isBlank()) HeroBackdrop(heroShown)
    Column(
        Modifier.fillMaxSize().onFocusChanged { screenHasFocus = it.hasFocus }.padding(horizontal = 40.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (filmsSeries) FilmsSeriesSwitch(isSeries = info.isSeries, onSwitch = onSwitch)
            else Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.width(16.dp))
            (loading ?: if (updating) "Updating the list…" else factsProgressText(vm) ?: imdbLimitText(vm))?.let { Text(it, fontSize = 14.sp, color = TunerColors.TextSecondary, maxLines = 1) }
            Spacer(Modifier.weight(1f))
            PillButton(if (query.isBlank()) "🔍 Search" else "🔍 \"$query\"", { typing = true }, selected = query.isNotBlank(), compact = true)
            Spacer(Modifier.width(8.dp))
            if (query.isNotBlank()) {
                PillButton("✕ Clear", { query = "" }, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            PillButton("☰ Categories", onCategories, Modifier.focusRequester(first), compact = true)
            Spacer(Modifier.width(8.dp))
            if (onSurprise != null) {
                PillButton("🎲 Surprise me", onSurprise, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onPlex != null) {
                PillButton("Plex ›", onPlex, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onServer != null) {
                PillButton("$serverLabel ›", onServer, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            if (onEverything != null) {
                PillButton("Plex + provider ›", onEverything, compact = true)
            }
            if (!filmsSeries) {
                Spacer(Modifier.width(8.dp))
                PillButton(switchLabel, onSwitch, compact = true)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (query.isNotBlank()) {
            val plexExtra = plexOnly(plexFound.orEmpty(), found.map(nameOf))
            val siloExtra = remember(vm.media.titles, query, found, plexExtra) { siloOnly(vm, query, info.isSeries, found.map(nameOf) + plexExtra.map { it.title }) }
            if (found.isEmpty() && plexExtra.isEmpty() && siloExtra.isEmpty()) {
                CenterMessage(if (plexFound == null || loading != null) "Searching…" else "Nothing found for \"$query\"")
            } else LazyVerticalGrid(
                columns = GridCells.Adaptive(112.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(found.size) { i -> tile(found[i], Modifier) }
                if (plexExtra.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text("On your Plex", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                    items(plexExtra.size) { i -> PlexResultTile(vm, plexExtra[i], Modifier) }
                }
                if (siloExtra.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text("On ${vm.media.label}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                    items(siloExtra.size) { i -> SiloTile(vm, siloExtra[i], Modifier) }
                }
                if (plexFound == null) item(span = { GridItemSpan(maxLineSpan) }) { Text("Looking on your Plex…", color = TunerColors.TextSecondary, fontSize = 14.sp) }
            }
        } else {
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        // A fixed height, so the rows don't move as the panel's words change.
        Box(Modifier.fillMaxWidth().height(196.dp).padding(top = 4.dp)) { HeroDetails(vm, browseFocus, heroShown) }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f)) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        // A whole row fits, whatever the space; the highlighted one lines up with its title at the top.
        val tileWidth = browseTileWidth(maxHeight, density)
        val headroom = with(density) { browseHeadingHeight(density).toPx() }
        val rowsSpec = remember(rowSpec, headroom) { rowTitleSpec(rowSpec, headroom) }
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowsSpec) {
        LazyColumn(Modifier.fillMaxSize().focusRequester(rowsFocus), state = listState, verticalArrangement = Arrangement.spacedBy(ROW_GAP), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            // Carry on watching: your provider's and your Plex's, part-watched.
            val plexGoing = vm.myPlexItems.filter { (it.subtitle?.let { s -> Regex("^S\\d+ E\\d+").containsMatchIn(s) } == true) == info.isSeries }
            val siloGoing = siloCarryOn(vm, info.isSeries)
            if (continueEntries.isNotEmpty() || plexGoing.isNotEmpty() || siloGoing.isNotEmpty()) {
                item(key = "h-cont") { RowHeading("Carry on watching", 20.sp) }
                item(key = "r-cont") {
                    PosterRow(12.dp) {
                        items(plexGoing.size) { pi ->
                            val it = plexGoing[pi]
                            PosterCard(
                                title = it.title, image = it.image,
                                caption = listOfNotNull(it.subtitle?.substringBefore("  "), "Plex").joinToString(" · "),
                                progress = if (it.durationMs > 0) it.viewOffsetMs.toFloat() / it.durationMs else null,
                                onClick = { vm.openPlexItemInfo(it) }, modifier = Modifier.width(tileWidth),
                                // (A film's is its year, which the panel shows already.)
                                heroNote = it.subtitle?.substringBefore("  ")?.takeIf { info.isSeries }, yours = true,
                            )
                        }
                        items(siloGoing.size) { si -> SiloGoingTile(vm, siloGoing[si], Modifier.width(tileWidth)) }
                        items(continueEntries.size) { ci ->
                            val e = continueEntries[ci]
                            PosterCard(
                                title = e.title, image = e.poster,
                                caption = e.subtitle ?: "${clock(e.positionMs)} of ${clock(e.durationMs)}",
                                progress = if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else null,
                                onClick = { onResume(e) }, modifier = Modifier.width(tileWidth),
                                heroNote = e.subtitle ?: "${clock(e.positionMs)} of ${clock(e.durationMs)}",
                            )
                        }
                    }
                }
            }
            var rowNo = 0
            fun row(name: String, list: List<T>) {
                if (list.isEmpty()) return
                val n = rowNo++
                item(key = "h$n") { RowHeading(name, 20.sp) }
                item(key = "r$n") {
                    PosterRow(12.dp) {
                        items(list.size) { i -> tile(list[i], Modifier.width(tileWidth)) }
                    }
                }
            }
            trendingRow(vm, info.isSeries, tileWidth, 20.sp)
            myListRow(vm, info.isSeries, myList, tile, tileWidth, 20.sp) { haHold = it }
            streamRows(vm, rowsMap, if (info.isSeries) vm.streamBusySeries else vm.streamBusyFilms, tileWidth, 20.sp)
            // Christmas (in season) and New releases first, then Recently added, Top rated and the genres.
            val smartRows = index?.let { browseRows(it.cats) }.orEmpty()
            fun cellRow(id: String, label: String) {
                val cells = rowCells[id].orEmpty()
                if (cells.isEmpty()) return
                val n = rowNo++
                item(key = "h$n") { RowHeading(label, 20.sp) }
                item(key = "r$n") {
                    PosterRow(12.dp) {
                        items(cells.size) { i -> CellTile(cells[i], vm, tile, Modifier.width(tileWidth)) }
                    }
                }
            }
            smartRows.filter { it.section == com.titanejstudios.tuner.data.SmartCategories.SEC_TOP }.forEach { cellRow(it.id, it.label) }
            val newest = recentCells(recent, index)
            if (newest.isNotEmpty()) {
                val n = rowNo++
                item(key = "h$n") { RowHeading("Recently added", 20.sp) }
                item(key = "r$n") {
                    PosterRow(12.dp) {
                        items(newest.size) { i -> CellTile(newest[i], vm, tile, Modifier.width(tileWidth)) }
                    }
                }
            }
            row("Top rated", top)
            smartRows.filter { it.section != com.titanejstudios.tuner.data.SmartCategories.SEC_TOP }.forEach { cellRow(it.id, it.label) }
        }
        }
        }
        }
    }
    }
    }
    haHold?.let { HaHoldMenu(vm, it) { haHold = null } }
    if (typing) {
        TextInputDialog(title = "Search $title", initial = query, label = "Title", onDismiss = { typing = false }) {
            typing = false
            query = it.trim()
        }
    }
}

/** A title tidied for matching ("The Batman (2022)" → "batman"). */
private val notLetters = Regex("[^a-z0-9]")

private fun searchKey(name: String): String =
    com.titanejstudios.tuner.integrations.Tmdb.cleanTitle(name).first.lowercase().removePrefix("the ").replace(notLetters, "")

/** Best matches first: the title itself, then starting with it, then the rest (each A–Z). */
internal fun <T> searchRank(list: List<T>, q: String, nameOf: (T) -> String): List<T> {
    val want = searchKey(q)
    return list.sortedWith(compareBy<T>({ val k = searchKey(nameOf(it)); if (k == want) 0 else if (k.startsWith(want)) 1 else 2 }, { nameOf(it).lowercase() }))
}

/** Your Plex's films (or shows) for [query] – null while it looks, empty when Plex isn't linked. */
@Composable
internal fun rememberPlexMatches(vm: TunerViewModel, query: String, series: Boolean): List<com.titanejstudios.tuner.integrations.Plex.Entry>? {
    var found by remember { mutableStateOf<List<com.titanejstudios.tuner.integrations.Plex.Entry>?>(emptyList()) }
    LaunchedEffect(query, series) {
        val q = query.trim()
        if (q.isEmpty() || !vm.plexLinked || (vm.activeProfile.kids && !vm.kidsHavePlex)) {
            found = emptyList()
            return@LaunchedEffect
        }
        found = null
        delay(250)
        found = vm.plexFeature.searchTitles(q, series, kidsOnly = vm.activeProfile.kids)
    }
    return found
}

/** Silo's for [query] that aren't among [haveNames]. */
internal fun siloOnly(vm: TunerViewModel, query: String, series: Boolean, haveNames: List<String>): List<com.titanejstudios.tuner.integrations.MediaServer.Item> {
    if (vm.activeProfile.kids) return emptyList()
    val have = haveNames.map(::searchKey).toSet()
    return vm.media.titles.search(query, series).filter { searchKey(it.name) !in have }.distinctBy { searchKey(it.name) + "|" + it.year }
}

/** Part-watched on your Silo, Jellyfin or Emby (and the next episode of its shows), for Carry on watching. */
internal fun siloCarryOn(vm: TunerViewModel, series: Boolean): List<com.titanejstudios.tuner.integrations.MediaServer.Item> {
    if (vm.activeProfile.kids) return emptyList()
    return vm.media.resume.filter { (it.type == "Episode") == series && (series || it.type == "Movie") }
}

@Composable
internal fun SiloGoingTile(vm: TunerViewModel, i: com.titanejstudios.tuner.integrations.MediaServer.Item, modifier: Modifier) {
    val where = if (i.type == "Episode" && i.season != null && i.episode != null) "S${i.season} E${i.episode}" else null
    PosterCard(
        title = i.seriesName?.takeIf { i.type == "Episode" } ?: i.name, image = i.image,
        caption = listOfNotNull(where, vm.serverLabel(i)).joinToString(" · "),
        progress = if (i.durationMs > 0 && i.positionMs > 0) i.positionMs.toFloat() / i.durationMs else null,
        onClick = { vm.openSiloGoing(i) }, modifier = modifier, heroNote = where, yours = true,
    )
}

/** The Top 10 and Popular on… rows, with your Silo copies marked. Not on kids' profiles, even if a grown-up's was open before. */
@Composable
internal fun rememberStreamRows(vm: TunerViewModel, series: Boolean): Map<com.titanejstudios.tuner.integrations.Tmdb.Service, com.titanejstudios.tuner.StreamRow> {
    val rows = if (series) vm.streamRowsSeries else vm.streamRowsFilms
    val kids = vm.activeProfile.kids
    return remember(rows, vm.media.titles, kids) { if (kids) emptyMap() else rows.mapValues { vm.withSilo(it.value) } }
}

/** Plex results that aren't already among your provider's ([haveNames]). */
internal fun plexOnly(plex: List<com.titanejstudios.tuner.integrations.Plex.Entry>, haveNames: List<String>): List<com.titanejstudios.tuner.integrations.Plex.Entry> {
    val have = haveNames.map(::searchKey).toSet()
    return plex.filter { searchKey(it.title) !in have }.distinctBy { searchKey(it.title) + "|" + it.year }
}

@Composable
internal fun PlexResultTile(vm: TunerViewModel, e: com.titanejstudios.tuner.integrations.Plex.Entry, modifier: Modifier) {
    PosterCard(
        title = e.title + (e.year?.let { " ($it)" } ?: ""), image = e.image,
        caption = ratedCaption(vm, titleOf(e), e.isShow, e.score, null, "Plex"),
        progress = null,
        onClick = { vm.openPlexEntryInfo(e) },
        modifier = modifier,
        badges = e.quality,
        yours = true,
    )
}

/** This week's trending films (or series), as tiles: In library when you have it, OK for its info card. */
internal fun trendingPicks(vm: TunerViewModel, series: Boolean): List<com.titanejstudios.tuner.LikePick> =
    if (vm.activeProfile.kids) emptyList() else vm.trendingFor(series).map { t ->
        val tr = t.trend
        com.titanejstudios.tuner.LikePick(
            part = com.titanejstudios.tuner.integrations.Tmdb.Part(tr.title, tr.year, tr.poster, tr.backdrop, tr.overview, tr.rating),
            series = series, film = t.film, show = t.series, onTv = null, plex = t.plex, silo = t.silo ?: vm.siloCopy(tr.title, tr.year, series),
        )
    }

/** 🔥 Trending now: near the top of Films and Series. */
internal fun androidx.compose.foundation.lazy.LazyListScope.trendingRow(
    vm: TunerViewModel,
    series: Boolean,
    tileWidth: androidx.compose.ui.unit.Dp,
    titleSize: androidx.compose.ui.unit.TextUnit,
) {
    val picks = trendingPicks(vm, series)
    if (picks.isEmpty()) return
    item(key = "h-trending") { RowHeading("🔥 Trending now", titleSize) }
    item(key = "r-trending") {
        PosterRow(10.dp) {
            items(picks.size) { i -> LikeTile(picks[i], tileWidth) { vm.openLikePickInfo(picks[i]) } }
        }
    }
}

/** Your Home Assistant watchlist titles for this page: films on Films, series on Series (unknown ones on both). */
internal fun haPicksFor(vm: TunerViewModel, series: Boolean): List<com.titanejstudios.tuner.LikePick> =
    if (vm.activeProfile.kids) emptyList() else vm.haPicks.map { it.second }.filter { p ->
        p.series == series || (!p.yours && p.part.year == null && p.part.poster == null)
    }

/**
 * ★ My list: your Home Assistant watchlist first (OK for info, hold for ✓ Done), then the titles
 * you've saved in Flicker.
 */
internal fun <T> androidx.compose.foundation.lazy.LazyListScope.myListRow(
    vm: TunerViewModel,
    series: Boolean,
    myList: List<T>,
    tile: @Composable (T, Modifier) -> Unit,
    tileWidth: androidx.compose.ui.unit.Dp,
    titleSize: androidx.compose.ui.unit.TextUnit,
    onHold: (com.titanejstudios.tuner.LikePick) -> Unit,
) {
    val ha = haPicksFor(vm, series)
    if (ha.isEmpty() && myList.isEmpty()) return
    item(key = "h-mylist") { RowHeading("★ My list", titleSize) }
    item(key = "r-mylist") {
        PosterRow(10.dp) {
            items(ha.size) { i -> LikeTile(ha[i], tileWidth, onLongClick = { onHold(ha[i]) }) { vm.openLikePickInfo(ha[i]) } }
            items(myList.size) { i -> tile(myList[i], Modifier.width(tileWidth)) }
        }
    }
}

/** Hold on a Home Assistant watchlist title: tick it off, or its info. */
@Composable
private fun HaHoldMenu(vm: TunerViewModel, p: com.titanejstudios.tuner.LikePick, onDismiss: () -> Unit) {
    MenuDialog(
        title = p.part.title,
        subtitle = "On your Home Assistant watchlist",
        items = listOf(
            MenuItem("✓ Done – tick it off") { vm.haTickOff(p.part.title) },
            MenuItem("ℹ More info") { vm.openLikePickInfo(p) },
        ),
        onDismiss = onDismiss,
    )
}
