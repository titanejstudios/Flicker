package com.titanejstudios.tuner.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.titanejstudios.tuner.data.CatIndex
import com.titanejstudios.tuner.data.Cell
import com.titanejstudios.tuner.data.RatingRules
import com.titanejstudios.tuner.data.SmartCategories
import com.titanejstudios.tuner.data.buildCatIndex
import com.titanejstudios.tuner.data.browseRows
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.openSiloInfo
import com.titanejstudios.tuner.serverLabel
import com.titanejstudios.tuner.plexCatalogue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Newest added first (each id read once, not once per comparison). */
internal fun <T> newestFirst(list: List<T>, idOf: (T) -> String): List<T> =
    list.map { it to addedOrder(idOf(it)) }.sortedByDescending { it.second }.map { it.first }

/** Leaves out adult titles if [hideAdult], and picks the newest. */
internal fun <T> shownTitles(items: List<T>, hideAdult: Boolean, idOf: (T) -> String, nameOf: (T) -> String, categoryOf: (T) -> String): com.titanejstudios.tuner.data.ShownTitles<T> {
    val all = if (!hideAdult) items else items.filter { !com.titanejstudios.tuner.data.isAdultTitle(nameOf(it), categoryOf(it)) }
    return com.titanejstudios.tuner.data.ShownTitles(all, newestFirst(all, idOf).take(30))
}

/**
 * The page's titles, worked out in the background (going through them all on the screen's own thread
 * held the page up). Null until they're ready – so an adult title is never shown first and hidden after.
 */
@Composable
internal fun <T> rememberShownTitles(info: PhoneCatalogueInfo<T>, items: List<T>?, nameOf: (T) -> String, categoryOf: (T) -> String): com.titanejstudios.tuner.data.ShownTitles<T>? {
    val vm = info.vm
    val mem = vm.browseMemory(info.isSeries)
    val hideAdult = vm.hideAdult || vm.activeProfile.kids
    val opened = remember(info.isSeries) { android.os.SystemClock.elapsedRealtime() }
    var shown by remember(info.isSeries, hideAdult, items == null) { mutableStateOf(mem.titles(items, hideAdult)) }
    LaunchedEffect(items, hideAdult) {
        val list = items ?: return@LaunchedEffect
        val kept = mem.titles(list, hideAdult)
        val first = shown == null
        shown = kept ?: withContext(Dispatchers.Default) {
            shownTitles(list, hideAdult, info.idOf, nameOf, categoryOf).also { mem.keepTitles(list, hideAdult, it) }
        }
        if (first && list.isNotEmpty()) com.titanejstudios.tuner.data.AppLog.info(
            "Speed: ${if (info.isSeries) "Series" else "Films"} page had its titles ${android.os.SystemClock.elapsedRealtime() - opened} ms after opening",
        )
    }
    return shown
}

