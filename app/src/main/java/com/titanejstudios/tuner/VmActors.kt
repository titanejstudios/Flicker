package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// The info card's cast: tap an actor for what else they've been in (and where you can watch it).

/** An actor and what they've been in; [films] and [shows] are null while still looking. */
class ActorPage(
    val id: Long,
    val name: String,
    val photo: String?,
    val films: List<LikePick>? = null,
    val shows: List<LikePick>? = null,
    val failed: Boolean = false,
    /** Still working out which ones you can watch (they're listed already). */
    val checking: Boolean = false,
    /** The title you came from (TMDB id, and whether it's a series): always on their page. */
    val from: Pair<Long, Boolean>? = null,
)

/** The ones you can watch first (yours, then on TV), otherwise as they were. */
internal fun List<LikePick>.yoursFirst() = sortedByDescending { if (it.yours) 2 else if (it.onTv != null) 1 else 0 }

/** [fresh] in the order already on screen, so nothing moves under the highlight once you're in the row. */
internal fun keepOrder(shown: List<LikePick>, fresh: List<LikePick>): List<LikePick> {
    val at = HashMap<Tmdb.Part, Int>()
    shown.forEachIndexed { i, p -> at[p.part] = i }
    return fresh.sortedBy { at[it.part] ?: Int.MAX_VALUE }
}

/**
 * Opens [name]'s page over the info card. What they've been in shows as soon as TMDB answers; which
 * of them you can watch is filled in after that (your Plex library can take minutes to read).
 */
fun TunerViewModel.openActor(
    id: Long,
    name: String,
    photo: String?,
    from: Pair<Long, Boolean>? = filmInfo?.id?.takeIf { it != 0L }?.let { it to filmInfoSeries },
) {
    val key = tmdbKey ?: return
    actorJob?.cancel()
    actorPage = ActorPage(id, name, photo, from = from)
    actorJob = viewModelScope.launch {
        val asked = async(Dispatchers.IO) { runCatching { Tmdb.personCredits(key, id, from) } }
        val c = withTimeoutOrNull(15_000) { asked.await() }?.getOrNull()
        ensureActive()
        if (c == null) {
            actorPage = ActorPage(id, name, photo, emptyList(), emptyList(), failed = true, from = from)
            return@launch
        }
        fun show(films: List<LikePick>, shows: List<LikePick>, checking: Boolean) {
            actorPage = ActorPage(id, name, photo, films.yoursFirst(), shows.yoursFirst(), checking = checking, from = from)
        }
        show(c.films.map { LikePick(it, false, null, null, null) }, c.shows.map { LikePick(it, true, null, null, null) }, checking = true)
        try {
            fun listsMissing() = hasVod && ((c.films.isNotEmpty() && movies == null) || (c.shows.isNotEmpty() && series == null))
            val more = listsMissing() || (c.films.isNotEmpty() && !plexReady(false)) || (c.shows.isNotEmpty() && !plexReady(true))
            // With what's known already…
            val (films, shows) = matchParts(c.films, c.shows, loadPlex = false)
            show(films, shows, checking = more)
            if (!more) return@launch
            // …then your films and series, and Plex, once they've been read.
            withTimeoutOrNull(30_000) { while (listsMissing()) delay(300) }
            // (They're already on their way: asking again would download them twice.)
            val (f, s) = matchParts(c.films, c.shows, loadPlex = true, startLoading = false)
            show(f, s, checking = false)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.warn("Couldn't check which of an actor's films you have", e)
            actorPage?.let { if (it.id == id && it.films != null && it.shows != null) show(it.films, it.shows, checking = false) }
        }
    }
}

fun TunerViewModel.closeActor() {
    actorJob?.cancel()
    actorPage = null
}

/** Picked on an actor's page: that title's info card (Back comes back to this actor). */
fun TunerViewModel.pickFromActor(p: LikePick) {
    val a = actorPage ?: return
    closeActor()
    // On TV and not yours: when it's on, with remind / record (over the info card).
    if (!p.yours && p.onTv != null) {
        likeTvMenu = p
        return
    }
    val title = filmInfo?.title
    val series = filmInfoSeries
    val play = filmInfoPlay
    val fromPlex = filmInfoFromPlex
    val plexItem = filmInfoPlexItem
    when {
        p.film != null -> openMovieInfo(p.film)
        p.plex != null -> openPlexEntryInfo(p.plex)
        p.silo != null -> openSiloInfo(p.silo)
        // Your series' card has 📺 Episodes, ✓ Watched… and Follow.
        p.show != null -> openFilmInfo(p.part.fullName, true)
        else -> openInfoLookingOnPlex(p.part.title, p.part.year, p.series)
    }
    if (title != null) infoBack.add {
        openFilmInfo(title, series, play, fromPlex, plexItem)
        openActor(a.id, a.name, a.photo, a.from)
    }
}

/** Back on the info card: to the actor page you came from (if any), else closed. */
fun TunerViewModel.backFromFilmInfo() {
    val back = infoBack.removeLastOrNull()
    val rest = infoBack.toList()
    closeFilmInfo()
    infoBack.addAll(rest)
    back?.invoke()
}
