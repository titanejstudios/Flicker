package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.ShowCopies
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

/** Your IPTV provider, as a place. */
internal const val YOUR_PROVIDER = "your provider"

/** Somewhere you have a film, show or episode. [start]: where from (0: the start; null: wherever you'd got to there), and what to do if it won't start. */
class PlayPlace(
    /** "Plex", "Jellyfin", "Silo", "your provider". */
    val name: String,
    /** A film: where you've got to in it here. */
    val going: EpMark? = null,
    val detail: String? = null,
    /** Your provider's film. */
    val film: VodItem? = null,
    val start: (Long?, (() -> Unit)?) -> Unit,
)

/** Starts the first of [places]; one that won't start hands over to the next. */
internal fun playThrough(places: List<PlayPlace>, startAt: Long?, say: (String) -> Unit) {
    val p = places.firstOrNull() ?: return
    val rest = places.drop(1)
    p.start(startAt, if (rest.isEmpty()) null else ({
        say("Couldn't play it from ${p.name} – trying ${rest.first().name}")
        playThrough(rest, startAt, say)
    }))
}

/**
 * The info card's main button: ▶ Play or ▶ Resume for a film (from the first place that has it, wherever
 * you started it), ▶ Resume or ▶ Play next for a show once its episodes are in ([show]), else ▶ Episodes.
 */
internal fun cardPlay(opened: InfoPlay?, places: List<PlayPlace>, series: Boolean, show: InfoPlay? = null, go: (List<PlayPlace>, Long?) -> Unit): InfoPlay? {
    if (series && show != null) return show
    if (opened?.strict == true || places.isEmpty()) return opened
    val from = places.first().name
    if (series) return InfoPlay("▶ Episodes", { go(places, null) }, from = from)
    val mark = places.mapNotNull { it.going }.filter { !it.done && it.positionMs > 0 }.maxByOrNull { it.at }
    return InfoPlay(if (mark != null) "▶ Resume" else "▶ Play", { go(places, mark?.positionMs) }, if (mark != null) ({ go(places, 0L) }) else null, from = from)
}

/** A show's card button, once its episodes are in: what's next, or the very episode the card was opened from. */
internal fun TunerViewModel.showPlay(opened: InfoPlay?): InfoPlay? {
    val c = showCopies?.takeIf { it.keys.isNotEmpty() } ?: return null
    val asked = opened?.takeIf { it.strict }?.let { ShowCopies.keyIn(it.label) }?.takeIf { it in c.keys }
    val next = c.next(showMarks(c))
    val key = asked ?: next?.key ?: return null
    val label = opened?.label?.takeIf { asked != null } ?: next!!.label
    return InfoPlay(label, { playShowEpisode(key) }, if (label.startsWith("▶ Resume")) ({ playShowEpisode(key, fromStart = true) }) else null, from = episodePlace(c, key))
}

/** Your copies on Jellyfin, Emby and Silo, in that order (never on kids' profiles). */
internal fun TunerViewModel.siloCopies(title: String, year: String?, series: Boolean): List<MediaServer.Item> =
    if (activeProfile.kids) emptyList()
    else media.titles.findAll(title, year, series).sortedBy { i -> if (media.server(i.serverId)?.kind == SiloApi.KIND) 1 else 0 }

/** "Silo", "Jellyfin"… for one of a server's titles. */
internal fun TunerViewModel.serverLabel(i: MediaServer.Item): String = media.server(i.serverId)?.label ?: "Your server"

private fun TunerViewModel.plexPlace(e: Plex.Entry) = PlayPlace(
    "Plex",
    if (e.isShow) null else plexMarkOf(e) ?: myPlexItems.firstOrNull { it.ratingKey == e.ratingKey && it.server.machineId == e.server.machineId && it.viewOffsetMs > 0 }
        ?.let { EpMark(it.viewOffsetMs, it.durationMs, false, it.lastViewedMs) },
    e.quality.joinToString(" ").ifEmpty { e.library },
) { at, onFail -> if (e.isShow) openPlexShow(e) else playPlexEntry(e, fromStart = at == 0L, fallback = onFail, startAt = at) }

private fun TunerViewModel.serverPlace(i: MediaServer.Item) = PlayPlace(
    serverLabel(i), media.resume.firstOrNull { it.serverId == i.serverId && it.id == i.id && it.positionMs > 0 }?.let { EpMark(it.positionMs, it.durationMs, false, it.lastPlayedMs) },
    media.server(i.serverId)?.name,
) { at, onFail -> playSiloCopy(i, fromStart = at == 0L, onFail = onFail, startAt = at) }

