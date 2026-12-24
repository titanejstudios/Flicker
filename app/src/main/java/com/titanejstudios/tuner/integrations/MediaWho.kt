package com.titanejstudios.tuner.integrations

import org.json.JSONObject

/**
 * Whose Silo, Jellyfin or Emby it is. A device signs in to a server once, but each of Flicker's
 * profiles watches there as its own person: its own Silo profile, or its own Jellyfin or Emby user.
 * A profile that hasn't picked one plays everything, sees nobody else's Carry on watching, tells the
 * server nothing ([MediaServer.Server.own] is false), and keeps its place here instead (see [mark]).
 * Shared with the Windows app.
 */
object MediaWho {
    /** Who a profile is on a server ([token]: a Jellyfin or Emby user's own, or the Silo profile – see SiloApi.Auth). */
    data class Who(val userId: String, val userName: String, val token: String)

    fun of(s: MediaServer.Server) = Who(s.userId, s.userName, s.token)

    fun key(profile: String, serverId: String): String = "$profile\t$serverId"

    fun parse(json: String?): Map<String, Who> = runCatching {
        val o = JSONObject(json ?: "{}")
        o.keys().asSequence().mapNotNull { k ->
            o.optJSONObject(k)?.let { k to Who(it.optString("u"), it.optString("n"), it.getString("t")) }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun toJson(map: Map<String, Who>): String = JSONObject().also { o ->
        map.forEach { (k, w) -> o.put(k, JSONObject().put("u", w.userId).put("n", w.userName).put("t", w.token)) }
    }.toString()

    /** The device's sign-in [s] as [who] (null: nobody's – nothing's shown as theirs, or told to the server). */
    fun asProfile(s: MediaServer.Server, who: Who?): MediaServer.Server = when {
        who == null -> s.copy(own = false)
        // (One Silo account: its newest key, with this profile.)
        s.kind == SiloApi.KIND -> s.copy(userName = who.userName, token = SiloApi.Auth.withKeysOf(who.token, s.token), own = true)
        else -> s.copy(userId = who.userId, userName = who.userName, token = who.token, own = true)
    }

    /** "Mark" out of "account · Mark" (Silo), or the user's name. */
    fun personOf(userName: String): String = userName.substringAfterLast(" · ").trim()

    /**
     * Whose the sign-in from before this was: the grown-up profile of the same name, or the only one.
     * Null when it can't be told (nobody's then, until somebody picks it).
     */
    fun ownerOf(s: MediaServer.Server, grownUps: List<Pair<String, String>>): String? =
        (grownUps.firstOrNull { it.second.trim().equals(personOf(s.userName), ignoreCase = true) } ?: grownUps.singleOrNull())?.first

    // ---------------- A profile's own place, kept in Flicker ----------------

    private const val KEEP = 300

    private fun placeKey(i: MediaServer.Item) = i.serverId + "|" + i.id

    fun placesFrom(json: String?): Map<String, MediaServer.Item> = runCatching {
        val o = JSONObject(json ?: "{}")
        fun JSONObject.text(k: String) = optString(k).takeIf { it.isNotBlank() && it != "null" }
        o.keys().asSequence().mapNotNull { k ->
            val m = o.optJSONObject(k) ?: return@mapNotNull null
            k to MediaServer.Item(
                id = m.getString("id"), serverId = m.getString("srv"), type = m.getString("ty"), name = m.optString("n"),
                seriesName = m.text("sn"), seriesId = m.text("si"),
                season = m.optInt("s", -1).takeIf { it >= 0 }, episode = m.optInt("e", -1).takeIf { it >= 0 }, year = m.optInt("y").takeIf { it > 0 },
                overview = null, image = m.text("img"), backdrop = null,
                positionMs = m.optLong("p"), durationMs = m.optLong("d"), played = m.optBoolean("w"), lastPlayedMs = m.optLong("at"), rating = null,
            )
        }.toMap()
    }.getOrDefault(emptyMap())

    fun placesToJson(places: Map<String, MediaServer.Item>): String = JSONObject().also { o ->
        places.values.sortedByDescending { it.lastPlayedMs }.take(KEEP).forEach { i ->
            o.put(
                placeKey(i),
                JSONObject().put("id", i.id).put("srv", i.serverId).put("ty", i.type).put("n", i.name).put("sn", i.seriesName).put("si", i.seriesId)
                    .put("s", i.season).put("e", i.episode).put("y", i.year).put("img", i.image)
                    .put("p", i.positionMs).put("d", i.durationMs).put("w", i.played).put("at", i.lastPlayedMs),
            )
        }
    }.toString()

    /** [places] with [item] at [positionMs]: near the end is watched; a look of under 30 seconds isn't kept. */
    fun mark(places: Map<String, MediaServer.Item>, item: MediaServer.Item, positionMs: Long, durationMs: Long, now: Long): Map<String, MediaServer.Item> {
        val length = item.durationMs.takeIf { it > 0 } ?: durationMs
        if (length <= 0) return places
        val done = positionMs > length * 95 / 100
        if (!done && positionMs < 30_000) return places
        return places + (placeKey(item) to item.copy(positionMs = if (done) 0L else positionMs, durationMs = length, played = done, lastPlayedMs = now))
    }

    /** Marked by hand as watched, or not. */
    fun watched(places: Map<String, MediaServer.Item>, item: MediaServer.Item, watched: Boolean, now: Long): Map<String, MediaServer.Item> =
        if (watched) places + (placeKey(item) to item.copy(positionMs = 0L, played = true, lastPlayedMs = now)) else places - placeKey(item)

    /** [item] with this profile's own place on it. */
    fun mine(places: Map<String, MediaServer.Item>, item: MediaServer.Item): MediaServer.Item {
        val p = places[placeKey(item)] ?: return item
        return item.copy(positionMs = p.positionMs, durationMs = item.durationMs.takeIf { it > 0 } ?: p.durationMs, played = p.played, lastPlayedMs = p.lastPlayedMs)
    }

    /** What it's part-way through on [serverId], newest first. */
    fun going(places: Map<String, MediaServer.Item>, serverId: String): List<MediaServer.Item> =
        places.values.filter { it.serverId == serverId && !it.played && it.positionMs > 0 }.sortedByDescending { it.lastPlayedMs }.take(20)
}
