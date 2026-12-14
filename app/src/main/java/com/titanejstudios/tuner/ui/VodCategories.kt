package com.titanejstudios.tuner.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.titanejstudios.tuner.data.SmartCategories
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.plexCatalogue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tile in a category: one of your provider's titles, or one from your Plex. */
internal sealed class Cell<out T> {
    class Own<out T>(val v: T) : Cell<T>()
    class Px(val e: Plex.Entry) : Cell<Nothing>()
}

/**
 * Films & TV sorted into Flicker's own categories: [own] your provider's titles per category,
 * [plex] Plex titles per category that your provider doesn't have (a Plex library lists all of its own).
 */
internal class CatIndex<T>(
    val cats: List<SmartCategories.Cat>,
    val own: Map<String, List<T>>,
    val plex: Map<String, List<Plex.Entry>>,
    /** Plex titles your provider doesn't have, for "All". */
    val plexAll: List<Plex.Entry>,
    /** Second copies of a title you already have (same name and year): shown once, not twice. */
    val dupes: Set<T> = emptySet(),
) {
    fun label(id: String): String = cats.firstOrNull { it.id == id }?.label ?: id.substringAfter(':')

    fun cells(id: String, all: List<T>): List<Cell<T>> =
        if (id == ALL_ID) (if (dupes.isEmpty()) all else all.filter { it !in dupes }).map<T, Cell<T>> { Cell.Own(it) } + plexAll.map<Plex.Entry, Cell<T>> { Cell.Px(it) }
        else own[id].orEmpty().map<T, Cell<T>> { Cell.Own(it) } + plex[id].orEmpty().map<Plex.Entry, Cell<T>> { Cell.Px(it) }

    companion object {
        const val ALL_ID = "All"
    }
}

/**
 * Builds (and keeps up to date) the categories for a Films or Series page: starts TMDB looking up
 * anything not known yet, reads your Plex once, and works the lists out again as facts arrive.
 * Null until the first go is ready (a second or two).
 */
@Composable
internal fun <T> rememberCatIndex(info: PhoneCatalogueInfo<T>, all: List<T>, nameOf: (T) -> String, categoryOf: (T) -> String): CatIndex<T>? {
    val vm = info.vm
    val facts = vm.titleFacts
    LaunchedEffect(all, vm.tmdbKey) {
        if (all.isEmpty()) return@LaunchedEffect
        val names = withContext(Dispatchers.Default) { all.sortedByDescending { addedOrder(info.idOf(it)) }.map(nameOf) }
        facts.start(vm.tmdbKey, names, info.isSeries)
    }
    var plex by remember(info.isSeries) { mutableStateOf<List<Plex.Entry>>(emptyList()) }
    LaunchedEffect(info.isSeries, vm.plexLinked, vm.activeProfile.id) {
        plex = runCatching { vm.plexCatalogue(info.isSeries) }.getOrDefault(emptyList())
    }
    var index by remember(info.isSeries) { mutableStateOf<CatIndex<T>?>(null) }
    val version = facts.version
    val hidden = vm.vodHiddenCats
    val christmas = facts.christmas
    val halloween = facts.halloween
    LaunchedEffect(all, plex, version, hidden, christmas, halloween) {
        // If it ever fails (short of memory, say), keep what's there – the provider's lists still work.
        withContext(Dispatchers.Default) {
            runCatching { buildCatIndex(all, plex, info.isSeries, nameOf, categoryOf, hidden, christmas, halloween) { k -> facts.getKey(k) } }
                .onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't sort Films & TV into categories", it) }
                .getOrNull()
        }?.let { index = it }
    }
    return index
}

internal fun <T> buildCatIndex(
    all: List<T>,
    plex: List<Plex.Entry>,
    isSeries: Boolean,
    nameOf: (T) -> String,
    categoryOf: (T) -> String,
    hidden: Set<String>,
    christmas: Set<String>,
    halloween: Set<String>,
    factsOf: (String) -> com.titanejstudios.tuner.data.TitleFacts?,
): CatIndex<T> {
    val cal = java.util.Calendar.getInstance()
    val nowYear = cal.get(java.util.Calendar.YEAR)
    val month = cal.get(java.util.Calendar.MONTH) + 1
    // A provider's category name → genres, worked out once per category (not once per film).
    val providerGenres = HashMap<String, List<String>>()
    val own = HashMap<String, MutableList<T>>()
    val ownTitles = HashSet<String>()
    // A provider often lists the same film twice (in two of its categories, or two copies): one tile
    // per title in each category. Name + year (+ 4K, which is a different copy worth having) → the
    // categories its first copy is already in.
    val firstTags = HashMap<String, Set<String>>()
    val dupes: MutableSet<T> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    for (x in all) {
        val name = nameOf(x)
        val (t, y) = SmartCategories.parse(name)
        val year = y?.toIntOrNull()
        val norm = SmartCategories.norm(t)
        ownTitles += norm
        val item = SmartCategories.Item(
            name = name, year = year, providerCategory = categoryOf(x),
            facts = factsOf(SmartCategories.key(t, year, isSeries)),
            seasonKey = SmartCategories.key(t, null, isSeries),
        )
        val tags = SmartCategories.tagsOf(item, nowYear, christmas, halloween) { c -> providerGenres.getOrPut(c) { SmartCategories.genresIn(c) } }
        val k = norm + "|" + (year ?: "") + (if (SmartCategories.FOUR_K in tags) "|4k" else "")
        val had = firstTags[k]
        if (had == null) {
            firstTags[k] = tags
            for (tag in tags) own.getOrPut(tag) { ArrayList() }.add(x)
        } else {
            dupes += x
            val now = had as? HashSet<String> ?: HashSet(had).also { firstTags[k] = it }
            for (tag in tags) if (now.add(tag)) own.getOrPut(tag) { ArrayList() }.add(x)
        }
    }
    val plexBy = HashMap<String, MutableList<Plex.Entry>>()
    val plexAll = ArrayList<Plex.Entry>()
    val seen = HashSet<String>()
    for (e in plex) {
        val (t, _) = SmartCategories.parse(e.title)
        val norm = SmartCategories.norm(t)
        val year = e.year?.toIntOrNull()
        val item = SmartCategories.Item(
            name = t, year = year, providerCategory = null,
            facts = factsOf(SmartCategories.key(t, year, isSeries)),
            plexGenres = e.genres, plexLibrary = e.library,
            seasonKey = SmartCategories.key(t, null, isSeries),
        )
        val tags = SmartCategories.tagsOf(item, nowYear, christmas, halloween)
        val yours = norm in ownTitles
        // The same film in two Plex libraries (Films and Films 4K) shows once outside its libraries.
        val firstCopy = seen.add(norm + "|" + (e.year ?: ""))
        for (tag in tags) {
            if (tag.startsWith("pl:") || (!yours && firstCopy)) plexBy.getOrPut(tag) { ArrayList() }.add(e)
        }
        if (!yours && firstCopy) plexAll += e
    }
    val counts = HashMap<String, Int>()
    own.forEach { (k, v) -> counts[k] = v.size }
    plexBy.forEach { (k, v) -> counts[k] = (counts[k] ?: 0) + v.size }
    val cats = SmartCategories.build(counts, month, hidden)
    return CatIndex(cats, own, plexBy, plexAll, dupes)
}

