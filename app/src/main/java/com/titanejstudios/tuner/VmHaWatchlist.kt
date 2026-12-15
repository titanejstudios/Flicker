package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.NetError
import com.titanejstudios.tuner.data.WatchFor
import com.titanejstudios.tuner.integrations.HomeAssistant
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// Your Home Assistant to-do list as a watchlist: shown in My list, added to from Flicker, ticked off
// when you've watched something to the end (or choose ✓ Done).

val TunerViewModel.haConnected: Boolean get() = store.haUrl != null && store.haToken != null && store.haList != null

/** Connects to Home Assistant and lists its to-do lists (to pick one). */
fun TunerViewModel.haConnect(address: String, token: String) {
    val a = address.trim()
    val t = token.trim()
    if (a.isEmpty() || t.isEmpty()) {
        store.haUrl = null; store.haToken = null; store.haList = null
        haPicks = emptyList(); haLists = emptyList(); haStatus = null
        // Off on every device signed in with your Google account.
        store.haAt = System.currentTimeMillis()
        cloud.syncNow()
        showNotice("Home Assistant watchlist turned off")
        return
    }
    haStatus = "Connecting to Home Assistant…"
    viewModelScope.launch {
        val r = withContext(Dispatchers.IO) { runCatching { HomeAssistant.lists(a, t) } }
        r.onSuccess { lists ->
            store.haUrl = HomeAssistant.normalise(a)
            store.haToken = t
            haLists = lists
            haStatus = if (lists.isEmpty()) "Connected, but Home Assistant has no to-do lists" else null
        }.onFailure {
            haStatus = "Couldn't connect to Home Assistant – " + (it.message?.takeIf { m -> m.startsWith("Home Assistant said") } ?: NetError.brief(it))
        }
    }
}

/** Uses [entity] ("todo.movies") as the watchlist. */
fun TunerViewModel.haChooseList(entity: String) {
    store.haList = entity
    haReadAt = 0L
    // Set up once: every device signed in with your Google account gets it on its next sync.
    store.haAt = System.currentTimeMillis()
    cloud.syncNow()
    refreshHaWatchlist(force = true)
    showNotice("Watchlist linked – it shows in My list on Home, Films and Series" + if (cloud.signedIn) ", and on your other devices shortly" else "")
}

/**
 * Reads the list (at most every 4 minutes unless [force]d) and matches each title: your films, series
 * and Plex (In library), the TV guide, or neither – those get a 🔎 Watch for, quietly.
 */
fun TunerViewModel.refreshHaWatchlist(force: Boolean = false) {
    val url = store.haUrl ?: return
    val token = store.haToken ?: return
    val list = store.haList ?: return
    if (activeProfile.kids) return
    val now = System.currentTimeMillis()
    if (!force && now - haReadAt < 4 * 60_000L) return
    haReadAt = now
    viewModelScope.launch {
        val items = withContext(Dispatchers.IO) { runCatching { HomeAssistant.items(url, token, list) } }
            .onFailure { AppLog.warn("Home Assistant watchlist", it); haStatus = "Couldn't read the Home Assistant watchlist – " + NetError.brief(it) }
            .getOrNull() ?: return@launch
        haStatus = null
        val key = tmdbKey
        // Each title as TMDB knows it (a film, else a series), so it can be matched and given a poster.
        val looked = withContext(Dispatchers.IO) {
            items.map { item ->
                async {
                    // Both looked up, then the better fit: asking "a film?" first turned most shows
                    // into some film of a similar name ("Severance" the 2006 film).
                    val film = key?.let { runCatching { Tmdb.lookup(it, item.summary, false) }.getOrNull() }
                    val show = key?.let { runCatching { Tmdb.lookup(it, item.summary, true) }.getOrNull() }
                    val series = filmOrShow(item.summary, film?.title, film?.votes ?: 0, show?.title, show?.votes ?: 0)
                    val i = if (series) show else film
                    Triple(item, series, Tmdb.Part(i?.title ?: item.summary, i?.year, i?.poster, i?.backdrop, i?.overview, i?.rating))
                }
            }.awaitAll()
        }
        val films = matchParts(looked.filter { !it.second }.map { it.third }, false)
        val shows = matchParts(looked.filter { it.second }.map { it.third }, true)
        var fi = 0
        var si = 0
        haPicks = looked.mapNotNull { (item, series, _) -> (if (series) shows.getOrNull(si++) else films.getOrNull(fi++))?.let { item to it } }
        AppLog.info(
            "Home Assistant watchlist: ${items.size} titles – ${films.size} films, ${shows.size} shows, " +
                "${haPicks.count { it.second.yours }} on your provider or Plex" +
                (if (haPicks.size < items.size) " (${items.size - haPicks.size} couldn't be matched)" else ""),
        )
        // Not to be had anywhere yet: watch for it (quietly; once).
        val have = watchForItems().map { it.words.lowercase() }.toSet()
        val missing = haPicks.map { it.second }.filter { !it.available }.map { it.part.title }.filter { it.lowercase() !in have }
        if (missing.isNotEmpty()) setWatchFor(watchFor + missing.map { WatchFor.Item(it, false).encode() })
    }
}

