package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.SyncCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/**
 * Settings the PC shares with Flicker on your TVs and phone (their "prefs" section: the newest
 * change to each one wins): reminders, subtitle size, merging channel versions, Hide adult and your
 * OpenSubtitles key (sent encrypted with your Google account).
 *
 * The PC notices its own changes when it syncs: a setting that's different from how it was last
 * time has changed here.
 */
object PcPrefs {
    private class P(val name: String, val get: (Config) -> Any?, val set: (Config, Any?) -> Unit, val secret: Boolean = false)

    private val shared = listOf(
        // The TV keeps it as 1.0 = normal; the PC as a percentage.
        P("subtitle_scale", { it.subtitleScale / 100.0 }, { c, v -> (v as? Number)?.let { c.subtitleScale = (it.toDouble() * 100).roundToInt().coerceIn(50, 300) } }),
        P("subtitle_box", { it.subBox }, { c, v -> (v as? Boolean)?.let { c.subBox = it } }),
        P("subtitle_light", { it.subLight }, { c, v -> (v as? Boolean)?.let { c.subLight = it } }),
        P("subtitle_yellow", { it.subYellow }, { c, v -> (v as? Boolean)?.let { c.subYellow = it } }),
        P("subtitle_bold", { it.subBold }, { c, v -> (v as? Boolean)?.let { c.subBold = it } }),
        P("subtitle_raised", { it.subRaised }, { c, v -> (v as? Boolean)?.let { c.subRaised = it } }),
        P("subtitle_tidy", { it.subTidy }, { c, v -> (v as? Boolean)?.let { c.subTidy = it } }),
        // The TV keeps them one per line.
        P("subs_shows", { it.subShows.sorted().joinToString("\n") }, { c, v -> (v as? String)?.let { s -> c.subShows = s.split('\n').filter { it.isNotBlank() }.toSet() } }),
        P("merge_versions", { it.mergeVersions }, { c, v -> (v as? Boolean)?.let { c.mergeVersions = it } }),
        P("hide_adult", { it.hideAdult }, { c, v -> (v as? Boolean)?.let { c.hideAdult = it } }),
        P("spoiler_shield", { it.spoilerShield }, { c, v -> (v as? Boolean)?.let { c.spoilerShield = it } }),
        // The TV keeps the list as a JSON array in a string.
        P("watch_for", { JSONArray(it.watchFor).toString() }, { c, v ->
            (v as? String)?.let { s -> runCatching { JSONArray(s) }.getOrNull()?.let { a -> c.watchFor = (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } }
        }),
        P("opensubtitles_key", { it.openSubtitlesKey }, { c, v -> c.openSubtitlesKey = (v as? String)?.ifBlank { null } }, secret = true),
        P("reminders", { remindersJson(it.reminders) }, { c, v -> (v as? String)?.let { c.reminders = remindersFrom(it) } }),
    )

    /** In the TV's form (an end time too: the PC doesn't keep one, so an hour after it starts). */
    fun remindersJson(list: List<Reminder>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("c", it.channelId).put("n", it.channelName).put("t", it.title).put("s", it.start).put("e", it.start + 3_600_000L)) }
    }.toString()

    fun remindersFrom(json: String): List<Reminder> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it) }.map { Reminder(it.optString("c"), it.optString("n"), it.optString("t"), it.optLong("s")) }
    }.getOrDefault(emptyList())

    private fun seen(v: Any?): String = v?.toString() ?: ""

    /** Before syncing: anything changed here since last time is stamped now (first time: "long ago"). */
    fun noteLocalChanges(config: Config) {
        val now = System.currentTimeMillis()
        for (p in shared) {
            val cur = seen(p.get(config))
            val was = config.prefSeen(p.name)
            if (was == null) {
                config.setPrefSeen(p.name, cur)
                if (config.prefStamp(p.name) == 0L) config.setPrefStamp(p.name, 1L)
            } else if (was != cur) {
                config.setPrefSeen(p.name, cur)
                config.setPrefStamp(p.name, now)
            }
        }
    }

    /** Ours, for the TVs (the TV's "prefs" section). */
    fun json(config: Config): JSONObject {
        val out = JSONObject()
        for (p in shared) {
            val at = config.prefStamp(p.name)
            if (at <= 0L) continue
            var v: Any? = p.get(config)
            if (p.secret && v is String) v = "enc:" + SyncCrypto.encrypt(v, config.googleEmail ?: "")
            out.put(p.name, JSONObject().put("at", at).put("v", v ?: JSONObject.NULL))
        }
        return out
    }

    /** Another device's: each newer than ours is taken. True if any changed. */
    fun apply(config: Config, o: JSONObject): Boolean {
        var any = false
        for (p in shared) {
            val e = o.optJSONObject(p.name) ?: continue
            val at = e.optLong("at")
            if (at <= config.prefStamp(p.name)) continue
            var v: Any? = e.opt("v")
            if (v == JSONObject.NULL) v = null
            if (p.secret && v is String) {
                if (!v.startsWith("enc:")) continue
                val enc = v.removePrefix("enc:")
                v = SyncCrypto.decrypt(enc, config.googleEmail) ?: SyncCrypto.decrypt(enc, "") ?: continue
            }
            val before = seen(p.get(config))
            p.set(config, v)
            val after = seen(p.get(config))
            config.setPrefStamp(p.name, at)
            config.setPrefSeen(p.name, after)
            if (after != before) any = true
        }
        return any
    }
}

/**
 * IMDb ratings your TVs have looked up (their "ratings" section), kept in ~/.tuner/ratings.json:
 * the PC shows and sorts by them where it has one, and TMDB's score otherwise.
 */
object PcRatings {
    private val file = File(File(System.getProperty("user.home"), ".tuner"), "ratings.json")
    @Volatile private var map: Map<String, Double>? = null
    @Volatile private var raw: JSONObject? = null

    private fun load(): JSONObject = raw ?: runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()).also { raw = it }

    /** "f:<name>" / "s:<name>" → IMDb rating (0: none). */
    fun imdb(name: String, isSeries: Boolean): Double? {
        val m = map ?: synchronized(this) {
            val o = load()
            val out = HashMap<String, Double>()
            for (k in o.keys()) {
                val a = o.optJSONArray(k) ?: continue
                if (a.optString(1) == "IMDb" && a.optDouble(0, 0.0) > 0.0) out[k] = a.optDouble(0)
            }
            out.also { map = it }
        }
        return m[(if (isSeries) "s:" else "f:") + name.trim()]
    }

    /** Merges another device's ratings in (the newest look-up of each wins). True if any were new. */
    fun merge(theirsJson: String): Boolean {
        val theirs = runCatching { JSONObject(theirsJson) }.getOrNull() ?: return false
        if (theirs.length() == 0) return false
        synchronized(this) {
            val mine = load()
            var any = false
            for (k in theirs.keys()) {
                val t = theirs.optJSONArray(k) ?: continue
                val m = mine.optJSONArray(k)
                if (m == null || t.optLong(2) > m.optLong(2)) {
                    mine.put(k, t)
                    any = true
                }
            }
            if (any) {
                runCatching { file.parentFile.mkdirs(); file.writeText(mine.toString()) }
                map = null
            }
            return any
        }
    }
}
