package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.data.XtreamClient
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.integrations.Tmdb
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// "More like this" on a film's or series' info card: TMDB's suggestions, and where you can watch each.

/** A suggestion and where it is: your films, your series, or on TV this week (or none of them). */
class LikePick(
    val part: Tmdb.Part,
    val series: Boolean,
    val film: VodItem?,
    val show: SeriesItem?,
    val onTv: Pair<Channel, Programme>?,
    /** Your Plex copy (film or show), when your provider hasn't got it. */
    val plex: com.titanejstudios.tuner.integrations.Plex.Entry? = null,
    /** Your Silo copy (film or show). */
    val silo: com.titanejstudios.tuner.integrations.MediaServer.Item? = null,
) {
    /** You have it: your provider's film or series, or on your Plex or Silo. */
    val yours: Boolean get() = film != null || show != null || plex != null || silo != null
    val available: Boolean get() = yours || onTv != null
}

/**
 * The suggestions for [info], the ones you can watch first. [first] gets them as soon as TMDB answers
 * (matched to your provider and the guide, and Plex if it's been read); the answer adds your Plex
 * copies once your library's been read (that can take minutes).
 */
internal suspend fun TunerViewModel.moreLikeThis(
    info: Tmdb.Info,
    isSeries: Boolean,
    first: ((List<LikePick>) -> Unit)? = null,
): List<LikePick> {
    val key = tmdbKey ?: return emptyList()
    val parts = withContext(Dispatchers.IO) { runCatching { Tmdb.recommendations(key, info.id, isSeries) }.getOrDefault(emptyList()) }
    if (first != null && !plexReady(isSeries)) first(matchParts(parts, isSeries, loadPlex = false).yoursFirst())
    return matchParts(parts, isSeries).yoursFirst()
}

/** Each of [parts] with where you can watch it: your films or series, or on TV in the next week. */
internal suspend fun TunerViewModel.matchParts(parts: List<Tmdb.Part>, isSeries: Boolean, loadPlex: Boolean = true): List<LikePick> =
    if (isSeries) matchParts(emptyList(), parts, loadPlex).second else matchParts(parts, emptyList(), loadPlex).first

/** The same for films and series together: one look through the guide for both. */
internal suspend fun TunerViewModel.matchParts(films: List<Tmdb.Part>, shows: List<Tmdb.Part>, loadPlex: Boolean, startLoading: Boolean = true): Pair<List<LikePick>, List<LikePick>> {
    if (films.isEmpty() && shows.isEmpty()) return emptyList<LikePick>() to emptyList()
    if (hasVod && startLoading) {
        if (films.isNotEmpty() && movies == null) loadMovies()
        if (shows.isNotEmpty() && series == null) loadSeries()
    }
    val myShows = series.orEmpty()
    val plexFilms = if (films.isEmpty()) emptyMap() else plexIndex(false, load = loadPlex)
    val plexShows = if (shows.isEmpty()) emptyMap() else plexIndex(true, load = loadPlex)
    val guide = epg
    val chans = allChannels.filter { isAllowed(it) }.associateBy { it.id }
    val now = System.currentTimeMillis()
    return withContext(Dispatchers.Default) {
        // Upcoming programmes by tidied title (the next week of the guide that's loaded).
        val wantedFilms = films.map { norm(it.title) }.filter { it.isNotEmpty() }.toSet()
        val wantedShows = shows.map { norm(it.title) }.filter { it.isNotEmpty() }.toSet()
        val tv = HashMap<String, Pair<Channel, Programme>>()
        // Films: every showing, as two films can share a name and the guide may say which one it is.
        val filmsOn = HashMap<String, ArrayList<Pair<Channel, Programme>>>()
        for ((id, list) in guide) {
            ensureActive()
            val c = chans[id] ?: continue
            for (p in list) {
                if (p.stop <= now || p.start > now + 7 * 86_400_000L) continue
                val n = norm(p.title)
                if (n in wantedFilms) filmsOn.getOrPut(n) { ArrayList() } += c to p
                if (n in wantedShows) {
                    val have = tv[n]
                    if (have == null || p.start < have.second.start) tv[n] = c to p
                }
            }
        }
        val index = if (shows.isEmpty()) emptyMap() else showIndex(myShows)
        films.map { part ->
            val n = norm(part.title)
            LikePick(
                part, false, film = findFilmFor(part.title, part.year), show = null,
                onTv = filmsOn[n]?.filter { (_, p) -> couldBeFrom(part.year, p.title, p.desc) }?.minByOrNull { (_, p) -> p.start },
                plex = plexFilms[n]?.let { c -> sameYear(c, part.year) { it.year } },
                silo = siloCopy(part.title, part.year, false),
            )
        } to shows.map { part ->
            val n = norm(part.title)
            LikePick(
                part, true, film = null,
                show = index[n]?.let { c -> sameYear(c, part.year) { com.titanejstudios.tuner.data.FilmName.parse(it.name).second } },
                onTv = tv[n],
                plex = plexShows[n]?.let { c -> sameYear(c, part.year) { it.year } },
                silo = siloCopy(part.title, part.year, true),
            )
        }
    }
}

