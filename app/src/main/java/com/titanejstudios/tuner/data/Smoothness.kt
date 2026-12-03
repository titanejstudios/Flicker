package com.titanejstudios.tuner.data

/**
 * How smooth each screen is: Android reports every frame drawn, and whether it was late (a
 * stutter). Counted per screen and written to the problem log every 15 minutes of use, e.g.
 * "Smoothness: Guide 6% late (of 2,400 frames) · Home 1% · Player 0%" – so the screens that really
 * stutter on a box can be fixed, rather than guessed at.
 */
object Smoothness {
    @Volatile var screen: String = "Home"

    private class Count {
        var frames = 0
        var late = 0
    }

    private val counts = HashMap<String, Count>()
    private var since = System.currentTimeMillis()

    /** Every frame (on the screen's own thread, so kept tiny). */
    fun onFrame(late: Boolean) {
        val c = counts.getOrPut(screen) { Count() }
        c.frames++
        if (late) c.late++
        if (System.currentTimeMillis() - since >= 15 * 60_000L) flush()
    }

    /** Writes what's been counted (also when Flicker goes into the background). */
    fun flush() {
        since = System.currentTimeMillis()
        val line = summary(counts.mapValues { it.value.frames to it.value.late })
        counts.clear()
        if (line != null) AppLog.info("Smoothness: $line")
    }

    /** "Guide 6% late (of 2,400 frames) · Home 1% (of 900)", worst first; null if too little to tell. */
    fun summary(byScreen: Map<String, Pair<Int, Int>>): String? {
        val worth = byScreen.filter { it.value.first >= 120 }
        if (worth.isEmpty()) return null
        return worth.entries.sortedByDescending { it.value.second.toDouble() / it.value.first }
            .joinToString(" · ") { (name, v) ->
                val pct = Math.round(v.second * 100.0 / v.first)
                "$name $pct% late (of " + "%,d".format(java.util.Locale.UK, v.first) + " frames)"
            }
    }
}
