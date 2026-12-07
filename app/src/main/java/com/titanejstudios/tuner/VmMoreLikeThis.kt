package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// "More like this" on a film's or series' info card: TMDB's suggestions, and where you can watch each.

/** A suggestion and where it is: your films, your series, or on TV this week (or none of them). */
class LikePick(val part: Tmdb.Part, val series: Boolean, val film: VodItem?, val show: SeriesItem?, val onTv: Pair<Channel, Programme>?) {
    val available: Boolean get() = film != null || show != null || onTv != null
}

/** The suggestions for [info], the ones you can watch first. */
internal suspend fun TunerViewModel.moreLikeThis(info: Tmdb.Info, isSeries: Boolean): List<LikePick> {
    val key = tmdbKey ?: return emptyList()
    val parts = withContext(Dispatchers.IO) { runCatching { Tmdb.recommendations(key, info.id, isSeries) }.getOrDefault(emptyList()) }
    if (parts.isEmpty()) return emptyList()
    if (hasVod) {
        if (!isSeries && movies == null) loadMovies()
        if (isSeries && series == null) loadSeries()
    }
    val shows = series.orEmpty()
    val guide = epg
    val chans = allChannels.filter { isAllowed(it) }.associateBy { it.id }
    val now = System.currentTimeMillis()
    return withContext(Dispatchers.Default) {
        // Upcoming programmes by tidied title (the next week of the guide that's loaded).
        val wanted = parts.map { norm(it.title) }.toSet()
        val tv = HashMap<String, Pair<Channel, Programme>>()
        for ((id, list) in guide) {
            val c = chans[id] ?: continue
            for (p in list) {
                if (p.stop <= now || p.start > now + 7 * 86_400_000L) continue
                val n = norm(p.title)
                if (n in wanted) {
                    val have = tv[n]
                    if (have == null || p.start < have.second.start) tv[n] = c to p
                }
            }
        }
        val showIndex = shows.groupBy { norm(com.titanejstudios.tuner.data.FilmName.parse(it.name).first) }
        parts.map { part ->
            val n = norm(part.title)
            LikePick(
                part, isSeries,
                film = if (isSeries) null else findFilmFor(part.title, part.year),
                show = if (isSeries) showIndex[n]?.firstOrNull() else null,
                onTv = tv[n],
            )
        }.sortedByDescending { if (it.film != null || it.show != null) 2 else if (it.onTv != null) 1 else 0 }
    }
}

/** Picked from "More like this": play it, open the series, show the TV listing, or look it up. */
fun TunerViewModel.chooseLikePick(p: LikePick) {
    when {
        p.film != null -> {
            closeFilmInfo()
            playMovie(p.film, fromStart = false)
        }
        p.show != null -> {
            closeFilmInfo()
            openSeriesDetail(p.show)
        }
        p.onTv != null -> likeTvMenu = p
        else -> openFilmInfo(p.part.title, p.series)
    }
}