/**
 * Of your copies with the same name, the one from [year] (or a year either side); one with no year
 * if none says; none at all when they're all clearly a different one (your 1995 "Pride and
 * Prejudice" isn't the 2026 series in the chart).
 */
internal fun <T> sameYear(copies: List<T>, year: String?, yearOf: (T) -> String?): T? {
    val want = year?.toIntOrNull() ?: return copies.firstOrNull()
    copies.firstOrNull { c -> yearOf(c)?.toIntOrNull()?.let { kotlin.math.abs(it - want) <= 1 } == true }?.let { return it }
    return copies.firstOrNull { yearOf(it)?.toIntOrNull() == null }
}

private val guideYear = Regex("[(\\[]((?:19|20)\\d\\d)[)\\]]")

/**
 * A film in the guide could be the one from [year]: false only when the guide gives a year ("(2009)" in
 * its title or description) and none of them is it, or a year either side.
 */
internal fun couldBeFrom(year: String?, title: String, desc: String?): Boolean {
    val want = year?.toIntOrNull() ?: return true
    val said = guideYear.findAll(title + " " + desc.orEmpty()).map { it.groupValues[1].toInt() }.toList()
    return said.isEmpty() || said.any { kotlin.math.abs(it - want) <= 1 }
}

/** Picked from "More like this": play it, open the series, show the TV listing, or look it up. */
fun TunerViewModel.chooseLikePick(p: LikePick) {
    when {
        // Yours: its own info card (with ▶ Play) takes this one's place.
        p.film != null -> openMovieInfo(p.film)
        p.plex != null -> openPlexEntryInfo(p.plex)
        p.silo != null -> openSiloInfo(p.silo)
        p.show != null -> {
            closeFilmInfo()
            openSeriesDetail(p.show)
        }
        p.onTv != null -> likeTvMenu = p
        else -> openInfoLookingOnPlex(p)
    }
}

/**
 * Not matched to anything you have: ask Plex itself first (the copy of your library used for matching
 * may not be read yet, or the title is spelled a little differently there), else just its info.
 */
private fun TunerViewModel.openInfoLookingOnPlex(p: LikePick) = openInfoLookingOnPlex(p.part.title, p.part.year, p.series)

/** [title] isn't one of your provider's: its Plex copy's info card (with ▶ Play), else just its info. */
internal fun TunerViewModel.openInfoLookingOnPlex(title: String, year: String?, series: Boolean) {
    val name = Tmdb.Part(title, year, null).fullName
    if (!plexLinked) {
        openFilmInfo(name, series)
        return
    }
    viewModelScope.launch {
        val e = plexFeature.findTitle(title, year, series, kidsOnly = activeProfile.kids)
        if (e != null) openPlexEntryInfo(e) else openFilmInfo(name, series)
    }
}


