package com.titanejstudios.tuner.data

import com.titanejstudios.tuner.integrations.MediaServer

/**
 * The rows on a child's Home that come from their own libraries, and the shows in "Learn
 * something". Nothing here unlocks anything: every row is made from titles already allowed.
 */
object KidsShelf {
    /** An educational show for "Learn something"; [youtube]: its official channel's handle, if it has one. */
    class Learn(val name: String, val also: List<String> = emptyList(), val youtube: String? = null)

    /** The starter list (a grown-up can add and take away shows in the child's profile). */
    val STARTERS = listOf(
        Learn("Numberblocks", youtube = "@Numberblocks"),
        Learn("Alphablocks", youtube = "@Alphablocks"),
        Learn("Colourblocks", youtube = "@Colourblocks"),
        Learn("Hey Duggee"),
        Learn("Octonauts"),
        Learn("Go Jetters"),
        Learn("Maddie's Do You Know?", also = listOf("Maddies Do You Know")),
        Learn("StoryBots", also = listOf("Ask the StoryBots")),
        Learn("Sesame Street", youtube = "@SesameStreet"),
        Learn("Puffin Rock"),
    )

    /** The shows for a profile: its own list ([chosen]), or the starters when it hasn't one. */
    fun learnShows(chosen: List<String>?): List<Learn> =
        chosen?.map { n -> STARTERS.firstOrNull { plain(it.name) == plain(n) } ?: Learn(n.trim()) }?.filter { it.name.isNotBlank() } ?: STARTERS

    /** Letters and digits only, lower case: "Maddie's Do You Know?" → "maddiesdoyouknow". */
    fun plain(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * [title] is [show]: the same name, or the name and then more ("Numberblocks: Series 2"), but
     * not a name that merely starts the same ("Numberblockstars" isn't).
     */
    fun matches(show: Learn, title: String): Boolean {
        val t = title.lowercase().trim().removePrefix("the ").removePrefix("new: ").trim()
        return (listOf(show.name) + show.also).any { n ->
            val want = n.lowercase().trim()
            t == want || (t.startsWith(want) && !t[want.length].isLetterOrDigit()) || plain(t) == plain(want)
        }
    }

    /** A YouTube channel found by its handle really is the show's (its name says so): not someone else's. */
    fun officialName(show: Learn, channelTitle: String): Boolean = plain(channelTitle).contains(plain(show.name))

    /** An approved channel ("UC…id\tName") that's this show's, if a grown-up has ticked one. */
    fun approvedChannel(show: Learn, approved: List<String>): String? =
        approved.firstOrNull { officialName(show, it.substringAfter('\t', "")) }?.substringBefore('\t')

    private val gentle = setOf("animation", "family", "kids", "children")

    private fun gentleFirst(i: MediaServer.Item): Int = if (i.genres.any { it.lowercase() in gentle }) 0 else 1

    /** Newest added first. */
    fun newest(items: List<MediaServer.Item>, max: Int = 20): List<MediaServer.Item> =
        items.filter { it.addedMs > 0 }.sortedByDescending { it.addedMs }.take(max)

    /** Their shows, best rated first. */
    fun shows(items: List<MediaServer.Item>, max: Int = 20): List<MediaServer.Item> =
        items.filter { it.isSeries }.sortedWith(compareBy<MediaServer.Item> { gentleFirst(it) }.thenByDescending { it.score ?: 0.0 }).take(max)

    /** Their films, animation and family ones first, then best rated. */
    fun films(items: List<MediaServer.Item>, max: Int = 20): List<MediaServer.Item> =
        items.filter { it.type == "Movie" }.sortedWith(compareBy<MediaServer.Item> { gentleFirst(it) }.thenByDescending { it.score ?: 0.0 }).take(max)

    /** When nothing's been watched yet: the best-rated family titles they have. */
    fun topRated(items: List<MediaServer.Item>, skip: Set<String>, max: Int = 20): List<MediaServer.Item> =
        items.filter { (it.isSeries || it.type == "Movie") && it.id !in skip && (it.score ?: 0.0) > 0.0 }
            .sortedWith(compareBy<MediaServer.Item> { gentleFirst(it) }.thenByDescending { it.score ?: 0.0 }).take(max)

    /** The film or show of each thing watched (an episode: its show's name), newest first, no repeats. */
    fun watchedNames(watched: List<MediaServer.Item>): List<String> =
        watched.sortedByDescending { it.lastPlayedMs }.map { (if (it.type == "Episode") it.seriesName else null) ?: it.name }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { plain(it) }
}
