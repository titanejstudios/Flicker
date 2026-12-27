package com.titanejstudios.tuner.integrations

import com.titanejstudios.tuner.data.SmartCategories

/**
 * The Silo libraries a child's profile may see. Each child has their own list ("server/library"),
 * empty until a grown-up ticks some, and everything a child is shown or plays has to be in one of
 * them. Shared with the Windows app.
 */
object KidsSilo {
    /** Most titles read from one library. (They come A to Z: too few, and the end of the alphabet can't be found or played.) */
    private const val MOST = 25_000

    /** Near misses are added to a search up to this many results. */
    private const val NEAR = 40

    fun isSilo(s: MediaServer.Server): Boolean = s.label == "Silo"

    /** How a library's kept in the profile: the same on every device. */
    fun key(serverId: String, libraryId: String): String = "$serverId/$libraryId"

    /** The libraries of [s] among those [chosen]. */
    fun on(s: MediaServer.Server, chosen: Set<String>): List<String> =
        if (!isSilo(s)) emptyList()
        else chosen.filter { it.startsWith(s.id + "/") }.map { it.removePrefix(s.id + "/") }.filter { it.isNotEmpty() && !SiloApi.isEverything(it) }

    /** The servers a child with these [chosen] sees at all. */
    fun shown(servers: List<MediaServer.Server>, chosen: Set<String>): List<MediaServer.Server> = servers.filter { on(it, chosen).isNotEmpty() }

    /** The libraries that can be ticked (not the "all films" that stands in when Silo doesn't list its libraries). */
    fun choices(libraries: List<MediaServer.Library>): List<MediaServer.Library> = libraries.filter { !SiloApi.isEverything(it.id) }

    /** The films and shows in a child's libraries. */
    class Titles(val items: List<MediaServer.Item>) {
        private val byId = items.associateBy { it.serverId + "|" + it.id }

        /** [item]'s film or show, if it's one of these (an episode: its show). */
        private fun find(item: MediaServer.Item): MediaServer.Item? =
            byId[item.serverId + "|" + item.id] ?: item.seriesId?.let { byId[item.serverId + "|" + it] }

        fun has(item: MediaServer.Item): Boolean = find(item) != null

        /** Its age rating as the server says it (an episode: its show's). */
        fun ratingOf(item: MediaServer.Item): String? = find(item)?.rating ?: item.rating

        /** Without accents: "Pokémon" → "Pokemon". */
        private fun plain(s: String): String =
            if (s.all { it.code < 128 }) s
            else java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

        fun search(query: String): List<MediaServer.Item> {
            val asked = plain(query)
            val words = asked.lowercase().split(Regex("\\s+")).map { SmartCategories.norm(it) }.filter { it.isNotEmpty() && it != "the" }
            if (words.isEmpty()) return emptyList()
            val whole = SmartCategories.norm(asked)
            val (hits, rest) = items.partition { i -> SmartCategories.norm(plain(i.name)).let { n -> words.all { it in n } } }
            // What starts with it first, then small slips and accents ("pokemon", "incredables"), as a grown-up's search does.
            val near = if (hits.size >= NEAR) emptyList() else rest.asSequence().map { it to com.titanejstudios.tuner.data.Fuzzy.score(asked, plain(it.name)) }
                .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.take(NEAR - hits.size).toList()
            return hits.sortedByDescending { SmartCategories.norm(plain(it.name)).startsWith(whole) } + near
        }

        operator fun plus(more: List<MediaServer.Item>): Titles = Titles((items + more).distinctBy { it.serverId + "|" + it.id })
    }

    val NONE = Titles(emptyList())

    /** What was read; not [complete] when part of it couldn't be. */
    class Read(val titles: Titles, val complete: Boolean)

    /** Reads the [chosen] libraries (on the IO thread). One that can't be read is left out, never let through. */
    fun read(api: MediaServer, servers: List<MediaServer.Server>, chosen: Set<String>): Read {
        val out = ArrayList<MediaServer.Item>()
        var complete = true
        for (s in servers) for (library in on(s, chosen)) {
            var start = 0
            while (start < MOST) {
                val (page, total) = runCatching { api.libraryItems(s, library, start, 200) }.getOrElse {
                    com.titanejstudios.tuner.data.AppLog.warn("Silo: couldn't read a kids' library", it)
                    complete = false
                    null
                } ?: break
                // (Only what a poster and the checks need.)
                page.mapTo(out) { it.copy(overview = null, backdrop = null) }
                start += page.size
                if (page.isEmpty() || start >= total) break
            }
        }
        return Read(Titles(out.distinctBy { it.serverId + "|" + it.id }), complete)
    }

    private val ages = listOf("U", "PG", "12", "15", "18")

    /** [certificate] is above the profile's [limit] (blank: no limit; not rated: allowed, as everywhere else). */
    fun tooOld(certificate: String?, limit: String): Boolean =
        limit.isNotBlank() && certificate != null && ages.indexOf(certificate) > ages.indexOf(limit)
}
