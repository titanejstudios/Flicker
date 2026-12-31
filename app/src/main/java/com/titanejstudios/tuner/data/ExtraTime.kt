package com.titanejstudios.tuner.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Extra minutes a grown-up's phone gives a child on the TVs. They go straight over the Wi-Fi; for a
 * TV that can't be reached they wait in the phone's part of the Google account sync file, until the
 * TV next syncs. Each one has an id, so a TV that hears about it both ways only adds it once.
 */
object ExtraTime {
    /** What's sent to a TV. [at]: when it was given; [day]: the day it's for. */
    fun gift(id: String, kid: String, minutes: Int, chore: String?, day: String, at: Long): JSONObject =
        JSONObject().put("kind", "bonus").put("gift", id).put("profile", kid).put("minutes", minutes).put("day", day).put("at", at)
            .apply { if (chore != null) put("chore", chore) }

    /** Waiting gifts with [gift] added, not for the TVs that [got] it already; other days' are dropped. */
    fun waiting(list: String?, gift: JSONObject, got: Collection<String>): String {
        val out = JSONArray()
        all(list).filter { it.optString("day") == gift.optString("day") && it.optString("gift") != gift.optString("gift") }.forEach { out.put(it) }
        out.put(JSONObject(gift.toString()).put("got", JSONArray(got.toList())))
        return out.toString()
    }

    /** Without the gift [id] (it couldn't be sent after all). */
    fun without(list: String?, id: String): String = JSONArray(all(list).filter { it.optString("gift") != id }).toString()

    /** Today's gifts in another device's list that are for this TV ([me]) and haven't been [taken]. */
    fun due(list: JSONArray?, day: String, me: String, taken: Set<String>): List<JSONObject> = all(list?.toString()).filter { g ->
        val got = g.optJSONArray("got")
        g.optString("day") == day && g.optString("gift").isNotBlank() && g.optString("gift") !in taken &&
            (0 until (got?.length() ?: 0)).none { got!!.optString(it) == me }
    }

    fun all(list: String?): List<JSONObject> {
        val a = runCatching { JSONArray(list ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    /**
     * What to tell the grown-up. [reached]: TVs that took it. [viaGoogle]: it's waiting there for a TV.
     * [refused]: something answered but isn't linked to this phone. [linked]: this phone is linked at all.
     */
    fun said(name: String, minutes: Int, reached: Int, viaGoogle: Boolean, refused: Boolean, linked: Boolean): String = when {
        reached > 0 -> "+$minutes minutes for $name today ✓"
        viaGoogle -> "No TV answered on the Wi-Fi, so +$minutes minutes for $name went through your Google account – a TV picks it up when it next syncs"
        !linked -> "Link your TV first: Settings › Linked devices"
        refused -> "A device answered but isn't linked to this phone any more – link your TV again in Settings › Linked devices"
        else -> "No TV answered – is Flicker open on it, and on the same Wi-Fi?"
    }
}
