package com.titanejstudios.tuner.data

import java.util.Locale

/**
 * Finding channels by name the way people type them: spaces, punctuation and "UK |" prefixes
 * don't matter ("itv1" finds "UK | ITV 1 HD"), number words match digits ("bbc one" finds "BBC 1"),
 * and a number on its own finds the channel with that number.
 */
object ChannelSearch {
    private val numberWords = mapOf(
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
    )
    private const val COUNTRIES = "uk|gb|us|usa|ie|irl|ca|au|nz|de|fr|es|it|nl|pt|pl|tr|in"
    private val prefix = Regex("^\\s*(\\[($COUNTRIES)]|\\(($COUNTRIES)\\)|($COUNTRIES)\\s*[:|\\-])\\s*")

    /** Lower case, prefix gone, number words as digits, words split on anything that isn't a letter or digit. */
    fun words(s: String): List<String> {
        val t = s.lowercase(Locale.ROOT).replace(prefix, "")
        return PlainText.asciiWords(t).split(' ').filter { it.isNotEmpty() }.map { numberWords[it] ?: it }
    }

    /** Just the letters and digits, joined up: "UK | BBC One HD" → "bbc1hd". */
    fun compact(s: String): String = words(s).joinToString("")

    /** 0 = not a match; higher = better (same name, then name starts with it, then contains it). */
    fun score(query: String, name: String, number: Int = 0): Int {
        val q = query.trim()
        if (q.isEmpty()) return 0
        if (q.all { it.isDigit() }) {
            if (number > 0 && q.toIntOrNull() == number) return 100
        }
        val qc = compact(q)
        if (qc.isEmpty()) return 0
        val n = compact(name)
        return when {
            n == qc -> 90
            n.startsWith(qc) -> 70
            qc in n -> 50
            // Every word somewhere in the name ("sky sports" in "SKYSPORTS MAIN EVENT").
            words(q).all { it in n } -> 30
            else -> 0
        }
    }

    /**
     * Channels before films and shows? Only when it's a channel you're after: its number, the start of
     * its name ("bbc", "sky sports"), or 4K channels – or when no film or show ([titles]) has it in its name.
     * [channels]: the ones found, with their numbers.
     */
    fun channelsFirst(query: String, channels: List<Pair<String, Int>>, titles: List<String>): Boolean {
        if (channels.isEmpty()) return false
        if (ChannelQuality.isFourKQuery(query)) return true
        if (channels.any { (name, number) -> score(query, name, number) >= 70 }) return true
        val want = words(query)
        // (Near misses don't count: "bbbc" shouldn't put films that look a bit like it first.)
        return want.isEmpty() || titles.none { t -> words(t).let { have -> want.all { w -> have.any { it.startsWith(w) } } } }
    }

    /** The channels matching [query], best first (the list's own order breaks ties). */
    fun <T> find(query: String, channels: List<T>, name: (T) -> String, number: (T) -> Int = { 0 }, limit: Int = 50): List<T> =
        channels.asSequence()
            .mapIndexedNotNull { i, c -> score(query, name(c), number(c)).takeIf { it > 0 }?.let { Triple(c, it, i) } }
            .sortedWith(compareByDescending<Triple<T, Int, Int>> { it.second }.thenBy { it.third })
            .take(limit).map { it.first }.toList()
}
