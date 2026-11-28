package com.titanejstudios.tuner.data

import org.json.JSONObject

/**
 * A profile's own place in Plex films and episodes, kept in Flicker rather than sent to Plex.
 * With one Plex account for the whole house, only the profile that owns it tells Plex what it
 * watched; everyone else's progress and watched ticks live here (and sync between your devices).
 */
object PlexPrivate {
    class Mark(
        val ratingKey: String,
        val positionMs: Long,
        val durationMs: Long,
        val at: Long,
        val watched: Boolean,
        val title: String,
        val subtitle: String?,
        val image: String?,
        /** The Plex server's machine id. */
        val server: String,
    )

    /** How many items each profile keeps (newest first). */
    private const val KEEP = 400

    fun parse(json: String?): Map<String, Mark> = runCatching {
        val o = JSONObject(json ?: "{}")
        o.keys().asSequence().mapNotNull { k ->
            val m = o.optJSONObject(k) ?: return@mapNotNull null
            k to Mark(
                k, m.optLong("p"), m.optLong("d"), m.optLong("at"), m.optBoolean("w"),
                m.optString("t"), m.optString("s").takeIf { it.isNotBlank() && it != "null" },
                m.optString("img").takeIf { it.isNotBlank() && it != "null" }, m.optString("srv"),
            )
        }.toMap()
    }.getOrDefault(emptyMap())

    fun toJson(map: Map<String, Mark>): JSONObject {
        val o = JSONObject()
        for ((key, m) in map.entries.sortedByDescending { it.value.at }.take(KEEP)) {
            o.put(
                key,
                JSONObject().put("p", m.positionMs).put("d", m.durationMs).put("at", m.at).put("w", m.watched)
                    .put("t", m.title).put("s", m.subtitle).put("img", m.image).put("srv", m.server),
            )
        }
        return o
    }

    /** Both lists together, item by item: the newer one wins. */
    fun merge(mine: Map<String, Mark>, theirs: Map<String, Mark>): Map<String, Mark> {
        val out = HashMap(mine)
        for ((k, t) in theirs) {
            val m = out[k]
            if (m == null || t.at > m.at) out[k] = t
        }
        return out
    }

    /**
     * Where you got to at [positionMs] of [durationMs]: near the end counts as watched (and starts
     * from the beginning next time). Null for a quick look (under 30 seconds) that isn't worth keeping.
     */
    fun mark(ratingKey: String, positionMs: Long, durationMs: Long, title: String, subtitle: String?, image: String?, server: String, now: Long = System.currentTimeMillis()): Mark? {
        if (durationMs <= 0) return null
        val done = positionMs > durationMs * 95 / 100
        if (!done && positionMs < 30_000) return null
        return Mark(ratingKey, if (done) 0L else positionMs, durationMs, now, done, title, subtitle, image, server)
    }
}
