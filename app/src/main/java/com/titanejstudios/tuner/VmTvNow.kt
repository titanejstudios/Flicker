package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.Omdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// The phone's "📺 On the living room TV" card: what a linked TV is playing, with its details.

/** What one TV is showing, and what's known about it (TMDB / IMDb). */
class TvNow(
    val tvId: String,
    val tvName: String,
    val title: String,
    val detail: String,
    val logo: String?,
    val what: String?,
    val series: Boolean,
    val desc: String?,
    val info: com.titanejstudios.tuner.integrations.Tmdb.Info? = null,
    val imdb: Double? = null,
)

/**
 * While the phone's Home is open: asks the linked TVs what they're playing every 10 seconds and
 * looks the programme or film up when it changes. Runs until the caller (Home) goes away.
 */
suspend fun TunerViewModel.followTvNow() {
    if (!isPhone || activeProfile.kids) return
    if (link.linked && link.tvs.isEmpty()) link.search()
    val known = HashMap<String, Pair<com.titanejstudios.tuner.integrations.Tmdb.Info?, Double?>>()
    while (true) {
        val now = ArrayList<TvNow>()
        for (tv in link.tvs.take(3)) {
            val s = runCatching { link.remoteState(tv) }.getOrNull() ?: continue
            val what = s.optString("what").takeIf { it.isNotBlank() }
            val detail = s.optString("detail")
            // Nothing playing on that TV.
            if (what == null && (detail.startsWith("Nothing playing") || s.optString("title") == "Flicker")) continue
            val series = s.optBoolean("series", true)
            val key = (what ?: "") + "|" + series
            val found = if (what == null) null to null else known[key] ?: run {
                val info = aboutTv(what, series)
                val omdb = BuildConfig.OMDB_KEY.takeIf { it.isNotBlank() }
                val imdb = if (omdb != null && info?.imdbId != null) withContext(Dispatchers.IO) { runCatching { Omdb.imdbRating(omdb, info.imdbId) }.getOrNull() }?.takeIf { it > 0.0 } else null
                (info to imdb).also { known[key] = it }
            }
            now += TvNow(
                tv.id, tv.name, s.optString("title"), detail, s.optString("logo").takeIf { it.isNotBlank() },
                what, series, s.optString("desc").takeIf { it.isNotBlank() }, found.first, found.second,
            )
        }
        tvNowList = now
        delay(10_000)
    }
}
