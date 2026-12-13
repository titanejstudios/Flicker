package com.titanejstudios.tuner.integrations

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * A Home Assistant to-do list used as your watchlist ("Movies"): read it, add to it, tick things off.
 * Uses Home Assistant's own REST API with a long-lived access token (made in your HA profile).
 */
object HomeAssistant {
    class Item(val uid: String, val summary: String, val done: Boolean)

    /** "192.168.1.20:8123" → "http://192.168.1.20:8123"; no trailing slash. */
    fun normalise(address: String): String {
        val a = address.trim().trimEnd('/')
        return if (a.startsWith("http://") || a.startsWith("https://")) a else "http://$a"
    }

    private fun call(base: String, token: String, method: String, path: String, body: JSONObject? = null): String {
        val c = URL(normalise(base) + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            if (code == 401) throw IllegalStateException("Home Assistant said 401 – check the access token")
            if (code !in 200..299) throw IllegalStateException("Home Assistant said $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Your to-do lists: (entity id, name), e.g. ("todo.movies", "Movies"). */
    fun lists(base: String, token: String): List<Pair<String, String>> {
        val a = JSONArray(call(base, token, "GET", "/api/states"))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.optString("entity_id").startsWith("todo.") }
            .map { o -> o.optString("entity_id") to (o.optJSONObject("attributes")?.optString("friendly_name")?.ifBlank { null } ?: o.optString("entity_id")) }
            .sortedBy { it.second.lowercase() }
    }

    /** The list's items still to watch, in the list's order. */
    fun items(base: String, token: String, entity: String): List<Item> {
        val root = JSONObject(
            call(base, token, "POST", "/api/services/todo/get_items?return_response", JSONObject().put("entity_id", entity).put("status", JSONArray().put("needs_action"))),
        )
        return parseItems(root, entity)
    }

    /** Reads get_items' answer (newer Home Assistant wraps it in "service_response"). */
    fun parseItems(root: JSONObject, entity: String): List<Item> {
        val resp = root.optJSONObject("service_response") ?: root
        val a = resp.optJSONObject(entity)?.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val s = o.optString("summary").trim().ifBlank { return@mapNotNull null }
            Item(o.optString("uid").ifBlank { s }, s, o.optString("status") == "completed")
        }.filter { !it.done }
    }

    fun add(base: String, token: String, entity: String, summary: String) {
        call(base, token, "POST", "/api/services/todo/add_item", JSONObject().put("entity_id", entity).put("item", summary))
    }

    /** Ticks [item] off (by its id, or its words when the list has no ids). */
    fun complete(base: String, token: String, entity: String, item: Item) {
        call(base, token, "POST", "/api/services/todo/update_item", JSONObject().put("entity_id", entity).put("item", item.uid).put("status", "completed"))
    }
}
