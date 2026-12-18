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
import com.titanejstudios.tuner.plexCatalogue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        is Cell.Own -> RatingRules.order(info.ratingValue(c.v), facts.get(nameOf(c.v), info.isSeries)?.votes)
        is Cell.Px -> RatingRules.order(c.e.score ?: 0.0, facts.get(c.e.title + (c.e.year?.let { " ($it)" } ?: ""), info.isSeries)?.votes)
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
