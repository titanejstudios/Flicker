package com.titanejstudios.tuner.data

/**
 * Spoiler shield: your teams' matches that have started keep their score out of sight (no
 * description, no picture, no "2-1" in the title) until you've watched them.
 */
object Spoilers {
    const val HIDDEN = "🙈 Score hidden – your team's match. Watch it to see the details."

    /** "2-1", "3 – 0" (not "2024-25": a year has no word break before its last two digits). */
    private val score = Regex("(?<![\\p{N}])\\d{1,2}\\s*[-–]\\s*\\d{1,2}(?![\\p{N}])")

    fun teamsIn(title: String, teams: Set<String>): List<String> = teams.filter { SportFollow.mentions(title, it) }

    /** One key per team per day, the same for the guide listing, catch-up and the recording. */
    fun key(title: String, start: Long, teams: Set<String>): String? {
        val mine = teamsIn(title, teams)
        return if (mine.isEmpty()) null else SportFollow.dayKey(mine, start)
    }

    fun cleanTitle(title: String): String =
        title.replace(score, " v ").replace(Regex("\\s+v\\s+v\\s+"), " v ").replace(Regex("\\s{2,}"), " ").trim()

    /** True when [title] starting at [start] should be hidden now. */
    fun hides(title: String, start: Long, now: Long, teams: Set<String>, seen: Set<String>): Boolean {
        if (start > now || teams.isEmpty()) return false
        val k = key(title, start, teams) ?: return false
        return k !in seen
    }

    fun shield(p: Programme): Programme = p.copy(title = cleanTitle(p.title), desc = HIDDEN, image = null)
}
