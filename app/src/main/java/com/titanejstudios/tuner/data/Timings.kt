package com.titanejstudios.tuner.data

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * How long things take on this TV: opening Flicker (to the first picture, and until the channels
 * are ready), changing channel (to the first frame of video) and opening the TV guide. The last 20
 * of each are kept, so Settings › Updates, help & backup can show the typical time, and anything
 * very slow goes in the problem log.
 */
object Timings {
    const val START = "start"
    const val READY = "ready"
    const val ZAP = "zap"
    const val GUIDE = "guide"

    private val LABELS = linkedMapOf(START to "Opening", READY to "Channels ready", ZAP to "Changing channel", GUIDE to "Opening the guide")
    /** Slower than this goes in the problem log. */
    private val SLOW = mapOf(START to 4_000L, READY to 15_000L, ZAP to 5_000L, GUIDE to 2_500L)
    private const val KEEP = 20

    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val recent = HashMap<String, MutableList<Long>>()
    private val started = HashMap<String, Long>()

    /** When Flicker's process started (set first thing in the app). */
    @Volatile var appStartedAt: Long = 0L

    fun init(context: Context) {
        prefs = context.getSharedPreferences("timings", Context.MODE_PRIVATE)
        runCatching {
            val o = JSONObject(prefs?.getString("recent", "{}") ?: "{}")
            synchronized(recent) {
                for (k in o.keys()) {
                    val a = o.getJSONArray(k)
                    recent[k] = (0 until a.length()).map { a.getLong(it) }.toMutableList()
                }
            }
        }
    }

    /** Something has started (a channel change, the guide opening). */
    fun begin(kind: String) {
        synchronized(started) { started[kind] = SystemClock.elapsedRealtime() }
    }

    /** …and finished: records how long since [begin] (nothing if it wasn't started). */
    fun end(kind: String) {
        val t0 = synchronized(started) { started.remove(kind) } ?: return
        record(kind, SystemClock.elapsedRealtime() - t0)
    }

    /** Time since Flicker started, for [START] and [READY] (once each per run). */
    fun sinceStart(kind: String) {
        if (appStartedAt == 0L) return
        synchronized(started) {
            if (started.containsKey("done_$kind")) return
            started["done_$kind"] = 1L
        }
        record(kind, SystemClock.elapsedRealtime() - appStartedAt)
    }

    fun record(kind: String, ms: Long) {
        if (ms < 0 || ms > 10 * 60_000L) return
        synchronized(recent) {
            val l = recent.getOrPut(kind) { ArrayList() }
            l += ms
            while (l.size > KEEP) l.removeAt(0)
        }
        if (ms > (SLOW[kind] ?: Long.MAX_VALUE)) AppLog.info("Slow: ${LABELS[kind] ?: kind} took ${seconds(ms)}")
        save()
    }

    private fun save() {
        val o = JSONObject()
        synchronized(recent) { for ((k, l) in recent) o.put(k, JSONArray(l)) }
        prefs?.edit()?.putString("recent", o.toString())?.apply()
    }

    /** The middle value of the last few (one slow channel doesn't skew it). */
    fun typical(kind: String): Long? = synchronized(recent) { recent[kind]?.takeIf { it.isNotEmpty() }?.let { median(it) } }

    fun median(values: List<Long>): Long {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun seconds(ms: Long): String = String.format(java.util.Locale.UK, "%.1f s", ms / 1000.0)

    /** "Opening 2.1 s · Changing channel 1.4 s · Opening the guide 0.6 s" (typical times). */
    fun summary(): String = LABELS.mapNotNull { (k, label) -> typical(k)?.let { "$label ${seconds(it)}" } }.joinToString(" · ")
        .ifEmpty { "Nothing measured yet" }
}
