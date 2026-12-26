package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.SiloTitles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A show wherever you have it (as the TV's VmShows): each episode from Plex, else Jellyfin or Emby, else
 * Silo, else your provider, with your place and ticks from all of them together.
 */
class PcShows(private val app: AppState, private val scope: CoroutineScope) {
    var copies by mutableStateOf<ShowCopies?>(null); private set
    private var job: Job? = null
    private var loadedAt = 0L

    /** Your provider's copy is the one you asked for. */
    private var providerFirst = false

    /** "Open from your provider" was picked for the show about to be opened. */
    private var pinned = false
    fun pinProvider() { pinned = true }
    fun takePin(): Boolean = pinned.also { pinned = false }

    /** Where you've got to since Flicker opened, by show and episode (the servers' lists catch up later). */
    private var seen by mutableStateOf<Map<String, Map<Int, EpMark>>>(emptyMap())

    private class Playing(val show: ShowCopies, val key: Int, val providerFirst: Boolean)
    private var playing: Playing? = null

    /** The film started last, if your provider has it: played from somewhere else, its place there is kept in step. */
    var filmMoving: VodItem? = null

    private fun idOf(c: ShowCopies) = SiloTitles.nameKey(c.title) + "|" + c.year

    fun profileChanged() {
        copies = null
        seen = emptyMap()
        playing = null
    }

    fun load(title: String, year: String?, provider: SeriesItem? = null, plex: Plex.Entry? = null, server: MediaServer.Item? = null, fromProvider: Boolean = false) {
        providerFirst = fromProvider
        job?.cancel()
        val servers = (listOfNotNull(server) + app.serverCopies(title, year, true)).distinctBy { it.serverId }
        val fresh = ShowCopies(
            title, year, provider ?: if (app.kids) null else app.series.orEmpty().firstOrNull { app.sameTitle(it.name, title, year) },
            plex ?: if (app.kids) null else app.plexCopy(title, year, true), servers,
        )
        val had = copies
        if (fresh.sameAs(had) && had!!.ready && System.currentTimeMillis() - loadedAt < 5 * 60_000L) return
        copies = if (fresh.sameAs(had)) had!!.with(ready = false) else fresh
        job = scope.launch {
            fun put(change: (ShowCopies) -> ShowCopies) {
                copies = copies?.takeIf { it.sameAs(fresh) }?.let(change) ?: copies
            }
            coroutineScope {
                fresh.provider?.let { s -> launch { val eps = withTimeoutOrNull(20_000) { app.episodes(s) }.orEmpty(); put { it.with(providerEps = eps.ifEmpty { it.providerEps }) } } }
                fresh.plex?.let { p ->
                    launch {
                        val eps = withTimeoutOrNull(12_000) { withContext(Dispatchers.IO) { runCatching { app.plex.episodes(p) }.getOrNull() } }.orEmpty()
                        put { it.with(plexEps = eps.ifEmpty { it.plexEps }) }
                    }
                }
                for (i in fresh.servers) launch {
                    val s = app.mediaServer(i.serverId) ?: return@launch
                    val eps = withTimeoutOrNull(15_000) { withContext(Dispatchers.IO) { runCatching { app.media.episodes(s, i.id) }.getOrNull() } }.orEmpty()
                    if (eps.isNotEmpty()) put { it.with(serverEps = it.serverEps + (i.serverId to eps)) }
                }
            }
            put { it.with(ready = true) }
            loadedAt = System.currentTimeMillis()
        }
    }

    /** Ticked by hand somewhere: read again. */
    fun changed(c: ShowCopies, keys: List<Int>, watched: Boolean) {
        val id = idOf(c)
        val now = System.currentTimeMillis()
        val ids = keys.flatMap { k -> c.atProvider(k).map { it.id } }.toSet()
        if (ids.isNotEmpty()) {
            app.config.done = if (watched) app.config.done + ids.associateWith { now } else app.config.done - ids
            app.config.resume = app.config.resume - ids
            app.changed()
        }
        seen = seen + (id to if (watched) seen[id].orEmpty() + keys.associateWith { EpMark(0L, 0L, true, now) } else seen[id].orEmpty() - keys.toSet())
        loadedAt = 0L
        scope.launch {
            delay(1_500)
            if (copies?.sameAs(c) == true) load(c.title, c.year, c.provider, c.plex, c.servers.firstOrNull(), providerFirst)
        }
    }

    fun marks(c: ShowCopies): Map<Int, EpMark> {
        val places = app.config.resume
        val done = app.config.done
        val going = app.mediaResume
        val private = if (app.reportsToPlex()) null else app.profile?.let { app.config.plexPrivate(it.name) }.orEmpty()
        return c.marks(
            seen = seen[idOf(c)].orEmpty(),
            providerMark = { e -> places[e.id]?.let { ShowCopies.mark(it.pos, it.dur, it.at) } ?: done[e.id]?.let { EpMark(0L, 0L, true, it) } },
            plexMark = { e ->
                if (private != null) private[e.ratingKey]?.let { EpMark(it.positionMs, it.durationMs, it.watched, it.at) }
                else if (e.watched) EpMark(0L, e.durationMs, true, 0L) else e.viewOffsetMs.takeIf { it > 0 }?.let { EpMark(it, e.durationMs, false, 0L) }
            },
            serverMark = { item ->
                val i = going.firstOrNull { it.serverId == item.serverId && it.id == item.id && it.positionMs > 0 } ?: app.mineOnServer(item)
                if (i.played) EpMark(0L, i.durationMs, true, i.lastPlayedMs) else i.positionMs.takeIf { it > 0 }?.let { EpMark(it, i.durationMs, false, i.lastPlayedMs) }
            },
        )
    }

    /** The places that have an episode, in the order they're tried. */
    private fun places(c: ShowCopies, key: Int, exact: Episode?, provider: Boolean): List<Pair<String, (Long, () -> Unit) -> Unit>> {
        val sub = "${ShowCopies.name(key)}  ${c.titleOf(key)}"
        val next: (() -> Unit)? = c.after(key)?.takeIf { ShowCopies.seasonOf(it) > 0 || ShowCopies.seasonOf(key) == 0 }?.let { n -> { start(c, n, 0L, provider) } }
        val own = ArrayList<Pair<String, (Long, () -> Unit) -> Unit>>()
        c.onPlex(key)?.let { e ->
            own += "Plex" to { at: Long, fail: () -> Unit -> app.playPlex(e.ratingKey, c.title, sub, e.image, e.playUrl, e.server, at, fromStart = at == 0L, onFail = fail, startAt = at, next = next) }
        }
        for (s in c.servers) c.onServer(s.serverId, key)?.let { i ->
            own += (app.mediaServer(i.serverId)?.label ?: "your server") to { at: Long, fail: () -> Unit -> app.playMedia(i.copy(positionMs = at, played = false), fromStart = at == 0L, onFail = fail, then = next) }
        }
        val mine = (exact ?: c.atProvider(key).firstOrNull())?.let { e ->
            "your provider" to { at: Long, fail: () -> Unit ->
                app.watch(Watching(e.id, c.provider?.name ?: c.title, "S${e.season} E${e.number}  ${e.title}", e.image ?: c.provider?.cover, e.url, c.provider?.id, resumable = true, next = next), startAt = at)
                app.ifItFails(e.id, fail)
            }
        }
        return if (provider) listOfNotNull(mine) + own else own + listOfNotNull(mine)
    }

    fun placeOf(c: ShowCopies, key: Int): String? = places(c, key, null, providerFirst).firstOrNull()?.first

    fun play(key: Int, fromStart: Boolean = false, exact: Episode? = null, orElse: (() -> Unit)? = null) {
        val asked = copies ?: return
        val provider = providerFirst
        scope.launch {
            // Still finding out who has it: a moment, so the first place isn't passed over.
            if (!asked.ready) {
                app.say("Finding ${ShowCopies.name(key)}…")
                withTimeoutOrNull(10_000) { while (copies?.let { it.sameAs(asked) && !it.ready } == true) delay(100) }
            }
            val c = copies?.takeIf { it.sameAs(asked) } ?: asked
            if (orElse != null && key !in c.keys) return@launch orElse()
            start(c, key, if (fromStart) 0L else marks(c)[key]?.takeIf { !it.done }?.positionMs ?: 0L, provider, exact)
        }
    }

    private fun start(c: ShowCopies, key: Int, at: Long, provider: Boolean, exact: Episode? = null) {
        val all = places(c, key, exact, provider)
        if (all.isEmpty()) return app.say("Couldn't find ${ShowCopies.name(key)} anywhere")
        filmMoving = null
        playing = Playing(c, key, provider)
        app.tryInTurn(all, at)
    }

    /** Where you've got to, noted for the show or film as a whole, and kept in step at your provider (which your other devices share). */
    fun noteWatching(w: Watching, positionMs: Long, durationMs: Long, ended: Boolean) {
        if (!ended && (durationMs <= 0 || positionMs < 30_000)) return
        val now = System.currentTimeMillis()
        val done = ended || positionMs > durationMs * 95 / 100
        val mark = EpMark(if (done) 0L else positionMs, durationMs, done, now)
        fun step(ids: List<String>, entry: () -> Resume) {
            app.config.resume = app.config.resume - ids.toSet() + if (done) emptyMap() else entry().let { mapOf(it.id to it) }
            if (done) app.config.done = app.config.done + ids.associateWith { now }
        }
        playing?.let { p ->
            val its = p.show.atProvider(p.key).any { it.id == w.id } || p.show.onPlex(p.key)?.let { "plex:" + it.ratingKey == w.id } == true ||
                p.show.servers.any { s -> p.show.onServer(s.serverId, p.key)?.let { "ms:${it.serverId}:${it.id}" == w.id } == true }
            if (!its) return@let
            val id = idOf(p.show)
            seen = seen + (id to seen[id].orEmpty() + (p.key to mark))
            val theirs = p.show.atProvider(p.key)
            if (theirs.isNotEmpty() && theirs.none { it.id == w.id }) step(theirs.map { it.id }) {
                val e = theirs.first()
                Resume(e.id, p.show.provider?.name ?: p.show.title, "S${e.season} E${e.number}  ${e.title}", e.image ?: p.show.provider?.cover, e.url, positionMs, durationMs, now, p.show.provider?.id)
            }
        }
        // (By name too: something else may have been started since.)
        filmMoving?.takeIf { it.id != w.id && w.seriesId == null && SiloTitles.nameKey(it.name) == SiloTitles.nameKey(w.title) }?.let { f ->
            step(listOf(f.id)) { Resume(f.id, f.name, f.category, f.poster, f.url, positionMs, durationMs, now, null) }
        }
    }

    /** Carry on with one of your provider's: from the first place that has it, at the same place. */
    fun carryOn(r: Resume, fromStart: Boolean = false) {
        val here = {
            val w = Watching(r.id, r.title, r.sub, r.poster, r.url, r.series, resumable = true)
            app.watch(w, fromStart)
            app.nextUp.atProvider(w)
        }
        if (app.kids) return here()
        if (r.series == null) return app.playBest(app.movies?.firstOrNull { it.id == r.id } ?: VodItem(r.id, r.title, r.poster, r.sub.orEmpty(), r.url, null), fromStart)
        val key = ShowCopies.keyIn(r.sub) ?: return here()
        val s = app.series?.firstOrNull { it.id == r.series } ?: return here()
        val (title, year) = FilmName.parse(s.name)
        if (app.plexCopy(title, year, true) == null && app.serverCopies(title, year, true).isEmpty()) return here()
        load(title, year, provider = s)
        play(key, fromStart, orElse = here)
    }

    /** This page's show: every copy once they're in, until then its own ([own]). */
    @Composable
    fun page(own: ShowCopies?, isMine: (ShowCopies) -> Boolean): ShowPage {
        val c = copies?.takeIf { isMine(it) && it.keys.isNotEmpty() && (own == null || it.keys.size >= own.keys.size) } ?: own
        return remember(c, seen, app.listsVersion, app.mediaResume, app.profileId) {
            val m = c?.let { marks(it) }.orEmpty()
            ShowPage(c, m, c?.next(m))
        }
    }
}

class ShowPage(val copies: ShowCopies?, val marks: Map<Int, EpMark>, val next: ShowCopies.Next?)

/** ▶ Resume or ▶ Play next, from the very start, and how far through you are. */
@Composable
fun ShowMainButton(app: AppState, page: ShowPage) {
    val c = page.copies ?: return
    val next = page.next ?: return
    val real = c.keys.filter { ShowCopies.seasonOf(it) > 0 }.ifEmpty { c.keys }
    val watched = real.count { page.marks[it]?.done == true }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill(next.label, selected = true) { app.shows.play(next.key, fromStart = next.positionMs == 0L) }
        // (Not when the main button does exactly that.)
        real.firstOrNull()?.takeUnless { it == next.key && next.positionMs == 0L }?.let { first ->
            Pill("⏮ From the very start") { app.shows.play(first, fromStart = true) }
        }
        Text(
            (if (watched >= real.size) "✓ All ${real.size} episodes watched" else if (watched == 0) "${real.size} episodes" else "$watched of ${real.size} watched") +
                (app.shows.placeOf(c, next.key)?.let { "  ·  from $it" } ?: ""),
            color = Soft, fontSize = 13.sp,
        )
    }
}

/** An episode that isn't in this page's place, from the one that has it. */
@Composable
fun OtherEpisodeRow(app: AppState, page: ShowPage, key: Int) {
    val c = page.copies ?: return
    val mark = page.marks[key]
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Panel).clickable { app.shows.play(key) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (if (mark?.done == true) "✓ " else if ((mark?.positionMs ?: 0L) > 0) "▶ " else "") + "${ShowCopies.name(key)}  ${c.titleOf(key)}",
            color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        app.shows.placeOf(c, key)?.let { Text("on $it", color = Soft, fontSize = 13.sp) }
    }
}
