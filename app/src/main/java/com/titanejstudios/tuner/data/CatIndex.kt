package com.titanejstudios.tuner.data

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Plex

// Flicker's own categories for Films & TV, worked out the same way on the TV, phone and Windows app.

/** A tile in a category: one of your provider's titles, or one from your Plex. */
sealed class Cell<out T> {
    class Own<out T>(val v: T) : Cell<T>()
    class Px(val e: Plex.Entry) : Cell<Nothing>()
    /** One from your Silo server. */
    class Ms(val i: MediaServer.Item) : Cell<Nothing>()
}

/**
 * Films & TV sorted into Flicker's own categories: [own] your provider's titles per category,
 * [plex] Plex titles per category that your provider doesn't have (a Plex library lists all of its own).
 */
class CatIndex<T>(
    val cats: List<SmartCategories.Cat>,
    val own: Map<String, List<T>>,
    val plex: Map<String, List<Plex.Entry>>,
    /** Plex titles your provider doesn't have, for "All". */
    val plexAll: List<Plex.Entry>,
    /** Second copies of a title you already have (same name and year): shown once, not twice. */
    val dupes: Set<T> = emptySet(),
    /** Silo titles neither your provider nor your Plex has, per category and all of them. */
    val silo: Map<String, List<MediaServer.Item>> = emptyMap(),
    val siloAll: List<MediaServer.Item> = emptyList(),
) {
    fun label(id: String): String = cats.firstOrNull { it.id == id }?.label ?: id.substringAfter(':')

    fun cells(id: String, all: List<T>): List<Cell<T>> =
        if (id == ALL_ID) (if (dupes.isEmpty()) all else all.filter { it !in dupes }).map<T, Cell<T>> { Cell.Own(it) } + plexAll.map<Plex.Entry, Cell<T>> { Cell.Px(it) } + siloAll.map<MediaServer.Item, Cell<T>> { Cell.Ms(it) }
        else own[id].orEmpty().map<T, Cell<T>> { Cell.Own(it) } + plex[id].orEmpty().map<Plex.Entry, Cell<T>> { Cell.Px(it) } + silo[id].orEmpty().map<MediaServer.Item, Cell<T>> { Cell.Ms(it) }

    companion object {
        const val ALL_ID = "All"
    }
}

/**
 * Builds (and keeps up to date) the categories for a Films or Series page: starts TMDB looking up
 * anything not known yet, reads your Plex once, and works the lists out again as facts arrive.
 * Null until the first go is ready (a second or two).
 */
fun <T> buildCatIndex(
    all: List<T>,
    plex: List<Plex.Entry>,
    isSeries: Boolean,
    nameOf: (T) -> String,
    categoryOf: (T) -> String,
    hidden: Set<String>,
    christmas: Set<String>,
    halloween: Set<String>,
    silo: List<MediaServer.Item> = emptyList(),
    factsOf: (String) -> com.titanejstudios.tuner.data.TitleFacts?,
): CatIndex<T> {
    val cal = java.util.Calendar.getInstance()
    val nowYear = cal.get(java.util.Calendar.YEAR)
    val month = cal.get(java.util.Calendar.MONTH) + 1
    // A provider's category name → genres, worked out once per category (not once per film).
    val providerGenres = HashMap<String, List<String>>()
    val own = HashMap<String, MutableList<T>>()
    val ownTitles = HashSet<String>()
    // A provider often lists the same film twice (in two of its categories, or two copies): one tile
    // per title in each category. Name + year (+ 4K, which is a different copy worth having) → the
    // categories its first copy is already in.
    val firstTags = HashMap<String, Set<String>>()
    val dupes: MutableSet<T> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    for (x in all) {
        val name = nameOf(x)
        val (t, y) = SmartCategories.parse(name)
        val year = y?.toIntOrNull()
        val norm = SmartCategories.norm(t)
        ownTitles += norm
        val item = SmartCategories.Item(
            name = name, year = year, providerCategory = categoryOf(x),
            facts = factsOf(SmartCategories.key(t, year, isSeries)),
            seasonKey = SmartCategories.key(t, null, isSeries),
        )
        val tags = SmartCategories.tagsOf(item, nowYear, christmas, halloween) { c -> providerGenres.getOrPut(c) { SmartCategories.genresIn(c) } }
        val k = norm + "|" + (year ?: "") + (if (SmartCategories.FOUR_K in tags) "|4k" else "")
        val had = firstTags[k]
        if (had == null) {
            firstTags[k] = tags
            for (tag in tags) own.getOrPut(tag) { ArrayList() }.add(x)
        } else {
            dupes += x
            val now = had as? HashSet<String> ?: HashSet(had).also { firstTags[k] = it }
            for (tag in tags) if (now.add(tag)) own.getOrPut(tag) { ArrayList() }.add(x)
        }
    }
    val plexBy = HashMap<String, MutableList<Plex.Entry>>()
    val plexAll = ArrayList<Plex.Entry>()
    val seen = HashSet<String>()
    for (e in plex) {
        val (t, _) = SmartCategories.parse(e.title)
        val norm = SmartCategories.norm(t)
        val year = e.year?.toIntOrNull()
        val item = SmartCategories.Item(
            name = t, year = year, providerCategory = null,
            facts = factsOf(SmartCategories.key(t, year, isSeries)),
            plexGenres = e.genres, plexLibrary = e.library,
            seasonKey = SmartCategories.key(t, null, isSeries),
        )
        val tags = SmartCategories.tagsOf(item, nowYear, christmas, halloween)
        val yours = norm in ownTitles
        // The same film in two Plex libraries (Films and Films 4K) shows once outside its libraries.
        val firstCopy = seen.add(norm + "|" + (e.year ?: ""))
        for (tag in tags) {
            if (tag.startsWith("pl:") || (!yours && firstCopy)) plexBy.getOrPut(tag) { ArrayList() }.add(e)
        }
        if (!yours && firstCopy) plexAll += e
    }
    // Silo's: the ones you don't already have here (each once, if two servers have it).
    val siloBy = HashMap<String, MutableList<MediaServer.Item>>()
    val siloAll = ArrayList<MediaServer.Item>()
    for (m in silo) {
        val (t, _) = SmartCategories.parse(m.name)
        val norm = SmartCategories.norm(t)
        if (norm in ownTitles || !seen.add(norm + "|" + (m.year ?: ""))) continue
        val item = SmartCategories.Item(
            name = t, year = m.year, providerCategory = null,
            facts = factsOf(SmartCategories.key(t, m.year, isSeries)),
            plexGenres = m.genres, seasonKey = SmartCategories.key(t, null, isSeries),
        )
        for (tag in SmartCategories.tagsOf(item, nowYear, christmas, halloween)) siloBy.getOrPut(tag) { ArrayList() }.add(m)
        siloAll += m
    }
    val counts = HashMap<String, Int>()
    own.forEach { (k, v) -> counts[k] = v.size }
    plexBy.forEach { (k, v) -> counts[k] = (counts[k] ?: 0) + v.size }
    siloBy.forEach { (k, v) -> counts[k] = (counts[k] ?: 0) + v.size }
    val cats = SmartCategories.build(counts, month, hidden)
    return CatIndex(cats, own, plexBy, plexAll, dupes, siloBy, siloAll)
}

