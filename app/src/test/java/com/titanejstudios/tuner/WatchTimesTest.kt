package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.WatchStats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WatchTimesTest {
    private fun at(h: Int, m: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 16, h, m, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun recordsAndUpdatesASitting() {
        var json = WatchStats.putSitting("{}", at(7, 2), at(7, 30), "Bluey")
        json = WatchStats.putSitting(json, at(7, 2), at(8, 25), "Bluey")
        json = WatchStats.putSitting(json, at(16, 10), at(17, 20), "Trolls")
        val arr = JSONObject(json).getJSONObject(WatchStats.dayKey(at(7, 2))).getJSONArray("s")
        assertEquals(2, arr.length())
        assertEquals(at(8, 25) / 1000, arr.getJSONObject(0).getLong("b"))
    }

    @Test
    fun joinsShortPausesAndKeepsOrder() {
        var json = "{}"
        json = WatchStats.putSitting(json, at(16, 10), at(17, 0), "Trolls")
        json = WatchStats.putSitting(json, at(7, 2), at(7, 40), "Bluey")
        // A two-minute pause: the same sitting.
        json = WatchStats.putSitting(json, at(7, 42), at(8, 25), "Bluey")
        // Under a minute: left out.
        json = WatchStats.putSitting(json, at(9, 0), at(9, 0) + 30_000, "Zapping")
        val list = WatchStats.sittings(JSONObject(json).getJSONObject(WatchStats.dayKey(at(7, 2))).getJSONArray("s"), 19)
        assertEquals(listOf("Bluey", "Trolls"), list.map { it.title })
        assertEquals(at(7, 2), list[0].startMs)
        assertEquals(at(8, 25), list[0].endMs)
        assertFalse(list[0].late)
        assertEquals("7:02–8:25am", WatchStats.spanText(list[0].startMs, list[0].endMs))
        assertEquals("11:50am–12:30pm", WatchStats.spanText(at(11, 50), at(12, 30)))
    }

    @Test
    fun lateIsAfterBedtime() {
        val json = WatchStats.putSitting("{}", at(18, 30), at(19, 20), "Spidey")
        val list = WatchStats.sittings(JSONObject(json).getJSONObject(WatchStats.dayKey(at(18, 30))).getJSONArray("s"), 19)
        assertTrue(list.single().late)
    }

    @Test
    fun devicesAddUpWithoutDoubles() {
        val tv = WatchStats.tagDevice(WatchStats.putSitting("{}", at(7, 2), at(8, 0), "Bluey"), "Living Room TV")
        val stick = WatchStats.tagDevice(WatchStats.putSitting("{}", at(16, 0), at(17, 0), "Trolls"), "Mark's 4th Fire TV")
        // The same TV's again (from the cloud) – counted once.
        val all = WatchStats.merge(WatchStats.merge(tv, stick), tv)
        val list = WatchStats.sittings(JSONObject(all).getJSONObject(WatchStats.dayKey(at(7, 2))).getJSONArray("s"), 19)
        assertEquals(listOf("Living Room TV", "Mark's 4th Fire TV"), list.map { it.device })
    }

    @Test
    fun busiestHoursForOlderDays() {
        val h = mapOf(7 to 1800L, 8 to 1200L, 12 to 120L, 16 to 3000L, 17 to 900L)
        assertEquals("Mostly 7–9am and 4–6pm", WatchStats.busyHours(h))
        assertEquals("Mostly 11am–1pm", WatchStats.busyHours(mapOf(11 to 600L, 12 to 600L)))
        assertEquals("Mostly 8pm–midnight", WatchStats.busyHours((20..23).associateWith { 900L }))
        assertNull(WatchStats.busyHours(mapOf(9 to 60L)))
    }
}
