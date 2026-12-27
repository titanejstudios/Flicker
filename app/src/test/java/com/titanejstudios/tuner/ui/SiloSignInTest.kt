package com.titanejstudios.tuner.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.VodCache
import com.titanejstudios.tuner.features.MediaServerFeature
import com.titanejstudios.tuner.integrations.SiloApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Signing in to Silo all the way: a pretend server, the real "Who's watching" box, and a profile pressed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class SiloSignInTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked = CopyOnWriteArrayList<String>()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** An older Silo turns down options it doesn't know. */
    @Volatile private var old = false
    /** A film put on Silo part-way through. */
    @Volatile private var added = ""
    @Volatile private var starts = 0

    private fun answer(method: String, path: String, profile: String): Pair<Int, String> = when {
        old && ("poster_width" in path || "skip_total" in path || "item_limit" in path) -> 422 to """{"title":"Validation failed","detail":"unknown query parameter"}"""
        path == "/api/v2/system/info" -> 200 to """{"api_major":2,"links":{}}"""
        path == "/api/v2/system/identity" -> 200 to """{"server_id":"srv"}"""
        path == "/api/v2/auth/login" -> 200 to """{"access_token":"a","refresh_token":"r","user":{"id":"1","username":"someone"}}"""
        path == "/api/v2/profiles" -> 200 to """{"items":[{"id":"p1","name":"Everyone","is_primary":true},{"id":"p2","name":"Second"},{"id":"p3","name":"Third","has_pin":true}]}"""
        path == "/api/v2/profiles/p3/verify-pin" -> 200 to """{"valid":true,"profile_token":"proof"}"""
        path.startsWith("/api/v2/catalog?type=movie") -> 200 to """{"items":[{"content_id":"m1","type":"movie","title":"Heat","year":1995,"genres":["Crime"],"added_at":"2026-01-02T03:04:05.000Z"}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/catalog?type=series") -> 200 to """{"items":[{"content_id":"s1","type":"series","title":"Dark","year":2017,"genres":[]}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/home/sections") -> 200 to """{"sections":[{"section_type":"continue_watching","items":[{"content_id":"going-$profile","type":"movie","title":"Going for $profile","item_source":"in_progress","position_seconds":600,"duration_seconds":6000}]}]}"""
        path == "/api/v2/user/libraries" -> 200 to """{"items":[{"id":"1","name":"Films","type":"movies"},{"id":"7","name":"Kids Films","type":"movies"},{"id":"8","name":"Kids TV","type":"series"}]}"""
        // Silo's own search: other names too, and from every library.
        path.startsWith("/api/v2/catalog?q=") -> 200 to """{"items":[{"content_id":"k1","type":"movie","title":"The Paper Boat"},{"content_id":"m1","type":"movie","title":"Heat"}$added]}"""
        path == "/api/v2/playback/capabilities" -> 200 to """{"installation_id":"inst"}"""
        path.endsWith("/versions") -> 200 to """{"items":[{"file_id":"f1"}]}"""
        path == "/api/v2/playback/start" -> (++starts).let { 200 to """{"outcome":"playable","session_id":"ses$it","playback_plan":{"delivery":"original_http","stream":{"url":"/stream/$it"},"timeline":{"timeline_offset_seconds":0,"player_start_seconds":600}}}""" }
        path.startsWith("/api/v2/playback/") -> 200 to "{}"
        path.startsWith("/api/v2/catalog?library_id=7") && added.isNotEmpty() -> 200 to """{"items":[{"content_id":"k1","type":"movie","title":"The Paper Boat","year":2012}$added],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/catalog?library_id=7") -> 200 to """{"items":[{"content_id":"k1","type":"movie","title":"The Paper Boat","year":2012,"content_rating":"PG"}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/catalog?library_id=8") -> 200 to """{"items":[{"content_id":"k2","type":"series","title":"Tiny Trains","year":2018,"content_rating":"TV-Y"}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/catalog?library_id=1") -> 200 to """{"items":[{"content_id":"m1","type":"movie","title":"Heat","year":1995,"content_rating":"18"}],"page":{"has_more":false}}"""
        else -> 404 to "{}"
    }

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        c.use {
                            val r = c.getInputStream().bufferedReader()
                            val (method, path) = r.readLine().split(' ')
                            var length = 0
                            var profile = ""
                            while (true) {
                                val h = r.readLine() ?: break
                                if (h.isEmpty()) break
                                if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt()
                                if (h.startsWith("X-Profile-Id:", true)) profile = h.substringAfter(':').trim()
                            }
                            repeat(length) { r.read() }
                            asked += "$method $path $profile"
                            val (code, body) = answer(method, path, profile)
                            val bytes = body.toByteArray()
                            c.getOutputStream().apply {
                                write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                write(bytes)
                                flush()
                            }
                        }
                    }
                }
            }
        }
    }

    @After
    fun stop() {
        scope.cancel()
        socket.close()
    }

    private val store = Store(RuntimeEnvironment.getApplication())

    private fun signIn(): MediaServerFeature {
        val media = MediaServerFeature(store, scope, VodCache(Files.createTempDirectory("vod").toFile()))
        compose.setContent { SiloProfileBox(media) }
        compose.runOnIdle { media.signIn("http://127.0.0.1:${socket.localPort}", "someone", "secret") {} }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Second").fetchSemanticsNodes().isNotEmpty() }
        return media
    }

    private fun until(what: String, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ready() && System.currentTimeMillis() < end) {
            compose.waitForIdle()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertTrue("$what – asked $asked", ready())
    }

    private fun MediaServerFeature.on() = SiloApi.Auth.decode(servers.single().token)

    @Test
    fun eachProfileIsItsOwnPersonOnSilo() {
        val mark = Profile("m", "Mark")
        val hannah = Profile("h", "Hannah")
        store.profiles = listOf(mark, hannah)
        store.activeProfileId = "m"
        val media = signIn()
        compose.onNodeWithText("Second").performClick()
        waitForTitles(media)
        until("Mark's own") { media.resume.map { it.name } == listOf("Going for p2") }

        // Hannah hasn't picked: nothing of Mark's, straight away and after asking again.
        media.useProfile(hannah)
        assertTrue(media.resume.isEmpty())
        media.refresh(force = true)
        until("read again") { !media.loading }
        assertTrue(media.resume.toString(), media.resume.isEmpty())
        assertTrue(!media.servers.single().own)
        assertEquals("Heat", media.titles.films.single().name)

        // What she plays stays in Flicker, and is hers alone.
        media.startedPlaying(media.servers.single(), media.titles.films.single(), "session", 0L)
        media.report(600_000, 6_000_000, paused = false, stopped = true)
        media.refresh(force = true)
        until("her place") { media.resume.singleOrNull()?.positionMs == 600_000L }
        assertEquals("Heat", media.resume.single().name)
        assertTrue(asked.toString(), asked.none { "/playback" in it || "/watched" in it })
        media.useProfile(mark)
        media.refresh(force = true)
        until("only Mark's") { media.resume.map { it.name } == listOf("Going for p2") }

        // Then she picks her own, with its PIN; Mark's is as it was, and it's all there next time.
        media.useProfile(hannah)
        media.pickProfile(media.servers.single())
        until("the profiles") { media.profileChoice != null }
        media.chooseProfile(media.profileChoice!!.profiles.single { it.hasPin }, "1234")
        until("her own") { media.resume.map { it.name } == listOf("Going for p3") }
        assertEquals("proof", media.on()?.profileToken)
        media.useProfile(mark)
        assertEquals("p2", media.on()?.profileId)
        assertEquals(null, media.on()?.profileToken)
        store.activeProfileId = "h"
        assertEquals("p3", MediaServerFeature(store, scope, VodCache(Files.createTempDirectory("vod").toFile())).on()?.profileId)
        assertTrue(asked.toString(), asked.none { "logout" in it })
        assertTrue("tokens stay out of backups", "ms_who" !in store.exportBackup())
    }

    private fun waitForTitles(media: MediaServerFeature) {
        val end = System.currentTimeMillis() + 15_000
        while (media.titles.isEmpty && System.currentTimeMillis() < end) {
            // (Runs what's waiting on the main thread, which waiting alone doesn't.)
            compose.waitForIdle()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertTrue("servers ${media.servers.size}, status ${media.status}, titles ${media.titlesStatus}, asked $asked", !media.titles.isEmpty)
    }

    @Test
    fun pickingAProfileFinishesSigningIn() {
        val media = signIn()
        val said = ArrayList<String>()
        media.onNotice = { said += it }
        compose.onNodeWithText("Second").performClick()
        waitForTitles(media)
        assertEquals("p2", SiloApi.Auth.decode(media.servers.single().token)?.profileId)
        assertTrue(media.profileChoice == null)
        assertEquals("Heat", media.titles.films.single().name)
        assertEquals("Dark", media.titles.shows.single().name)
        // As the profile picked, and never signed out again.
        assertTrue(asked.toString(), asked.any { it.startsWith("GET /api/v2/catalog?type=movie") && it.endsWith(" p2") })
        assertTrue(asked.toString(), asked.none { "logout" in it })
        assertEquals(listOf("Signed in to Silo as Second – now reading its films and shows", "Silo's 1 film and 1 show are now in Films & TV"), said)
    }

    @Test
    fun anOlderSiloIsAskedMoreSimply() {
        old = true
        val media = signIn()
        compose.onNodeWithText("Everyone").performClick()
        waitForTitles(media)
        assertEquals("Heat", media.titles.films.single().name)
        assertEquals("/api/v2/catalog?type=movie&sort=-added_at&limit=200", SiloApi.withoutOptions("/api/v2/catalog?type=movie&sort=-added_at&limit=200&poster_width=300&skip_total=true"))
        assertEquals("/api/v2/catalog/items/1", SiloApi.withoutOptions("/api/v2/catalog/items/1?poster_width=300"))
    }

    @Test
    fun childrenSeeOnlyTheirOwnLibraries() {
        val mark = Profile("m", "Mark")
        val one = Profile("a", "One", kids = true, siloLibraries = setOf("srv/7"))
        val two = Profile("b", "Two", kids = true, siloLibraries = setOf("srv/8"))
        val none = Profile("c", "Three", kids = true)
        store.profiles = listOf(mark, one, two, none)
        store.activeProfileId = "m"
        val media = signIn()
        compose.onNodeWithText("Second").performClick()
        waitForTitles(media)
        media.loadKidsChoices()
        until("the libraries to tick") { media.kidsChoices.size == 3 }
        assertEquals(listOf("srv/1", "srv/7", "srv/8"), media.kidsChoices.map { it.key })

        fun find(q: String): List<String> {
            var found: List<String>? = null
            scope.launch { found = media.kidsSearch(q).map { it.name } }
            until("search for $q") { found != null }
            return found!!
        }
        val heat = media.titles.films.single()
        val dark = media.titles.shows.single()

        media.useProfile(one)
        assertTrue(media.resume.isEmpty())
        assertEquals(listOf("The Paper Boat"), find("the paper"))
        assertEquals(emptyList<String>(), find("heat"))
        assertEquals(emptyList<String>(), find("trains"))
        assertTrue(!media.kidsMay(heat) && !media.kidsMay(dark))
        media.openServer(media.servers.single())
        until("their library") { media.libraryItems.isNotEmpty() }
        assertEquals(listOf("Kids Films"), media.libraries.map { it.name })
        val boat = media.libraryItems.single()
        assertTrue(media.kidsMay(boat))
        assertEquals("PG", media.kidsRating(boat))
        // One that isn't theirs can't be opened, whoever asks.
        media.openLibrary(com.titanejstudios.tuner.integrations.MediaServer.Library("1", "Films", "movies"))
        assertEquals("Kids Films", media.library?.name)

        // Their place is kept in Flicker, and is theirs alone.
        media.startedPlaying(media.servers.single(), boat, "session", 0L)
        media.report(600_000, 6_000_000, paused = false, stopped = true)
        media.refresh(force = true)
        until("their place") { media.resume.singleOrNull()?.name == "The Paper Boat" }

        media.useProfile(two)
        assertEquals(listOf("Tiny Trains"), find("trains"))
        assertTrue(!media.kidsMay(boat))
        // An episode goes by its show.
        val ep = heat.copy(id = "e1", type = "Episode", name = "Pilot", seriesId = "k2", rating = null)
        assertTrue(media.kidsMay(ep))
        assertEquals("TV-Y", media.kidsRating(ep))
        media.refresh(force = true)
        assertTrue(media.resume.isEmpty())

        media.useProfile(none)
        assertEquals(emptyList<String>(), find("trains"))
        assertTrue(!media.kidsMay(ep))

        // Unticked while they're watching: gone from Carry on watching too.
        media.useProfile(one)
        media.refresh(force = true)
        until("back again") { media.resume.isNotEmpty() }
        media.profileEdited(one.copy(siloLibraries = setOf("srv/8")))
        assertTrue(!media.kidsMay(boat))
        assertEquals(listOf("Tiny Trains"), find("trains"))
        until("read again") { asked.any { "library_id=8" in it } }
        assertTrue(media.resume.toString(), media.resume.isEmpty())
        // Nothing they did was told to Silo.
        assertTrue(asked.toString(), asked.none { "/playback" in it || "/watched" in it })
    }

    @Test
    fun aChildsSearchAsksSiloTooButOnlyShowsWhatsTheirs() {
        val one = Profile("a", "One", kids = true, siloLibraries = setOf("srv/7"))
        store.profiles = listOf(Profile("m", "Mark"), one)
        store.activeProfileId = "m"
        val media = signIn()
        compose.onNodeWithText("Second").performClick()
        waitForTitles(media)
        media.useProfile(one)
        fun find(q: String): List<String> {
            var found: List<String>? = null
            scope.launch { found = media.kidsSearchAtServer(q).map { it.name } }
            until("search for $q") { found != null }
            return found!!
        }
        // Heat isn't in their library, whatever Silo finds.
        assertEquals(listOf("The Paper Boat"), find("bateau"))
        // Put on Silo since their library was read: read again, and there it is.
        added = """,{"content_id":"k9","type":"movie","title":"Brand New","added_at":"2099-01-02T03:04:05.000Z"}"""
        assertEquals(listOf("The Paper Boat", "Brand New"), find("new"))
    }

    @Test
    fun aPausedFilmIsKeptAndALostOneStartedAgain() {
        store.profiles = listOf(Profile("m", "Mark"))
        store.activeProfileId = "m"
        val media = signIn()
        compose.onNodeWithText("Second").performClick()
        waitForTitles(media)
        val s = media.servers.single()
        val film = media.titles.films.single()
        val first = media.client.let { c ->
            var p: SiloApi.Play? = null
            thread { p = c.siloStart(s, film.id, 600_000) }.join()
            p!!
        }
        media.startedPlaying(s, film, first.session, first.startMs)
        media.stillPaused(610_000)
        until("told it's paused") { asked.any { it.startsWith("POST /api/v2/playback/ses1/progress") } }

        var again: SiloApi.Play? = null
        scope.launch { again = media.renewSilo(s, film, first.session, 610_000).getOrNull() }
        until("a new link") { again != null }
        assertEquals("ses2", again!!.session)
        assertTrue(again!!.url, again!!.url.endsWith("/stream/2"))
        // The old one's ended first, so it isn't counted as playing.
        assertTrue(asked.toString(), asked.indexOfFirst { it.startsWith("DELETE /api/v2/playback/ses1") } in 0 until asked.indexOfLast { it.startsWith("POST /api/v2/playback/start") })
    }
}
