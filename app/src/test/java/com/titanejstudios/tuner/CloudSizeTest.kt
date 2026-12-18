package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.TvSync
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The sync file in your Google Drive stays small, and nothing's lost here for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CloudSizeTest {
    /** [n] ratings, "f:Film 0" the oldest. */
    private fun ratings(n: Int) = JSONObject().apply {
        for (i in 0 until n) put("f:Film $i", JSONArray(listOf(7.1, "IMDb", 1_000L + i, "PG", 0L)))
    }.toString()

    @Test
    fun onlyTheNewestRatingsAreSent() {
        val cut = JSONObject(LinkSync.newestRatings(ratings(6_000)))
        assertEquals(LinkSync.CLOUD_RATINGS, cut.length())
        assertTrue(cut.has("f:Film 5999"))
        assertFalse(cut.has("f:Film 0"))
        // A few: sent as they are.
        val few = ratings(20)
        assertSame(few, LinkSync.newestRatings(few))
    }

    @Test
    fun thisDeviceKeepsAllOfItsOwn() {
        val store = Store(RuntimeEnvironment.getApplication())
        store.vodRatings = ratings(6_000)
        val snap = LinkSync.snapshot(store)
        LinkSync.slimForCloud(snap)
        val sent = JSONObject(snap.getJSONObject("sections").getJSONObject(LinkSync.RATINGS).getString("data"))
        assertEquals(LinkSync.CLOUD_RATINGS, sent.length())
        assertEquals(6_000, JSONObject(store.vodRatings!!).length())
    }

    @Test
    fun newRatingsStillArrive() {
        val store = Store(RuntimeEnvironment.getApplication())
        store.vodRatings = null
        fun from(text: String) = JSONObject().put("sections", JSONObject().put(LinkSync.RATINGS, JSONObject().put("data", text)))
        assertTrue(LinkSync.RATINGS in LinkSync.apply(store, from(ratings(3))))
        // The same again: nothing new.
        assertFalse(LinkSync.RATINGS in LinkSync.apply(store, from(ratings(3))))
        assertTrue(LinkSync.RATINGS in LinkSync.apply(store, from(ratings(4))))
        assertEquals(4, JSONObject(store.vodRatings!!).length())
    }

    @Test
    fun onlyTheUsefulPartsAreKept() {
        val snap = JSONObject()
            .put("sections", JSONObject()
                .put(LinkSync.PROFILES, JSONObject().put("list", JSONArray(listOf(JSONObject().put("name", "Kids")))))
                .put(TvSync.FAVOURITES, JSONObject().put("data", JSONObject()))
                .put(LinkSync.RATINGS, JSONObject().put("data", ratings(50))))
            .put("kidsweek", JSONObject().put("k1", JSONObject().put("stats", "x")))
        val kept = LinkSync.partsToKeep(snap)
        assertEquals("Kids", kept.getJSONObject("sections").getJSONObject(LinkSync.PROFILES).getJSONArray("list").getJSONObject(0).getString("name"))
        assertTrue(kept.getJSONObject("sections").has(TvSync.FAVOURITES))
        assertFalse(kept.getJSONObject("sections").has(LinkSync.RATINGS))
        assertEquals("x", kept.getJSONObject("kidsweek").getJSONObject("k1").getString("stats"))
        // Its own copy: what's done to the snapshot afterwards doesn't reach it.
        snap.getJSONObject("sections").remove(TvSync.FAVOURITES)
        assertTrue(kept.getJSONObject("sections").has(TvSync.FAVOURITES))
    }
}
