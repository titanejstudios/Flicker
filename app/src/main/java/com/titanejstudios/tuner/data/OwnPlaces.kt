package com.titanejstudios.tuner.data

/**
 * Each profile's own place in your provider's films and episodes (what it's part-way through, and
 * what it's finished). There used to be one place for the whole house; these are the rules for
 * sharing that out. Shared with the Windows app.
 */
object OwnPlaces {
    /** Its part of what your devices send each other: profile name → {"r": part-way, "d": finished}. */
    const val SECTION = "resume_own"

    /** The first profile, while it's still called this, is the whole house's: it sees everybody's. */
    const val EVERYONE = "Everyone"

    fun nameKey(name: String): String = name.lowercase().trim()

    fun isEveryone(name: String?): Boolean = nameKey(name ?: EVERYONE) == nameKey(EVERYONE)

    /**
     * Whose each of [entries] is: everybody who's started it ([startedBy]: profile → "v:<film or
     * episode>" and "s:<series>"), or [fallback] when that isn't known.
     */
    fun <E> share(entries: Map<String, E>, seriesOf: (E) -> String?, startedBy: Map<String, Set<String>>, fallback: String): Map<String, Map<String, E>> {
        val out = HashMap<String, HashMap<String, E>>()
        for ((id, e) in entries) {
            // The very film or episode first: two people can be watching the same series.
            val exact = startedBy.filterValues { "v:$id" in it }.keys
            val whose = exact.ifEmpty { seriesOf(e)?.let { s -> startedBy.filterValues { "s:$s" in it }.keys }.orEmpty() }.ifEmpty { setOf(fallback) }
            for (p in whose) out.getOrPut(p) { HashMap() }[id] = e
        }
        return out
    }

    /** Everybody's together, the newest place in each. */
    fun <E> together(all: Collection<Map<String, E>>, at: (E) -> Long): Map<String, E> {
        val out = HashMap<String, E>()
        for (m in all) for ((id, e) in m) if (out[id]?.let { at(it) >= at(e) } != true) out[id] = e
        return out
    }

    /** Finished lists together: the latest time for each. */
    fun finished(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
        val out = HashMap(a)
        for ((id, t) in b) if ((out[id] ?: 0L) < t) out[id] = t
        return out
    }
}
