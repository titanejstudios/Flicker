package com.titanejstudios.tuner.data

import org.json.JSONObject

/**
 * Dodge the adverts: how long each channel's breaks usually last, learned from you – going back
 * early, or adding a minute, tells Flicker the real length. Starts at 3 minutes (a typical UK break).
 */
object AdBreaks {
    const val DEFAULT_SECONDS = 180
    private const val MIN = 60
    private const val MAX = 420

    fun lengthFor(json: String, channelId: String): Int =
        runCatching { JSONObject(json).optInt(channelId, DEFAULT_SECONDS) }.getOrDefault(DEFAULT_SECONDS).coerceIn(MIN, MAX)

    /** Blends a break you've just seen ([seconds]) into what's known for the channel. */
    fun learn(json: String, channelId: String, seconds: Int): String {
        val o = runCatching { JSONObject(json) }.getOrDefault(JSONObject())
        val seen = seconds.coerceIn(MIN, MAX)
        val old = if (o.has(channelId)) o.optInt(channelId, DEFAULT_SECONDS) else null
        val next = if (old == null) (DEFAULT_SECONDS + seen) / 2 else (old * 0.6 + seen * 0.4).toInt()
        o.put(channelId, next.coerceIn(MIN, MAX))
        // Keep the 100 most recent channels.
        if (o.length() > 100) o.keys().asSequence().toList().take(o.length() - 100).forEach { o.remove(it) }
        return o.toString()
    }

    /** "2:40". */
    fun text(seconds: Int): String = "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')
}
