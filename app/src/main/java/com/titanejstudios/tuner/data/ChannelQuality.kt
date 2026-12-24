package com.titanejstudios.tuner.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Is a "4K" channel really 4K? What each channel actually sent – picture size and how much data
 * a second – learned while you watch it (or from "Check all 4K channels"), kept per channel name
 * and shared with your other devices.
 */
object ChannelQuality {
    /** A measurement: picture [w]×[h], [mbps] (0 = not known), [at] when. */
    class Q(val w: Int, val h: Int, val mbps: Double, val at: Long)

    enum class Verdict { REAL, LOW_QUALITY, NOT_4K, UNKNOWN }

    /** Below this, a 4K-sized picture is almost certainly stretched up from HD. */
    const val REAL_4K_MBPS = 10.0

    fun verdict(q: Q?): Verdict = when {
        q == null || q.h <= 0 -> Verdict.UNKNOWN
        q.h >= 2000 || q.w >= 3500 -> if (q.mbps > 0.0 && q.mbps < REAL_4K_MBPS) Verdict.LOW_QUALITY else Verdict.REAL
        else -> Verdict.NOT_4K
    }

    /** Tried, but there's no answer: the channel wasn't sending anything, or the check didn't work. */
    enum class Miss { OFF_AIR, FAILED }

    /** "✓ Real 4K", "4K size, low quality", "✗ Really 1080p", "? Not checked" – or why a check got nowhere. */
    fun label(q: Q?, miss: Miss? = null): String = when (verdict(q)) {
        Verdict.REAL -> "✓ Real 4K"
        Verdict.LOW_QUALITY -> "4K size, low quality"
        Verdict.NOT_4K -> "✗ Really ${q!!.h}p"
        Verdict.UNKNOWN -> when (miss) {
            Miss.OFF_AIR -> "Off air"
            Miss.FAILED -> "Couldn't check"
            null -> "? Not checked"
        }
    }

    /** "3840×2160 · 24.1 Mbps" for the detail line. */
    fun detail(q: Q): String =
        "${q.w}×${q.h}" + (if (q.mbps > 0.0) " · " + String.format(java.util.Locale.UK, "%.1f Mbps", q.mbps) else "")

    /**
     * The player's picture badge: what's really playing ([w]×[h], 0 while it starts), else what a
     * check found ([checked]), else what the name says. Second: it's not what the name claims (amber).
     */
    fun pictureBadge(name: String, group: String, w: Int, h: Int, checked: Q?): Pair<String, Boolean>? {
        val size = when {
            w > 0 && h > 0 -> w to h
            verdict(checked) != Verdict.UNKNOWN -> checked!!.w to checked.h
            else -> null
        }
        val claims = claims4k(name, group)
        if (size == null) return when {
            claims -> "4K" to false
            hasWord(name, hdWords) -> "HD" to false
            else -> null
        }
        val (sw, sh) = size
        val label = when {
            sh >= 2000 || sw >= 3500 -> "4K"
            sh >= 1000 || sw >= 1900 -> "1080p"
            sh >= 700 || sw >= 1200 -> "720p"
            else -> "SD"
        }
        return if (claims && label != "4K") "$label · not 4K" to true else label to false
    }

    private val hdWords = setOf("hd", "fhd", "1080p", "1080", "720p", "720")
    private val fourKWords = setOf("4k", "uhd", "2160p", "2160")

    /** The name or category says 4K ("Sky Sports 4K", "UK | UHD", "… 2160p"). Read by hand, no regex. */
    fun claims4k(name: String, group: String): Boolean = hasWord(name) || hasWord(group)

    private fun hasWord(text: String, words: Set<String> = fourKWords): Boolean {
        val lower = text.lowercase()
        if (words === fourKWords && "ultra hd" in lower) return true
        var i = 0
        while (i < lower.length) {
            while (i < lower.length && !lower[i].isLetterOrDigit()) i++
            val start = i
            while (i < lower.length && lower[i].isLetterOrDigit()) i++
            if (i > start && lower.substring(start, i) in words) return true
        }
        return false
    }

    /** A search for 4K channels ("4k", "4K channels", "uhd", "ultra hd"). */
    fun isFourKQuery(q: String): Boolean {
        val t = q.trim().lowercase().removeSuffix(" channels").removeSuffix(" channel").trim()
        return t == "4k" || t == "4 k" || t == "uhd" || t == "ultra hd" || t == "2160p"
    }

    /** Channels are kept by name (the same channel has different ids on different devices' lists). */
    fun key(channelName: String): String = buildString {
        for (c in channelName.lowercase()) if (c.isLetterOrDigit()) append(c)
    }

    fun encode(map: Map<String, Q>): String {
        val o = JSONObject()
        for ((k, q) in map) o.put(k, JSONArray().put(q.w).put(q.h).put(q.mbps).put(q.at))
        return o.toString()
    }

    fun decode(json: String?): Map<String, Q> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(json)
            o.keys().asSequence().mapNotNull { k ->
                val a = o.optJSONArray(k) ?: return@mapNotNull null
                k to Q(a.optInt(0), a.optInt(1), a.optDouble(2, 0.0), a.optLong(3))
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** Two devices' measurements: the newer for each channel. */
    fun merge(mine: Map<String, Q>, theirs: Map<String, Q>): Map<String, Q> {
        val out = HashMap(mine)
        for ((k, q) in theirs) if ((out[k]?.at ?: 0L) < q.at) out[k] = q
        return out
    }
}
