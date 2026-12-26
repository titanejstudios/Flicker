package com.titanejstudios.tuner

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.NextUp
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.integrations.MediaServer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// An episode started by itself (Carry on watching, a bookmark, a download) doesn't come with the rest of
// its show: that's looked up while it plays, so the next one follows on.

/** Looking for what follows [contentId]. [find] queues it, and is true once that's known (even if nothing does). */
internal class NextUpLookup(val contentId: String, val job: Deferred<Boolean>, val find: suspend () -> Boolean) {
    var known = false
}

private fun TunerViewModel.lookUpNext(contentId: String, find: suspend () -> Boolean) {
    nextUp?.job?.cancel()
    // (A moment first, so the video gets the connection to itself while it starts.)
    val job = viewModelScope.async {
        delay(4_000)
        find()
    }
    val lookup = NextUpLookup(contentId, job, find)
    nextUp = lookup
    viewModelScope.launch { if (job.await()) lookup.known = true }
}

private fun TunerViewModel.isPlayingNow(contentId: String) = (mode as? PlayMode.Vod)?.contentId == contentId

/** After starting one of your provider's episodes by itself. */
internal fun TunerViewModel.queueRestAtProvider() {
    val m = mode as? PlayMode.Vod ?: return
    val seriesId = m.seriesId ?: return
    if (m.contentId.startsWith("plex:") || m.contentId.startsWith("ms:")) return
    val place = ShowCopies.keyIn(m.subtitle)
    val key = { e: Episode -> ShowCopies.key(e.season, e.number) }
    val offline = m.url.startsWith("file:")
    lookUpNext(m.contentId) {
        val s = series?.firstOrNull { it.id == seriesId } ?: followedSeries.firstOrNull { it.series.id == seriesId }?.series?.toSeries()
            ?: NextUp.seriesFrom(seriesId, m.title)
        val listed = s?.let { withTimeoutOrNull(20_000) { providerEpisodes(it) } }.orEmpty()
        val rest = if (listed.isNotEmpty()) {
            NextUp.after(listed, m.contentId, place, { it.id }, key).map { e -> if (offline) downloadedCopy(e) else e }
        } else if (offline && place != null) {
            // No internet: the downloads that follow straight on.
            NextUp.unbroken(NextUp.after(downloadedEpisodes(seriesId), m.contentId, place, { it.id }, key), place, key)
        } else emptyList()
        if (isPlayingNow(m.contentId) && rest.isNotEmpty()) episodeQueue = rest
        listed.isNotEmpty() || rest.isNotEmpty()
    }
}

private fun TunerViewModel.downloadedCopy(e: Episode): Episode {
    val d = downloads.firstOrNull { it.contentId == e.id && downloader.isReady(it.contentId) && File(it.file).exists() } ?: return e
    return e.copy(url = Uri.fromFile(File(d.file)).toString())
}

private fun TunerViewModel.downloadedEpisodes(seriesId: String): List<Episode> =
    downloads.filter { it.seriesId == seriesId && downloader.isReady(it.contentId) && File(it.file).exists() }.mapNotNull { d ->
        val k = ShowCopies.keyIn(d.subtitle) ?: return@mapNotNull null
        Episode(
            d.contentId, ShowCopies.seasonOf(k), ShowCopies.episodeOf(k), d.subtitle.orEmpty().substringAfter("  ", ""),
            Uri.fromFile(File(d.file)).toString(), null, d.poster, 0,
        )
    }

/** After starting an episode from Silo, Jellyfin or Emby by itself. */
internal fun TunerViewModel.queueRestAtServer(s: MediaServer.Server, item: MediaServer.Item) {
    // (From a show's page the rest is known already.)
    if (item.type != "Episode" || mediaEpisodeQueue.isNotEmpty() || playingInShow() != null) return
    val id = "ms:${s.id}:${item.id}"
    lookUpNext(id) {
        val all = withTimeoutOrNull(20_000) {
            withContext(Dispatchers.IO) {
                runCatching {
                    (item.seriesId ?: media.client.itemById(s, item.id)?.seriesId)?.let { media.client.episodes(s, it) }
                }.onFailure { AppLog.warn("${s.label}: couldn't read what follows ${item.title}", it) }.getOrNull()
            }
        }.orEmpty()
        val today = NextUp.today()
        val rest = NextUp.after(all, item.id, placeOf(item), { it.id }, { placeOf(it) }).filter { NextUp.isOut(it.aired, today) }
        if (isPlayingNow(id)) mediaEpisodeQueue = rest
        all.isNotEmpty()
    }
}

private fun placeOf(i: MediaServer.Item): Int? = i.season?.let { s -> i.episode?.let { e -> ShowCopies.key(s, e) } }

/**
 * [m] ended with nothing queued: waits for (or tries again) what follows it, then plays that or closes the
 * player. False: it's known that nothing follows, or this isn't an episode started by itself.
 */
internal fun TunerViewModel.finishWithNext(m: PlayMode.Vod): Boolean {
    val lookup = nextUp?.takeIf { it.contentId == m.contentId && !it.known } ?: return false
    showNotice("Finding the next episode…")
    viewModelScope.launch {
        withTimeoutOrNull(20_000) { if (!lookup.job.await()) lookup.find() }
        if (mode !== m || nextUp !== lookup) return@launch // something else was started meanwhile
        nextUp = null
        if (!playQueued(m) && screen == Screen.Player) back()
    }
    return true
}
