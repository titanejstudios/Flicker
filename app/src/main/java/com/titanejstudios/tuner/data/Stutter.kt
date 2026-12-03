package com.titanejstudios.tuner.data

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Finds the cause when the picture sticks for a moment.
 *
 * Two things are watched:
 * - The picture: every frame the player is about to show. A gap of a quarter of a second or more
 *   between frames that follow on in the video (not a pause, a skip or a new channel) is a stick.
 * - The screen thread: something is sent to it every 200 ms; if it takes over a quarter of a
 *   second to get round to it, something on it was busy.
 *
 * Each is written to the problem log with what Flicker was doing at the time ([doing]), at most a
 * few times every 10 minutes, e.g. "Picture stuck for 480 ms (live TV · busy with: saving stats;
 * screen thread held up 450 ms just before)".
 */
object Stutter {
    /** What Flicker's regular check is doing right now ("" when it isn't running). */
    @Volatile
    var doing: String = ""

    /** What's playing, for the log ("live TV", "film"…). */
    @Volatile
    var playing: String = ""

    // ---- The picture (called on the player's own thread) ----

    private var lastFrameNs = 0L
    private var lastPtsUs = 0L

    /** A frame is about to be shown. */
    fun onFrame(presentationUs: Long, releaseNs: Long) {
        val prevNs = lastFrameNs
        val prevPts = lastPtsUs
        lastFrameNs = releaseNs
        lastPtsUs = presentationUs
        if (prevNs == 0L) return
        val gapMs = (releaseNs - prevNs) / 1_000_000L
        val videoGapMs = (presentationUs - prevPts) / 1_000L
        if (isStick(gapMs, videoGapMs)) note("Picture stuck for $gapMs ms", gapMs)
    }

    /** Paused, a skip, a new channel: the next frame doesn't follow on. */
    fun reset() {
        lastFrameNs = 0L
    }

    /** A real stick: a long wait between two frames that are next to each other in the video. */
    fun isStick(gapMs: Long, videoGapMs: Long): Boolean = gapMs in 250..10_000 && videoGapMs in 0..150

    // ---- The screen thread ----

    @Volatile
    private var lastHeldMs = 0L
    @Volatile
    private var lastHeldAt = 0L
    private var watching = false

    /** Starts watching the screen thread (once). */
    fun start() {
        if (watching) return
        watching = true
        val main = Handler(Looper.getMainLooper())
        Thread({
            while (true) {
                val sent = SystemClock.uptimeMillis()
                var ranAt = 0L
                main.post { ranAt = SystemClock.uptimeMillis() }
                Thread.sleep(200)
                // Not run yet: wait until it does (up to 10 s), to see how long it was held up.
                var waited = 0
                while (ranAt == 0L && waited < 10_000) {
                    Thread.sleep(25)
                    waited += 25
                }
                val held = (if (ranAt == 0L) SystemClock.uptimeMillis() else ranAt) - sent
                // Only while something's playing (browsing has its own smoothness count).
                if (held >= 250 && playing.isNotEmpty()) {
                    lastHeldMs = held
                    lastHeldAt = SystemClock.uptimeMillis()
                    note("Screen thread held up for $held ms", held)
                }
            }
        }, "flicker-stutter").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    // ---- Writing it down ----

    private var windowStart = 0L
    private var inWindow = 0
    private var skipped = 0

    @Synchronized
    private fun note(what: String, ms: Long) {
        val now = SystemClock.uptimeMillis()
        if (now - windowStart > 10 * 60_000L) {
            if (skipped > 0) AppLog.info("Stutter: $skipped more in the last 10 minutes (not listed)")
            windowStart = now
            inWindow = 0
            skipped = 0
        }
        if (inWindow >= 6) {
            skipped++
            return
        }
        inWindow++
        val busy = doing.ifEmpty { "nothing scheduled" }
        val held = if (!what.startsWith("Screen") && now - lastHeldAt < 2_000) "; screen thread held up ${lastHeldMs} ms just before" else ""
        val on = playing.ifEmpty { "nothing playing" }
        AppLog.warn("$what ($on · busy with: $busy$held)")
    }
}
