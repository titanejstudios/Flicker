package com.titanejstudios.tuner.data

import java.util.Locale

/**
 * "Watch for": names and words you care about ("Attenborough", "Gavin & Stacey"). Anything in the
 * coming week's guide that mentions one shows on Home; each can also be set to record.
 */
object WatchFor {
    class Item(val words: String, val record: Boolean) {
        fun encode(): String = words.replace('\t', ' ').trim() + if (record) "\t1" else ""
    }

    fun parse(lines: List<String>): List<Item> = lines.mapNotNull { l ->
        val w = l.substringBefore('\t').trim()
        if (w.isEmpty()) null else Item(w, l.substringAfter('\t', "") == "1")
    }

    class Match(val channel: Channel, val programme: Programme, val item: Item)

    /** Whether [p] mentions [words] (whole words, in its title or description). */
    fun mentions(p: Programme, words: String): Boolean {
        val w = words.trim()
        return PlainText.mentions(p.title, w) || p.desc?.let { PlainText.mentions(it, w) } == true
    }

    /**
     * Upcoming (or on now) programmes in the next [hours] that match, soonest first – the same
     * programme on several channels once (a favourite channel if there is one).
     */
    fun find(
        items: List<Item>,
        channels: List<Channel>,
        epg: Map<String, List<Programme>>,
        favourites: Set<String>,
        now: Long,
        hours: Int = 168,
        limit: Int = 40,
    ): List<Match> {
        if (items.isEmpty()) return emptyList()
        val until = now + hours * 3_600_000L
        val best = LinkedHashMap<String, Match>()
        for (c in channels) {
            val list = epg[c.id] ?: continue
            for (p in list) {
                if (p.stop <= now || p.start > until) continue
                val title = p.title.lowercase(Locale.ROOT)
                val hit = items.firstOrNull { mentions(p, it.words) } ?: continue
                val key = title.trim() + "|" + p.start
                val have = best[key]
                if (have == null || (c.id in favourites && have.channel.id !in favourites)) best[key] = Match(c, p, hit)
            }
        }
        return best.values.sortedBy { it.programme.start }.take(limit)
    }
}