@Composable
internal fun <T> rememberCatIndex(info: PhoneCatalogueInfo<T>, all: List<T>, nameOf: (T) -> String, categoryOf: (T) -> String): CatIndex<T>? {
    val vm = info.vm
    val facts = vm.titleFacts
    val mem = vm.browseMemory(info.isSeries)
    val who = vm.activeProfile.id
    LaunchedEffect(all, vm.tmdbKey) {
        if (all.isEmpty()) return@LaunchedEffect
        // Once the page has settled: it goes through every title.
        kotlinx.coroutines.delay(4_000)
        val names = withContext(Dispatchers.Default) { newestFirst(all, info.idOf).map(nameOf) }
        facts.start(vm.tmdbKey, names, info.isSeries)
    }
    var index by remember(info.isSeries, who) { mutableStateOf(mem.index(all, who)) }
    var plex by remember(info.isSeries, who) { mutableStateOf(if (index != null) mem.plex else emptyList()) }
    LaunchedEffect(info.isSeries, vm.plexLinked, who) {
        plex = runCatching { vm.plexCatalogue(info.isSeries) }.getOrDefault(emptyList())
    }
    val version = facts.version
    val hidden = vm.vodHiddenCats
    val christmas = facts.christmas
    val halloween = facts.halloween
    // Not on kids' profiles (Silo isn't there at all).
    val silo = if (vm.activeProfile.kids || !info.withSilo) com.titanejstudios.tuner.integrations.SiloTitles.NONE else vm.media.titles
    LaunchedEffect(Unit) { vm.media.loadTitles() }
    LaunchedEffect(all, plex, silo, version, hidden, christmas, halloween, who) {
        if (all.isEmpty()) return@LaunchedEffect
        // What's known about each title first, or the categories are worked out twice.
        // (Reading it moves the version on, which starts this again.)
        runCatching { facts.load() }
        if (facts.version != version) return@LaunchedEffect
        // If it ever fails (short of memory, say), keep what's there – the provider's lists still work.
        withContext(Dispatchers.Default) {
            val key = listOf(plex, silo, version, hidden, christmas, halloween)
            mem.index(all, who, key) ?: runCatching {
                val t0 = android.os.SystemClock.elapsedRealtime()
                buildCatIndex(all, plex, info.isSeries, nameOf, categoryOf, hidden, christmas, halloween, silo.of(info.isSeries)) { k -> facts.getKey(k) }.also {
                    mem.keepIndex(all, who, key, plex, it)
                    com.titanejstudios.tuner.data.AppLog.info("Speed: ${if (info.isSeries) "series" else "films"} sorted into categories in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                }
            }.onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't sort Films & TV into categories", it) }
                .getOrNull()
        }?.let { index = it }
    }
    return index
}

/** Cells in the order picked with ⇅ (Highest rated goes by the rating shown). */
internal fun <T> sortCells(
    cells: List<Cell<T>>,
    sort: String,
    info: PhoneCatalogueInfo<T>,
    nameOf: (T) -> String,
): List<Cell<T>> {
    val facts = info.vm.titleFacts
    // Each title tidied once, not once per comparison while sorting.
    // The remembered tidy-up (no regex per title).
    fun name(c: Cell<T>) = when (c) {
        is Cell.Own -> SmartCategories.parse(nameOf(c.v)).first.lowercase()
        is Cell.Px -> c.e.title.lowercase()
        is Cell.Ms -> c.i.name.lowercase()
    }
    fun year(c: Cell<T>): Int = when (c) {
        is Cell.Own -> SmartCategories.parse(nameOf(c.v)).second?.toIntOrNull() ?: 0
        is Cell.Px -> c.e.year?.toIntOrNull() ?: 0
        is Cell.Ms -> c.i.year ?: 0
    }
    fun <K : Comparable<K>> keyed(key: (Cell<T>) -> K, desc: Boolean): List<Cell<T>> {
        val k = cells.map { it to key(it) }
        return (if (desc) k.sortedByDescending { it.second } else k.sortedBy { it.second }).map { it.first }
    }
    fun rated(c: Cell<T>): Double = when (c) {
        is Cell.Own -> RatingRules.order(info.ratingValue(c.v), facts.get(nameOf(c.v), info.isSeries)?.votes)
        is Cell.Px -> RatingRules.order(c.e.score ?: info.vm.ratingValueFor(titleOf(c.e), info.isSeries, null), facts.get(c.e.title + (c.e.year?.let { " ($it)" } ?: ""), info.isSeries)?.votes)
        is Cell.Ms -> RatingRules.order(c.i.score ?: info.vm.ratingValueFor(titleOf(c.i), info.isSeries, null), facts.get(c.i.name + (c.i.year?.let { " ($it)" } ?: ""), info.isSeries)?.votes)
    }
    return when (sort) {
        "new" -> {
            val (own, others) = cells.partition { it is Cell.Own }
            val (silo, px) = others.partition { it is Cell.Ms }
            own.map { c -> c to ((c as? Cell.Own<T>)?.let { addedOrder(info.idOf(it.v)) } ?: 0L) }
                .sortedByDescending { it.second }.map { it.first } + px + silo.sortedByDescending { (it as Cell.Ms).i.addedMs }
        }
        "rating" -> byKey(cells) { rated(it) }
        "year" -> keyed({ year(it) }, desc = true)
        "az" -> keyed({ name(it) }, desc = false)
        else -> cells
    }
}

/** A cell as a poster: your provider's through [tile], Plex's opening its info card. */
@Composable
internal fun <T> CellTile(cell: Cell<T>, vm: com.titanejstudios.tuner.TunerViewModel?, tile: @Composable (T, Modifier) -> Unit, modifier: Modifier) {
    when (cell) {
        is Cell.Own -> tile(cell.v, modifier)
        is Cell.Px -> if (vm != null) PlexResultTile(vm, cell.e, modifier)
        is Cell.Ms -> if (vm != null) SiloTile(vm, cell.i, modifier)
    }
}

/** "Sorting your films with TMDB… 1,240 of 8,310" while it looks titles up. */
internal fun factsProgressText(vm: com.titanejstudios.tuner.TunerViewModel): String? =
    vm.titleFacts.progress?.let { (done, of) ->
        String.format(java.util.Locale.UK, "Sorting into categories… %,d of %,d", done, of)
    }

/**
 * ⇅ Highest rated used to sort before most ratings had arrived (they were only looked up for the
 * posters on screen), so nearly everything counted as 0 and stayed in the usual order. Now every
 * title being sorted is asked for (up to [RATING_SORT_MAX] at a time – OMDb allows 1,000 a day).
 * Only for the category you stop on: each one you passed on the way down the list used to add its own.
 */
internal const val RATING_SORT_MAX = 500

internal fun requestRatingsForSort(vm: com.titanejstudios.tuner.TunerViewModel, names: List<String>, isSeries: Boolean) {
    vm.requestSortRatings(names.distinct().take(RATING_SORT_MAX).map { it to isSeries })
}

/** How long you stay on a category before its ratings are looked up. */
internal const val RATING_SORT_WAIT_MS = 800L

/**
 * While sorting by rating: a value that moves on every few seconds as ratings (and vote counts)
 * come in, to put in [rememberInBackground]'s keys. In steps, so the posters don't jump with every
 * single rating. Stays still for the other sorts.
 */
@Composable
internal fun rememberRatingsTick(vm: com.titanejstudios.tuner.TunerViewModel, on: Boolean): Any {
    var tick by remember { mutableStateOf<Any>(0) }
    LaunchedEffect(on) {
        if (!on) return@LaunchedEffect
        while (true) {
            val now = Triple(vm.vodRatings.size, vm.ratingsDone, vm.titleFacts.version)
            if (now != tick) tick = now
            kotlinx.coroutines.delay(2_500)
        }
    }
    return tick
}

/** IMDb's lookups for the day are used up (shared by all your devices): says so, rather than ratings just stopping. */
internal fun imdbLimitText(vm: com.titanejstudios.tuner.TunerViewModel): String? =
    if (vm.imdbAgainAt > vm.now) "IMDb's limit for today is reached – new ratings are TMDB's for now" else null

/** The names to look ratings up by for titles that aren't your provider's. */
internal fun titleOf(e: Plex.Entry): String = e.title + (e.year?.let { " ($it)" } ?: "")
internal fun titleOf(i: com.titanejstudios.tuner.integrations.MediaServer.Item): String = i.name + (i.year?.let { " ($it)" } ?: "")

/** What to look up for ⇅ Highest rated: all of your provider's, and Plex's and Silo's without a score of their own. */
internal fun <T> namesToRate(cells: List<Cell<T>>, nameOf: (T) -> String): List<String> = cells.mapNotNull { c ->
    when (c) {
        is Cell.Own -> nameOf(c.v)
        is Cell.Px -> if (c.e.score == null) titleOf(c.e) else null
        is Cell.Ms -> if (c.i.score == null) titleOf(c.i) else null
    }
}

/** A Plex or Silo poster's words: its rating (its own, or looked up the first time it's on screen), then where it is. */
@Composable
internal fun ratedCaption(vm: com.titanejstudios.tuner.TunerViewModel, name: String, isSeries: Boolean, score: Double?, from: String?, place: String): String {
    val own = RatingRules.text(score, from)
    if (own == null) LaunchedEffect(name, isSeries) { vm.requestRatings(listOf(name), isSeries) }
    return listOfNotNull(own ?: vm.ratingLabelFor(name, isSeries, null), place).joinToString("  ·  ")
}

/** "Getting ratings… 120 to go" while sorting by rating. */
internal fun ratingsProgressText(vm: com.titanejstudios.tuner.TunerViewModel, sort: String): String? =
    vm.ratingsLeft.takeIf { sort == "rating" && it > 0 }?.let { String.format(java.util.Locale.UK, "Getting ratings… %,d to go", it) }

/** One from your Silo server, as a poster: its info card, with ▶ Play or ▶ Episodes. */
@Composable
internal fun SiloTile(vm: com.titanejstudios.tuner.TunerViewModel, i: com.titanejstudios.tuner.integrations.MediaServer.Item, modifier: Modifier) {
    PosterCard(
        title = i.name + (i.year?.let { " ($it)" } ?: ""), image = i.image, caption = ratedCaption(vm, titleOf(i), i.isSeries, i.score, i.scoreFrom, vm.serverLabel(i)), progress = null,
        onClick = { vm.openSiloInfo(i) }, modifier = modifier, yours = true,
    )
}

/**
 * A row's tiles: Silo's among your provider's (every third), not after all of them, where a row of 20
 * would never reach them.
 */
internal fun <T> mixedRow(cells: List<Cell<T>>, most: Int = 20): List<Cell<T>> {
    val (silo, rest) = cells.partition { it is Cell.Ms }
    if (silo.isEmpty() || rest.isEmpty()) return cells.take(most)
    val out = ArrayList<Cell<T>>(most)
    val a = rest.iterator()
    val b = silo.iterator()
    while (out.size < most && (a.hasNext() || b.hasNext())) out += if ((out.size % 3 == 2 && b.hasNext()) || !a.hasNext()) b.next() else a.next()
    return out
}

/** Recently added: your provider's newest with Silo's newest among them. */
internal fun <T> recentCells(recent: List<T>, index: CatIndex<T>?): List<Cell<T>> =
    mixedRow(recent.map<T, Cell<T>> { Cell.Own(it) } + index?.siloAll.orEmpty().sortedByDescending { it.addedMs }.take(15).map<com.titanejstudios.tuner.integrations.MediaServer.Item, Cell<T>> { Cell.Ms(it) }, 30)

/** The titles of yours (not Plex's) among [cells]. */
internal fun <T> ownOf(cells: List<Cell<T>>): List<T> = cells.mapNotNull { (it as? Cell.Own<T>)?.v }

/**
 * [calc] worked out on a background thread whenever [keys] change, keeping the last answer
 * meanwhile ([initial] at first). For sorting and grouping thousands of titles, which froze the
 * screen when done on its own thread (Sentry FLICKER-E).
 */
@Composable
internal fun <R> rememberInBackground(vararg keys: Any?, initial: R, calc: () -> R): R {
    var value by remember { mutableStateOf(initial) }
    LaunchedEffect(*keys) {
        withContext(Dispatchers.Default) {
            runCatching { calc() }.onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't sort the list", it) }
        }.onSuccess { value = it }
    }
    return value
}

/** The tiles for each category row on the Films & TV page (newest first, 20 each), worked out in the background. */
@Composable
internal fun <T> rememberBrowseRows(index: CatIndex<T>?, all: List<T>, info: PhoneCatalogueInfo<T>, nameOf: (T) -> String): Map<String, List<Cell<T>>> {
    val mem = info.vm.browseMemory(info.isSeries)
    return rememberInBackground(index, all, initial = mem.rows(index).orEmpty()) {
        index?.let { ix ->
            mem.rows(ix) ?: browseRows(ix.cats).associate { c -> c.id to mixedRow(sortCells(ix.cells(c.id, all), "new", info, nameOf)) }.also { mem.keepRows(ix, it) }
        }.orEmpty()
    }
}

/** The best-rated titles, worked out in the background (last time's meanwhile). */
@Composable
internal fun <T> rememberTopRated(info: PhoneCatalogueInfo<T>, all: List<T>, nameOf: (T) -> String): List<T> {
    val mem = info.vm.browseMemory(info.isSeries)
    return rememberInBackground(all, info.vm.vodRatings.size, info.vm.titleFacts.version, initial = mem.top(all).orEmpty()) {
        topRated(info, all, nameOf).also { mem.keepTop(all, it) }
    }
}

/**
 * Up onto the big feature: show all of it. Waits for Android's own "keep the button on screen"
 * scroll to finish first – started together, that one won and left the top cut off.
 */
internal suspend fun scrollFullyToTop(state: androidx.compose.foundation.lazy.LazyListState) {
    kotlinx.coroutines.delay(300)
    if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
        runCatching { state.animateScrollToItem(0) }
    }
}
