package com.titanejstudios.tuner.data

/**
 * The channels you settled on, newest first – what ▶ goes back to, and the Recent channels strip.
 * A channel only joins after [SETTLED_MS], so ones you passed while surfing don't get in the way.
 */
object ChannelTrail {
    /** How long a channel has to be on before it counts as watched. */
    const val SETTLED_MS = 10_000L

    /** The strip shows this many. */
    const val SHOWN = 8

    /** A few more than are shown, as some may since have been locked or gone from the playlist. */
    private const val KEEP = 20

    fun add(trail: List<String>, id: String): List<String> = (listOf(id) + trail.filter { it != id }).take(KEEP)

    /**
     * The channel to flip back to: the last one settled on that isn't the one playing. [recents]
     * (which has surfed-past channels too) only helps when there's nothing better.
     */
    fun previous(trail: List<String>, recents: List<String>, usable: (String) -> Boolean): String? =
        trail.firstOrNull(usable) ?: recents.firstOrNull(usable)

    fun shown(trail: List<String>, usable: (String) -> Boolean): List<String> =
        trail.asSequence().filter(usable).take(SHOWN).toList()
}
