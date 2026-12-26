package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.ResumeEntry
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.data.XtreamClient
import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.SiloApi
import com.titanejstudios.tuner.integrations.SiloTitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// A show wherever you have it: each episode from Plex, else Jellyfin or Emby, else Silo, else your
// provider, with your place and your ticks from all of them together.

/** What's playing, as an episode of [show] ([first]: the place you picked yourself, tried before the rest). */
internal class ShowPlaying(val show: ShowCopies, val key: Int, val first: String?)

private fun showId(c: ShowCopies): String = SiloTitles.nameKey(c.title) + "|" + c.year

/** Finds [title] everywhere you have it, and its episodes there. The page or card for it uses them as they come. */
internal fun TunerViewModel.loadShow(title: String, year: String?, provider: SeriesItem? = null, plex: Plex.Entry? = null, server: MediaServer.Item? = null, keepFirst: Boolean = false) {
    if (!keepFirst) {
        showFirst = pinNextShow
        pinNextShow = null
    }
    val name = norm(FilmName.parse(title).first)
    val kids = activeProfile.kids
    showJob?.cancel()
    showJob = viewModelScope.launch {
        val atProvider = provider ?: if (kids || !hasVod) null else withContext(Dispatchers.Default) {
            showIndex(series.orEmpty())[name]?.let { c -> sameYear(c, year) { FilmName.parse(it.name).second } }
        }
        val onPlex = plex ?: if (kids) null else plexIndex(true, load = false)[name]?.let { c -> sameYear(c, year) { it.year } }
        val onServers = (listOfNotNull(server) + siloCopies(title, year, true)).distinctBy { it.serverId }
            .sortedBy { i -> if (media.server(i.serverId)?.kind == SiloApi.KIND) 1 else 0 }
        val fresh = ShowCopies(title, year, atProvider, onPlex, onServers)
        val had = showCopies
        if (fresh.sameAs(had) && had!!.ready && System.currentTimeMillis() - showLoadedAt < 5 * 60_000L) return@launch
        showCopies = if (fresh.sameAs(had)) had!!.with(ready = false) else fresh
        fun put(change: (ShowCopies) -> ShowCopies) {
            showCopies = showCopies?.takeIf { it.sameAs(fresh) }?.let(change)
        }
        coroutineScope {
            if (atProvider != null) launch {
                val eps = withTimeoutOrNull(20_000) { providerEpisodes(atProvider) }.orEmpty()
                put { it.with(providerEps = eps.ifEmpty { it.providerEps }) }
            }
            if (onPlex != null) launch {
                val eps = withTimeoutOrNull(12_000) { withContext(Dispatchers.IO) { runCatching { Plex(store.plexClientId).episodes(onPlex) }.getOrNull() } }.orEmpty()
                put { it.with(plexEps = eps.ifEmpty { it.plexEps }) }
            }
            for (i in onServers) launch {
                val s = media.server(i.serverId) ?: return@launch
                val eps = withTimeoutOrNull(15_000) {
                    withContext(Dispatchers.IO) { runCatching { media.client.episodes(s, i.id) }.onFailure { AppLog.warn("${s.label}: couldn't read the episodes of $title", it) }.getOrNull() }
                }.orEmpty()
                if (eps.isNotEmpty()) put { it.with(serverEps = it.serverEps + (i.serverId to eps)) }
            }
        }
        put { it.with(ready = true) }
        showLoadedAt = System.currentTimeMillis()
    }
}

