package com.titanejstudios.tuner

import com.titanejstudios.backupguide.BackupGuideCore
import com.titanejstudios.tuner.data.Database
import com.titanejstudios.tuner.data.GuideWork
import com.titanejstudios.tuner.data.GuideWork.Why
import com.titanejstudios.tuner.data.MemoryWatch
import com.titanejstudios.tuner.data.Programme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** TV guide updates: one at a time, making way for a film, and carrying on where they stopped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GuideWorkTest {
    private fun why(
        auto: Boolean = true, extra: Boolean = true, evenIfWatching: Boolean = false, android: Boolean = false,
        asked: Boolean = false, watching: Boolean = false, tight: Boolean = false,
    ) = GuideWork.reason(auto, extra, evenIfWatching, android, asked, watching, tight)

    @Test
    fun whenAnUpdateStops() {
        assertEquals(null, why())
        assertEquals(Why.WATCHING, why(watching = true))
        assertEquals(Why.MEMORY, why(tight = true))
        assertEquals(Why.ANDROID, why(android = true, extra = false))
        assertEquals(Why.ASKED, why(asked = true, extra = false))
        // Once started, the main guide finishes: stopping would lose all of it.
        assertEquals(null, why(extra = false, watching = true, tight = true))
        // One you asked for, or that's waited hours, carries on while you watch.
        assertEquals(null, why(auto = false, watching = true))
        assertEquals(null, why(evenIfWatching = true, watching = true))
    }

    @Test
    fun memoryLimit() {
        val mb = 1_048_576L
        assertTrue(MemoryWatch.heapTight(379 * mb, 384 * mb)) // FLICKER-N
        assertFalse(MemoryWatch.heapTight(238 * mb, 384 * mb))
        assertFalse(MemoryWatch.heapTight(0, 0))
    }

    @Test
    fun onlyOneAtATime() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val first = thread { GuideWork.alone(asked = false) { started.countDown(); finish.await(10, TimeUnit.SECONDS) } }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        try {
            GuideWork.alone(asked = false, waitMs = 50) { fail("Two guide updates at once") }
            fail("Should have said it was busy")
        } catch (e: GuideWork.Stopped) {
            assertEquals(Why.BUSY, e.why)
        } finally {
            finish.countDown()
            first.join(10_000)
        }
        assertEquals("ran", GuideWork.alone(asked = true) { "ran" })
    }

    @Test
    fun stoppedGuideKeepsTheOldOne() {
        val db = Database.get(RuntimeEnvironment.getApplication())
        val now = System.currentTimeMillis()
        fun p(title: String) = Programme(now, now + 3_600_000, title, null, null, null, null)
        fun saved() = db.loadEpg(listOf("s"), now - 1000, now + 7_200_000, emptyMap())["c"].orEmpty().map { it.title }
        db.replaceEpg("s") { add, _ -> add("c", p("Old")) }
        assertEquals(listOf("Old"), saved())
        try {
            db.replaceEpg("s") { add, _ -> add("c", p("Half")); throw GuideWork.Stopped(Why.ANDROID) }
            fail("Should have stopped")
        } catch (e: GuideWork.Stopped) {
            assertEquals(Why.ANDROID, e.why)
        }
        assertEquals(listOf("Old"), saved())
        // And the next one works (the side tables are left clean).
        db.replaceEpg("s") { add, _ -> add("c", p("New")) }
        assertEquals(listOf("New"), saved())
    }

    private val from = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).parse("20261217100000 +0000")!!.time
    private val xml = """<tv><channel id="bbc1"><display-name>BBC One</display-name></channel>
        <programme channel="bbc1" start="20261217110000 +0000" stop="20261217120000 +0000"><title>News</title></programme></tv>"""

    private fun fill(read: MutableList<String>, skip: Set<String>, check: () -> Unit): List<String> {
        val done = ArrayList<String>()
        BackupGuideCore.fill(
            BackupGuideCore.Settings(emptyList(), emptyMap(), HashMap()),
            listOf(BackupGuideCore.Channel("1", "bbc1", "BBC One", "UK | General")), from, from + 86_400_000,
            open = { url -> read += url; xml.byteInputStream() },
            covered = { null }, add = { _, _ -> }, log = {},
            newParser = { android.util.Xml.newPullParser() }, saveChannels = { _, _ -> },
            skip = skip, check = check, isStop = { it is GuideWork.Stopped },
            onSourceDone = { done += it; doneSoFar += it },
        )
        return done
    }

    private val doneSoFar = LinkedHashSet<String>()

    @Test
    fun extraGuidesCarryOnWhereTheyStopped() {
        val read = ArrayList<String>()
        try {
            fill(read, emptySet()) { if (doneSoFar.size == 2) throw GuideWork.Stopped(Why.WATCHING) }
            fail("Should have stopped")
        } catch (e: GuideWork.Stopped) {
            assertEquals(Why.WATCHING, e.why)
        }
        assertEquals(listOf("epgtalk_uk", "freeview"), doneSoFar.toList())
        assertEquals(2, read.size)
        // The next run reads only the rest.
        read.clear()
        assertEquals(listOf("epgpw_uk", "epgshare_uk"), fill(read, doneSoFar.toSet()) {})
        assertEquals(2, read.size)
    }

    @Test
    fun stoppingMidDownloadIsNotAFailedSource() {
        val read = ArrayList<String>()
        try {
            BackupGuideCore.fill(
                BackupGuideCore.Settings(emptyList(), emptyMap(), HashMap()),
                listOf(BackupGuideCore.Channel("1", "bbc1", "BBC One", "UK | General")), from, from + 86_400_000,
                open = { url -> read += url; throw GuideWork.Stopped(Why.ANDROID) },
                covered = { null }, add = { _, _ -> }, log = { fail("Reported as a failure: $it") },
                newParser = { android.util.Xml.newPullParser() }, saveChannels = { _, _ -> },
                isStop = { it is GuideWork.Stopped },
                onSourceDone = { fail("$it wasn't read") },
            )
            fail("Should have stopped")
        } catch (e: GuideWork.Stopped) {
            assertEquals(1, read.size)
        }
    }
}
