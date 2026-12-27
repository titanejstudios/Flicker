package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.NextUp
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.integrations.MediaServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An episode started by itself (as the TV's VmNextUp): the rest of its show is looked up while it plays. */
class PcNextUp(private val app: AppState, private val scope: CoroutineScope) {
    /** The answer ([next] null: nothing follows). */
    private class Found(val next: (() -> Unit)?)
    private class Lookup(val w: Watching, val job: Deferred<Found?>, val find: suspend () -> Found?) {
        var known = false
    }
    private var lookup: Lookup? = null

    private fun lookUp(w: Watching, find: suspend () -> Found?) {
        lookup?.job?.cancel()
        // (A moment first, so the video gets the connection to itself while it starts.)
        val job = scope.async {
            delay(4_000)
            find()
        }
        val l = Lookup(w, job, find)
        lookup = l
        scope.launch {
            job.await()?.let {
                w.next = it.next
                l.known = true
            }
        }
    }

    /** After starting one of your provider's episodes by itself. */
    fun atProvider(w: Watching) {
        val seriesId = w.seriesId ?: return
        if (app.watching !== w || w.next != null || w.id.startsWith("plex:") || w.id.startsWith("ms:")) return
        lookUp(w) {
            val s = app.series?.firstOrNull { it.id == seriesId } ?: NextUp.seriesFrom(seriesId, w.title)
            val all = s?.let { withTimeoutOrNull(20_000) { app.episodes(it) } }.orEmpty()
            if (all.isEmpty()) null
            else Found(inTurn(w, NextUp.after(all, w.id, ShowCopies.keyIn(w.subtitle), { it.id }, { ShowCopies.key(it.season, it.number) })))
        }
    }

    private fun inTurn(w: Watching, rest: List<Episode>): (() -> Unit)? {
        val e = rest.firstOrNull() ?: return null
        return {
            app.watch(
                Watching(e.id, w.title, "S${e.season} E${e.number}  ${e.title}", e.image ?: w.poster, e.url, w.seriesId, resumable = true, next = inTurn(w, rest.drop(1))),
                fromStart = true,
            )
        }
    }

    /** After starting an episode from Silo, Jellyfin or Emby by itself. */
    fun atServer(w: Watching, s: MediaServer.Server, item: MediaServer.Item) {
        if (item.type != "Episode" || w.next != null) return
        lookUp(w) {
            val all = withTimeoutOrNull(20_000) {
                withContext(Dispatchers.IO) {
                    runCatching { (item.seriesId ?: app.media.itemById(s, item.id)?.seriesId)?.let { app.media.episodes(s, it) } }.getOrNull()
                }
            }.orEmpty()
            val today = NextUp.today()
            val rest = NextUp.after(all, item.id, placeOf(item), { it.id }, { placeOf(it) }).filter { NextUp.isOut(it.aired, today) }
            if (all.isEmpty()) null
            else Found(rest.firstOrNull()?.let { n -> { app.playMedia(n, fromStart = true, queue = rest.drop(1)) } })
        }
    }

    private fun placeOf(i: MediaServer.Item): Int? = i.season?.let { s -> i.episode?.let { e -> ShowCopies.key(s, e) } }

    /** [w] ended before what follows it was known: waits for that (or tries again). False: nothing to wait for. */
    fun finish(w: Watching): Boolean {
        val l = lookup?.takeIf { it.w === w && !it.known } ?: return false
        app.say("Finding the next episode…")
        scope.launch {
            val found = withTimeoutOrNull(20_000) { l.job.await() ?: l.find() }
            if (app.watching != null || app.playingChannel != null || lookup !== l) return@launch // something else was started meanwhile
            lookup = null
            found?.next?.let {
                app.say("Playing the next episode")
                it()
            }
        }
        return true
    }
}
