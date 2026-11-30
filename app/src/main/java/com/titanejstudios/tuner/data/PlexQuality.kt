package com.titanejstudios.tuner.data

/**
 * How a Plex film is played away from home. Plex's own apps do the same: the original file when
 * the connection can carry it, otherwise Plex converts it to fit, stepping down if it still struggles.
 */
object PlexQuality {
    /** The qualities Plex is asked for (kbps), best first. */
    val LADDER = listOf(20_000, 12_000, 8_000, 4_000, 2_000)

    /** When there's no speed test yet: what an internet connection to a Plex server usually carries. */
    const val ASSUMED_KBPS = 15_000

    /**
     * What to try, in order: null = the original file, a number = Plex converting to that many kbps.
     * The first is played; the rest are stepped down to if the film keeps stopping.
     */
    fun plan(choice: String, local: Boolean, relay: Boolean, bitrateKbps: Int, measuredMbps: Float): List<Int?> {
        if (choice == "original" || local) return listOf(null)
        // Plex's relay only carries about 2 Mbps.
        if (relay) return listOf(1_500, 800)
        // Leave room: other people may be watching from the same server.
        val fits = if (measuredMbps > 0f) (measuredMbps * 1000 * 0.6f).toInt() else ASSUMED_KBPS
        val lower = { below: Int -> LADDER.filter { it < below } }
        return if (bitrateKbps in 1..fits) {
            listOf<Int?>(null) + lower((bitrateKbps * 0.8).toInt())
        } else {
            val start = LADDER.firstOrNull { it <= fits } ?: LADDER.last()
            listOf<Int?>(start) + lower(start)
        }
    }

    /** For the problem log and notices: "original", or "8 Mbps". */
    fun label(step: Int?): String = if (step == null) "original" else "${step / 1000} Mbps"
}