/** Cells in the order picked with ⇅ (Highest rated favours well-known titles). */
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
    }
    fun year(c: Cell<T>): Int = when (c) {
        is Cell.Own -> SmartCategories.parse(nameOf(c.v)).second?.toIntOrNull() ?: 0
        is Cell.Px -> c.e.year?.toIntOrNull() ?: 0
    }
    fun <K : Comparable<K>> keyed(key: (Cell<T>) -> K, desc: Boolean): List<Cell<T>> {
        val k = cells.map { it to key(it) }
        return (if (desc) k.sortedByDescending { it.second } else k.sortedBy { it.second }).map { it.first }
    }
    fun rated(c: Cell<T>): Double = when (c) {
        is Cell.Own -> SmartCategories.wellKnown(info.ratingValue(c.v), facts.get(nameOf(c.v), info.isSeries)?.votes)
        is Cell.Px -> SmartCategories.wellKnown(c.e.score ?: 0.0, facts.get(c.e.title + (c.e.year?.let { " ($it)" } ?: ""), info.isSeries)?.votes)
    }
    return when (sort) {
        "new" -> {
            val (own, px) = cells.partition { it is Cell.Own }
            own.map { c -> c to ((c as? Cell.Own<T>)?.let { addedOrder(info.idOf(it.v)) } ?: 0L) }
                .sortedByDescending { it.second }.map { it.first } + px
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
    }
}

/** Categories that make good rows on the Films & TV page (seasonal first, then new, genres, family, 4K). */
internal fun browseRows(cats: List<SmartCategories.Cat>): List<SmartCategories.Cat> =
    cats.filter {
        it.section == SmartCategories.SEC_TOP || it.section == SmartCategories.SEC_GENRES ||
            it.id == SmartCategories.NEW || it.id == SmartCategories.FOUR_K
    }.sortedBy {
        when {
            it.section == SmartCategories.SEC_TOP -> 0
            it.id == SmartCategories.NEW -> 1
            else -> 2
        }
    }.take(20)

/** "Sorting your films with TMDB… 1,240 of 8,310" while it looks titles up. */
internal fun factsProgressText(vm: com.titanejstudios.tuner.TunerViewModel): String? =
    vm.titleFacts.progress?.let { (done, of) ->
        String.format(java.util.Locale.UK, "Sorting into categories… %,d of %,d", done, of)
    }

/**
 * ⇅ Highest rated used to sort before most ratings had arrived (they were only looked up for the
 * posters on screen), so nearly everything counted as 0 and stayed in the usual order. Now every
 * title being sorted is asked for (up to [RATING_SORT_MAX] at a time – OMDb allows 1,000 a day).
 */
internal const val RATING_SORT_MAX = 500

internal fun requestRatingsForSort(vm: com.titanejstudios.tuner.TunerViewModel, names: List<String>, isSeries: Boolean) {
    if (names.isNotEmpty()) vm.requestRatings(names.distinct().take(RATING_SORT_MAX), isSeries)
}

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
            val now = vm.vodRatings.size to vm.titleFacts.version
            if (now != tick) tick = now
            kotlinx.coroutines.delay(2_500)
        }
    }
    return tick
}

/** "Getting ratings… 120 to go" while sorting by rating. */
internal fun ratingsProgressText(vm: com.titanejstudios.tuner.TunerViewModel, sort: String): String? =
    vm.ratingsLeft.takeIf { sort == "rating" && it > 0 }?.let { String.format(java.util.Locale.UK, "Getting ratings… %,d to go", it) }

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
internal fun <T> rememberBrowseRows(index: CatIndex<T>?, all: List<T>, info: PhoneCatalogueInfo<T>, nameOf: (T) -> String): Map<String, List<Cell<T>>> =
    rememberInBackground(index, all, initial = emptyMap<String, List<Cell<T>>>()) {
        index?.let { ix -> browseRows(ix.cats).associate { c -> c.id to sortCells(ix.cells(c.id, all), "new", info, nameOf).take(20) } }.orEmpty()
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