/** Categories that make good rows on the Films & TV page (seasonal first, then new, genres, family, 4K). */
fun browseRows(cats: List<SmartCategories.Cat>): List<SmartCategories.Cat> =
    cats.filter {
        it.section == SmartCategories.SEC_TOP || it.section == SmartCategories.SEC_GENRES ||
            it.id == SmartCategories.NEW || it.id == SmartCategories.FOUR_K
    }.sortedBy {
        when {
            it.section == SmartCategories.SEC_TOP -> 0
            it.id == SmartCategories.NEW -> 1
            else -> 2
        }
    }.take(20)


private val episodeCode = Regex("^(?:[Ss]\\d{1,2}\\s*[Ee]\\d{1,3}|\\d{1,2}x\\d{1,3}|[Ee]\\d{1,3})")

/**
 * "History 101 - S01E03 - The Rise of China" → "The Rise of China": the series' name and the
 * episode code off the front (the number's already shown). Falls back to "Episode 3".
 */
fun tidyEpisodeTitle(title: String, seriesName: String, number: Int): String {
    var t = title.trim()
    val name = SmartCategories.parse(seriesName).first.trim()
    if (name.isNotEmpty() && t.startsWith(name, ignoreCase = true)) t = t.substring(name.length)
    t = t.trimStart(' ', '-', '–', ':', '|', '.')
    episodeCode.find(t)?.let { t = t.substring(it.range.last + 1) }
    t = t.trimStart(' ', '-', '–', ':', '|', '.').trim()
    return t.ifEmpty { "Episode $number" }
}


private val adultWords = setOf("xxx", "porn", "erotic", "erotica", "adult", "sex", "nude", "naked", "playboy", "hentai", "upskirt", "uncensored", "softcore", "hardcore")
private val adultCats = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

/** Whole words only ("Essex" isn't "sex"), read by hand – no regex for each of thousands of titles. */
private fun hasAdultWord(text: String): Boolean {
    val lower = text.lowercase()
    if ("18+" in lower) return true
    var i = 0
    while (i < lower.length) {
        while (i < lower.length && !lower[i].isLetterOrDigit()) i++
        val start = i
        while (i < lower.length && lower[i].isLetterOrDigit()) i++
        if (i > start && lower.substring(start, i) in adultWords) return true
    }
    return false
}

/** Adult titles (by name or category) – hidden on phones unless you turn it off, always for kids. */
fun isAdultTitle(name: String, category: String): Boolean =
    adultCats.getOrPut(category) { hasAdultWord(category) } || hasAdultWord(name)