/** One service's rows: its Top 10 (numbered) and the rest of what's popular on it. */
class StreamRow(val topLabel: String, val top: List<LikePick>, val rest: List<LikePick>)

/** Netflix's official UK Top 10 as TMDB titles (posters, pictures), or null if Netflix's chart can't be had. */
private suspend fun TunerViewModel.netflixTop10Parts(key: String, isSeries: Boolean): List<Tmdb.Part>? = withContext(Dispatchers.IO) {
    val chart = runCatching { com.titanejstudios.tuner.integrations.NetflixTop10.uk(getApplication<android.app.Application>().cacheDir) }.getOrNull()
        ?: return@withContext null
    val entries = if (isSeries) chart.tv else chart.films
    if (entries.isEmpty()) return@withContext null
    entries.map { e ->
        async {
            // Netflix's own extras off, and the newest of the same name: the chart is what's on now.
            val name = com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle(e.title)
            val i = runCatching { Tmdb.lookup(key, name, isSeries, preferRecent = true) }.getOrNull()
            Tmdb.Part(i?.title ?: name, i?.year, i?.poster, i?.backdrop, i?.overview, i?.rating)
        }
    }.awaitAll()
}

/**
 * Loads the Top 10 and "Popular on…" rows for films or series. They show as soon as TMDB's lists are in
 * (matched against your provider's films and series, all in one go); then your Plex copies (In library) and
 * Netflix's official UK chart are filled in when they're ready. Then the other kind is fetched quietly.
 */
fun TunerViewModel.loadStreamingRows(isSeries: Boolean) {
    val key = tmdbKey ?: return
    if (activeProfile.kids) return
    val tag = if (isSeries) "tv" else "film"
    if ((if (isSeries) streamRowsSeries else streamRowsFilms).isNotEmpty()) return
    if (streamRowsLoading.contains(tag)) return
    streamRowsLoading = streamRowsLoading + tag
    if (isSeries) streamBusySeries = true else streamBusyFilms = true
    fun publish(rows: Map<Tmdb.Service, StreamRow>) {
        if (rows.isEmpty()) return
        if (isSeries) streamRowsSeries = rows else streamRowsFilms = rows
    }
    viewModelScope.launch {
        // Every service's list at once (each is kept for 6 hours).
        val lists = withContext(Dispatchers.IO) {
            Tmdb.SERVICES.map { svc -> async { svc to runCatching { Tmdb.popularOn(key, svc, isSeries) }.getOrDefault(emptyList()) } }.awaitAll()
        }.filter { it.second.isNotEmpty() }
        suspend fun build(netflix: List<Tmdb.Part>?, loadPlex: Boolean): Map<Tmdb.Service, StreamRow> {
            val tops = lists.associate { (svc, parts) -> svc to (if (svc.key == "netflix" && netflix != null) netflix else parts.take(10)) }
            val rests = lists.associate { (svc, parts) -> svc to parts.filter { p -> tops[svc].orEmpty().none { it.title.equals(p.title, ignoreCase = true) } } }
            fun id(p: Tmdb.Part) = p.title.lowercase() + "|" + p.year
            val all = (tops.values.flatten() + rests.values.flatten()).distinctBy(::id)
            // One look through your films, series, Plex and the guide for all of them.
            val picks = matchParts(all, isSeries, loadPlex).associateBy { id(it.part) }
            return lists.associate { (svc, _) ->
                svc to StreamRow(
                    if (svc.key == "netflix" && netflix != null) "Top 10 on Netflix in the UK this week" else "Top 10 popular on ${svc.name}",
                    tops[svc].orEmpty().mapNotNull { picks[id(it)] },
                    rests[svc].orEmpty().mapNotNull { picks[id(it)] },
                )
            }
        }
        // Straight away: with whatever Plex copies are already known.
        publish(build(null, loadPlex = false))
        if (isSeries) streamBusySeries = false else streamBusyFilms = false
        // Then Netflix's official chart and your Plex library, filled in when they're ready.
        val netflix = if (lists.any { it.first.key == "netflix" }) netflixTop10Parts(key, isSeries) else null
        publish(build(netflix, loadPlex = true))
        streamRowsLoading = streamRowsLoading - tag
        // Get the other kind ready in the background.
        withContext(Dispatchers.IO) {
            Tmdb.SERVICES.map { svc -> async { runCatching { Tmdb.popularOn(key, svc, !isSeries) } } }.awaitAll()
        }
    }
}

