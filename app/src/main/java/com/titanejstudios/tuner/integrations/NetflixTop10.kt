package com.titanejstudios.tuner.integrations

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Netflix's official weekly Top 10 for the UK (films and TV), from the data file Netflix publishes.
 * The file holds every country and week since 2021, so it's read as a stream (only the UK's newest
 * week is kept) and the result is saved for 3 days – Netflix updates it once a week.
 */
object NetflixTop10 {
    class Entry(val rank: Int, val title: String)
    class Chart(val week: String, val films: List<Entry>, val tv: List<Entry>)

    private const val URL_TSV = "https://www.netflix.com/tudum/top10/data/all-weeks-countries.tsv"
    private const val KEEP_MS = 3 * 86_400_000L

    @Volatile private var memory: Pair<Long, Chart>? = null

    /** The UK chart (saved copy if it's recent), or null if Netflix can't be reached. Blocking. */
    @Synchronized
    fun uk(cacheDir: File): Chart? {
        val now = System.currentTimeMillis()
        memory?.let { (at, c) -> if (now - at < KEEP_MS) return c }
        val file = File(cacheDir, "netflix-top10-uk.json")
        runCatching {
            if (file.exists() && now - file.lastModified() < KEEP_MS) {
                fromJson(JSONObject(file.readText()))?.let { memory = file.lastModified() to it; return it }
            }
        }
        val fresh = runCatching { download() }.getOrNull()
        if (fresh != null) {
            memory = now to fresh
            runCatching { file.writeText(toJson(fresh).toString()) }
            return fresh
        }
        // Couldn't reach Netflix: an older saved copy is better than nothing.
        return runCatching { if (file.exists()) fromJson(JSONObject(file.readText())) else null }.getOrNull()
    }

    private fun download(): Chart? {
        val c = URL(URL_TSV).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Flicker")
            if (c.responseCode !in 200..299) return null
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { r -> parse(r.lineSequence()) }
        } finally {
            c.disconnect()
        }
    }

    /** The UK's newest week from the file's lines (header first). */
    private val chartExtras = Regex("(?i)\\s*[:–-]\\s*(limited series|miniseries|(season|series|part|volume|vol\\.?|book|chapter|collection)\\s*\\d+)\\s*$")

    /** "Pride and Prejudice: Limited Series" → "Pride and Prejudice"; "Wednesday: Season 2" → "Wednesday". */
    fun tidyTitle(title: String): String = title.replace(chartExtras, "").trim().ifEmpty { title }

    fun parse(lines: Sequence<String>): Chart? {
        val it = lines.iterator()
        if (!it.hasNext()) return null
        val head = it.next().split('\t').map { h -> h.trim().lowercase() }
        val iso = head.indexOf("country_iso2")
        val week = head.indexOf("week")
        val cat = head.indexOf("category")
        val rank = head.indexOf("weekly_rank")
        val title = head.indexOf("show_title")
        if (listOf(iso, week, cat, rank, title).any { i -> i < 0 }) return null
        var newest = ""
        val films = ArrayList<Entry>()
        val tv = ArrayList<Entry>()
        var seenUk = false
        var sinceUk = 0
        while (it.hasNext()) {
            val cols = it.next().split('\t')
            if (cols.size <= maxOf(iso, week, cat, rank, title)) continue
            if (cols[iso] != "GB") {
                // The file is grouped by country: well past the UK's rows, stop reading.
                if (seenUk && ++sinceUk > 20_000) break
                continue
            }
            seenUk = true
            sinceUk = 0
            val w = cols[week]
            if (w > newest) {
                newest = w
                films.clear()
                tv.clear()
            }
            if (w != newest) continue
            val e = Entry(cols[rank].toIntOrNull() ?: continue, cols[title].trim())
            if (cols[cat].startsWith("Film", ignoreCase = true)) films += e else tv += e
        }
        if (films.isEmpty() && tv.isEmpty()) return null
        return Chart(newest, films.sortedBy { e -> e.rank }.take(10), tv.sortedBy { e -> e.rank }.take(10))
    }

    private fun toJson(c: Chart) = JSONObject().put("week", c.week)
        .put("films", JSONArray().apply { c.films.forEach { put(JSONObject().put("r", it.rank).put("t", it.title)) } })
        .put("tv", JSONArray().apply { c.tv.forEach { put(JSONObject().put("r", it.rank).put("t", it.title)) } })

    private fun fromJson(o: JSONObject): Chart? {
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Entry(it.optInt("r"), it.optString("t")) } } }.orEmpty()
        val c = Chart(o.optString("week"), list("films"), list("tv"))
        return c.takeIf { it.films.isNotEmpty() || it.tv.isNotEmpty() }
    }
}
