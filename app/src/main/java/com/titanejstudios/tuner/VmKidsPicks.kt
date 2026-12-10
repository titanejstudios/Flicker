package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).

/**
 * Kids' Home "Picked for you": for the last few things this child started on Plex, TMDB's
 * "if you liked this…" – but only titles already in the kids' libraries, so nothing new is unlocked.
 * Worked out at most every 6 hours per profile (or when what they've watched changes).
 */
fun TunerViewModel.loadKidsPicks() {
    val key = tmdbKey
    if (!activeProfile.kids || !kidsHavePlex || key == null) {
        kidsPicks = emptyList(); kidsPicksBecause = null
        return
    }
    // Newest first: titles this child started (Plex keys are "p:<title>").
    val seeds = (myPlexItems.map { it.title.lowercase().trim() } + started.toList().asReversed().filter { it.startsWith("p:") }.map { it.removePrefix("p:") })
        .filter { it.isNotBlank() }.distinct().take(12)
    if (seeds.isEmpty()) {
        kidsPicks = emptyList(); kidsPicksBecause = null
        return
    }
    val stamp = activeProfile.id + "|" + seeds.joinToString("|")
    val t = System.currentTimeMillis()
    if (stamp == kidsPicksKey && t - kidsPicksAt < 6 * 3_600_000L) return
    kidsPicksKey = stamp
    kidsPicksAt = t
    val profile = activeProfile.id
    viewModelScope.launch {
        val result = runCatching {
            val library = plexFeature.kidsLibrary().filter { it.type == "movie" || it.isShow }
            if (library.isEmpty()) return@runCatching null
            withContext(Dispatchers.Default) {
                fun plain(s: String) = norm(FilmName.parse(s).first.replace(Regex("^(the|a|an) ", RegexOption.IGNORE_CASE), ""))
                val byTitle = library.groupBy { plain(it.title) }
                val seen = seeds.map { plain(it) }.toSet()
                // The seeds that are films or shows in the kids' libraries (episode titles won't match: their show's will).
                val watched = seeds.mapNotNull { byTitle[plain(it)]?.firstOrNull() }.distinctBy { it.server.machineId + it.ratingKey }.take(5)
                val picks = LinkedHashMap<String, Plex.Entry>()
                var because: String? = null
                for (w in watched) {
                    val info = withContext(Dispatchers.IO) {
                        runCatching { Tmdb.lookup(key, w.title + (w.year?.let { " ($it)" } ?: ""), w.isShow) }.getOrNull()
                    } ?: continue
                    val recs = withContext(Dispatchers.IO) { runCatching { Tmdb.recommendations(key, info.id, w.isShow) }.getOrDefault(emptyList()) }
                    var added = 0
                    for (r in recs) {
                        val n = plain(r.title)
                        if (n in seen) continue
                        val e = byTitle[n]?.let { c -> c.firstOrNull { it.year == r.year } ?: c.first() } ?: continue
                        if (picks.putIfAbsent(e.server.machineId + e.ratingKey, e) == null) added++
                    }
                    if (added > 0 && because == null) because = w.title
                    if (picks.size >= 20) break
                }
                picks.values.take(20).toList() to because
            }
        }.onFailure { AppLog.warn("Kids picks failed", it) }.getOrNull()
        if (activeProfile.id != profile) return@launch
        kidsPicks = result?.first.orEmpty()
        kidsPicksBecause = result?.second
    }
}
