package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloApi
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// Asking your Silo server for a film or show it doesn't have (＋ Request on the info card).

/** Where [info] stands on your Silo, for the info card (nothing without a Silo that takes requests). */
internal suspend fun TunerViewModel.loadSiloRequest(info: Tmdb.Info, isSeries: Boolean) {
    if (activeProfile.kids || info.id == 0L) return
    val servers = media.servers
    if (servers.none { it.kind == SiloApi.KIND }) return
    val found = withContext(Dispatchers.IO) { media.client.requestInfo(servers, info.id, isSeries) }
    // (Not under a card opened since.)
    if (filmInfo === info) siloRequest = found
}

/** ＋ Request: a film straight away, a series after choosing seasons (when the server takes them one by one). */
fun TunerViewModel.siloRequestPressed() {
    val (_, r) = siloRequest ?: return
    when {
        !r.requestable -> showNotice(r.label)
        r.choices.size > 1 -> siloSeasons = true
        else -> sendSiloRequest(r.choices.map { it.number })
    }
}

/** Sends it, for [seasons] of a series (empty: a film, or everything that's missing). */
fun TunerViewModel.sendSiloRequest(seasons: List<Int>) {
    val (s, r) = siloRequest ?: return
    siloSeasons = false
    if (siloRequesting) return
    siloRequesting = true
    val info = filmInfo
    viewModelScope.launch {
        val sent = withContext(Dispatchers.IO) { runCatching { media.client.silo.request(s, r, seasons) } }
        siloRequesting = false
        sent.onSuccess {
            AppLog.info("Silo: requested ${r.title}")
            showNotice("Requested ${r.title}")
            if (info != null) loadSiloRequest(info, r.series)
        }.onFailure {
            AppLog.warn("Silo: couldn't request ${r.title}", it)
            showNotice("Couldn't request ${r.title}: ${SiloApi.reason(it)}")
            // Someone may have asked for it meanwhile: show how it stands now.
            if (info != null) loadSiloRequest(info, r.series)
        }
    }
}

/** It's on your Silo: play the film, or open the show. */
fun TunerViewModel.openSiloTitle() {
    val (s, r) = siloRequest ?: return
    val id = r.contentId ?: return
    viewModelScope.launch {
        val item = withContext(Dispatchers.IO) { runCatching { media.client.silo.itemById(s, id) } }
        val found: MediaServer.Item? = item.getOrNull()
        if (found == null) {
            showNotice("Couldn't open ${r.title} on ${s.name}")
            return@launch
        }
        closeFilmInfo()
        playMediaItem(found)
    }
}
