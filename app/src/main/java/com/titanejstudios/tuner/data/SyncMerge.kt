package com.titanejstudios.tuner.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * How My list and the profiles are put together when two devices have both changed them: film by
 * film and profile by profile, so neither device's change is lost. (The TV, phone and Windows apps
 * all use this.) Things taken off are remembered with when, so they aren't put back by a device
 * that still has them.
 */
object SyncMerge {
    /** Most removed films remembered. */
    private const val KEEP_GONE = 300

    /** My list, and what's been taken off it (id → when). */
    class MyList(val items: List<WatchItem>, val gone: Map<String, Long>)

    /** [item] added (or taken off, if it's there). Always later than what was known, even if another device's clock is fast. */
    fun toggle(mine: MyList, item: WatchItem, now: Long): MyList {
        val old = mine.items.firstOrNull { it.id == item.id }
        return if (old != null) MyList(mine.items.filter { it.id != item.id }, tidy(mine.gone + (item.id to maxOf(now, old.added + 1)), emptySet()))
        else MyList(listOf(item.copy(added = maxOf(now, (mine.gone[item.id] ?: 0L) + 1))) + mine.items, mine.gone - item.id)
    }

    /** Both lists together, newest first: each film as whoever changed it last left it. */
    fun myList(mine: MyList, theirs: MyList): MyList {
        val gone = newest(mine.gone, theirs.gone)
        val items = (mine.items + theirs.items).groupBy { it.id }.values.map { same -> same.maxByOrNull { it.added }!! }
            .filter { (gone[it.id] ?: -1L) < it.added }
            .sortedWith(compareByDescending<WatchItem> { it.added }.thenBy { it.id })
        return MyList(items, tidy(gone, items.map { it.id }.toSet()))
    }

    private fun tidy(gone: Map<String, Long>, here: Set<String>): Map<String, Long> =
        gone.entries.filter { it.key !in here }.sortedByDescending { it.value }.take(KEEP_GONE).associate { it.key to it.value }

    fun newest(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> =
        HashMap(a).also { out -> for ((k, v) in b) if (v > (out[k] ?: 0L)) out[k] = v }

    /** {"a": 5} as a map. */
    fun times(o: JSONObject?): Map<String, Long> = o?.keys()?.asSequence()?.associateWith { o.optLong(it) }.orEmpty()

    // ---------------- Profiles ----------------

    /**
     * A device's profiles: [list] as saved, when each was last changed ([ats], by id; null: an older
     * version, which only knows when any of them was: [at]), and the deleted ones (name → when).
     */
    class Profiles(val list: JSONArray, val ats: Map<String, Long>?, val gone: Map<String, Long>, val at: Long)

    private fun objects(a: JSONArray): List<JSONObject> = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { id(it).isNotBlank() }
    private fun id(o: JSONObject): String = if (o.isNull("id")) "" else o.optString("id")
    fun nameKey(name: String): String = name.trim().lowercase()
    private fun key(o: JSONObject): String = nameKey(o.optString("name"))

    fun same(a: JSONObject, b: JSONObject): Boolean =
        (a.keys().asSequence() + b.keys().asSequence()).toSet().all { a.opt(it)?.toString() == b.opt(it)?.toString() }

    /** When each profile was last changed, after [before] became [after] here. ([base]: when any was, for those not known.) */
    fun stamped(before: JSONArray, after: JSONArray, ats: Map<String, Long>, gone: Map<String, Long>, base: Long, now: Long): Map<String, Long> {
        val had = objects(before).associateBy { id(it) }
        return objects(after).associate { p ->
            val was = had[id(p)]
            val known = ats[id(p)] ?: if (was == null) 0L else base
            id(p) to if (was != null && same(was, p)) known else maxOf(now, known + 1, (gone[key(p)] ?: 0L) + 1)
        }
    }

    /**
     * [mine] with whatever's newer in [theirs], profile by profile (matched by id, else by name).
     * [untouched]: this device has only the profile it started with, so it takes theirs. Null if
     * that would leave no grown-up's profile.
     */
    fun profiles(mine: Profiles, theirs: Profiles, untouched: Boolean): Profiles? {
        val here = objects(mine.list)
        val gone = newest(mine.gone, theirs.gone)
        fun myAt(o: JSONObject): Long = mine.ats?.get(id(o)) ?: if (untouched) -1L else mine.at
        fun theirAt(o: JSONObject): Long =
            if (theirs.ats != null) theirs.ats[id(o)] ?: theirs.at
            // An older version: all of them, or none.
            else if (theirs.at > mine.at || untouched) theirs.at else -2L

        class Entry(val o: JSONObject, val at: Long)
        val out = LinkedHashMap<String, Entry>()
        val matched = HashSet<String>()
        for (t in objects(theirs.list)) {
            val local = here.firstOrNull { id(it) == id(t) } ?: here.firstOrNull { key(it) == key(t) }
            val at = theirAt(t)
            if (local != null) {
                if (!matched.add(id(local))) continue
                out[id(local)] = if (at > myAt(local)) Entry(JSONObject(t.toString()).put("id", id(local)), at) else Entry(local, myAt(local))
            } else if (at > 0L || (untouched && at == 0L)) out.getOrPut(id(t)) { Entry(t, at) }
        }
        for (m in here) {
            if (id(m) in out || out.values.any { key(it.o) == key(m) }) continue
            out[id(m)] = Entry(m, myAt(m))
        }
        // Deleted since it was last changed, on whichever device.
        val left = out.filterValues { (gone[key(it.o)] ?: -1L) <= it.at || gone[key(it.o)] == null }
        if (left.values.none { !it.o.optBoolean("kids") }) return null
        // In the order of whoever changed theirs last.
        val order = if (theirs.at > mine.at || untouched) left.keys.toList() else here.map { id(it) }.filter { it in left }.let { mineFirst -> mineFirst + left.keys.filter { it !in mineFirst } }
        return Profiles(
            JSONArray().apply { order.forEach { put(left.getValue(it).o) } },
            order.associateWith { maxOf(0L, left.getValue(it).at) },
            gone, maxOf(mine.at, theirs.at),
        )
    }

    fun sameProfiles(a: JSONArray, b: JSONArray): Boolean {
        val x = objects(a)
        val y = objects(b)
        return x.size == y.size && x.indices.all { same(x[it], y[it]) }
    }
}
