package com.titanejstudios.tuner.integrations

import com.titanejstudios.tuner.data.SmartCategories

/**
 * Every film and show on your Silo, Jellyfin and Emby server(s), newest added first, for putting among the rest of
 * Films & TV. One of these is swapped for the next as a whole (compared by which it is, not by going
 * through thousands of titles).
 */
class SiloTitles(val films: List<MediaServer.Item>, val shows: List<MediaServer.Item>) {
    val isEmpty: Boolean get() = films.isEmpty() && shows.isEmpty()

    fun of(series: Boolean): List<MediaServer.Item> = if (series) shows else films

    private val filmNames by lazy { films.groupBy { nameKey(it.name) } }
    private val showNames by lazy { shows.groupBy { nameKey(it.name) } }

    /** Works out the names ahead, off the screen's thread (thousands of titles). */
    fun warm() {
        filmNames.size
        showNames.size
    }

    /** The copy of [title] (a year either side of [year], as releases differ; any if neither says). */
    fun find(title: String, year: String?, series: Boolean): MediaServer.Item? {
        return findAll(title, year, series).firstOrNull()
    }

    /** Each server's copy of it. */
    fun findAll(title: String, year: String?, series: Boolean): List<MediaServer.Item> {
        val (name, inName) = SmartCategories.parse(title)
        val copies = (if (series) showNames else filmNames)[SmartCategories.norm(name)] ?: return emptyList()
        val want = (year ?: inName)?.toIntOrNull() ?: copies.first().year
        val same = if (want == null) copies.filter { it.year == null }
        else copies.filter { c -> c.year?.let { kotlin.math.abs(it - want) <= 1 } == true }.sortedBy { kotlin.math.abs(it.year!! - want) }
        return same.ifEmpty { copies.filter { it.year == null } }.distinctBy { it.serverId }
    }

    /** Those with [query] in the name, for the search on Films & TV. */
    fun search(query: String, series: Boolean): List<MediaServer.Item> {
        val q = query.trim()
        return if (q.isEmpty()) emptyList() else of(series).filter { it.name.contains(q, ignoreCase = true) }.take(60)
    }

    companion object {
        val NONE = SiloTitles(emptyList(), emptyList())
        internal fun nameKey(name: String): String = SmartCategories.norm(SmartCategories.parse(name).first)
    }
}