/** Picked from a "Popular on…" row or the feature: play your copy, open the series, or show its info (🔎 Watch for). */
fun TunerViewModel.chooseLikePickFromBrowse(p: LikePick) {
    when {
        p.film != null -> playMovie(p.film, fromStart = false)
        p.series && p.yours -> openShowPlaces(p.show, p.plex, p.silo)
        p.plex != null -> playPlexEntry(p.plex, fallback = p.silo?.let { i -> { playSiloCopy(i) } })
        p.silo != null -> playSiloCopy(p.silo)
        else -> openFilmInfo(p.part.fullName, p.series)
    }
}

/**
 * Your Plex films (or shows) by tidied-up title, kept for an hour (empty without Plex). Read once at a
 * time (the rows all asking at once read the whole library over and over); with [load] false, only
 * what's already been read.
 */
internal suspend fun TunerViewModel.plexIndex(shows: Boolean, load: Boolean = true): Map<String, List<com.titanejstudios.tuner.integrations.Plex.Entry>> {
    if (!plexLinked || activeProfile.kids) return emptyMap()
    val k = if (shows) 1 else 0
    fun fresh() = plexIndexCache[k]?.takeIf { (at, _) -> System.currentTimeMillis() - at < 3_600_000L }?.second
    fresh()?.let { return it }
    if (!load) return plexIndexCache[k]?.second.orEmpty()
    // Plex couldn't be read a moment ago: not again for 5 minutes (each info card waited for it).
    if (System.currentTimeMillis() - plexIndexFailedAt[k] < 5 * 60_000L) return plexIndexCache[k]?.second.orEmpty()
    return plexIndexLock.withLock {
        // Once started it's finished and kept, even if what asked has been closed (it'd only start again).
        fresh() ?: if (System.currentTimeMillis() - plexIndexFailedAt[k] < 5 * 60_000L) plexIndexCache[k]?.second.orEmpty() else withContext(NonCancellable) {
            // Slim copies: a whole library with every description ran a Fire TV Stick out of memory (FLICKER-8).
            val list = runCatching { plexFeature.allOf(shows, slim = true) }.getOrDefault(emptyList())
            val m = withContext(Dispatchers.Default) {
                list.filter { if (shows) it.isShow else it.type == "movie" }
                    .groupBy { norm(com.titanejstudios.tuner.data.FilmName.parse(it.title).first) }
            }
            if (list.isNotEmpty()) plexIndexCache[k] = System.currentTimeMillis() to m
            else plexIndexFailedAt[k] = System.currentTimeMillis()
            m
        }
    }
}

/** Plex has been read in the last hour (or isn't used here), so asking for it takes no time. */
internal fun TunerViewModel.plexReady(shows: Boolean): Boolean = !plexLinked || activeProfile.kids ||
    plexIndexCache[if (shows) 1 else 0]?.let { (at, _) -> System.currentTimeMillis() - at < 3_600_000L } == true ||
    System.currentTimeMillis() - plexIndexFailedAt[if (shows) 1 else 0] < 5 * 60_000L

