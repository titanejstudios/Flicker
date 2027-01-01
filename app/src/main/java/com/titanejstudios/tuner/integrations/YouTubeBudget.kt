package com.titanejstudios.tuner.integrations

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * YouTube's free daily allowance, and searches kept so they aren't paid for twice.
 *
 * The Google project gets 10,000 "units" a day, shared by every TV, phone and PC using it. A search
 * costs 100, a like or subscribe 50, nearly everything else 1. The day starts again at midnight in
 * California (8am in the UK). Google doesn't say how much is left, so this device counts what it
 * spends itself, and remembers when YouTube said the day's allowance was used up (that's for everyone).
 *
 * No Android in here: the PC app shares it.
 */
object YouTubeBudget {
    const val DAILY = 10_000
    const val SEARCH = 100
    const val CHANGE = 50
    /** How long a search's results are reused. */
    const val KEEP_MS = 6 * 3_600_000L
    /** Explore's category rows: for most of a day (what's new this week barely changes in that time). */
    const val EXPLORE_KEEP_MS = 20 * 3_600_000L
    private const val CACHE_SIZE = 60
    /** How many searches are kept for after Flicker restarts. */
    private const val SAVED_SEARCHES = 25

    private val pacific: TimeZone = TimeZone.getTimeZone("America/Los_Angeles")

    /** What one request costs: [method] POST/DELETE are likes and subscriptions. */
    fun cost(url: String, method: String = "GET"): Int = when {
        method != "GET" -> CHANGE
        "/youtube/v3/search?" in url -> SEARCH
        else -> 1
    }

    /** YouTube's day for [t]: the date in California. */
    fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = pacific }.format(Date(t))

    /** When the allowance next starts again after [t]: the next midnight in California. */
    fun nextReset(t: Long): Long = Calendar.getInstance(pacific, Locale.US).apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

    // ---------------- What this device has spent today ----------------

    private val lock = Any()
    private var usedDay = ""
    private var used = 0
    private var outUntil = 0L
    private var saveState: ((String) -> Unit)? = null

    /** Picks up where the last run left off ([saved] from [state]); [save] keeps it after each change. */
    fun attach(saved: String?, save: (String) -> Unit) = synchronized(lock) {
        runCatching {
            val o = JSONObject(saved ?: "{}")
            usedDay = o.optString("day")
            used = o.optInt("used")
            outUntil = o.optLong("out")
        }
        saveState = save
    }

    private fun state(): String = JSONObject().put("day", usedDay).put("used", used).put("out", outUntil).toString()

    /** [units] spent just now. */
    fun spent(units: Int, now: Long = System.currentTimeMillis()) {
        val s = synchronized(lock) {
            val d = day(now)
            if (d != usedDay) {
                usedDay = d
                used = 0
            }
            used += units
            state()
        }
        saveState?.invoke(s)
    }

    /** Units this device has used since the day started (the allowance is shared, so others may have used more). */
    fun usedToday(now: Long = System.currentTimeMillis()): Int = synchronized(lock) { if (usedDay == day(now)) used else 0 }

    /** YouTube said the day's allowance is gone: no point asking again until it starts again. */
    fun ranOut(now: Long = System.currentTimeMillis()) {
        val s = synchronized(lock) {
            outUntil = nextReset(now)
            state()
        }
        saveState?.invoke(s)
    }

    fun isOut(now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) { now < outUntil }

    /** Roughly how many searches are left today, going by this device's own use (0 once YouTube's said it's gone). */
    fun searchesLeft(now: Long = System.currentTimeMillis()): Int =
        if (isOut(now)) 0 else ((DAILY - usedToday(now)) / SEARCH).coerceAtLeast(0)

    /** For YouTube's settings: "About 87 searches left today" (or when they come back). */
    fun label(now: Long = System.currentTimeMillis()): String {
        if (isOut(now)) return "YouTube's searches are used up for today – back at " + resetTime(now)
        val left = searchesLeft(now)
        return "About $left search${if (left == 1) "" else "es"} left today (shared by every device) – resets at " + resetTime(now)
    }

    /** "08:00" – when the allowance starts again, in this device's time. */
    fun resetTime(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("HH:mm", Locale.UK).format(Date(nextReset(now)))

    /** The message when YouTube says the allowance is gone (the same words everywhere). */
    const val USED_UP = "YouTube's daily limit is used up – it resets overnight (US time)"

    // ---------------- Searches kept ----------------

    private class Kept(val at: Long, val videos: List<YouTube.Video>)

    private val kept = object : LinkedHashMap<String, Kept>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > CACHE_SIZE
    }
    private var saveSearches: ((String) -> Unit)? = null

    /** What identifies a search: the words (any case) and everything that changes its results. */
    fun key(query: String, strict: Boolean, filter: String, channelId: String?, order: String?, category: String?, max: Int, extra: String = ""): String =
        listOf(query.trim().lowercase(Locale.UK).replace(Regex("\\s+"), " "), if (strict) "s" else "", filter, channelId.orEmpty(), order.orEmpty(), category.orEmpty(), max.toString(), extra)
            .joinToString("|")

    /**
     * A search's results if they're recent enough, or null: "live now" for an hour, Explore's category
     * rows ([key] ending "|gb") for most of a day, anything else for [KEEP_MS].
     */
    fun cached(key: String, now: Long = System.currentTimeMillis()): List<YouTube.Video>? = synchronized(kept) {
        val k = kept[key] ?: return null
        val keep = when {
            "|live|" in key -> 3_600_000L
            key.endsWith("|gb") -> EXPLORE_KEEP_MS
            else -> KEEP_MS
        }
        if (now - k.at > keep) {
            kept.remove(key)
            null
        } else k.videos
    }

    fun remember(key: String, videos: List<YouTube.Video>, now: Long = System.currentTimeMillis()) {
        val s = synchronized(kept) {
            kept[key] = Kept(now, videos)
            if (saveSearches == null) null else searchesJson(now)
        }
        s?.let { saveSearches?.invoke(it) }
    }

    /** The kept searches from last time ([saved], written by [save]). */
    fun attachSearches(saved: String?, save: (String) -> Unit, now: Long = System.currentTimeMillis()) {
        synchronized(kept) {
            runCatching {
                val o = JSONObject(saved ?: "{}")
                for (k in o.keys()) {
                    val e = o.optJSONObject(k) ?: continue
                    val at = e.optLong("at")
                    if (now - at <= EXPLORE_KEEP_MS) kept[k] = Kept(at, YouTube.fromJson(e.optString("v", "[]")))
                }
            }
            saveSearches = save
        }
    }

    private fun searchesJson(now: Long): String {
        val o = JSONObject()
        kept.entries.filter { now - it.value.at <= EXPLORE_KEEP_MS }.takeLast(SAVED_SEARCHES).forEach { (k, v) ->
            o.put(k, JSONObject().put("at", v.at).put("v", YouTube.toJson(v.videos)))
        }
        return o.toString()
    }

    /** For tests. */
    internal fun reset() {
        synchronized(lock) {
            usedDay = ""
            used = 0
            outUntil = 0L
            saveState = null
        }
        synchronized(kept) {
            kept.clear()
            saveSearches = null
        }
    }
}
