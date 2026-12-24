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
    siloCopies(title, year, series).firstOrNull()

/** Films and shows you have in more than one place play from your own servers before your provider (Settings turns it off). */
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

/** A Silo, Jellyfin or Emby film or show: its info first (▶ Play / Resume, or ▶ Episodes for a show). */
fun TunerViewModel.openSiloInfo(i: MediaServer.Item) {
    val name = i.name + (i.year?.let { " ($it)" } ?: "")
    if (i.isSeries) {
        openFilmInfo(name, true, InfoPlay("▶ Episodes", { openMediaShow(i) }, from = serverLabel(i), server = i))
        return
    }
    val partWay = siloGoing(i) != null
    openFilmInfo(name, false, InfoPlay(if (partWay) "▶ Resume" else "▶ Play", { playSiloCopy(i) }, if (partWay) ({ playSiloCopy(i, fromStart = true) }) else null, from = serverLabel(i), server = i))
}

/** Carry on watching there: its info first, with ▶ Resume (an episode shows its show's info). */
fun TunerViewModel.openSiloGoing(i: MediaServer.Item) {
    if (i.type != "Episode") {
        openSiloInfo(i)
        return
    }
    val label = (if (i.positionMs > 0) "▶ Resume" else "▶ Play") + if (i.season != null && i.episode != null) " S${i.season} E${i.episode}" else ""
    openFilmInfo(
        i.seriesName ?: i.name, true,
        InfoPlay(label, { playMediaItem(i) }, if (i.positionMs > 0) ({ playMediaItem(i, fromStart = true) }) else null, from = serverLabel(i), strict = true),
    )
}

/** Plays a server's film from where you'd got to there (a show opens); [onFail] if the server can't. */
fun TunerViewModel.playSiloCopy(i: MediaServer.Item, fromStart: Boolean = false, onFail: (() -> Unit)? = null, startAt: Long? = null) {
    val s = media.server(i.serverId)
    if (i.isSeries || s == null) {
        if (s != null) openMediaShow(i) else onFail?.invoke()
        return
    }
    showNotice("Starting ${i.title} on ${s.name}…")
    viewModelScope.launch {
        // The saved list doesn't say where you'd got to: ask. (No answer at all: the server's off.)
        val now = withContext(Dispatchers.IO) { runCatching { media.itemNow(s, i.id) }.getOrNull() }
        if (now == null && onFail != null) {
            onFail()
            return@launch
        }
        val it = (now ?: siloGoing(i) ?: i).copy(image = i.image)
        // ([startAt]: where you'd got to, perhaps in another copy.)
        playMediaItem(if (startAt != null && startAt > 0) it.copy(positionMs = startAt, played = false) else it, fromStart, onFail = onFail)
    }
}

/** The same for one that's only known by its id on the server. */
internal fun TunerViewModel.playSiloById(s: MediaServer.Server, id: String, title: String, fromStart: Boolean, onFail: (() -> Unit)?) {
    viewModelScope.launch {
        val found = withContext(Dispatchers.IO) { runCatching { media.itemNow(s, id) }.getOrNull() }
        when {
            found != null -> playMediaItem(found, fromStart, onFail = onFail)
            onFail != null -> onFail()
            else -> showNotice("Couldn't open $title on ${s.name}")
        }
    }
}
