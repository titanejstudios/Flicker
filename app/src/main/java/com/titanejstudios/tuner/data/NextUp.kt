package com.titanejstudios.tuner.data

/** What plays after an episode that was started by itself (Carry on watching, a bookmark, a download). Shared with the Windows app. */
object NextUp {
    /**
     * The episodes of [all] after the one called [id] (or, if it isn't listed under that name, the one at
     * [place]), in order and once each. Specials only follow specials.
     */
    fun <T> after(all: List<T>, id: String, place: Int?, idOf: (T) -> String, keyOf: (T) -> Int?): List<T> {
        val here = all.firstOrNull { idOf(it) == id }?.let(keyOf) ?: place ?: return emptyList()
        val special = ShowCopies.seasonOf(here) == 0
        return all.mapNotNull { e -> keyOf(e)?.let { it to e } }
            .filter { (k, _) -> k > here && (ShowCopies.seasonOf(k) == 0) == special }
            .sortedBy { it.first }.distinctBy { it.first }.map { it.second }
    }

    /** Only those straight after [place] with none missing (offline, a gap would skip an episode). */
    fun <T> unbroken(after: List<T>, place: Int, keyOf: (T) -> Int?): List<T> =
        after.withIndex().takeWhile { (i, e) -> keyOf(e) == place + 1 + i }.map { it.value }

    /** Your provider's series from its id alone ("<source>/s<series>"), when the lists haven't loaded. */
    fun seriesFrom(id: String, name: String): SeriesItem? {
        val source = id.substringBeforeLast("/s", "").ifEmpty { return null }
        val series = id.substringAfterLast("/s").ifEmpty { return null }
        return SeriesItem(id, source, series, name, null, "", null, null)
    }

    /** Shown already ([aired] "2026-11-03"; not said counts as shown). */
    fun isOut(aired: String?, today: String): Boolean = aired == null || aired <= today

    /** "2026-12-26" (not java.time: Fire OS 6 doesn't have it). */
    fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.UK).format(java.util.Date())
}
