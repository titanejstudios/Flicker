package com.titanejstudios.tuner.data

import com.titanejstudios.tuner.integrations.Plex

/** A Films or Series page's titles (adult ones left out where they should be), and the newest of them. */
class ShownTitles<T>(val all: List<T>, val recent: List<T>)

/**
 * What the Films page (and the Series page) worked out last time, so going back to it is quick.
 * Each part is only used again for exactly the list, profile and settings it was worked out from.
 */
class BrowseMemory {
    private class Kept(val from: Any?, val rule: Any?, val value: Any?)

    @Volatile private var titles: Kept? = null
    @Volatile private var index: Kept? = null
    @Volatile private var rows: Kept? = null
    @Volatile private var top: Kept? = null

    /** The profile's Plex titles [index] was made with. */
    @Volatile var plex: List<Plex.Entry> = emptyList(); private set

    @Suppress("UNCHECKED_CAST")
    private fun <R> Kept?.of(from: Any?, rule: Any? = null): R? = this?.takeIf { from != null && it.from === from && it.rule == rule }?.value as R?

    fun <T> titles(items: List<T>?, hideAdult: Boolean): ShownTitles<T>? = titles.of(items, hideAdult)
    fun <T> keepTitles(items: List<T>, hideAdult: Boolean, v: ShownTitles<T>) { titles = Kept(items, hideAdult, v) }

    /** The categories for [all], as [profile] sees them. */
    fun <T> index(all: List<T>, profile: String): CatIndex<T>? = index.of<Pair<CatIndex<T>, Any?>>(all, profile)?.first
    /** The categories, if everything they depend on ([key]) is the same too. */
    fun <T> index(all: List<T>, profile: String, key: List<Any?>): CatIndex<T>? = index.of<Pair<CatIndex<T>, Any?>>(all, profile)?.takeIf { it.second == key }?.first
    fun <T> keepIndex(all: List<T>, profile: String, key: List<Any?>, plex: List<Plex.Entry>, v: CatIndex<T>) {
        this.plex = plex
        index = Kept(all, profile, v to key)
    }

    fun <T> rows(index: CatIndex<T>?): Map<String, List<Cell<T>>>? = rows.of(index)
    fun <T> keepRows(index: CatIndex<T>, v: Map<String, List<Cell<T>>>) { rows = Kept(index, null, v) }

    fun <T> top(all: List<T>): List<T>? = top.of(all)
    fun <T> keepTop(all: List<T>, v: List<T>) { top = Kept(all, null, v) }

    /** Lets go of everything (the lists it was made from have gone). */
    fun clear() {
        titles = null
        index = null
        rows = null
        top = null
        plex = emptyList()
    }
}
