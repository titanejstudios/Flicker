package com.titanejstudios.tuner.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.VodCache
import com.titanejstudios.tuner.features.MediaServerFeature
import com.titanejstudios.tuner.integrations.SiloApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    private fun answer(method: String, path: String): Pair<Int, String> = when {
        old && ("poster_width" in path || "skip_total" in path || "item_limit" in path) -> 422 to """{"title":"Validation failed","detail":"unknown query parameter"}"""
        path == "/api/v2/system/info" -> 200 to """{"api_major":2,"links":{}}"""
        path == "/api/v2/system/identity" -> 200 to """{"server_id":"srv"}"""
        path == "/api/v2/auth/login" -> 200 to """{"access_token":"a","refresh_token":"r","user":{"id":"1","username":"someone"}}"""
        path == "/api/v2/profiles" -> 200 to """{"items":[{"id":"p1","name":"Everyone","is_primary":true},{"id":"p2","name":"Second"}]}"""
        path.startsWith("/api/v2/catalog?type=movie") -> 200 to """{"items":[{"content_id":"m1","type":"movie","title":"Heat","year":1995,"genres":["Crime"],"added_at":"2026-01-02T03:04:05.000Z"}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/catalog?type=series") -> 200 to """{"items":[{"content_id":"s1","type":"series","title":"Dark","year":2017,"genres":[]}],"page":{"has_more":false}}"""
        path.startsWith("/api/v2/home/sections") -> 200 to """{"sections":[]}"""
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
                            val (code, body) = answer(method, path)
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

    private fun signIn(): MediaServerFeature {
        val media = MediaServerFeature(Store(RuntimeEnvironment.getApplication()), scope, VodCache(Files.createTempDirectory("vod").toFile()))
        compose.setContent { SiloProfileBox(media) }
        compose.runOnIdle { media.signIn("http://127.0.0.1:${socket.localPort}", "someone", "secret") {} }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Second").fetchSemanticsNodes().isNotEmpty() }
        return media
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
}
