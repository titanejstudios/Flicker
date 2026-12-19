package com.titanejstudios.tuner.data

/**
 * Finds a few dozen titles (this week's trending) among the many thousands your provider has, in one
 * pass that keeps only what matches. It used to tidy up and list every film you have just to look up
 * twenty of them, with regexes made afresh for each – which is where a nearly full TV ran out of
 * memory during an episode (Sentry FLICKER-R). Now nearly every name is ruled out by a plain look
 * for the title's letters, and only the few left are read properly with [FilmName].
 */
class TitlePicker<T>(titles: Collection<String>) {
    class Match<T>(val item: T, val year: String?)

    private val wanted: Set<String> = titles.mapTo(HashSet()) { key(it) }.apply { remove("") }
    private val found = HashMap<String, MutableList<Match<T>>>()

    /** Nothing to look for, so there's no need to go through the list. */
    val isEmpty: Boolean get() = wanted.isEmpty()

    /** Keeps [item] if its [name] ("EN - Home Alone (1990) 4K") is one of the titles. */
    fun offer(name: String, item: T) {
        if (!mightMatch(name)) return
        val (title, year) = FilmName.parse(name)
        val k = key(title)
        if (k in wanted) found.getOrPut(k) { ArrayList(2) } += Match(item, year)
    }

    /** Everything found called [title], in the order offered. */
    fun of(title: String): List<Match<T>> = found[key(title)].orEmpty()

    private fun mightMatch(name: String): Boolean {
        val all = PlainText.joined(name)
        if (wanted.any { all.contains(it) }) return true
        // A year in the middle splits the title up ("Elf (2003) Extended"), so look without it too.
        val at = lastYear(name)
        if (at < 0) return false
        val without = PlainText.joined(name.removeRange(at, at + 4))
        return wanted.any { without.contains(it) }
    }

    companion object {
        /** "The Lion King" → "lionking": no leading the/a/an, only letters and numbers (any alphabet). */
        fun key(title: String): String = PlainText.joined(PlainText.withoutArticle(title))

        /** Where the last 19xx or 20xx standing on its own starts, or -1. */
        private fun lastYear(s: String): Int {
            fun joins(i: Int) = i in s.indices && (s[i] == '_' || s[i].isLetterOrDigit())
            for (i in s.length - 4 downTo 0) {
                if (!s.startsWith("19", i) && !s.startsWith("20", i)) continue
                if (s[i + 2] in '0'..'9' && s[i + 3] in '0'..'9' && !joins(i - 1) && !joins(i + 4)) return i
            }
            return -1
        }
    }
}
