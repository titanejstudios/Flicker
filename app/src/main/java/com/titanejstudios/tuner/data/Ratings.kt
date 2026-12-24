package com.titanejstudios.tuner.data

import org.json.JSONArray

/**
 * How long a looked-up rating is good for, and which of two to keep. Saved as
 * [value, source, when looked up, certificate, look up again after] – the last one is missing from
 * ratings saved before it was added.
 */
object RatingRules {
    private const val DAY = 86_400_000L
    private const val NEW_TITLE = 30 * DAY
    private const val OLD_TITLE = 180 * DAY
    /** IMDb couldn't be asked (its daily limit, say): what TMDB says will do until tomorrow. */
    const val TRY_AGAIN = DAY

    /** "IMDb 7.5" ("★ 7.5" if it doesn't say whose it is); null without a score. */
    fun text(score: Double?, from: String?): String? =
        score?.takeIf { it > 0.0 && !it.isNaN() }?.let { (from ?: "★") + " " + String.format(java.util.Locale.UK, "%.1f", it) }

    /** When to look a rating up again: about six months for titles two or more years old, else 30 days. */
    fun until(at: Long, found: Boolean, year: Int?, nowYear: Int): Long =
        at + if (found && year != null && year <= nowYear - 2) OLD_TITLE else NEW_TITLE

    /** The same for a saved rating ([yearOf] is only asked for ratings saved without a date). */
    fun until(saved: JSONArray, nowYear: Int, yearOf: () -> Int?): Long {
        val until = saved.optLong(4)
        if (until > 0L) return until
        val at = saved.optLong(2)
        return until(at, saved.optDouble(0, 0.0) > 0.0, if (at + NEW_TITLE > System.currentTimeMillis()) null else yearOf(), nowYear)
    }

    /** Only there until IMDb can be asked again. */
    private fun stopgap(a: JSONArray): Boolean = a.optLong(4) > 0L && a.optLong(4) - a.optLong(2) <= TRY_AGAIN

    /** Is [theirs] the one to keep? The newest look-up, but a stopgap never replaces a proper IMDb rating. */
    fun better(mine: JSONArray?, theirs: JSONArray): Boolean {
        if (mine == null) return true
        if (mine.optString(1) == "IMDb" && stopgap(theirs)) return false
        if (theirs.optString(1) == "IMDb" && stopgap(mine)) return true
        return theirs.optLong(2) > mine.optLong(2)
    }

    /**
     * ⇅ Highest rated: the order of the ratings as they're shown (7.5 before 7.3); of those showing
     * the same, the one more people have rated first. It used to favour well-known titles, which put
     * a 7.1 many had rated before a 7.5 fewer had, so the list looked out of order.
     */
    fun order(score: Double, votes: Int?): Double {
        if (score.isNaN() || score <= 0.0) return 0.0
        val v = (votes ?: 0).coerceAtLeast(0).toDouble()
        return Math.round(score * 10) / 10.0 + 0.05 * v / (v + 1_000.0)
    }
}

/**
 * Titles waiting for their rating. Two lines: what's on screen (newest first), and the category
 * being sorted by ⇅ Highest rated – only ever the one you're in, so a new one takes its place.
 * Titles whose rating is still good aren't asked for again.
 */
class RatingQueue {
    class Ask(val name: String, val isSeries: Boolean) {
        val key = key(name, isSeries)
    }

    companion object {
        fun key(name: String, isSeries: Boolean) = (if (isSeries) "s:" else "f:") + name.trim()
    }

    /** key → when to look it up again. */
    private val until = HashMap<String, Long>()
    private val shown = LinkedHashMap<String, Ask>()
    private val sorting = LinkedHashMap<String, Ask>()
    private var current: String? = null

    /** Still to look up for the category being sorted. */
    val sortLeft: Int @Synchronized get() = sorting.size

    @Synchronized
    fun untilOf(key: String): Long = until[key] ?: 0L

    /** [key]'s rating is good until [time]. */
    @Synchronized
    fun goodUntil(key: String, time: Long) {
        until[key] = time
        if (key == current) current = null
        if (time > 0L) {
            shown.remove(key)
            sorting.remove(key)
        }
    }

    private fun wanted(a: Ask, now: Long) = a.key != current && (until[a.key] ?: 0L) <= now

    /** Ask for these (the last asked for is looked up first, in the order given). */
    @Synchronized
    fun ask(asks: List<Ask>, now: Long) {
        // The end of the line is taken first.
        for (a in asks.asReversed()) if (a.key !in shown && wanted(a, now)) shown[a.key] = a
    }

    /** The category being sorted now: whatever was left of the last one is dropped. */
    @Synchronized
    fun sort(asks: List<Ask>, now: Long) {
        sorting.clear()
        for (a in asks) if (wanted(a, now)) sorting[a.key] = a
    }

    /** The next to look up, or null when there's nothing left. */
    @Synchronized
    fun next(): Ask? {
        val a = shown.values.lastOrNull() ?: sorting.values.firstOrNull()
        if (a != null) {
            shown.remove(a.key)
            sorting.remove(a.key)
        }
        current = a?.key
        return a
    }

    /** Nothing's getting through (offline, say): forget the lot, to be asked for again later. */
    @Synchronized
    fun clear() {
        shown.clear()
        sorting.clear()
        current = null
    }
}
