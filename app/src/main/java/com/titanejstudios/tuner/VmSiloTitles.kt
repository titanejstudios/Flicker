package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.integrations.MediaServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// Silo's films and shows among the rest: finding your copy, its info card, and playing it.

/** Your Silo copy of [title], if it's there (never on kids' profiles). */
internal fun TunerViewModel.siloCopy(title: String, year: String?, series: Boolean): MediaServer.Item? =
    if (activeProfile.kids) null else media.titles.find(title, year, series)

/** Films you have in more than one place play from Plex, then Silo, before your provider (Settings › Plex turns it off). */
internal val TunerViewModel.siloFirst: Boolean get() = preferPlexFilms && preferredCopy != "iptv"

/** [p] with your Silo copy, for rows matched before Silo's titles were in. */
internal fun TunerViewModel.withSilo(p: LikePick): LikePick {
    if (p.silo != null) return p
    val copy = siloCopy(p.part.title, p.part.year, p.series) ?: return p
    return LikePick(p.part, p.series, p.film, p.show, p.onTv, p.plex, copy)
}

internal fun TunerViewModel.withSilo(r: StreamRow): StreamRow = StreamRow(r.topLabel, r.top.map { withSilo(it) }, r.rest.map { withSilo(it) })

/** Where you've got to on Silo (its Carry on watching), for a title or a show's next episode. */
private fun TunerViewModel.siloGoing(i: MediaServer.Item): MediaServer.Item? =
    media.resume.firstOrNull { it.serverId == i.serverId && it.id == i.id && it.positionMs > 0 }

/** A Silo film or show: its info first (▶ Play / Resume, or ▶ Episodes for a show). */
fun TunerViewModel.openSiloInfo(i: MediaServer.Item) {
    val name = i.name + (i.year?.let { " ($it)" } ?: "")
    if (i.isSeries) {
        openFilmInfo(name, true, InfoPlay("▶ Episodes", { openMediaShow(i) }, onSilo = true))
        return
    }
    val partWay = siloGoing(i) != null
    openFilmInfo(name, false, InfoPlay(if (partWay) "▶ Resume" else "▶ Play", { playSiloCopy(i) }, if (partWay) ({ playSiloCopy(i, fromStart = true) }) else null, onSilo = true))
}

/** Carry on watching on Silo: its info first, with ▶ Resume (an episode shows its show's info). */
fun TunerViewModel.openSiloGoing(i: MediaServer.Item) {
    if (i.type != "Episode") {
        openSiloInfo(i)
        return
    }
    val label = (if (i.positionMs > 0) "▶ Resume" else "▶ Play") + if (i.season != null && i.episode != null) " S${i.season} E${i.episode}" else ""
    openFilmInfo(i.seriesName ?: i.name, true, InfoPlay(label, { playMediaItem(i) }, if (i.positionMs > 0) ({ playMediaItem(i, fromStart = true) }) else null, onSilo = true))
}

/** Plays a Silo film from where you'd got to there (a show opens); [onFail] if the server can't. */
fun TunerViewModel.playSiloCopy(i: MediaServer.Item, fromStart: Boolean = false, onFail: (() -> Unit)? = null) {
    val s = media.server(i.serverId)
    if (i.isSeries || s == null) {
        if (s != null) openMediaShow(i) else onFail?.invoke()
        return
    }
    showNotice("Starting ${i.title} on ${s.name}…")
    viewModelScope.launch {
        // The saved list doesn't say where you'd got to: ask.
        val now = if (fromStart) null else withContext(Dispatchers.IO) { runCatching { media.client.silo.itemById(s, i.id) }.getOrNull() }
        playMediaItem((now ?: siloGoing(i) ?: i).copy(image = i.image), fromStart, onFail = onFail)
    }
}

/** "▶ Play on Silo" / "📺 Open on Silo" on the info card. */
fun TunerViewModel.openOnSilo() {
    if (siloRequest?.second?.contentId != null) {
        openSiloTitle()
        return
    }
    val info = filmInfo ?: return
    val copy = siloCopy(info.title, info.year, filmInfoSeries) ?: return
    closeFilmInfo()
    playSiloCopy(copy)
}
