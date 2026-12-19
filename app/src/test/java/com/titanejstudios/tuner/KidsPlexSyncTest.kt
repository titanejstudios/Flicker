package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.LinkSync
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Plex libraries kids may see, shared between devices: the latest choice wins, "none" included. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class KidsPlexSyncTest {
    private val store by lazy { Store(RuntimeEnvironment.getApplication()) }

    private fun choose(ids: Set<String>, at: Long) {
        store.plexKidsSections = ids
        store.setSyncStamp(LinkSync.PLEX_KIDS, at)
    }

    /** Another device's copy; [at] null = a version that didn't date the choice. */
    private fun from(ids: List<String>, at: Long?, profilesAt: Long = 0L): JSONObject {
        val p = JSONObject().put("at", profilesAt).put("plex_kids", JSONArray(ids))
        if (at != null) p.put("plex_kids_at", at)
        return JSONObject().put("sections", JSONObject().put(LinkSync.PROFILES, p))
    }

    @Test
    fun untickingThemAllStays() {
        choose(emptySet(), 200)
        LinkSync.apply(store, from(listOf("srv/1"), 100))
        assertEquals(emptySet<String>(), store.plexKidsSections)
        // Nor does a device on an older version bring them back.
        LinkSync.apply(store, from(listOf("srv/1"), null, profilesAt = 900))
        assertEquals(emptySet<String>(), store.plexKidsSections)
    }

    @Test
    fun untickingThemAllReachesTheOtherDevice() {
        choose(setOf("srv/1"), 100)
        assertTrue(LinkSync.PROFILES in LinkSync.apply(store, from(emptyList(), 200)))
        assertEquals(emptySet<String>(), store.plexKidsSections)
        assertEquals(200L, store.syncStamp(LinkSync.PLEX_KIDS))
    }

    @Test
    fun aDeviceThatNeverChoseDoesntClearThem() {
        choose(setOf("srv/1"), 100)
        LinkSync.apply(store, from(emptyList(), 0, profilesAt = 900))
        assertEquals(setOf("srv/1"), store.plexKidsSections)
    }

    @Test
    fun choicesFromBeforeTheyWereDatedStillCross() {
        LinkSync.apply(store, from(listOf("srv/1", "srv/2"), null))
        assertEquals(setOf("srv/1", "srv/2"), store.plexKidsSections)
    }
}
