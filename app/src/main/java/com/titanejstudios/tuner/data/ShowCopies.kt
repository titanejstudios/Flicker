package com.titanejstudios.tuner.data

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Plex

/** Where you are in an episode or film, wherever that's kept ([at]: when, 0 if the place doesn't say). */
data class EpMark(val positionMs: Long, val durationMs: Long, val done: Boolean, val at: Long)

/**
 * A show wherever you have it, episode by episode, so each one plays from the first place that has it
 * and your place comes with you. Shared with the Windows app.
 */
class ShowCopies(
    val title: String,
    val year: String?,
    val provider: SeriesItem?,
    val plex: Plex.Entry?,
    /** Your copies on Jellyfin, Emby and Silo, in the order they're tried. */
    val servers: List<MediaServer.Item>,
    val providerEps: List<Episode> = emptyList(),
    val plexEps: List<Plex.Entry> = emptyList(),
    /** Server id → its episodes. */
    val serverEps: Map<String, List<MediaServer.Item>> = emptyMap(),
    /** Everywhere's answered (or taken too long to). */
    val ready: Boolean = false,
) {
    fun with(
        providerEps: List<Episode> = this.providerEps, plexEps: List<Plex.Entry> = this.plexEps,
        serverEps: Map<String, List<MediaServer.Item>> = this.serverEps, ready: Boolean = this.ready,
    ) = ShowCopies(title, year, provider, plex, servers, providerEps, plexEps, serverEps, ready)

    /** The same show, from the same places. */
    fun sameAs(o: ShowCopies?): Boolean = o != null && provider?.id == o.provider?.id && plex?.ratingKey == o.plex?.ratingKey && servers.map { it.serverId + it.id } == o.servers.map { it.serverId + it.id }

    private val byProvider by lazy { providerEps.groupBy { key(it.season, it.number) } }
    private val byPlex by lazy { plexEps.associateBy { key(it.season, it.episode) } }
    private val byServer by lazy { serverEps.mapValues { (_, l) -> l.filter { it.season != null && it.episode != null }.associateBy { key(it.season!!, it.episode!!) } } }

    /** Every episode there is, in order (specials last). */
    val keys: List<Int> by lazy { (byProvider.keys + byPlex.keys + byServer.values.flatMap { it.keys }).sortedBy { if (seasonOf(it) == 0) it + SPECIALS else it } }
    val seasons: List<Int> get() = keys.map { seasonOf(it) }.distinct()

    /** (The provider can have an episode more than once.) */
    fun atProvider(key: Int): List<Episode> = byProvider[key].orEmpty()
    fun onPlex(key: Int): Plex.Entry? = byPlex[key]
    fun onServer(serverId: String, key: Int): MediaServer.Item? = byServer[serverId]?.get(key)

    fun titleOf(key: Int): String = (servers.firstNotNullOfOrNull { onServer(it.serverId, key)?.name } ?: onPlex(key)?.title ?: atProvider(key).firstOrNull()?.title).orEmpty()

    /** The one after [key]. */
    fun after(key: Int): Int? = keys.getOrNull(keys.indexOf(key) + 1).takeIf { key in keys }

    /** Where you are in each: [providerMark], [plexMark] and [serverMark] say what each place knows. */
    fun marks(
        seen: Map<Int, EpMark>, providerMark: (Episode) -> EpMark?, plexMark: (Plex.Entry) -> EpMark?, serverMark: (MediaServer.Item) -> EpMark?,
    ): Map<Int, EpMark> {
        val out = HashMap<Int, EpMark>()
        for (k in keys) {
            val all = atProvider(k).mapNotNull(providerMark) + listOfNotNull(onPlex(k)?.let(plexMark), seen[k]) + servers.mapNotNull { s -> onServer(s.serverId, k)?.let(serverMark) }
            newest(all)?.let { out[k] = it }
        }
        return out
    }

    /** The episode to play when you open the show. */
    class Next(val key: Int, val positionMs: Long, val label: String)

    /**
     * What's next: the one you're part-way through, or the first you haven't seen after the last you
     * watched (so one skipped long ago doesn't take you back), or the very first.
     */
    fun next(marks: Map<Int, EpMark>): Next? {
        val order = keys.filter { seasonOf(it) > 0 }.ifEmpty { keys }
        if (order.isEmpty()) return null
        fun at(k: Int) = marks[k]!!.at
        val latest = compareBy<Int>({ at(it) }, { order.indexOf(it) })
        val going = order.filter { k -> marks[k]?.let { !it.done && it.positionMs > 0 } == true }.maxWithOrNull(latest)
        val last = order.filter { marks[it]?.done == true }.maxWithOrNull(latest)
        val still = going?.takeIf { g ->
            last == null || when {
                at(g) > 0 && at(last) > 0 -> at(g) > at(last)
                // One of them doesn't say when: the further on.
                else -> order.indexOf(g) > order.indexOf(last)
            }
        }
        val pick = still ?: last?.let { l -> order.drop(order.indexOf(l) + 1).firstOrNull { marks[it]?.done != true } }
        if (pick != null) {
            val pos = marks[pick]?.takeIf { !it.done }?.positionMs ?: 0L
            return Next(pick, pos, if (pos > 0) "▶ Resume ${name(pick)}" else "▶ Play next: ${name(pick)}")
        }
        val first = order.first()
        return if (last == null) Next(first, 0L, "▶ Play ${name(first)}")
        else order.firstOrNull { marks[it]?.done != true }?.let { Next(it, 0L, "▶ Play ${name(it)}") } ?: Next(first, 0L, "▶ Watch again: ${name(first)}")
    }

    companion object {
        private const val PER_SEASON = 10_000
        private const val SPECIALS = 100_000_000

        fun key(season: Int, episode: Int): Int = season * PER_SEASON + episode
        fun seasonOf(key: Int): Int = key / PER_SEASON
        fun episodeOf(key: Int): Int = key % PER_SEASON
        fun name(key: Int): String = "S${seasonOf(key)} E${episodeOf(key)}"

        /** "S7 E16  Searching" → its key. */
        fun keyIn(text: String?): Int? = text?.let { Regex("\\bS(\\d+) E(\\d+)").find(it) }?.let { key(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

        /** Of what each place says, the latest; finished beats part-way when one of them doesn't say when. */
        fun newest(all: List<EpMark>): EpMark? {
            val done = all.filter { it.done }.maxByOrNull { it.at }
            val going = all.filter { !it.done && it.positionMs > 0 }.maxWithOrNull(compareBy({ it.at }, { it.positionMs }))
            return if (done != null && going != null) (if (done.at > 0 && going.at > done.at) going else done) else done ?: going
        }

        /** Near enough the end to count as watched. */
        fun mark(positionMs: Long, durationMs: Long, at: Long): EpMark = (durationMs > 0 && positionMs >= durationMs * 9 / 10).let { EpMark(if (it) 0L else positionMs, durationMs, it, at) }
    }
}