/** Adds [title] to the Home Assistant watchlist (from "Add to My list"), unless it's already there. */
fun TunerViewModel.haAdd(title: String) {
    val url = store.haUrl ?: return
    val token = store.haToken ?: return
    val list = store.haList ?: return
    if (haPicks.any { it.first.summary.equals(title, ignoreCase = true) || it.second.part.title.equals(title, ignoreCase = true) }) return
    viewModelScope.launch {
        withContext(Dispatchers.IO) { runCatching { HomeAssistant.add(url, token, list, title) } }
            .onFailure { showNotice("Couldn't add it to Home Assistant – " + NetError.brief(it)) }
            .onSuccess { refreshHaWatchlist(force = true) }
    }
}

/** Watched [title] to the end (or ✓ Done): ticks it off the Home Assistant watchlist. */
fun TunerViewModel.haTickOff(title: String) {
    val url = store.haUrl ?: return
    val token = store.haToken ?: return
    val list = store.haList ?: return
    fun n(s: String) = com.titanejstudios.tuner.data.PlainText.letters(com.titanejstudios.tuner.data.FilmName.parse(s).first)
    val want = n(title)
    val hit = haPicks.firstOrNull { (item, p) -> n(item.summary) == want || n(p.part.title) == want } ?: return
    viewModelScope.launch {
        withContext(Dispatchers.IO) { runCatching { HomeAssistant.complete(url, token, list, hit.first) } }
            .onSuccess {
                haPicks = haPicks.filterNot { it.first.uid == hit.first.uid }
                showNotice("✓ Ticked ${hit.first.summary} off your watchlist")
            }
            .onFailure { showNotice("Couldn't tick it off in Home Assistant – " + NetError.brief(it)) }
    }
}

/**
 * A watchlist line is a show (true) or a film: whichever's title matches the line exactly, and if
 * both (or neither) do, whichever more people know on TMDB.
 */
internal fun filmOrShow(line: String, filmTitle: String?, filmVotes: Int, showTitle: String?, showVotes: Int): Boolean {
    if (showTitle == null) return false
    if (filmTitle == null) return true
    fun n(s: String) = com.titanejstudios.tuner.data.SmartCategories.norm(com.titanejstudios.tuner.data.SmartCategories.parse(s).first)
    val want = n(line)
    val filmExact = n(filmTitle) == want
    val showExact = n(showTitle) == want
    if (showExact != filmExact) return showExact
    return showVotes > filmVotes
}

/** Is [title] in My list – your Home Assistant watchlist, or a film/series you saved from your provider? */
fun TunerViewModel.inMyList(title: String): Boolean {
    val t = title.trim()
    if (haPicks.any { it.first.summary.equals(t, ignoreCase = true) || it.second.part.title.equals(t, ignoreCase = true) }) return true
    return watchlist.any { com.titanejstudios.tuner.data.FilmName.parse(it.name).first.equals(t, ignoreCase = true) }
}

/**
 * ＋ My list on an info card, for anything (your provider, Plex, Top 10, Trending): into your Home
 * Assistant watchlist when it's linked (so it shows everywhere), else your provider's copy.
 */
fun TunerViewModel.toggleMyList(title: String, year: String?, isSeries: Boolean) {
    val inList = inMyList(title)
    if (haConnected) {
        if (inList && haPicks.any { it.first.summary.equals(title, ignoreCase = true) || it.second.part.title.equals(title, ignoreCase = true) }) {
            haTickOff(title)
        } else if (!inList) {
            haAdd(title)
            showNotice("Added $title to My list")
        } else {
            // In My list as a provider save only.
            watchlist.firstOrNull { com.titanejstudios.tuner.data.FilmName.parse(it.name).first.equals(title, ignoreCase = true) }?.let { w ->
                if (w.isSeries) w.toSeries()?.let { toggleWatchlist(it) } else w.toVod()?.let { toggleWatchlist(it) }
            }
        }
        return
    }
    // No Home Assistant: only your provider's films and series can be saved.
    if (isSeries) {
        val s = series.orEmpty().firstOrNull { com.titanejstudios.tuner.data.FilmName.parse(it.name).first.equals(title, ignoreCase = true) }
        if (s != null) toggleWatchlist(s) else showNotice("Link your Home Assistant watchlist in Settings to keep anything in My list")
    } else {
        val f = findFilmFor(title, year)
        if (f != null) toggleWatchlist(f) else showNotice("Link your Home Assistant watchlist in Settings to keep anything in My list")
    }
}
