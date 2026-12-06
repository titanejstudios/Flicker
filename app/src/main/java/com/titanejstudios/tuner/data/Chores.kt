package com.titanejstudios.tuner.data

/**
 * Chores for screen time: jobs a child can do for extra TV minutes ("Make your bed" = 15), set per
 * kids' profile, ticked off by a grown-up, with a daily cap on what can be earned.
 */
object Chores {
    class Chore(val name: String, val minutes: Int) {
        fun encode(): String = name.replace('\t', ' ').trim() + "\t" + minutes
    }

    fun parse(lines: List<String>): List<Chore> = lines.mapNotNull { l ->
        val name = l.substringBefore('\t').trim()
        val m = l.substringAfter('\t', "").trim().toIntOrNull() ?: return@mapNotNull null
        if (name.isEmpty() || m <= 0) null else Chore(name, m.coerceIn(1, 240))
    }

    val minuteChoices = listOf(5, 10, 15, 20, 30, 45, 60)
    val capChoices = listOf(30, 60, 90, 120, 0)
    val suggestions = listOf("🛏 Make your bed", "📚 Homework done", "🍽 Clear the table", "🧸 Tidy your room", "🦷 Brush your teeth", "🐶 Feed the pet", "📖 Read for 20 minutes")

    /**
     * Minutes to give for [chore], given what's been earned today and the daily [cap]
     * (0 = no cap). 0 when the cap's already reached.
     */
    fun grant(chore: Chore, earnedToday: Int, cap: Int): Int =
        if (cap <= 0) chore.minutes else chore.minutes.coerceAtMost((cap - earnedToday).coerceAtLeast(0))

    /** Done today, as stored: "name\tminutes" lines. */
    fun earned(done: Set<String>): Int = done.sumOf { it.substringAfter('\t', "0").toIntOrNull() ?: 0 }
    fun doneNames(done: Set<String>): Set<String> = done.map { it.substringBefore('\t') }.toSet()
}
