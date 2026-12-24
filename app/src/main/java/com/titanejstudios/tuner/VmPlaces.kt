package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.SiloApi
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// One ▶ Play: from Plex, else Jellyfin or Emby, else Silo, else your IPTV provider.

/** Somewhere you have a film or show. [start] (from the start?, what to do if it won't start). */
class PlayPlace(
    /** "Plex", "Jellyfin", "Silo", "your provider". */
    val name: String,
    /** You're part-way through it here. */
    val partWay: Boolean = false,
    /** The copy the card was opened from. */
    val opened: Boolean = false,
    val detail: String? = null,
    val start: (Boolean, (() -> Unit)?) -> Unit,
)

/** The order to try them in: the copy you've started first (so you don't lose your place), then as given. */
internal fun playOrder(places: List<PlayPlace>): List<PlayPlace> {
    val first = places.firstOrNull { it.partWay && it.opened } ?: places.firstOrNull { it.partWay } ?: return places
    return listOf(first) + places.filter { it !== first }
}

/** Starts the first of [places]; one that won't start hands over to the next. */
internal fun playThrough(places: List<PlayPlace>, fromStart: Boolean, say: (String) -> Unit) {
    val p = places.firstOrNull() ?: return
    val rest = places.drop(1)
    p.start(fromStart, if (rest.isEmpty()) null else ({
        say("Couldn't play it from ${p.name} – trying ${rest.first().name}")
        playThrough(rest, fromStart, say)
    }))
}

/** The info card's one ▶ Play (or ▶ Resume, or ▶ Episodes), from where it's best played. */
internal fun cardPlay(opened: InfoPlay?, places: List<PlayPlace>, series: Boolean, go: (List<PlayPlace>, Boolean) -> Unit): InfoPlay? {
    if (opened?.strict == true || places.isEmpty()) return opened
    val order = playOrder(places)
    val first = order.first()
    if (series) return InfoPlay("▶ Episodes", { go(order, false) }, from = first.name)
    return InfoPlay(
        if (first.partWay) "▶ Resume" else "▶ Play", { go(order, false) },
        // (From the start: no place to lose, so the usual order.)
        if (first.partWay) ({ go(places, true) }) else null, from = first.name,
    )
}

/** Your copies on Jellyfin, Emby and Silo, in that order (never on kids' profiles). */
internal fun TunerViewModel.siloCopies(title: String, year: String?, series: Boolean): List<MediaServer.Item> =
    if (activeProfile.kids) emptyList()
    else media.titles.findAll(title, year, series).sortedBy { i -> if (media.server(i.serverId)?.kind == SiloApi.KIND) 1 else 0 }

/** "Silo", "Jellyfin"… for one of a server's titles. */
internal fun TunerViewModel.serverLabel(i: MediaServer.Item): String = media.server(i.serverId)?.label ?: "Your server"

private fun TunerViewModel.partWayOnPlex(e: Plex.Entry): Boolean =
    if (e.isShow) e.viewedLeafCount in 1 until e.leafCount
    else (reportsToPlex() && e.viewOffsetMs > 0) || myPlexItems.any { it.ratingKey == e.ratingKey && it.server.machineId == e.server.machineId && it.viewOffsetMs > 0 }

/** You've been watching this series from your provider. */
private fun TunerViewModel.partWayAtProvider(s: SeriesItem): Boolean =
    resume.values.any { it.seriesId == s.id } ||
        // (Followed shows are the house's: only if it's this profile that's been watching it.)
        (("s:" + s.id) in started && followedSeries.any { it.series.id == s.id && it.lastWatched > 0L })

private fun TunerViewModel.plexPlace(e: Plex.Entry, opened: Boolean) = PlayPlace(
    "Plex", partWayOnPlex(e), opened, e.quality.joinToString(" ").ifEmpty { e.library },
) { fromStart, onFail -> if (e.isShow) openPlexShow(e) else playPlexEntry(e, fromStart, fallback = onFail) }

private fun TunerViewModel.serverPlace(i: MediaServer.Item, opened: Boolean) = PlayPlace(
    serverLabel(i), media.resume.any { it.serverId == i.serverId && ((it.id == i.id && it.positionMs > 0) || (i.isSeries && it.seriesId == i.id)) }, opened,
    media.server(i.serverId)?.name,
) { fromStart, onFail -> playSiloCopy(i, fromStart, onFail) }

private fun TunerViewModel.filmPlace(m: VodItem, opened: Boolean) = PlayPlace(
    "your provider", (resume[m.id]?.positionMs ?: 0L) > 0, opened, m.category,
) { fromStart, onFail ->
    playMovie(m, fromStart, viaPlex = false)
    onFail?.let { ifNeverStarts(m.id, it) }
}

private fun TunerViewModel.showPlace(s: SeriesItem, opened: Boolean) =
    PlayPlace("your provider", partWayAtProvider(s), opened, s.category) { _, _ -> openSeriesDetail(s) }

