package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.HomeFeed
import com.titanejstudios.tuner.data.KidsShelf
import com.titanejstudios.tuner.integrations.KidsSilo
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.integrations.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).

/** One show in "Learn something": the best place it can be watched from. */
class KidsLearn(val show: String, val silo: MediaServer.Item? = null, val videos: List<YouTube.Video> = emptyList())

/** A child's Home rows from their Silo libraries (each only titles they're allowed). */
class KidsShelfRows(
    val picks: List<MediaServer.Item> = emptyList(),
    /** "Because you watched …", or null for the best-rated ones (nothing watched yet). */
    val because: String? = null,
    val learn: List<KidsLearn> = emptyList(),
    val newest: List<MediaServer.Item> = emptyList(),
    val shows: List<MediaServer.Item> = emptyList(),
    val films: List<MediaServer.Item> = emptyList(),
)

/**
 * Kids' Home: Picked for you (what's like the things this child watched, else the best-rated),
 * Learn something, and New / Shows / Films – all from the Silo libraries ticked for them, within
 * their age rating. Worked out at most every half hour (or when what they've watched changes).
 */
fun TunerViewModel.loadKidsHome(force: Boolean = false) {
    val p = activeProfile
    if (!p.kids) {
        kidsShelf = KidsShelfRows()
        return
    }
    val watched = KidsShelf.watchedNames(media.watchedHere).take(8)
    val stamp = p.id + "|" + watched.joinToString("|") + "|" + p.learnShows.orEmpty().joinToString("|") + "|" + p.siloLibraries.sorted().joinToString("|")
    val t = System.currentTimeMillis()
    if (!force && stamp == kidsShelfKey && t - kidsShelfAt < 30 * 60_000L) return
    kidsShelfKey = stamp
    kidsShelfAt = t
    val key = tmdbKey
    viewModelScope.launch {
        val rows = runCatching {
            val all = if (p.siloLibraries.isEmpty()) emptyList() else media.readKidsTitles().items
            // All of it off the main thread: a child's libraries can hold tens of thousands of titles,
            // and sorting them there froze the screen (a search typed meanwhile stuck for seconds).
            withContext(Dispatchers.Default) {
                // Within their age rating (as everywhere else; not rated counts as allowed).
                val mine = all.filter { !KidsSilo.tooOld(it.rating, p.maxCertificate) }
                val (picks, because) = kidsSiloPicks(mine, watched, key)
                KidsShelfRows(
                    picks = picks, because = because,
                    learn = kidsLearn(p, mine),
                    newest = KidsShelf.newest(mine), shows = KidsShelf.shows(mine), films = KidsShelf.films(mine),
                )
            }
        }.onFailure { AppLog.warn("Kids' Home rows failed", it) }.getOrNull() ?: return@launch
        if (activeProfile.id == p.id) kidsShelf = rows
    }
}

/**
 * TMDB's "if you liked this…" for the last few things watched, kept to titles in [mine]; with
 * nothing watched (or no TMDB key), the best-rated family titles they have.
 */
private suspend fun kidsSiloPicks(mine: List<MediaServer.Item>, watched: List<String>, key: String?): Pair<List<MediaServer.Item>, String?> {
    fun plain(s: String) = com.titanejstudios.tuner.data.PlainText.letters(com.titanejstudios.tuner.data.PlainText.withoutArticle(FilmName.parse(s).first))
    val byTitle = mine.filter { it.isSeries || it.type == "Movie" }.groupBy { plain(it.name) }
    val seen = watched.map { plain(it) }.toSet()
    val picks = LinkedHashMap<String, MediaServer.Item>()
    var because: String? = null
    if (key != null) for (w in watched.take(5)) {
        val title = byTitle[plain(w)]?.firstOrNull() ?: continue
        val info = withContext(Dispatchers.IO) { runCatching { Tmdb.lookup(key, title.name + (title.year?.let { " ($it)" } ?: ""), title.isSeries) }.getOrNull() } ?: continue
        val recs = withContext(Dispatchers.IO) { runCatching { Tmdb.recommendations(key, info.id, title.isSeries) }.getOrDefault(emptyList()) }
        var added = 0
        for (r in recs) {
            val n = plain(r.title)
            if (n in seen) continue
            val e = byTitle[n]?.let { c -> c.firstOrNull { it.year?.toString() == r.year } ?: c.first() } ?: continue
            if (picks.putIfAbsent(e.serverId + "|" + e.id, e) == null) added++
        }
        if (added > 0 && because == null) because = title.name
        if (picks.size >= 20) break
    }
    if (picks.isNotEmpty()) return picks.values.take(20).toList() to because
    val skip = mine.filter { plain(it.name) in seen }.map { it.id }.toSet()
    return KidsShelf.topRated(mine, skip) to null
}

/**
 * "Learn something": for each of the profile's shows, the show in their own libraries, else its
 * official YouTube channel's newest videos – only if YouTube's allowed for them, and on "only
 * channels I pick" only a channel a grown-up ticked. (On today's TV: see [kidsLearnOnTv].)
 */
private suspend fun TunerViewModel.kidsLearn(p: com.titanejstudios.tuner.data.Profile, mine: List<MediaServer.Item>): List<KidsLearn> {
    val out = ArrayList<KidsLearn>()
    val shelf = mine.filter { it.isSeries || it.type == "Movie" }
    for (show in KidsShelf.learnShows(p.learnShows)) {
        val silo = shelf.firstOrNull { KidsShelf.matches(show, it.name) }
        if (silo != null) {
            out += KidsLearn(show.name, silo = silo)
            continue
        }
        if (!youTubeAllowed) continue
        val channel = if (youTubeApprovedOnly) KidsShelf.approvedChannel(show, p.ytChannels)
        else show.youtube?.let { h -> youtube.officialChannel(h) { title -> KidsShelf.officialName(show, title) } }
        val videos = channel?.let { youtube.newestFrom(it) }.orEmpty()
        if (videos.isNotEmpty()) out += KidsLearn(show.name, videos = videos)
    }
    return out
}

/** The profile's "Learn something" shows on now or later today on [channels] (their allowed ones). */
fun TunerViewModel.kidsLearnOnTv(channels: List<Channel>, now: Long): List<HomeFeed.Pick> {
    val shows = KidsShelf.learnShows(activeProfile.learnShows)
    val out = ArrayList<HomeFeed.Pick>()
    for (c in channels) {
        val (cur, next) = nowNext(c.id, now)
        for (prog in listOfNotNull(cur, next)) {
            if (prog.stop <= now) continue
            if (shows.any { KidsShelf.matches(it, prog.title) }) out += HomeFeed.Pick(c, prog, "Learn something")
        }
    }
    return out.sortedBy { it.programme.start }.take(10)
}
