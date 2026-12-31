package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.OwnPlaces
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.ResumeEntry
import com.titanejstudios.tuner.data.SearchPlaces
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloTitles
import com.titanejstudios.tuner.integrations.TvSync
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Each profile has its own place in the provider's films, and search lists things under where they are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OwnPlacesTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var store: Store
    private val mark = Profile(Store.MAIN_PROFILE, "Mark")
    private val hannah = Profile("h", "Hannah")

    @Before
    fun start() {
        store = Store(app)
        store.profiles = listOf(mark, hannah)
        store.activeProfileId = mark.id
    }

    private fun at(id: String, pos: Long, updated: Long, series: String? = null) = ResumeEntry(id, "T$id", null, null, "http://x/$id", pos, 100_000, updated, series)
    private fun one(e: ResumeEntry) = mapOf(e.contentId to e)
    private fun places(s: Store, p: Profile) = s.resumeOf(p.id).mapValues { it.value.positionMs }

    /** A backup from before (the one list for everybody). */
    private fun oldList(vararg e: ResumeEntry, done: Map<String, Long> = emptyMap()) {
        fun text(v: String) = JSONObject().put("t", "s").put("v", v)
        val a = JSONArray().apply { e.forEach { put(TvSync.resumeToJson(it)) } }
        store.importBackup(
            JSONObject().put("app", "Flicker").put("settings", JSONObject().put("resume", text(a.toString())).put("resume_done", text(JSONObject(done.mapValues { it.value.toString() }).toString()))).toString(),
        )
    }

    @Test
    fun eachHasTheirOwnPlace() {
        store.resume = one(at("f", 10, 1))
        store.activeProfileId = hannah.id
        assertTrue(store.resume.isEmpty())
        store.resume = one(at("f", 90, 2))
        LinkSync.markDone(store, "g", 5)
        store.activeProfileId = mark.id
        assertEquals(10L, store.resume["f"]!!.positionMs)
        assertTrue(store.resumeDone.isEmpty())
    }

    @Test
    fun theOldListIsSharedOutByWhoStartedWhat() {
        store.setStarted(hannah.id, setOf("v:f", "s:show"))
        store.setStarted(mark.id, setOf("v:both"))
        store.setStarted(hannah.id, setOf("v:f", "s:show", "v:both"))
        oldList(at("f", 1, 1), at("e1", 2, 2, "show"), at("both", 3, 3), at("nobody", 4, 4), done = mapOf("seen" to 9L))
        assertEquals(setOf("f", "e1", "both"), store.resumeOf(hannah.id).keys)
        // Can't be told: the first profile's, so nothing's lost.
        assertEquals(setOf("both", "nobody"), store.resumeOf(mark.id).keys)
        assertEquals(setOf("seen"), store.resumeDoneOf(hannah.id).keys)
        assertEquals(setOf("seen"), store.resumeDoneOf(mark.id).keys)
    }

    @Test
    fun everyoneSeesTheLotUntilItsRenamed() {
        store.setResumeOf(hannah.id, one(at("f", 5, 5)))
        store.profiles = listOf(mark.copy(name = "Everyone"), hannah)
        assertEquals(setOf("f"), store.resume.keys)
        // Saving Everyone's list doesn't make Hannah's film Everyone's.
        store.resume = store.resume + one(at("own", 7, 7))
        assertEquals(setOf("own"), store.resumeOf(mark.id).keys)
        store.profiles = listOf(mark, hannah)
        assertEquals(setOf("own"), store.resume.keys)
    }

    @Test
    fun placesSyncToTheSamePersonAndFinishingIsTheirsToo() {
        store.setResumeOf(mark.id, one(at("f", 10, 10)))
        store.setResumeOf(hannah.id, one(at("f", 20, 20)))
        store.setResumeDoneOf(hannah.id, mapOf("g" to "30"))
        val sent = JSONObject(LinkSync.snapshot(store).toString())
        // The other TV: other ids, the same names. Mark's further on there, and part-way through what Hannah's finished.
        val there = Store(app)
        there.setResumeOf(mark.id, mapOf("f" to at("f", 50, 50), "g" to at("g", 1, 1)))
        there.setResumeOf(hannah.id, one(at("g", 2, 2)))
        there.setResumeDoneOf(hannah.id, emptyMap())
        assertTrue(LinkSync.applyPlaces(there, sent.getJSONObject("sections")))
        assertEquals(mapOf("f" to 50L, "g" to 1L), places(there, mark))
        assertEquals(mapOf("f" to 20L), places(there, hannah))
        assertFalse(LinkSync.applyPlaces(there, sent.getJSONObject("sections")))
    }

    @Test
    fun anOlderVersionsOneListIsSharedOut() {
        val sections = JSONObject()
            .put(TvSync.RESUME, JSONObject().put("data", JSONArray().put(TvSync.resumeToJson(at("f", 5, 5))).put(TvSync.resumeToJson(at("x", 6, 6)))))
            .put("started", JSONObject().put("hannah", JSONArray(listOf("v:f"))))
        assertTrue(LinkSync.applyPlaces(store, sections))
        assertEquals(setOf("f"), store.resumeOf(hannah.id).keys)
        assertEquals(setOf("x"), store.resumeOf(mark.id).keys)
    }

    @Test
    fun whatsStillGoingForSomebodyIsntSentAsFinished() {
        store.setResumeOf(mark.id, one(at("f", 10, 10)))
        store.setResumeDoneOf(hannah.id, mapOf("f" to "30", "g" to "31"))
        val s = LinkSync.snapshot(store).getJSONObject("sections")
        assertEquals(listOf("g"), s.getJSONObject("done").keys().asSequence().toList())
        assertTrue(s.getJSONObject(OwnPlaces.SECTION).getJSONObject("hannah").getJSONObject("d").has("f"))
    }

    // ---------------- Search ----------------

    private fun item(server: String, name: String, year: Int?, type: String = "Series") = MediaServer.Item(
        id = "$server-$name", serverId = server, type = type, name = name, seriesName = null, seriesId = null, season = null, episode = null, year = year,
        overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 0, played = false, lastPlayedMs = 0, rating = null,
    )

    @Test
    fun resultsGoUnderTheFirstPlaceThatHasThem() {
        val housewives = item("Silo", "Desperate Housewives", 2004)
        val titles = SiloTitles(emptyList(), listOf(housewives, item("Silo", "Desperate Romantics", 2009), item("Jellyfin", "Desperate Romantics", 2009)))
        val listed = SearchPlaces.Listed()
        listed.add("Desperate Measures", "2013", true)
        val provider = listOf("Desperate Housewives", "UK | Desperate Lies (2024)", "Desperate Measures (2013)")
        val servers = SearchPlaces.servers(titles.search("romantics", true) + SearchPlaces.copies(titles, provider, true), listed) { it.serverId }
        assertEquals(listOf("Jellyfin", "Silo"), servers.map { it.first })
        assertEquals(listOf("Desperate Romantics"), servers[0].second.map { it.name })
        // (The provider's match is shown under Silo though the search there missed it.)
        assertEquals(listOf("Desperate Housewives"), servers[1].second.map { it.name })
        assertEquals(listOf("UK | Desperate Lies (2024)"), provider.filter { !listed.has(it, null, true) })
        // A film of the same name isn't the show, nor a remake the original.
        assertFalse(listed.has("Desperate Housewives", null, false))
        assertFalse(listed.has("Desperate Housewives", "2024", true))
    }

    @Test
    fun anEmptySearchSaysWhy() {
        fun said(child: String? = "Jack", libraries: Boolean = true, waiting: Boolean = false, missed: Set<String> = emptySet(), youTube: Boolean = false) =
            SearchPlaces.nothing(child, libraries, waiting, missed, youTube)
        assertEquals("Not in the libraries ticked for Jack", said())
        assertEquals("Not in the libraries ticked for Jack – only on YouTube", said(youTube = true))
        assertTrue(said(libraries = false).startsWith("No film or TV libraries are ticked for Jack yet"))
        assertEquals("Couldn't reach Plex or Silo just now, so anything there isn't shown", said(missed = setOf("Silo", "Plex"), youTube = true))
        assertTrue(said(waiting = true, missed = setOf("Plex")).startsWith("Still looking"))
        assertEquals("Nothing found", said(child = null, libraries = false))
        assertEquals("Only on YouTube", said(child = null, libraries = false, youTube = true))
    }
}
