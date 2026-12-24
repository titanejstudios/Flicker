package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.RatingQueue
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// Films & TV on the TV: the big panel at the top that shows the poster you're on.

/** TMDB's details for the poster you've stopped on (null without a TMDB key, or if it's not found). */
internal suspend fun TunerViewModel.heroInfo(title: String, isSeries: Boolean): Tmdb.Info? {
    val key = tmdbKey ?: return null
    return withContext(Dispatchers.IO) { runCatching { Tmdb.lookup(key, title, isSeries) }.getOrNull() }
}

/** "IMDb 8.2" when it's been looked up for the rows already (no extra lookups), else TMDB's. */
internal fun TunerViewModel.heroRatingText(title: String, isSeries: Boolean, info: Tmdb.Info): String? {
    val r = vodRatings[RatingQueue.key(title, isSeries)]
    if (r != null && r.value > 0.0 && r.source == "IMDb") return String.format(Locale.UK, "IMDb %.1f", r.value)
    return Tmdb.ratingText(info.rating)
}
