package com.titanejstudios.tuner.data

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloPosters
import java.io.File

/**
 * Saved copies of the Films and Series lists, so those screens open straight away instead of
 * downloading the whole catalogue every time. Refreshed in the background when over 12 hours old.
 */
class VodCache(filesDir: File) {
    private val dir = File(filesDir, "vod").apply { mkdirs() }

    class Cached<T>(val items: List<T>, val savedAt: Long)

    private fun file(kind: String, sourceId: String) = File(dir, "${kind}_${sourceId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")

    fun saveMovies(sourceId: String, list: List<VodItem>) =
        write(file("films", sourceId), list) { m -> listOf(m.id, m.name, m.poster ?: "", m.category, m.url, m.rating ?: "") }

    fun loadMovies(sourceId: String): Cached<VodItem>? = read(file("films", sourceId), 5) { a, shared ->
        VodItem(a[0], a[1], a[2].ifEmpty { null }, shared(a[3]), a[4], a.getOrNull(5)?.ifEmpty { null })
    }

    fun saveSeries(sourceId: String, list: List<SeriesItem>) =
        write(file("series", sourceId), list) { s -> listOf(s.id, s.sourceId, s.seriesId, s.name, s.cover ?: "", s.category, s.plot ?: "", s.rating ?: "") }

    fun loadSeries(sourceId: String): Cached<SeriesItem>? = read(file("series", sourceId), 6) { a, shared ->
        SeriesItem(a[0], shared(a[1]), a[2], a[3], a[4].ifEmpty { null }, shared(a[5]), a.getOrNull(6)?.ifEmpty { null }, a.getOrNull(7)?.ifEmpty { null })
    }

    /** A Silo server's films or shows ([key]: which server, profile and kind). Not its poster links, which run out. */
    fun saveSilo(key: String, list: List<MediaServer.Item>) = write(file("silo", key), list) { i ->
        listOf(i.id, i.serverId, i.type, i.name, i.year?.toString() ?: "", i.genres.joinToString("|"), i.score?.toString() ?: "", i.addedMs.toString(), i.rating ?: "", i.scoreFrom ?: "")
    }

    fun loadSilo(key: String): Cached<MediaServer.Item>? = read(file("silo", key), 9) { a, shared ->
        MediaServer.Item(
            id = a[0], serverId = shared(a[1]), type = shared(a[2]), name = a[3], seriesName = null, seriesId = null, season = null, episode = null,
            year = a[4].toIntOrNull(), overview = null, image = SiloPosters.link(a[1], a[0]), backdrop = null,
            positionMs = 0L, durationMs = 0L, played = false, lastPlayedMs = 0L, rating = a[8].ifEmpty { null }?.let(shared),
            genres = if (a[5].isEmpty()) emptyList() else a[5].split('|').map(shared), score = a[6].toDoubleOrNull(), addedMs = a[7].toLongOrNull() ?: 0L,
            scoreFrom = a.getOrNull(9)?.ifEmpty { null }?.let(shared),
        )
    }

    fun forgetSilo() {
        dir.listFiles { f -> f.name.startsWith("silo_") }?.forEach { it.delete() }
    }

    /** Forgets one playlist's saved lists, or every one when [sourceId] is null. */
    fun clear(sourceId: String? = null) {
        if (sourceId == null) {
            dir.listFiles()?.forEach { it.delete() }
        } else {
            file("films", sourceId).delete()
            file("series", sourceId).delete()
        }
    }

    /** One small array per title, straight to the file (the whole list as text first took several times the memory). */
    private fun <T> write(f: File, list: List<T>, row: (T) -> List<String>) {
        val tmp = File(f.path + ".tmp")
        JsonWriter(tmp.bufferedWriter()).use { w ->
            w.beginArray()
            for (x in list) {
                w.beginArray()
                for (v in row(x)) w.value(v)
                w.endArray()
            }
            w.endArray()
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    /** Read a title at a time: quicker than the whole file as text, then as JSON, then as titles. */
    private fun <T> read(f: File, least: Int, row: (List<String>, (String) -> String) -> T): Cached<T>? = try {
        if (!f.exists()) null else {
            val out = ArrayList<T>()
            // The same few hundred category names, held once rather than once per title.
            val names = HashMap<String, String>()
            val shared = { v: String -> names.getOrPut(v) { v } }
            val cells = ArrayList<String>(8)
            JsonReader(f.bufferedReader()).use { r ->
                r.beginArray()
                while (r.hasNext()) {
                    cells.clear()
                    r.beginArray()
                    while (r.hasNext()) {
                        if (r.peek() == JsonToken.NULL) {
                            r.nextNull()
                            cells += ""
                        } else cells += r.nextString()
                    }
                    r.endArray()
                    if (cells.size >= least) out += row(cells, shared)
                }
                r.endArray()
            }
            Cached(out, f.lastModified())
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        const val MAX_AGE_MS = 12 * 3600_000L
    }
}
