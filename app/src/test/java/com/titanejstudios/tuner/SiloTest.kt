package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiloTest {
    @Test
    fun keysAndProfileKeptTogetherInTheToken() {
        val a = SiloApi.Auth("acc", "ref", "7", null)
        assertEquals(a, SiloApi.Auth.decode(a.encode()))
        val b = a.copy(profileToken = "pvt_1")
        assertEquals(b, SiloApi.Auth.decode(b.encode()))
        // A Jellyfin token isn't one.
        assertNull(SiloApi.Auth.decode("abcdef0123"))
        assertEquals("Silo", MediaServer.labelOf(SiloApi.KIND))
    }

    @Test
    fun ownConnectionLookedForAtTheWebAddress() {
        // Hosted, typed bare: https first; at home, the web page's port before the Jellyfin-style one.
        assertEquals("https://media.example.com", MediaServer.siloAddressesToTry("media.example.com").first())
        assertEquals(listOf("http://192.168.1.20:8090", "http://192.168.1.20:8096"), MediaServer.siloAddressesToTry("192.168.1.20"))
        assertEquals(listOf("https://silo.example.com"), MediaServer.siloAddressesToTry("https://silo.example.com"))
    }

    @Test
    fun startAsksForWhatThisDevicePlays() {
        val b = SiloApi("dev", "Flicker on TV", "6.40.0", tv = true).startBody("inst", "42", "1", 90_500)
        for (k in listOf("installation_id", "protocol_version", "client_features", "file_id", "profile_id", "playback_attempt_id",
            "quality_preference", "subtitle_fidelity_preference", "client_capabilities", "client_playback_context")) assertTrue(k, b.has(k))
        assertEquals(3, b.getInt("protocol_version"))
        assertEquals("42", b.getString("file_id"))
        assertEquals(90.5, b.getDouble("start_position"), 0.001)
        val ctx = b.getJSONObject("client_playback_context")
        for (k in listOf("protocol_version", "form_factor", "app_version", "device", "output", "deliveries")) assertTrue(k, ctx.has(k))
        assertTrue(ctx.getJSONObject("deliveries").has("hls"))
        val caps = b.getJSONObject("client_capabilities")
        for (k in listOf("video_evidence", "audio_evidence", "codecs_video", "codecs_video_hardware", "codecs_audio", "containers", "hdr")) assertTrue(k, caps.has(k))
    }

    @Test
    fun timesWithoutJavaTime() {
        assertEquals(1_798_097_400_000L, SiloApi.parseTime("2026-12-24T07:30:00.123Z"))
        assertEquals(0L, SiloApi.parseTime(""))
    }

    private fun detail(extra: String, request: String) = org.json.JSONObject(
        """{"media_type":"series","tmdb_id":1399,"title":"A Show","year":2011,"poster_path":"/p.jpg","request":{$request}$extra,
           "seasons":[{"season_number":1,"episode_count":10,"air_date":"2011-04-17","availability":"available","requested":false},
                      {"season_number":2,"episode_count":10,"air_date":"2012-04-01","availability":"missing","requested":true},
                      {"season_number":3,"episode_count":10,"air_date":"2013-03-31","availability":"partial","requested":false},
                      {"season_number":4,"episode_count":0,"air_date":"2027-01-01","availability":"missing","requested":false}]}""",
    )

    @Test
    fun requestButtonSaysHowItStands() {
        val can = """"requestable":true,"following":false,"requested_by_viewer":false"""
        val missing = SiloApi.parseRequestInfo(detail(""","availability":"missing"""", can), true, "2026-12-24")
        assertTrue(missing.requestable && missing.shown)
        assertEquals("Request", missing.label)
        assertNull(missing.contentId)
        // Not the ones it has, or that are asked for already; the one not shown yet isn't ticked.
        assertEquals(listOf(3, 4), missing.choices.map { it.number })
        assertEquals(listOf(3), missing.choices.filter { it.aired }.map { it.number })
        assertEquals("Declined – ask again", missing.copy(state = "declined").label)
        // A server that doesn't take seasons one by one: asked for as a whole.
        assertTrue(SiloApi.parseRequestInfo(detail("", can), false, "2026-12-24").choices.isEmpty())

        val there = SiloApi.parseRequestInfo(detail(""","availability":"available","library_content_id":"series:x"""", can), true, "2026-12-24")
        assertEquals("series:x", there.contentId)
        assertEquals("Request more seasons", there.label)

        val asked = SiloApi.parseRequestInfo(detail("", """"requestable":false,"request_id":"9","state":"processing","download":{"percent":43}"""), true, "2026-12-24")
        assertEquals("Requested – 43% there", asked.label)
        assertTrue(asked.shown && asked.choices.isEmpty())
        // Can't be asked for and nobody has: no button.
        assertTrue(!SiloApi.parseRequestInfo(detail("", """"requestable":false"""), true, "2026-12-24").shown)
    }

    @Test
    fun requestSendsWhatSiloNeeds() {
        val r = SiloApi.parseRequestInfo(detail("", """"requestable":true"""), true, "2026-12-24")
        val b = SiloApi.requestBody(r, listOf(4, 3))
        assertEquals("series", b.getString("media_type"))
        assertEquals(1399L, b.getLong("tmdb_id"))
        assertEquals("A Show", b.getString("title"))
        assertEquals("[3,4]", b.getJSONArray("seasons").toString())
        // A film, or everything that's missing: no seasons.
        assertTrue(!SiloApi.requestBody(r, emptyList()).has("seasons"))
        assertTrue(!SiloApi.requestBody(r.copy(series = false), listOf(1)).has("seasons"))
    }

    @Test
    fun myRequestsInWords() {
        val a = SiloApi.parseAsked(org.json.JSONObject("""{"media_type":"movie","tmdb_id":949,"title":"Heat","year":1995,"state":"declined","outcome_reason":"No room","seasons":[]}"""))
        assertEquals("Declined: No room", a.label)
        assertEquals("In library", SiloApi.requestLabel("available", null))
        assertEquals("already requested", SiloApi.reason(java.io.IOException("HTTP 409 from media.example.com: already requested")))
    }

    private fun film(id: String, name: String) = MediaServer.Item(
        id = id, serverId = "srv", type = "Movie", name = name, seriesName = null, seriesId = null, season = null, episode = null,
        year = null, overview = null, image = null, backdrop = null, positionMs = 0, durationMs = 0, played = false, lastPlayedMs = 0, rating = null,
    )

    @Test
    fun childrensSearchForgivesSlipsAndAccents() {
        val t = com.titanejstudios.tuner.integrations.KidsSilo.Titles(
            listOf(film("1", "The Lost Pok\u00e9mon"), film("2", "Spider-Man"), film("3", "The Incredibles"), film("4", "A Man Called Spider"), film("5", "Heat")),
        )
        fun find(q: String) = t.search(q).map { it.name }
        assertEquals(listOf("The Lost Pok\u00e9mon"), find("pokemon"))
        assertEquals("Spider-Man", find("spiderman").first())
        assertEquals("Spider-Man", find("spider man").first())
        assertEquals(listOf("The Incredibles"), find("incredables"))
        assertEquals(emptyList<String>(), find("zzzz"))
    }

    @Test
    fun aFilmThatStopsShortIsntFinished() {
        val two = 2 * 3_600_000L
        assertTrue(SiloApi.stoppedShort(two / 2, two))
        assertTrue(!SiloApi.stoppedShort(two - 60_000, two))
        assertTrue(!SiloApi.stoppedShort(two, two))
        assertTrue(!SiloApi.stoppedShort(0, two))
        assertTrue(!SiloApi.stoppedShort(1_000, 0))
    }
}