private fun TunerViewModel.filmPlace(m: VodItem) = PlayPlace(
    YOUR_PROVIDER, resume[m.id]?.let { ShowCopies.mark(it.positionMs, it.durationMs, it.updatedAt) }, m.category, m,
) { at, onFail ->
    playMovie(m, fromStart = at == 0L, viaPlex = false, startAt = at)
    onFail?.let { ifNeverStarts(m.id, it) }
}

private fun TunerViewModel.showPlace(s: SeriesItem) = PlayPlace(YOUR_PROVIDER, detail = s.category) { _, _ -> openSeriesDetail(s) }

/** Everywhere you have it, best first (your provider first instead, if that's how you've set it). */
private suspend fun TunerViewModel.placesFor(title: String, year: String?, series: Boolean, opened: InfoPlay?, loadPlex: Boolean): List<PlayPlace> {
    val name = norm(FilmName.parse(title).first)
    val plex = opened?.plex ?: plexIndex(series, load = loadPlex)[name]?.let { c -> sameYear(c, year) { it.year } }
    val servers = (listOfNotNull(opened?.server) + siloCopies(title, year, series)).distinctBy { it.serverId }
        .sortedBy { i -> if (media.server(i.serverId)?.kind == SiloApi.KIND) 1 else 0 }
    val mine = withContext(Dispatchers.Default) {
        if (series) (opened?.show ?: if (hasVod) showIndex(this@placesFor.series.orEmpty())[name]?.let { c -> sameYear(c, year) { FilmName.parse(it.name).second } } else null)
            ?.let { showPlace(it) }
        else (opened?.film ?: if (hasVod) findFilmFor(title, year) else null)?.let { filmPlace(it) }
    }
    val asked = siloRequest?.takeIf { (s, r) -> r.contentId != null && servers.none { it.serverId == s.id } }
    val own = listOfNotNull(plex?.let { plexPlace(it) }) + servers.map { serverPlace(it) } +
        // On Silo, but not in the list Flicker keeps (added since, or a box short of memory).
        listOfNotNull(asked?.let { (s, r) -> PlayPlace(s.label, detail = s.name) { at, onFail -> playSiloById(s, r.contentId!!, r.title, at == 0L, onFail) } })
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
        if (filmInfo !== info) return
        filmPlaces = found
        // A show you have: its episodes everywhere, for ▶ Resume or ▶ Play next.
        // (Not once the card's gone: its page has its own.)
        val here = showCopies?.let { norm(it.title) == norm(FilmName.parse(info.title).first) } == true && (screen == Screen.SeriesDetail || screen == Screen.MediaShow || screen == Screen.PlexShow)
        if (series && found.isNotEmpty() && filmInfoOpen) loadShow(info.title, info.year, provider = opened?.show, plex = opened?.plex, server = opened?.server, keepFirst = here)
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
internal fun TunerViewModel.playPlaces(order: List<PlayPlace>, startAt: Long?, info: Tmdb.Info?, series: Boolean) {
    val go = { l: List<PlayPlace> ->
        // Your provider has it too: its place there is kept in step.
        filmMoving = l.firstNotNullOfOrNull { it.film }
        playThrough(l, startAt) { showNotice(it) }
    }
    if (series || info == null || !siloFirst || plexReady(false) || order.any { it.name == "Plex" }) {
        go(order)
        return
    }
    showNotice("Starting ${info.title}…")
    viewModelScope.launch {
        val lookup = viewModelScope.async { plexFeature.copiesOf(info.title, info.year) }
        val e = withTimeoutOrNull(5_000) { lookup.await() }.orEmpty().firstOrNull()
        go(listOfNotNull(e?.let { plexPlace(it) }) + order)
    }
}

/** A series picked where it's in more than one place: opened from the first that has it. */
internal fun TunerViewModel.openShowPlaces(s: SeriesItem?, plex: Plex.Entry?, server: MediaServer.Item?) {
    val mine = s?.let { showPlace(it) }
    val own = listOfNotNull(plex?.let { plexPlace(it) }, server?.let { serverPlace(it) })
    playThrough(if (siloFirst) own + listOfNotNull(mine) else listOfNotNull(mine) + own, null) { showNotice(it) }
}

/** One of your provider's series: opened on Plex, Jellyfin, Emby or Silo if it's there too. */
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
internal fun TunerViewModel.playCopies(copies: List<MediaServer.Item>, fromStart: Boolean, startAt: Long?, last: () -> Unit) {
    val i = copies.firstOrNull() ?: return last()
    playSiloCopy(i, fromStart, onFail = { playCopies(copies.drop(1), fromStart, startAt, last) }, startAt = startAt)
}