/** Every Plex film (or show) you have, for Films & TV's categories (read at most hourly; empty without Plex). */
internal suspend fun TunerViewModel.plexCatalogue(shows: Boolean): List<com.titanejstudios.tuner.integrations.Plex.Entry> =
    // Boxes that give Flicker little memory (a Fire TV Stick 4K: 384 MB) leave Plex out of the categories.
    if (smallMemory) emptyList() else plexIndex(shows).values.flatten()

/** Android gives Flicker 400 MB or less here (older Fire TV Sticks): skip the extras that hold a lot in memory. */
internal val smallMemory: Boolean get() = Runtime.getRuntime().maxMemory() <= 400L * 1_048_576

/** A title's trailer on YouTube (from TMDB; looked-up titles are remembered), or null. */
internal suspend fun TunerViewModel.trailerKeyFor(title: String, isSeries: Boolean): String? {
    val key = tmdbKey ?: return null
    return withContext(Dispatchers.IO) { runCatching { Tmdb.lookup(key, title, isSeries)?.trailerKey }.getOrNull() }
}


/** The info card's buttons for something you have: ▶ Play or Resume, and Play from the start. */
class InfoPlay(
    val label: String,
    val play: () -> Unit,
    val fromStart: (() -> Unit)? = null,
    /** Where [play] plays it from ("Plex"), for the line under the buttons. */
    val from: String? = null,
    /** Exactly this (the episode you're part-way through), not the best copy of the title. */
    val strict: Boolean = false,
    /** The copy the card was opened from. */
    val plex: com.titanejstudios.tuner.integrations.Plex.Entry? = null,
    val server: com.titanejstudios.tuner.integrations.MediaServer.Item? = null,
    val film: VodItem? = null,
    val show: SeriesItem? = null,
)

/** A Plex film or show: its info first (▶ Play / Resume, or ▶ Episodes for a show). */
fun TunerViewModel.openPlexEntryInfo(e: com.titanejstudios.tuner.integrations.Plex.Entry) {
    val name = e.title + (e.year?.let { " ($it)" } ?: "")
    if (e.isShow) {
        openFilmInfo(name, true, InfoPlay("▶ Episodes", { openPlexShow(e) }, plex = e), fromPlex = true)
        return
    }
    val partWay = e.viewOffsetMs > 0
    openFilmInfo(
        name, false,
        InfoPlay(if (partWay) "▶ Resume" else "▶ Play", { playPlexEntry(e) }, if (partWay) ({ playPlexEntry(e, fromStart = true) }) else null, plex = e),
    )
}

/** Carry on watching on Plex: its info first, with ▶ Resume (an episode shows its show's info). */
fun TunerViewModel.openPlexItemInfo(item: com.titanejstudios.tuner.integrations.Plex.Item) {
    val episode = item.subtitle?.let { Regex("^S\\d+ E\\d+").containsMatchIn(it) } == true
    val label = if (episode) "▶ Resume " + item.subtitle.orEmpty().substringBefore("  ") else "▶ Resume"
    openFilmInfo(item.title, episode, InfoPlay(label, { playPlex(item) }, { playPlex(item, fromStart = true) }, from = "Plex", strict = true), fromPlex = true, plexItem = if (episode) item else null)
}

/** One of your provider's films: its info first, with ▶ Play or Resume. */
fun TunerViewModel.openMovieInfo(m: VodItem) {
    val partWay = (resume[m.id]?.positionMs ?: 0L) > 0
    openFilmInfo(
        m.name, false,
        InfoPlay(if (partWay) "▶ Resume" else "▶ Play", { playMovie(m, fromStart = false) }, if (partWay) ({ playMovie(m, fromStart = true) }) else null, film = m),
    )
}

/** A tile in Top 10 / Popular on… / More like this: your copy's info first (its ▶ Play is there). */
fun TunerViewModel.openLikePickInfo(p: LikePick) {
    when {
        p.film != null -> openMovieInfo(p.film)
        p.plex != null -> openPlexEntryInfo(p.plex)
        p.silo != null -> openSiloInfo(p.silo)
        p.show != null -> openSeriesDetail(p.show)
        else -> openInfoLookingOnPlex(p)
    }
}

