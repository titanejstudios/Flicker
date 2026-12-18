package com.titanejstudios.tuner.data

import android.content.Context
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * Keeps TV guide updates out of each other's way, and out of the way of what you're watching.
 *
 * Updates start in two places: the app (when it's open) and the overnight job, which also runs later
 * if the TV was off at 4am. They used to overlap – and Android stops a background job after about 10
 * minutes and starts it again, while the old one carried on – until Flicker ran out of memory in the
 * middle of a film (Sentry FLICKER-N). Now only one runs at a time, and a long one asks [check]
 * every so often whether it should stop. What's done is remembered, so the next one carries on.
 */
object GuideWork {
    enum class Why(val text: String) {
        ANDROID("Android stopped it"),
        ASKED("you asked for an update"),
        WATCHING("you're watching something"),
        MEMORY("Flicker is short of memory"),
        BUSY("another guide update is still running"),
        CLOSED("Flicker was closed"),
    }

    /** Thrown to stop an update part-way: not a failure, it carries on from there next time. */
    class Stopped(val why: Why) : Exception("stopped for now: ${why.text}")

    /** Whether something's playing on screen (set by the app while it's open). */
    @Volatile var watching: (() -> Boolean)? = null
    fun watchingNow(): Boolean = runCatching { watching?.invoke() }.getOrNull() ?: false

    private val lock = ReentrantLock(true)
    /** Updates you asked for that are waiting for an automatic one to make way. */
    private val asking = AtomicInteger(0)

    /** Runs [block] as the only guide update. One you [asked] for has an automatic one make way. */
    fun <T> alone(asked: Boolean, waitMs: Long = if (asked) 180_000L else 20_000L, block: () -> T): T {
        if (asked) asking.incrementAndGet()
        val mine = try {
            lock.tryLock(waitMs, TimeUnit.MILLISECONDS)
        } finally {
            if (asked) asking.decrementAndGet()
        }
        if (!mine) throw Stopped(Why.BUSY)
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /**
     * Why an update should stop here, or null to carry on. The main guide ([extra] false) is short
     * and the one that matters, so once started it only makes way for Android or for you (it pauses
     * for a film instead, see [Run.pauseWhileWatching]). The extra
     * guides take many minutes: they also stop for a film or when memory's short.
     */
    fun reason(auto: Boolean, extra: Boolean, evenIfWatching: Boolean, android: Boolean, asked: Boolean, watching: Boolean, tight: Boolean): Why? = when {
        android -> Why.ANDROID
        auto && asked -> Why.ASKED
        extra && auto && watching && !evenIfWatching -> Why.WATCHING
        extra && tight -> Why.MEMORY
        else -> null
    }

    /** What one update is allowed to do, and how it's told to stop. */
    class Run(
        private val context: Context,
        /** Started by itself (not by you). */
        val auto: Boolean,
        /** It's already waited hours for you to finish watching. */
        private val evenIfWatching: Boolean = false,
        /** Android has told the background job to stop. */
        private val androidStopped: () -> Boolean = { false },
        /** The Flicker that started it has been closed: an automatic one stops, so it can be let go of. */
        private val closed: () -> Boolean = { false },
    ) {
        private var pausedMs = 0L

        /**
         * Waits here while something's playing (the main guide, which can't stop without losing what
         * it's read). Only call it with nothing of the database's held. Gives up waiting after three
         * hours in all; throws [Stopped] as [check] does.
         */
        fun pauseWhileWatching(stepMs: Long = 1_000L) {
            check(extra = false)
            if (!auto || evenIfWatching || !watchingNow() || pausedMs >= MAX_PAUSE_MS) return
            AppLog.info("TV guide update paused while you're watching")
            val text = GuideProgress.text
            GuideProgress.text = "paused while you're watching"
            try {
                while (watchingNow() && pausedMs < MAX_PAUSE_MS) {
                    Thread.sleep(stepMs)
                    pausedMs += stepMs
                    check(extra = false)
                }
            } finally {
                GuideProgress.text = text
            }
            AppLog.info("TV guide update carrying on")
        }

        /** Throws [Stopped] if the update should stop here. */
        fun check(extra: Boolean) {
            if (auto && closed()) throw Stopped(Why.CLOSED)
            reason(auto, extra, evenIfWatching, androidStopped(), asking.get() > 0, watchingNow(), extra && stillTight(context))
                ?.let { throw Stopped(it) }
        }
    }

    /** Near the memory limit, even after clearing what can be cleared. */
    private fun stillTight(context: Context): Boolean {
        if (!MemoryWatch.heapTight()) return false
        MemoryWatch.easeHeap(context)
        // What's counted includes rubbish not yet collected: give Android a moment to clear it.
        Thread.sleep(2_000)
        return MemoryWatch.heapTight()
    }

    private const val MAX_PAUSE_MS = 3 * 3600_000L
    /** Recent enough that a job starting again should carry on rather than start from scratch. */
    const val CARRY_ON_MS = 6 * 3600_000L
    /** How long a round of the extra guides counts for. */
    const val ROUND_MS = 20 * 3600_000L
}
