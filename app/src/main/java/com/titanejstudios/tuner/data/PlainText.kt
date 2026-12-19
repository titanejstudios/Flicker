package com.titanejstudios.tuner.data

/**
 * Tidying names for matching, letter by letter. These run for every programme in the guide and every
 * film you have: a regex here (worse, one made afresh each time) is slow, and leaves memory behind
 * outside Flicker's own heap faster than it's cleared, which is what fills up a 32-bit TV.
 */
object PlainText {
    /** "Tom & Jerry: The Movie" → "tomandjerrythemovie" (only a–z and 0–9). */
    fun letters(s: String): String {
        val low = s.lowercase()
        val sb = StringBuilder(low.length + 4)
        for (c in low) {
            if (c == '&') sb.append("and")
            else if (c in 'a'..'z' || c in '0'..'9') sb.append(c)
        }
        return sb.toString()
    }

    /** Lower case, anything but letters and numbers (any alphabet) as a space, single spaces. */
    fun words(s: String): String = spaced(s) { isLetterOrNumber(it) }

    /** As [words], but only a–z and 0–9 count. */
    fun asciiWords(s: String): String = spaced(s) { it in 'a'..'z' || it in '0'..'9' }

    /** As [words], but with no spaces at all: "Léon: The Professional" → "léontheprofessional". */
    fun joined(s: String): String {
        val low = s.lowercase(java.util.Locale.ROOT)
        val sb = StringBuilder(low.length)
        for (c in low) if (isLetterOrNumber(c)) sb.append(c)
        return sb.toString()
    }

    private inline fun spaced(s: String, keep: (Char) -> Boolean): String {
        val low = s.lowercase(java.util.Locale.ROOT)
        val sb = StringBuilder(low.length)
        var gap = false
        for (c in low) {
            if (keep(c)) {
                if (gap && sb.isNotEmpty()) sb.append(' ')
                gap = false
                sb.append(c)
            } else gap = true
        }
        return sb.toString()
    }

    /** Without a leading "the ", "a " or "an " (any case). */
    fun withoutArticle(s: String): String {
        for (a in ARTICLES) if (s.startsWith(a, ignoreCase = true)) return s.substring(a.length)
        return s
    }

    private val ARTICLES = listOf("the ", "an ", "a ")

    /**
     * Whether [text] has [phrase] in it as whole words, ignoring case. With [digitsCount] off only a
     * letter next to it makes it part of a longer word ("Newcastle2" still mentions Newcastle).
     */
    fun mentions(text: String, phrase: String, digitsCount: Boolean = true): Boolean {
        if (phrase.isEmpty()) return false
        fun joins(c: Char) = if (digitsCount) isLetterOrNumber(c) else c.isLetter()
        var i = text.indexOf(phrase, ignoreCase = true)
        while (i >= 0) {
            val end = i + phrase.length
            if ((i == 0 || !joins(text[i - 1])) && (end == text.length || !joins(text[end]))) return true
            i = text.indexOf(phrase, i + 1, ignoreCase = true)
        }
        return false
    }

    private fun isLetterOrNumber(c: Char): Boolean = c.isLetterOrDigit() || when (Character.getType(c).toByte()) {
        Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }
}
