package com.titanejstudios.tuner.data

import java.util.Locale

/** What TMDB knows about a film or show, for Flicker's own categories (genres are Flicker's names). */
class TitleFacts(val genres: List<String>, val lang: String?, val votes: Int, val score: Double, val year: Int?)

/**
 * Flicker's own Films & TV categories – genres, new and by decade, 4K, family, Christmas,
 * languages, your Plex libraries – worked out from TMDB's facts (and Plex's genres), rather than
 * the provider's own messy lists (which stay, tucked away at the end).
 */
object SmartCategories {
    const val NEW = "new"
    const val FOUR_K = "4k"
    const val FAMILY = "family"
    const val CHRISTMAS = "x:christmas"
    const val HALLOWEEN = "x:halloween"

    const val SEC_TOP = ""
    const val SEC_GENRES = "Genres"
    const val SEC_YEARS = "New & by year"
    const val SEC_MORE = "More"
    const val SEC_PLEX = "Your Plex"
    const val SEC_LANG = "Languages"
    const val SEC_PROVIDER = "Your provider's lists"

    class Cat(val id: String, val label: String, val section: String, val count: Int)

    /** Flicker's genres, in the order they're listed. */
    val GENRES = listOf(
        "Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Fantasy", "History",
        "Horror", "Music", "Mystery", "Reality", "Romance", "Sci-Fi", "Thriller", "War", "Western",
    )

    /** TMDB's genre ids (films and TV) → Flicker's genres ("Family" and "Kids" mean the Family category). */
    private val TMDB = mapOf(
        28 to listOf("Action"), 12 to listOf("Adventure"), 16 to listOf("Animation"), 35 to listOf("Comedy"),
        80 to listOf("Crime"), 99 to listOf("Documentary"), 18 to listOf("Drama"), 10751 to listOf("Family"),
        14 to listOf("Fantasy"), 36 to listOf("History"), 27 to listOf("Horror"), 10402 to listOf("Music"),
        9648 to listOf("Mystery"), 10749 to listOf("Romance"), 878 to listOf("Sci-Fi"), 53 to listOf("Thriller"),
        10752 to listOf("War"), 37 to listOf("Western"),
        10759 to listOf("Action", "Adventure"), 10762 to listOf("Family"), 10764 to listOf("Reality"),
        10765 to listOf("Sci-Fi", "Fantasy"), 10768 to listOf("War"),
    )

    fun tmdbGenres(ids: List<Int>): List<String> = ids.flatMap { TMDB[it].orEmpty() }.distinct()

    /** Words in a Plex genre or a provider's category name → Flicker's genres. */
    private val WORDS: List<Pair<Regex, List<String>>> = listOf(
        "action" to listOf("Action"), "adventures?" to listOf("Adventure"),
        "animat(ion|ed)|anime|cartoons?" to listOf("Animation"),
        "comed(y|ies)|stand[- ]?up" to listOf("Comedy"), "crime|gangster" to listOf("Crime"),
        "documentar(y|ies)|docu(s|mentary)?" to listOf("Documentary"), "dramas?" to listOf("Drama"),
        "family|kids|children'?s?" to listOf("Family"), "fantasy" to listOf("Fantasy"),
        "history|historical|biography" to listOf("History"), "horror" to listOf("Horror"),
        "music(al)?s?|concerts?" to listOf("Music"), "myster(y|ies)" to listOf("Mystery"),
        "reality" to listOf("Reality"), "romance|romantic|rom-?com" to listOf("Romance"),
        "sci[- ]?fi|science fiction" to listOf("Sci-Fi"), "thrillers?|suspense" to listOf("Thriller"),
        "war" to listOf("War"), "westerns?" to listOf("Western"),
    ).map { (w, g) -> Regex("(?i)(^|[^a-z])($w)([^a-z]|$)") to g }

    /**
     * Genres in a Plex genre or provider category name – remembered, since the same few hundred
     * names come up again and again (and each regex check uses a little native memory on Android).
     */
    fun genresIn(text: String): List<String> {
        genreMemo[text]?.let { return it }
        val g = WORDS.filter { it.first.containsMatchIn(text) }.flatMap { it.second }.distinct()
        if (genreMemo.size > 5_000) genreMemo.clear()
        genreMemo[text] = g
        return g
    }

    private val genreMemo = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    /** Plain word checks (no regex) – they run for every title each time the lists are worked out. */
    private val fourKWords = setOf("4k", "uhd", "2160p")
    private val christmasWords = listOf("christmas", "xmas", "x-mas", "santa claus", "grinch")

    private fun words(text: String): List<String> = text.lowercase().split(' ', '|', '-', '_', '(', ')', '[', ']', '.', ',', ':', '/')

    private fun isFourK(text: String): Boolean = words(text).any { it in fourKWords }

    private fun isChristmas(text: String): Boolean = text.lowercase().let { t -> christmasWords.any { it in t } }

    private fun isHalloween(text: String): Boolean = "halloween" in text.lowercase()

    /** FilmName.parse, remembered (it's three regexes, run for every title every time). */
    fun parse(name: String): Pair<String, String?> {
        parseMemo[name]?.let { return it }
        val p = FilmName.parse(name)
        if (parseMemo.size > 60_000) parseMemo.clear()
        parseMemo[name] = p
        return p
    }

    private val parseMemo = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String?>>()

