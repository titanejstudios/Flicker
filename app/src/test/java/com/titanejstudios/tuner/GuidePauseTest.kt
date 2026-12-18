package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Database
import com.titanejstudios.tuner.data.GuideWork
import com.titanejstudios.tuner.data.GuideWork.Why
import com.titanejstudios.tuner.data.MemoryWatch
import com.titanejstudios.tuner.data.Programme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The main TV guide pausing for a film, and stopping when Flicker is closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GuidePauseTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After
    fun tidy() {
        GuideWork.watching = null
    }

    /** Says "watching" this many times, then not. */
    private fun watchingFor(times: Int): () -> Int {
        var asked = 0
        GuideWork.watching = { ++asked <= times }
        return { asked }
    }

    @Test
    fun waitsForTheFilmToFinish() {
        val asked = watchingFor(10)
        GuideWork.Run(app, auto = true).pauseWhileWatching(stepMs = 1)
        assertTrue("Didn't wait", asked() > 10)
        assertTrue(!GuideWork.watchingNow())
    }

    @Test
    fun oneYouAskedForDoesNotWait() {
        GuideWork.watching = { true }
        GuideWork.Run(app, auto = false).pauseWhileWatching(stepMs = 1)
        GuideWork.Run(app, auto = true, evenIfWatching = true).pauseWhileWatching(stepMs = 1)
    }

    @Test
    fun closingFlickerStopsIt() {
        GuideWork.watching = { true }
        var checks = 0
        try {
            GuideWork.Run(app, auto = true, closed = { ++checks > 3 }).pauseWhileWatching(stepMs = 1)
            fail("Should have stopped")
        } catch (e: GuideWork.Stopped) {
            assertEquals(Why.CLOSED, e.why)
        }
    }

    @Test
    fun stoppingBetweenBatchesKeepsTheOldGuide() {
        val db = Database.get(app)
        val now = System.currentTimeMillis()
        fun p(i: Int, title: String) = Programme(now + i, now + 3_600_000 + i, title, null, null, null, null)
        fun saved() = db.loadEpg(listOf("p"), now - 1000, now + 7_200_000, emptyMap())["c"].orEmpty().map { it.title }.distinct()
        db.replaceEpg("p") { add, _ -> add("c", p(0, "Old")) }
        try {
            db.replaceEpg("p", { throw GuideWork.Stopped(Why.CLOSED) }) { add, _ -> repeat(5_000) { add("c", p(it, "Half")) } }
            fail("Should have stopped")
        } catch (e: GuideWork.Stopped) {
            assertEquals(Why.CLOSED, e.why)
        }
        assertEquals(listOf("Old"), saved())
        // Pausing part-way loses nothing.
        var pauses = 0
        db.replaceEpg("p", { pauses++ }) { add, _ -> repeat(9_000) { add("c", p(it, "New")) } }
        assertEquals(2, pauses)
        assertEquals(listOf("New"), saved())
    }

    @Test
    fun countsCopiesOfFlicker() {
        val a = Any()
        val before = MemoryWatch.copiesAlive()
        MemoryWatch.noteCopy(a)
        assertTrue(MemoryWatch.copiesAlive() >= 1)
        assertTrue(MemoryWatch.copiesAlive() <= before + 1)
        assertTrue(a.hashCode() == a.hashCode()) // still held here
    }
}