/** What a series' info card offers besides Play: Episodes, Mark as watched, Follow, and how far through you are. */
class SeriesExtras(
    val progress: String?,
    val onEpisodes: (() -> Unit)?,
    val watchedChoices: List<Pair<String, () -> Unit>>,
    /** Following it now? (Read each time, so ⭐ updates when pressed.) Null: can't be followed. */
    val following: (() -> Boolean)?,
    val onFollow: () -> Unit,
)

/**
 * The series behind an info card: your provider's copy and/or your Plex one (Plex's when the card
 * was opened from Plex). Matched by name and year, without regex (thousands of series).
 */
internal suspend fun TunerViewModel.seriesExtras(info: Tmdb.Info, loadPlex: Boolean = true): SeriesExtras {
    val want = com.titanejstudios.tuner.data.SmartCategories.norm(com.titanejstudios.tuner.data.SmartCategories.parse(info.title).first)
    val provider = if (hasVod) withContext(Dispatchers.Default) {
        val same = series.orEmpty().filter { com.titanejstudios.tuner.data.SmartCategories.norm(com.titanejstudios.tuner.data.SmartCategories.parse(it.name).first) == want }
        sameYear(same, info.year) { com.titanejstudios.tuner.data.SmartCategories.parse(it.name).second }
    } else null
    val plex = plexIndex(true, load = loadPlex)[norm(com.titanejstudios.tuner.data.FilmName.parse(info.title).first)]?.let { sameYear(it, info.year) { e -> e.year } }
    val item = filmInfoPlexItem
    val usePlex = plex != null && (filmInfoFromPlex || provider == null || siloFirst)
    val next = item?.subtitle?.substringBefore("  ")?.takeIf { it.startsWith("S") }
    val progress: String? = when {
        usePlex && plex != null && plex.leafCount > 0 ->
            "Watched ${plex.viewedLeafCount} of ${plex.leafCount}" + (next?.let { " · next: $it" } ?: "")
        provider != null -> {
            val src = sources.firstOrNull { it.id == provider.sourceId } as? Source.Xtream
            val eps = src?.let { withContext(Dispatchers.IO) { runCatching { XtreamClient.loadEpisodes(it, provider.seriesId) }.getOrNull() } }
            if (eps.isNullOrEmpty()) null else {
                val done = store.resumeDone.keys
                val seen = eps.count { it.id in done }
                val nextEp = eps.sortedWith(compareBy({ it.season }, { it.number })).firstOrNull { it.id !in done }
                "Watched $seen of ${eps.size}" + (nextEp?.let { " · next: S${it.season} E${it.number}" } ?: " · all watched")
            }
        }
        else -> null
    }
    val choices = ArrayList<Pair<String, () -> Unit>>()
    if (usePlex && plex != null) {
        if (item != null) choices += ("✓ This episode watched" + (next?.let { " ($it)" } ?: "")) to {
            plexFeature.setWatchedKey(item.server, item.ratingKey, item.title, true) { showNotice(it) }
        }
        choices += "✓ Whole series watched" to { plexFeature.setWatched(plex, true, { showNotice(it) }) {} }
        choices += "↺ Whole series unwatched" to { plexFeature.setWatched(plex, false, { showNotice(it) }) {} }
    } else if (provider != null) {
        choices += "✓ Whole series watched" to { markSeriesWatched(provider) }
    }
    return SeriesExtras(
        progress = progress,
        onEpisodes = when {
            usePlex && plex != null -> ({ openPlexShow(plex) })
            provider != null -> ({ openSeriesDetail(provider) })
            else -> null
        },
        watchedChoices = choices,
        following = provider?.let { p -> { isFollowing(p) } },
        onFollow = { provider?.let { toggleFollowSeries(it) } },
    )
}