    /** A title tidied for matching and remembering: "m:batman|2022" (s: for series). */
    fun key(name: String, isSeries: Boolean): String {
        val (t, y) = parse(name)
        return key(t, y?.toIntOrNull(), isSeries)
    }

    fun key(title: String, year: Int?, isSeries: Boolean): String =
        (if (isSeries) "s:" else "m:") + norm(title) + "|" + (year ?: "")

    /** Letters and digits only, lower case, "&" as "and", no leading "the" – no regex (it runs for every title). */
    fun norm(t: String): String {
        val low = t.lowercase().removePrefix("the ")
        val sb = StringBuilder(low.length)
        for (ch in low) {
            when {
                ch == '&' -> sb.append("and")
                Character.isLetterOrDigit(ch) -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** One title to be sorted into categories: your provider's, or one from Plex ([plexLibrary] set). */
    class Item(
        val name: String,
        val year: Int?,
        val providerCategory: String?,
        val facts: TitleFacts?,
        val plexGenres: List<String> = emptyList(),
        val plexLibrary: String? = null,
        val seasonKey: String,
    )

    /** The categories [item] is in. [christmas]/[halloween]: keys TMDB says are Christmas/Halloween titles. */
    fun tagsOf(item: Item, nowYear: Int, christmas: Set<String>, halloween: Set<String>, providerTags: (String) -> List<String> = ::genresIn): Set<String> {
        val out = LinkedHashSet<String>()
        val f = item.facts
        val genres = when {
            f != null && f.genres.isNotEmpty() -> f.genres
            item.plexGenres.isNotEmpty() -> item.plexGenres.flatMap { genresIn(it) }
            item.providerCategory != null -> providerTags(item.providerCategory)
            else -> emptyList()
        }
        for (g in genres) if (g == "Family") out += FAMILY else out += "g:$g"
        if ("g:Animation" in out) out += FAMILY
        val year = f?.year ?: item.year
        if (year != null && year in 1900..nowYear + 1) {
            if (year >= nowYear - 1) out += NEW
            out += decadeOf(year)
        }
        val where = (item.providerCategory ?: "") + " " + (item.plexLibrary ?: "")
        if (isFourK(where) || isFourK(item.name)) out += FOUR_K
        if (item.seasonKey in christmas || isChristmas(item.name)) out += CHRISTMAS
        if (item.seasonKey in halloween || isHalloween(item.name)) out += HALLOWEEN
        f?.lang?.takeIf { it.isNotBlank() && it != "xx" }?.let { out += "l:$it" }
        item.providerCategory?.takeIf { it.isNotBlank() }?.let { out += "p:$it" }
        item.plexLibrary?.let { out += "pl:$it" }
        return out
    }

    fun decadeOf(year: Int): String = if (year < 1970) "d:old" else "d:" + (year / 10 * 10)

    private fun decadeLabel(id: String): String = when (val d = id.removePrefix("d:")) {
        "old" -> "Before 1970"
        else -> d.toIntOrNull()?.let { if (it >= 2000) "${it}s" else "${it % 100}s" } ?: d
    }

    fun languageName(code: String): String =
        runCatching { Locale(code).getDisplayLanguage(Locale.UK) }.getOrNull()?.takeIf { it.isNotBlank() && it != code } ?: code.uppercase()

    /**
     * The list, in sections, from how many titles each category has. [month] 1–12: Christmas shows
     * in November and December, Halloween in October. [hidden] categories are left out.
     */
    fun build(counts: Map<String, Int>, month: Int, hidden: Set<String>, minLanguage: Int = 5): List<Cat> {
        val out = ArrayList<Cat>()
        fun add(id: String, label: String, section: String, min: Int = 1) {
            val n = counts[id] ?: 0
            if (n >= min && id !in hidden) out += Cat(id, label, section, n)
        }
        if (month == 11 || month == 12) add(CHRISTMAS, "🎄 Christmas", SEC_TOP)
        if (month == 10) add(HALLOWEEN, "🎃 Halloween", SEC_TOP)
        for (g in GENRES) add("g:$g", g, SEC_GENRES)
        add(FAMILY, "Family & kids", SEC_GENRES)
        add(NEW, "New releases", SEC_YEARS)
        counts.keys.filter { it.startsWith("d:") }
            .sortedByDescending { it.removePrefix("d:").toIntOrNull() ?: 0 }
            .forEach { add(it, decadeLabel(it), SEC_YEARS) }
        add(FOUR_K, "4K", SEC_MORE)
        counts.keys.filter { it.startsWith("pl:") }.sorted().forEach { add(it, it.removePrefix("pl:"), SEC_PLEX) }
        counts.entries.filter { it.key.startsWith("l:") }.sortedByDescending { it.value }
            .forEach { add(it.key, languageName(it.key.removePrefix("l:")), SEC_LANG, minLanguage) }
        counts.keys.filter { it.startsWith("p:") }.sortedBy { it.lowercase() }.forEach { add(it, it.removePrefix("p:"), SEC_PROVIDER) }
        return out
    }

    /**
     * "Highest rated" that favours well-known titles: a score from a handful of votes is pulled
     * towards an average, so a film rated by thousands beats one rated by twenty. [votes] null =
     * not looked up yet (counted as a few).
     */
    fun wellKnown(score: Double, votes: Int?): Double {
        if (score <= 0.0) return 0.0
        val v = (votes ?: 50).coerceAtLeast(0).toDouble()
        val m = 400.0
        val c = 6.0
        return (v * score + m * c) / (v + m)
    }
}
