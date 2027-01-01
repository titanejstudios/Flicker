package com.titanejstudios.tuner.data

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloTitles

/**
 * Search results under where they are: On Plex, On Jellyfin, On Emby, On Silo, then Your provider with
 * only what none of the others has. Shared with the Windows app.
 */
object SearchPlaces {
    /** "Couldn't reach Plex, so anything there isn't shown". */
    fun missing(places: Set<String>): String = "Couldn't reach ${places.sorted().joinToString(" or ")} just now, so anything there isn't shown"

    /** Some of [places] was read but not all of it (a child's libraries): what was found, and that more may be missing. */
    fun partly(places: Set<String>): String = "Couldn't read all of ${places.sorted().joinToString(" or ")} just now, so some titles may be missing – try again in a minute"

    /**
     * What to say when a search found nothing. [child]: whose profile it is, if it's a child's, who's
     * only shown what's in the [libraries] ticked for them. [missed]: places that couldn't be asked.
     */
    fun nothing(child: String?, libraries: Boolean, waiting: Boolean, missed: Set<String>, youTube: Boolean): String = when {
        waiting -> if (child != null) "Still looking through your films and shows…" else "Still looking…"
        missed.isNotEmpty() -> missing(missed)
        child != null && !libraries -> "No film or TV libraries are ticked for $child yet – a grown-up can tick them in Settings › Profiles › $child"
        child != null -> "Not in the libraries ticked for $child" + if (youTube) " – only on YouTube" else ""
        youTube -> "Only on YouTube"
        else -> "Nothing found"
    }

    /** What's been listed so far: a film or show goes under the first place that has it. */
    class Listed {
        private val years = HashMap<String, ArrayList<Int?>>()

        private fun key(name: String, series: Boolean) = (if (series) "s:" else "f:") + SmartCategories.norm(name)

        fun has(title: String, year: String?, series: Boolean): Boolean {
            val (name, inName) = SmartCategories.parse(title)
            val y = (year ?: inName)?.toIntOrNull()
            // (Releases differ by a year; one that doesn't say could be either.)
            return years[key(name, series)]?.any { it == null || y == null || kotlin.math.abs(it - y) <= 1 } == true
        }

        fun add(title: String, year: String?, series: Boolean) {
            val (name, inName) = SmartCategories.parse(title)
            years.getOrPut(key(name, series)) { ArrayList(1) } += (year ?: inName)?.toIntOrNull()
        }
    }

    /**
     * [found] on your servers by place, leaving out what's [listed] already, and listing them.
     * [labelOf]: "Jellyfin", "Silo"… (Episodes are always kept: they aren't a film or a show.)
     */
    fun servers(found: List<MediaServer.Item>, listed: Listed, labelOf: (MediaServer.Item) -> String): List<Pair<String, List<MediaServer.Item>>> =
        found.distinctBy { it.serverId + it.id }.groupBy(labelOf).entries.sortedBy { order(it.key) }.map { (label, items) ->
            val kept = items.filter { i ->
                if (i.type != "Movie" && i.type != "Series") return@filter true
                val fresh = !listed.has(i.name, i.year?.toString(), i.isSeries)
                if (fresh) listed.add(i.name, i.year?.toString(), i.isSeries)
                fresh
            }
            label to kept
        }.filter { it.second.isNotEmpty() }

    private fun order(label: String): Int = when (label) {
        "Jellyfin" -> 0
        "Emby" -> 1
        "Silo" -> 3
        else -> 2
    }

    /** Your servers' copies of your provider's results, so what's hidden below is always shown above. */
    fun copies(titles: SiloTitles, names: List<String>, series: Boolean): List<MediaServer.Item> =
        if (titles.isEmpty) emptyList() else names.flatMap { titles.findAll(it, null, series) }
}
