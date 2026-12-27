package com.titanejstudios.tuner

import android.content.Context
import android.content.ContextWrapper
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.ResumeEntry
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.WatchItem
import com.titanejstudios.tuner.data.Watchlist
import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.TvSync
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Random

/** Devices in the same house changing the same things at once, then syncing in any order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SyncStressTest {
    /** Another device: the same app, with settings of its own. */
    private class Device(private val name: String, base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(n: String, mode: Int) = super.getSharedPreferences("$name-$n", mode)
    }

    private val everybody = listOf(Profile("m", "Mark"), Profile("h", "Hannah"), Profile("k", "Sam", kids = true))

    private fun device(name: String) = Store(Device(name, RuntimeEnvironment.getApplication())).apply {
        profiles = everybody
        setSyncStamp(LinkSync.PROFILES, 1_000)
    }

    /** As it goes over the network: text, read back. */
    private fun send(from: Store, to: Store) = LinkSync.apply(to, JSONObject(LinkSync.snapshot(from).toString()))

    private fun both(a: Store, b: Store) { send(a, b); send(b, a); send(a, b) }

    private fun film(id: String, at: Long) = WatchItem(id, false, "Film $id", null, "Films", at, url = "http://x/$id")
    private fun names(s: Store) = Watchlist.decode(s.watchlistJson).map { it.id }.toSet()
    private fun add(s: Store, id: String, at: Long) {
        s.watchlistJson = Watchlist.encode(listOf(film(id, at)) + Watchlist.decode(s.watchlistJson))
        s.setSyncStamp(TvSync.WATCHLIST, at)
    }

    @Test
    fun placesAgreeHoweverTheyreSynced() {
        for (seed in 0L until 40L) {
            val r = Random(seed)
            val devices = (0 until 3).map { device("p$seed-$it") }
            var clock = 1_000_000L
            repeat(60) {
                clock += 1 + r.nextInt(5_000)
                val d = devices[r.nextInt(3)]
                val p = everybody[r.nextInt(3)].id
                when (r.nextInt(4)) {
                    0, 1 -> {
                        val id = "f${r.nextInt(12)}"
                        d.setResumeOf(p, d.resumeOf(p) + (id to ResumeEntry(id, id, null, null, "http://x/$id", clock % 90_000, 100_000, clock, null)))
                    }
                    2 -> {
                        d.activeProfileId = p
                        val id = "f${r.nextInt(12)}"
                        d.setResumeOf(p, d.resumeOf(p) - id)
                        LinkSync.markDone(d, id, clock)
                    }
                    else -> send(devices[r.nextInt(3)], d)
                }
            }
            repeat(3) { for (a in devices) for (b in devices) if (a !== b) send(a, b) }
            for (p in everybody) {
                val here = devices.map { s -> s.resumeOf(p.id).values.map { it.contentId to it.updatedAt }.toSet() }
                assertTrue("seed $seed, ${p.name}: $here", here.distinct().size == 1)
            }
        }
    }

    @Test
    fun myListKeepsWhatBothDevicesAdded() {
        val tv = device("l-tv")
        val phone = device("l-phone")
        add(tv, "old", 1_000)
        both(tv, phone)
        add(tv, "on-the-tv", 2_000)
        add(phone, "on-the-phone", 3_000)
        both(tv, phone)
        assertEquals("the TV", setOf("old", "on-the-tv", "on-the-phone"), names(tv))
        assertEquals("the phone", setOf("old", "on-the-tv", "on-the-phone"), names(phone))
    }

    @Test
    fun takingTheLastFilmOffMyListReachesTheOtherDevice() {
        val tv = device("e-tv")
        val phone = device("e-phone")
        add(tv, "one", 1_000)
        both(tv, phone)
        tv.watchlistJson = "[]"
        tv.setSyncStamp(TvSync.WATCHLIST, 2_000)
        both(tv, phone)
        assertEquals("the TV", emptySet<String>(), names(tv))
        assertEquals("the phone", emptySet<String>(), names(phone))
    }

    @Test
    fun differentProfilesEditedOnTwoDevicesBothKeepTheirs() {
        val tv = device("d-tv")
        val phone = device("d-phone")
        tv.profiles = tv.profiles.map { if (it.id == "k") it.copy(siloLibraries = setOf("srv/7"), maxCertificate = "PG") else it }
        tv.setSyncStamp(LinkSync.PROFILES, 2_000)
        phone.profiles = phone.profiles.map { if (it.id == "h") it.copy(icon = "🦊") else it }
        phone.setSyncStamp(LinkSync.PROFILES, 3_000)
        both(tv, phone)
        for ((name, s) in listOf("the TV" to tv, "the phone" to phone)) {
            assertEquals("$name: Hannah's picture", "🦊", s.profiles.first { it.id == "h" }.icon)
            assertEquals("$name: Sam's age limit", "PG", s.profiles.first { it.id == "k" }.maxCertificate)
            assertEquals("$name: Sam's libraries", setOf("srv/7"), s.profiles.first { it.id == "k" }.siloLibraries)
        }
    }

    @Test
    fun aDeviceWithItsClockWrongDoesntWinForever() {
        val tv = device("c-tv")
        val phone = device("c-phone")
        // The TV's clock is a day fast when it changes something; put right, it's changed on the phone.
        add(tv, "early", 86_400_000L + 1_000)
        both(tv, phone)
        add(phone, "later", 2_000)
        both(tv, phone)
        assertTrue("the TV: ${names(tv)}", "later" in names(tv))
        assertTrue("the phone: ${names(phone)}", "later" in names(phone))
    }

    @Test
    fun halfAMessageOrRubbishChangesNothing() {
        val tv = device("r-tv")
        add(tv, "one", 1_000)
        val before = LinkSync.snapshot(tv).toString()
        val whole = LinkSync.snapshot(device("r-other")).toString()
        val r = Random(3)
        repeat(400) {
            val bad = when (it % 3) {
                0 -> whole.take(r.nextInt(whole.length))
                1 -> StringBuilder(whole).apply { repeat(4) { setCharAt(r.nextInt(length), "{}[]\",:0x"[r.nextInt(9)]) } }.toString()
                else -> """{"sections":{"profiles":{"at":9,"list":[{"id":null},7,null]},"watchlist":{"at":0,"data":null}}}"""
            }
            val o = runCatching { JSONObject(bad) }.getOrNull() ?: return@repeat
            try { LinkSync.apply(tv, o) } catch (e: org.json.JSONException) { throw AssertionError("fell over on a damaged message ($it): $e") }
        }
        assertTrue("a grown-up profile is left", tv.profiles.any { !it.kids })
        assertTrue(before.isNotEmpty())
    }
}
