package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The info card's cast: tap an actor for what else they've been in (and where you can watch it).

/** An actor and what they've been in; [films] and [shows] are null while still looking. */
class ActorPage(
    val id: Long,
    val name: String,
    val photo: String?,
    val films: List<LikePick>? = null,
    val shows: List<LikePick>? = null,
    val failed: Boolean = false,
)

/** Opens [name]'s page over the info card and looks up their films and series. */
fun TunerViewModel.openActor(id: Long, name: String, photo: String?) {
    val key = tmdbKey ?: return
    actorPage = ActorPage(id, name, photo)
    viewModelScope.launch {
        val c = withContext(Dispatchers.IO) { runCatching { Tmdb.personCredits(key, id) }.getOrNull() }
        if (actorPage?.id != id) return@launch
        if (c == null) {
            actorPage = ActorPage(id, name, photo, emptyList(), emptyList(), failed = true)
            return@launch
        }
        // The ones you can watch first (yours, then on TV), otherwise newest first.
        fun List<LikePick>.yoursFirst() = sortedByDescending { if (it.yours) 2 else if (it.onTv != null) 1 else 0 }
        val films = runCatching { matchParts(c.films, false).yoursFirst() }.getOrDefault(emptyList())
        val shows = runCatching { matchParts(c.shows, true).yoursFirst() }.getOrDefault(emptyList())
        if (actorPage?.id == id) actorPage = ActorPage(id, name, photo, films, shows)
    }
}

fun TunerViewModel.closeActor() {
    actorPage = null
}

/** Picked on an actor's page: that title's info card (Back comes back to this actor). */
fun TunerViewModel.pickFromActor(p: LikePick) {
    val a = actorPage ?: return
    actorPage = null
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
        // Your series' card has 📺 Episodes, ✓ Watched… and Follow.
        p.show != null -> openFilmInfo(p.part.title, true)
        else -> openInfoLookingOnPlex(p.part.title, p.part.year, p.series)
    }
    if (title != null) infoBack.add {
        openFilmInfo(title, series, play, fromPlex, plexItem)
        openActor(a.id, a.name, a.photo)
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
