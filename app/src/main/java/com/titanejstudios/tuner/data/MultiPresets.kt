package com.titanejstudios.tuner.data

import org.json.JSONArray
import org.json.JSONObject

/** Saved multi-view sets ("Saturday football": three sports channels), stored as JSON. */
object MultiPresets {
    class Preset(val name: String, val channelIds: List<String>)

    fun fromJson(json: String?): List<Preset> = runCatching {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val ids = o.optJSONArray("ids")?.let { ids -> (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotEmpty() } }.orEmpty()
            val name = o.optString("name").trim()
            if (name.isEmpty() || ids.isEmpty()) null else Preset(name, ids.take(4))
        }
    }.getOrDefault(emptyList())

    fun toJson(list: List<Preset>): String =
        JSONArray(list.map { p -> JSONObject().put("name", p.name).put("ids", JSONArray(p.channelIds)) }).toString()

    /** Adds [p], replacing one with the same name (any case); newest first, at most 12. */
    fun save(list: List<Preset>, p: Preset): List<Preset> =
        (listOf(p) + list.filterNot { it.name.equals(p.name, ignoreCase = true) }).take(12)

    /** How many pictures to open: 2 for two channels or fewer, else 4. */
    fun tiles(p: Preset): Int = if (p.channelIds.size <= 2) 2 else 4
}