/** Everywhere you have it, best first (your provider first instead, if that's how you've set it). */
private suspend fun TunerViewModel.placesFor(title: String, year: String?, series: Boolean, opened: InfoPlay?, loadPlex: Boolean): List<PlayPlace> {
    val name = norm(FilmName.parse(title).first)
    val plex = opened?.plex ?: plexIndex(series, load = loadPlex)[name]?.let { c -> sameYear(c, year) { it.year } }
    val servers = (listOfNotNull(opened?.server) + siloCopies(title, year, series)).distinctBy { it.serverId }
        .sortedBy { i -> if (media.server(i.serverId)?.kind == SiloApi.KIND) 1 else 0 }
    val mine = withContext(Dispatchers.Default) {
        if (series) (opened?.show ?: if (hasVod) showIndex(this@placesFor.series.orEmpty())[name]?.let { c -> sameYear(c, year) { FilmName.parse(it.name).second } } else null)
            ?.let { showPlace(it, opened?.show != null) }
        else (opened?.film ?: if (hasVod) findFilmFor(title, year) else null)?.let { filmPlace(it, opened?.film != null) }
    }
    val asked = siloRequest?.takeIf { (s, r) -> r.contentId != null && servers.none { it.serverId == s.id } }
    val own = listOfNotNull(plex?.let { plexPlace(it, opened?.plex != null) }) + servers.map { serverPlace(it, it.id == opened?.server?.id) } +
        // On Silo, but not in the list Flicker keeps (added since, or a box short of memory).
        listOfNotNull(asked?.let { (s, r) -> PlayPlace(s.label, detail = s.name) { fromStart, onFail -> playSiloById(s, r.contentId!!, r.title, fromStart, onFail) } })
    return if (siloFirst) own + listOfNotNull(mine) else listOfNotNull(mine) + own
}

/** Works out where the info card's film or show can be played: with what's known, then with Plex and the lists once read. */
internal suspend fun TunerViewModel.loadPlaces(info: Tmdb.Info) {
    // Kids: just the copy they opened (its own checks find Plex's for them).
    if (activeProfile.kids) return
    val series = filmInfoSeries
    suspend fun look(loadPlex: Boolean) {
        val opened = filmInfoPlay
        val found = runCatching { placesFor(info.title, info.year, series, opened, loadPlex) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            AppLog.warn("Couldn't check where ${info.title} is", it)
        }.getOrNull() ?: return
        // (Not under a card opened since.)
        if (filmInfo === info) filmPlaces = found
    }
    look(loadPlex = false)
    fun listMissing() = hasVod && (if (series) this.series == null else movies == null)
    val more = listMissing() || !plexReady(series)
    if (more) {
        if (listMissing()) { if (series) loadSeries() else loadMovies() }
        withTimeoutOrNull(30_000) { while (listMissing()) delay(300) }
        look(loadPlex = true)
    }
}

/** ▶ on the card. Plex not read yet: it's asked about this film first (up to 5 seconds), so it isn't passed over. */
internal fun TunerViewModel.playPlaces(order: List<PlayPlace>, fromStart: Boolean, info: Tmdb.Info?, series: Boolean) {
    val go = { l: List<PlayPlace> -> playThrough(l, fromStart) { showNotice(it) } }
    if (series || info == null || !siloFirst || plexReady(false) || order.first().partWay || order.any { it.name == "Plex" }) {
        go(order)
        return
    }
    showNotice("Starting ${info.title}…")
    viewModelScope.launch {
        val lookup = viewModelScope.async { plexFeature.copiesOf(info.title, info.year) }
        val e = withTimeoutOrNull(5_000) { lookup.await() }.orEmpty().firstOrNull()
        go(listOfNotNull(e?.let { plexPlace(it, false) }) + order)
    }
}

/** A series picked where it's in more than one place: opened from the first that has it. */
internal fun TunerViewModel.openShowPlaces(s: SeriesItem?, plex: Plex.Entry?, server: MediaServer.Item?) {
    val mine = s?.let { showPlace(it, false) }
    val own = listOfNotNull(plex?.let { plexPlace(it, false) }, server?.let { serverPlace(it, false) })
    playThrough(playOrder(if (siloFirst) own + listOfNotNull(mine) else listOfNotNull(mine) + own), false) { showNotice(it) }
}

/** One of your provider's series: opened on Plex, Jellyfin, Emby or Silo if it's there too (unless you've started it here). */
fun TunerViewModel.openSeriesBest(s: SeriesItem) {
    if (activeProfile.kids || !siloFirst || (!plexLinked && !media.linked)) {
        openSeriesDetail(s)
        return
    }
    val (title, year) = FilmName.parse(s.name)
    viewModelScope.launch {
        val plex = plexIndex(true, load = false)[norm(title)]?.let { c -> sameYear(c, year) { it.year } }
        openShowPlaces(s, plex, siloCopies(title, year, true).firstOrNull())
    }
}

/** Server copies of a film in turn, then [last]. */
internal fun TunerViewModel.playCopies(copies: List<MediaServer.Item>, fromStart: Boolean, last: () -> Unit) {
    val i = copies.firstOrNull() ?: return last()
    playSiloCopy(i, fromStart, onFail = { playCopies(copies.drop(1), fromStart, last) })
}