/** The provider's episodes (the open page's, if it's reading them already: it's a big answer). */
internal suspend fun TunerViewModel.providerEpisodes(s: SeriesItem): List<Episode> {
    if (screen == Screen.SeriesDetail && openSeries?.id == s.id) {
        while (openSeries?.id == s.id && episodes == null) delay(100)
        if (openSeries?.id == s.id) episodes?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    val src = sources.firstOrNull { it.id == s.sourceId } as? Source.Xtream ?: return emptyList()
    return withContext(Dispatchers.IO) { runCatching { XtreamClient.loadEpisodes(src, s.seriesId) }.getOrDefault(emptyList()) }
}

/** Where you are in each episode, from everywhere together. */
internal fun TunerViewModel.showMarks(c: ShowCopies): Map<Int, EpMark> {
    val places = resume
    val done = store.resumeDone
    val servers = media.resume
    return c.marks(
        seen = showSeen[showId(c)].orEmpty(),
        providerMark = { e -> places[e.id]?.let { ShowCopies.mark(it.positionMs, it.durationMs, it.updatedAt) } ?: done[e.id]?.let { EpMark(0L, 0L, true, it.toLongOrNull() ?: 0L) } },
        plexMark = { e -> plexMarkOf(e) },
        serverMark = { i -> serverMarkOf(i, servers) },
    )
}

internal fun TunerViewModel.plexMarkOf(entry: Plex.Entry): EpMark? {
    val e = mine(entry)
    val at = if (reportsToPlex()) 0L else plexPrivate[e.ratingKey]?.at ?: 0L
    return if (e.watched) EpMark(0L, e.durationMs, true, at) else e.viewOffsetMs.takeIf { it > 0 }?.let { EpMark(it, e.durationMs, false, at) }
}

private fun TunerViewModel.serverMarkOf(item: MediaServer.Item, going: List<MediaServer.Item>): EpMark? {
    // (Its Carry on watching is newer than the list, and says when.)
    val i = going.firstOrNull { it.serverId == item.serverId && it.id == item.id && it.positionMs > 0 } ?: media.mine(item)
    return if (i.played) EpMark(0L, i.durationMs, true, i.lastPlayedMs) else i.positionMs.takeIf { it > 0 }?.let { EpMark(it, i.durationMs, false, i.lastPlayedMs) }
}

/** The places that have an episode, in the order they're tried ([first] before the rest). */
private fun TunerViewModel.episodePlaces(c: ShowCopies, key: Int, exact: Episode?, first: String?): List<PlayPlace> {
    val own = listOfNotNull(c.onPlex(key)?.let { e ->
        PlayPlace("Plex") { at, onFail -> playPlexEntry(e, fromStart = at == 0L, chosen = true, fallback = onFail, showTitle = c.title, startAt = at) }
    }) + c.servers.mapNotNull { s -> c.onServer(s.serverId, key) }.map { i ->
        PlayPlace(serverLabel(i)) { at, onFail -> playMediaItem(i.copy(positionMs = at ?: 0L, played = false), fromStart = (at ?: 0L) == 0L, onFail = onFail) }
    }
    val provider = (exact ?: c.atProvider(key).firstOrNull())?.let { e -> PlayPlace(YOUR_PROVIDER) { at, onFail -> playProviderEpisode(e, c, at ?: 0L, onFail) } }
    val order = if (siloFirst) own + listOfNotNull(provider) else listOfNotNull(provider) + own
    return order.sortedBy { if (it.name == first) 0 else 1 }
}

/** Where an episode plays from ("Silo"), for the line under the button. */
internal fun TunerViewModel.episodePlace(c: ShowCopies, key: Int): String? = episodePlaces(c, key, null, showFirst).firstOrNull()?.name

/** Plays an episode of the open show from the first place that has it, from where you'd got to. */
internal fun TunerViewModel.playShowEpisode(key: Int, fromStart: Boolean = false, exact: Episode? = null, orElse: (() -> Unit)? = null) {
    val asked = showCopies ?: return orElse?.invoke() ?: Unit
    val first = showFirst
    viewModelScope.launch {
        // Still finding out who has it: a moment, so the first place isn't passed over.
        if (!asked.ready) {
            showNotice("Finding ${ShowCopies.name(key)}…")
            withTimeoutOrNull(10_000) { while (showCopies?.let { it.sameAs(asked) && !it.ready } == true) delay(100) }
        }
        val c = showCopies?.takeIf { it.sameAs(asked) } ?: asked
        val at = if (fromStart) 0L else showMarks(c)[key]?.takeIf { !it.done }?.positionMs ?: 0L
        startEpisode(c, key, at, first, exact, orElse)
    }
}

private fun TunerViewModel.startEpisode(c: ShowCopies, key: Int, at: Long, first: String?, exact: Episode? = null, orElse: (() -> Unit)? = null) {
    val places = episodePlaces(c, key, exact, first)
    if (places.isEmpty()) {
        orElse?.invoke() ?: showNotice("Couldn't find ${ShowCopies.name(key)} anywhere")
        return
    }
    // (Whatever plays it is recognised by its id: see playingInShow.)
    showPlaying = ShowPlaying(c, key, first)
    playThrough(places, at) { showNotice(it) }
}

private fun TunerViewModel.playProviderEpisode(e: Episode, c: ShowCopies, at: Long, onFail: (() -> Unit)?) {
    val s = c.provider
    rememberUnderPlayer("ep|${e.id}")
    playEpisodeOf(s, e, c.providerEps, at)
    onFail?.let { ifNeverStarts(e.id, it) }
}

/** The episode playing, if it's one started from a show (and nothing else has been since). */
internal fun TunerViewModel.playingInShow(): ShowPlaying? {
    val p = showPlaying ?: return null
    val id = (mode as? PlayMode.Vod)?.contentId ?: return null
    val its = p.show.atProvider(p.key).any { it.id == id } || p.show.onPlex(p.key)?.let { "plex:" + it.ratingKey == id } == true ||
        p.show.servers.any { s -> p.show.onServer(s.serverId, p.key)?.let { "ms:${it.serverId}:${it.id}" == id } == true }
    return p.takeIf { its }
}

/** On to the next episode, from the first place that has that one. False: there isn't one (or this isn't from a show). */
internal fun TunerViewModel.playNextInShow(): Boolean {
    val p = playingInShow() ?: return false
    val next = p.show.after(p.key)?.takeIf { ShowCopies.seasonOf(it) > 0 || ShowCopies.seasonOf(p.key) == 0 } ?: return false
    startEpisode(p.show, next, 0L, p.first)
    return true
}

/**
 * Where you've got to, noted for the show or film as a whole: if it's playing from somewhere else, your
 * provider's own place (which your other devices share) is kept in step.
 */
internal fun TunerViewModel.noteWatching(ended: Boolean) {
    val m = mode as? PlayMode.Vod ?: return
    val (pos, dur) = if (m.contentId.startsWith("ms:")) media.placeNow(playback.positionMs, playback.durationMs) else playback.positionMs to playback.durationMs
    if (dur <= 0 || (!ended && pos < 30_000)) return
    val now = System.currentTimeMillis()
    val done = ended || pos > dur * 95 / 100
    val mark = EpMark(if (done) 0L else pos, dur, done, now)
    val p = playingInShow()
    if (p != null) {
        val id = showId(p.show)
        showSeen = showSeen + (id to showSeen[id].orEmpty() + (p.key to mark))
        val theirs = p.show.atProvider(p.key)
        if (theirs.isNotEmpty() && theirs.none { it.id == m.contentId }) {
            val s = p.show.provider
            keepInStep(theirs.map { it.id }, mark) { theirs.first().let { e -> ResumeEntry(e.id, s?.name ?: p.show.title, "S${e.season} E${e.number}  ${e.title}", e.image ?: s?.cover, e.url, pos, dur, now, s?.id) } }
        }
    }
    // (By name too: something else may have been started since.)
    filmMoving?.takeIf { it.id != m.contentId && m.seriesId == null && SiloTitles.nameKey(it.name) == SiloTitles.nameKey(m.title) }?.let { f -> keepInStep(listOf(f.id), mark) { ResumeEntry(f.id, f.name, f.category, f.poster, f.url, pos, dur, now, null) } }
}

private fun TunerViewModel.keepInStep(ids: List<String>, mark: EpMark, entry: () -> ResumeEntry) {
    if (mark.done) {
        if (ids.all { it !in resume && it in store.resumeDone }) return
        resume = resume - ids.toSet()
        store.resume = resume
        ids.forEach { LinkSync.markDone(store, it) }
    } else {
        resume = resume - ids.toSet() + entry().let { it.contentId to it }
        store.resume = resume
    }
}

/**
 * Carry on with one of your provider's: from Plex, Jellyfin, Emby or Silo if it's there too, at the
 * same place. False: it's only at your provider.
 */
internal fun TunerViewModel.resumeElsewhere(entry: ResumeEntry): Boolean {
    if (activeProfile.kids || !siloFirst || (!plexLinked && !media.linked) || !entry.url.startsWith("http")) return false
    val here = { playResumeHere(entry) }
    if (entry.seriesId == null) {
        val m = movies?.firstOrNull { it.id == entry.contentId } ?: VodItem(entry.contentId, entry.title, entry.poster, entry.subtitle.orEmpty(), entry.url, null)
        playMovie(m, fromStart = false)
        return true
    }
    val key = ShowCopies.keyIn(entry.subtitle) ?: return false
    val s = series?.firstOrNull { it.id == entry.seriesId } ?: followedSeries.firstOrNull { it.series.id == entry.seriesId }?.series?.toSeries() ?: return false
    val (title, year) = FilmName.parse(s.name)
    if (siloCopies(title, year, true).isEmpty() && !plexLinked) return false
    viewModelScope.launch {
        val plex = plexIndex(true, load = false)[norm(title)]?.let { c -> sameYear(c, year) { it.year } }
        if (plex == null && siloCopies(title, year, true).isEmpty()) return@launch here()
        loadShow(title, year, provider = s, plex = plex)
        // (Found out who has it in there: a turn of the loop for it to start.)
        withTimeoutOrNull(2_000) { while (showCopies?.provider?.id != s.id) delay(30) }
        if (showCopies?.provider?.id != s.id) here() else playShowEpisode(key, orElse = here)
    }
    return true
}

/** Your provider's part-watched ones for Carry on watching, without those a server's or Plex's row has already. */
internal fun TunerViewModel.providerGoing(): List<ResumeEntry> {
    fun id(title: String, sub: String?): String = SiloTitles.nameKey(title) + "|" + (ShowCopies.keyIn(sub) ?: "")
    val elsewhere = HashSet<String>()
    if (!activeProfile.kids) media.resume.filter { it.positionMs > 0 }.forEach { elsewhere += id(if (it.type == "Episode") it.seriesName ?: it.name else it.name, it.subtitle) }
    myPlexItems.forEach { elsewhere += id(it.title, it.subtitle) }
    return resume.values.filter { id(it.title, it.subtitle.takeIf { _ -> it.seriesId != null }) !in elsewhere }.sortedByDescending { it.updatedAt }
}

/** Episodes of the open show ticked, or unticked, by hand: shown at once, and read again from everywhere. */
internal fun TunerViewModel.showWatched(eps: List<Pair<Int?, Int?>>, watched: Boolean) {
    val c = showCopies ?: return
    val keys = eps.mapNotNull { (s, e) -> if (s != null && e != null) ShowCopies.key(s, e) else null }.filter { it in c.keys }
    if (keys.isEmpty()) return
    val id = showId(c)
    val now = System.currentTimeMillis()
    val ids = keys.flatMap { k -> c.atProvider(k).map { it.id } }.toSet()
    if (!watched && ids.isNotEmpty()) store.resumeDone = store.resumeDone - ids
    if (watched && ids.isNotEmpty()) {
        store.resumeDone = (store.resumeDone + ids.associateWith { now.toString() }).entries.sortedByDescending { it.value.toLongOrNull() ?: 0L }.take(LinkSync.KEEP_DONE).associate { it.key to it.value }
    }
    resume = resume - ids
    store.resume = resume
    showSeen = showSeen + (id to if (watched) showSeen[id].orEmpty() + keys.associateWith { EpMark(0L, 0L, true, now) } else showSeen[id].orEmpty() - keys.toSet())
    showLoadedAt = 0L
    viewModelScope.launch {
        delay(1_500)
        if (showCopies?.sameAs(c) == true) loadShow(c.title, c.year, provider = c.provider, plex = c.plex, server = c.servers.firstOrNull(), keepFirst = true)
    }
}
