package com.titanejstudios.tuner.integrations

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Silo's own connection (its native API, version 2) – for servers that don't open Silo's
 * Jellyfin-style one, as hosted Silo servers often don't. Answers in [MediaServer]'s shapes, so
 * Home, Films & TV and the player treat a Silo server like any other (see MediaServer, which hands
 * every call for a [KIND] server here). Shared with the Windows app.
 *
 * Signing in gives a short-lived key and a refresh token, kept together with the chosen profile in
 * the server's token (see [Auth]); a key that has run out is renewed once, by itself, and the new
 * one handed to [onTokens] to be saved.
 */
class SiloApi(private val deviceId: String, private val deviceName: String, private val version: String, private val tv: Boolean) {

    /** The key, refresh token and profile (and its PIN proof) of one server, packed into Server.token. */
    data class Auth(val access: String, val refresh: String, val profileId: String?, val profileToken: String?) {
        fun encode(): String = PREFIX + JSONObject().put("a", access).put("r", refresh)
            .put("p", profileId ?: JSONObject.NULL).put("pt", profileToken ?: JSONObject.NULL).toString()

        companion object {
            private const val PREFIX = "silo2:"
            fun decode(token: String): Auth? = runCatching {
                if (!token.startsWith(PREFIX)) return null
                val o = JSONObject(token.removePrefix(PREFIX))
                Auth(o.getString("a"), o.getString("r"), o.optString("p").takeIf { it.isNotBlank() && it != "null" }, o.optString("pt").takeIf { it.isNotBlank() && it != "null" })
            }.getOrNull()
        }
    }

    /** A household profile on the account. */
    data class Profile(val id: String, val name: String, val hasPin: Boolean, val primary: Boolean, val child: Boolean)

    /** Told when a server's key was renewed (to save it), by server id. */
    var onTokens: ((String, String) -> Unit)? = null

    /** The newest token of each server (a renewed key, before the saved Server catches up). */
    private val tokens = ConcurrentHashMap<String, String>()

    private fun auth(s: MediaServer.Server): Auth =
        Auth.decode(tokens[s.id] ?: s.token) ?: throw IOException("Sign in to ${s.name} again")

    // ---------------- Signing in ----------------

    /** Silo's own connection answers at [base] (it says which API it serves). */
    fun answers(base: String): Boolean = runCatching {
        val o = JSONObject(request(base, "/api/v2/system/info", null, null, "GET", null, timeoutMs = 6_000))
        o.optInt("api_major") == 2 && o.has("links")
    }.getOrDefault(false)

    /** Signs in at [base]: the server (no profile chosen yet) and the account's profiles. */
    fun signIn(base: String, username: String, password: String): Pair<MediaServer.Server, List<Profile>> {
        val reply = try {
            JSONObject(request(base, "/api/v2/auth/login", null, null, "POST", JSONObject().put("username", username).put("password", password).toString()))
        } catch (e: IOException) {
            val code = Regex("HTTP (\\d{3})").find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            throw IOException(if (code == 401 || code == 400 || code == 403) "Wrong username or password" else MediaServer.reason(e), e)
        }
        val access = reply.optString("access_token").ifBlank { throw IOException("The server didn't sign you in – check the username and password") }
        val refresh = reply.optString("refresh_token")
        val user = reply.optJSONObject("user")
        val id = runCatching { JSONObject(request(base, "/api/v2/system/identity", null, null, "GET", null)).optString("server_id") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: base
        val server = MediaServer.Server(
            id = id,
            kind = KIND,
            name = hostName(base),
            url = base,
            userId = user?.optString("id").orEmpty(),
            userName = user?.optString("username")?.ifBlank { null } ?: username,
            token = Auth(access, refresh, null, null).encode(),
        )
        return server to profiles(server)
    }

    fun profiles(s: MediaServer.Server): List<Profile> {
        val a = JSONObject(get(s, "/api/v2/profiles", profile = false)).optJSONArray("items") ?: return emptyList()
        return objects(a).map { Profile(it.optString("id"), it.optString("name").ifBlank { "Profile" }, it.optBoolean("has_pin"), it.optBoolean("is_primary"), it.optBoolean("is_child")) }
    }

    /** The server acting as [p] ([pin] for a profile that has one); null if the PIN's wrong. */
    fun useProfile(s: MediaServer.Server, p: Profile, pin: String?): MediaServer.Server? {
        var proof: String? = null
        if (p.hasPin) {
            val o = JSONObject(send(s, "POST", "/api/v2/profiles/${enc(p.id)}/verify-pin", JSONObject().put("pin", pin.orEmpty()).toString(), profile = false))
            if (!o.optBoolean("valid")) return null
            proof = o.optString("profile_token").ifBlank { null }
        }
        val token = auth(s).copy(profileId = p.id, profileToken = proof).encode()
        tokens[s.id] = token
        return s.copy(token = token, userName = s.userName.substringBefore(" · ") + " · " + p.name)
    }

    fun signOut(s: MediaServer.Server) {
        runCatching { send(s, "POST", "/api/v2/auth/logout", "{}") }
        tokens.remove(s.id)
    }

    // ---------------- Home and browsing ----------------

    /** Carry on watching and Next up, from the Home page's sections. */
    fun resume(s: MediaServer.Server): List<MediaServer.Item> =
        homeCards(s).filter { it.second == "in_progress" }.map { it.first }

    fun nextUp(s: MediaServer.Server): List<MediaServer.Item> =
        homeCards(s).filter { it.second == "next_up" }.map { it.first }

    fun latest(s: MediaServer.Server): List<MediaServer.Item> {
        val sections = objects(JSONObject(get(s, "/api/v2/home/sections?item_limit=30&poster_width=300&backdrop_width=960")).optJSONArray("sections"))
        return sections.filter { it.optString("section_type").contains("recently_added") || it.optString("section_type").contains("latest") }
            .flatMap { objects(it.optJSONArray("items")).mapNotNull { c -> item(s, c) } }
            .distinctBy { it.id }.take(30)
    }

    // Home's cards are read once for both rows (each row asks within a moment of the other).
    private val homeCache = ConcurrentHashMap<String, Pair<Long, List<Pair<MediaServer.Item, String>>>>()

    private fun homeCards(s: MediaServer.Server): List<Pair<MediaServer.Item, String>> {
        homeCache[s.id]?.let { (at, cards) -> if (System.currentTimeMillis() - at < 20_000) return cards }
        val sections = objects(JSONObject(get(s, "/api/v2/home/sections?item_limit=30&poster_width=300&backdrop_width=960")).optJSONArray("sections"))
        val cards = sections.flatMap { sec ->
            objects(sec.optJSONArray("items")).mapNotNull { c ->
                val source = c.optString("item_source").ifBlank { null } ?: return@mapNotNull null
                item(s, c)?.let { it to source }
            }
        }.distinctBy { it.first.id }
        homeCache[s.id] = System.currentTimeMillis() to cards
        return cards
    }

    fun libraries(s: MediaServer.Server): List<MediaServer.Library> {
        val libs = runCatching {
            objects(JSONObject(get(s, "/api/v2/user/libraries")).optJSONArray("items"))
                .filter { it.optString("type") in setOf("movies", "series", "mixed", "tvshows", "movie") }
                .map { MediaServer.Library(it.optString("id"), it.optString("name"), it.optString("type")) }
        }.getOrDefault(emptyList())
        // Without the library list: everything, as films and series.
        return libs.ifEmpty { listOf(MediaServer.Library(ALL_FILMS, "Films", "movies"), MediaServer.Library(ALL_SERIES, "Series", "series")) }
    }

    // Silo pages by cursor; Flicker asks by position, so the cursor for each next page is kept.
    private val cursors = ConcurrentHashMap<String, String>()

    fun libraryItems(s: MediaServer.Server, libraryId: String, start: Int, limit: Int): Pair<List<MediaServer.Item>, Int> {
        val key = "${s.id}|$libraryId|$start"
        val cursor = if (start == 0) null else cursors[key] ?: return emptyList<MediaServer.Item>() to start
        val scope = when (libraryId) {
            ALL_FILMS -> "type=movie"
            ALL_SERIES -> "type=series"
            else -> "library_id=${enc(libraryId)}"
        }
        val q = "/api/v2/catalog?$scope&sort=title&limit=${limit.coerceAtMost(200)}&poster_width=300&skip_total=true" + (cursor?.let { "&cursor=${enc(it)}" } ?: "")
        val o = JSONObject(get(s, q))
        val items = objects(o.optJSONArray("items")).mapNotNull { item(s, it) }.filter { it.type == "Movie" || it.type == "Series" }
        val page = o.optJSONObject("page")
        val next = page?.optString("next_cursor")?.takeIf { page.optBoolean("has_more") && it.isNotBlank() }
        val total = if (next != null) {
            cursors["${s.id}|$libraryId|${start + items.size}"] = next
            start + items.size + 1
        } else start + items.size
        return items to total
    }

    fun episodes(s: MediaServer.Server, seriesId: String): List<MediaServer.Item> {
        val seasons = objects(JSONObject(get(s, "/api/v2/catalog/series/${enc(seriesId)}/seasons")).optJSONArray("items"))
            .sortedBy { if (it.optBoolean("is_specials")) 9_999 else it.optInt("season_number") }
        val series = runCatching { JSONObject(get(s, "/api/v2/catalog/items/${enc(seriesId)}")) }.getOrNull()
        val seriesName = series?.optString("title")?.ifBlank { null }
        val poster = series?.optString("poster_url")?.let { abs(s, it) }
        return seasons.flatMap { season ->
            val num = season.optInt("season_number")
            objects(JSONObject(get(s, "/api/v2/catalog/series/${enc(seriesId)}/seasons/$num/episodes?still_width=480")).optJSONArray("items")).map { e ->
                val ud = e.optJSONObject("user_data")
                MediaServer.Item(
                    id = e.optString("content_id"), serverId = s.id, type = "Episode", name = e.optString("title"),
                    seriesName = seriesName, seriesId = seriesId, season = e.optInt("season_number"), episode = e.optInt("episode_number"),
                    year = null, overview = e.optString("overview").ifBlank { null },
                    image = e.optString("still_url").ifBlank { null }?.let { abs(s, it) } ?: poster, backdrop = null,
                    positionMs = ((ud?.optDouble("position_seconds", 0.0) ?: 0.0) * 1000).toLong(),
                    durationMs = e.optLong("runtime") * 60_000L,
                    played = ud?.optBoolean("played") == true, lastPlayedMs = 0L, rating = null,
                )
            }
        }
    }

    fun search(s: MediaServer.Server, query: String, limit: Int = 30): List<MediaServer.Item> =
        objects(JSONObject(get(s, "/api/v2/catalog?q=${enc(query)}&limit=$limit&poster_width=300&skip_total=true")).optJSONArray("items"))
            .mapNotNull { item(s, it) }.filter { it.type == "Movie" || it.type == "Series" || it.type == "Episode" }

    fun markWatched(s: MediaServer.Server, itemId: String) {
        send(s, "POST", "/api/v2/watched/${enc(itemId)}", "{}")
        homeCache.remove(s.id)
    }

    fun markUnwatched(s: MediaServer.Server, itemId: String) {
        send(s, "DELETE", "/api/v2/watched/${enc(itemId)}", null)
        homeCache.remove(s.id)
    }

    // ---------------- Playing ----------------

    /** A started play: the address, where the player starts, and Silo's session (for progress). */
    class Play(val url: String, val startMs: Long, val session: String, val note: String)

    private class Running(val installation: String, val offsetMs: Long) {
        var sequence = 0L
    }

    private val running = ConcurrentHashMap<String, Running>()

    /**
     * Asks Silo to play [itemId] from [positionMs]: it answers with the original file or a converted
     * stream, chosen for what this device plays (H.264/HEVC, AAC/AC-3).
     */
    fun start(s: MediaServer.Server, itemId: String, positionMs: Long): Play {
        val a = auth(s)
        val profile = a.profileId ?: profiles(s).firstOrNull { it.primary }?.id ?: throw IOException("Choose a profile for ${s.name} in Settings")
        val caps = JSONObject(get(s, "/api/v2/playback/capabilities"))
        val installation = caps.optString("installation_id").ifBlank { throw IOException("${s.name} can't play to apps yet") }
        val versions = objects(JSONObject(get(s, "/api/v2/catalog/items/${enc(itemId)}/versions")).optJSONArray("items"))
        val file = versions.firstOrNull()?.optString("file_id")?.ifBlank { null } ?: throw IOException("${s.name} has no file for that")
        val body = startBody(installation, file, profile, positionMs)
        val d = JSONObject(send(s, "POST", "/api/v2/playback/start", body.toString()))
        if (d.optString("outcome") != "playable") {
            val t = d.optJSONObject("terminal")
            throw IOException(t?.optString("message")?.ifBlank { null } ?: "${s.name} couldn't play that (${t?.optString("reason") ?: "no reason given"})")
        }
        val plan = d.optJSONObject("playback_plan") ?: throw IOException("${s.name} answered without a stream")
        val stream = plan.optJSONObject("stream") ?: throw IOException("${s.name} answered without a stream")
        val session = d.optString("session_id").ifBlank { plan.optString("session_id") }
        if ((stream.optJSONObject("headers")?.length() ?: 0) > 0) {
            com.titanejstudios.tuner.data.AppLog.warn("Silo: the stream asks for headers Flicker doesn't send – it may not play")
        }
        val tl = plan.optJSONObject("timeline")
        val offsetMs = ((tl?.optDouble("timeline_offset_seconds", 0.0) ?: 0.0) * 1000).toLong()
        val startMs = ((tl?.optDouble("player_start_seconds", positionMs / 1000.0) ?: (positionMs / 1000.0)) * 1000).toLong()
        running[session] = Running(installation, offsetMs)
        val delivery = plan.optString("delivery")
        val note = if (delivery == "original_http") "original file" else "converted by the server (${delivery.removePrefix("server_").replace('_', ' ')})"
        return Play(abs(s, stream.optString("url")), startMs, session, note)
    }

    /** Where you've got to in the playing [session]. */
    fun progress(s: MediaServer.Server, session: String, positionMs: Long, paused: Boolean) {
        val r = running[session] ?: return
        r.sequence++
        val body = JSONObject().put("installation_id", r.installation).put("sequence", r.sequence)
            .put("position", (positionMs + r.offsetMs) / 1000.0).put("is_paused", paused)
        send(s, "POST", "/api/v2/playback/${enc(session)}/progress", body.toString())
    }

    /** Stopped (finished or left): the last position, and the session ended. */
    fun stopped(s: MediaServer.Server, session: String, positionMs: Long) {
        val r = running.remove(session) ?: return
        r.sequence++
        val body = JSONObject().put("installation_id", r.installation).put("stop_id", UUID.randomUUID().toString())
            .put("sequence", r.sequence).put("position", (positionMs + r.offsetMs) / 1000.0).put("is_paused", false)
        send(s, "DELETE", "/api/v2/playback/${enc(session)}", body.toString())
        homeCache.remove(s.id)
    }

    /** The start request: this device and what it plays (protocol 3, as Silo's own Android TV app sends). */
    internal fun startBody(installation: String, fileId: String, profileId: String, positionMs: Long): JSONObject {
        val video = JSONArray(listOf("h264", "hevc"))
        val audio = JSONArray(listOf("aac", "ac3", "eac3", "mp3"))
        fun decode(codec: String, profiles: List<String>, depths: List<Int>) = JSONObject()
            .put("codec", codec).put("profiles", JSONArray(profiles)).put("bit_depths", JSONArray(depths))
            .put("max_width", 3840).put("max_height", 2160).put("max_frame_rate", 60).put("hardware", true)
        val subtitles = JSONObject().put("embedded_text", true).put("sidecar_text", true).put("ass_styling", false)
            .put("embedded_bitmap", false).put("sidecar_bitmap", false).put("font_attachments", false)
        fun delivery(containers: List<String>) = JSONObject().put("enabled", true).put("supported_on_device", true)
            .put("containers", JSONArray(containers)).put("video_codecs", video).put("audio_decode_codecs", audio)
            .put("audio_passthrough_codecs", JSONArray()).put("subtitles", subtitles).put("features", JSONArray())
            .put("auth_header_refresh", false).put("validated_claims", JSONArray()).put("transformations", JSONArray())
        return JSONObject()
            .put("installation_id", installation)
            .put("protocol_version", 3)
            .put("client_features", JSONArray(listOf("playback_plan_v3")))
            .put("file_id", fileId)
            .put("profile_id", profileId)
            .put("playback_attempt_id", UUID.randomUUID().toString())
            .put("quality_preference", "auto")
            .put("subtitle_fidelity_preference", "compatible")
            .put("start_position", positionMs / 1000.0)
            .put("progress_persistence", "server")
            .put(
                "client_capabilities", JSONObject()
                    .put("video_evidence", "declared").put("audio_evidence", "declared")
                    .put("codecs_video", video).put("codecs_video_hardware", video).put("codecs_audio", audio)
                    .put("containers", JSONArray(listOf("mp4", "mkv", "mpegts", "mov")))
                    .put("max_resolution", "2160p").put("hdr", false)
                    .put("video_decode", JSONArray(listOf(decode("h264", listOf("high", "main", "baseline"), listOf(8)), decode("hevc", listOf("main", "main10"), listOf(8, 10))))),
            )
            .put(
                "client_playback_context", JSONObject()
                    .put("protocol_version", 3)
                    .put("form_factor", if (tv) "tv" else "desktop")
                    .put("app_version", version)
                    .put("device", JSONObject().put("platform", if (tv) "android" else "windows").put("model", deviceName))
                    .put("output", JSONObject())
                    .put("deliveries", JSONObject().put("original_http", delivery(listOf("mp4", "mkv", "mpegts", "mov"))).put("hls", delivery(listOf("hls")))),
            )
    }

    // ---------------- Cards ----------------

    /** A catalog card as a MediaServer item (a series' Next up card plays its episode). */
    private fun item(s: MediaServer.Server, c: JSONObject): MediaServer.Item? {
        val raw = c.optString("type")
        val playId = c.optString("play_content_id").ifBlank { null }
        val type = when (raw) {
            "movie" -> "Movie"
            "series" -> "Series"
            "episode" -> "Episode"
            "season" -> "Season"
            else -> return null
        }
        val episode = type == "Episode"
        val state = c.optJSONObject("user_state")
        return MediaServer.Item(
            id = c.optString("content_id").ifBlank { return null },
            serverId = s.id,
            type = type,
            name = c.optString("title"),
            seriesName = c.optString("series_title").ifBlank { null },
            seriesId = c.optString("series_id").ifBlank { null } ?: if (type == "Series" && playId != null) c.optString("content_id") else null,
            season = c.optInt("season_number").takeIf { it > 0 },
            episode = c.optInt("episode_number").takeIf { it > 0 },
            year = c.optInt("year").takeIf { it > 0 },
            overview = c.optString("overview").ifBlank { null },
            image = (c.optString("series_poster_url").takeIf { episode && it.isNotBlank() } ?: c.optString("poster_url").ifBlank { null })?.let { abs(s, it) },
            backdrop = c.optString("backdrop_url").ifBlank { null }?.let { abs(s, it) },
            positionMs = (c.optDouble("position_seconds", 0.0) * 1000).toLong(),
            durationMs = (c.optDouble("duration_seconds", 0.0) * 1000).toLong().takeIf { it > 0 } ?: c.optLong("runtime") * 60_000L,
            played = state?.optBoolean("played") == true,
            lastPlayedMs = parseTime(c.optString("progress_updated_at")),
            rating = c.optString("content_rating").ifBlank { null },
        )
    }

    // ---------------- Requests to the server ----------------

    private fun get(s: MediaServer.Server, path: String, profile: Boolean = true): String = send(s, "GET", path, null, profile)

    /** A call as the signed-in account (and its profile), renewing the key once if it has run out. */
    private fun send(s: MediaServer.Server, method: String, path: String, body: String?, profile: Boolean = true): String {
        val a = auth(s)
        return try {
            request(s.url, path, a, if (profile) a else null, method, body)
        } catch (e: IOException) {
            if (!(e.message.orEmpty().contains("HTTP 401"))) throw e
            val renewed = renew(s, a)
            request(s.url, path, renewed, if (profile) renewed else null, method, body)
        }
    }

    @Synchronized
    private fun renew(s: MediaServer.Server, old: Auth): Auth {
        // Another call may have renewed it meanwhile.
        auth(s).takeIf { it.access != old.access }?.let { return it }
        val o = try {
            JSONObject(request(s.url, "/api/v2/auth/refresh", null, null, "POST", JSONObject().put("refresh_token", old.refresh).toString()))
        } catch (e: IOException) {
            throw IOException("Signed out of ${s.name} – sign in again in Settings", e)
        }
        val fresh = old.copy(access = o.getString("access_token"), refresh = o.optString("refresh_token").ifBlank { old.refresh })
        val token = fresh.encode()
        tokens[s.id] = token
        onTokens?.invoke(s.id, token)
        return fresh
    }

    private fun request(base: String, path: String, a: Auth?, asProfile: Auth?, method: String, body: String?, timeoutMs: Int = 15_000): String {
        val conn = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = if (path.endsWith("/playback/start")) 45_000 else timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-Silo-Client-Family", if (tv) "tv" else "desktop")
            conn.setRequestProperty("X-Silo-Device-Id", deviceId)
            conn.setRequestProperty("X-Device-ID", deviceId)
            conn.setRequestProperty("X-Silo-Device-Name", deviceName)
            conn.setRequestProperty("X-Silo-Device-Platform", if (tv) "android" else "windows")
            conn.setRequestProperty("User-Agent", "Flicker/$version")
            if (a != null) conn.setRequestProperty("Authorization", "Bearer ${a.access}")
            asProfile?.profileId?.let { conn.setRequestProperty("X-Profile-Id", it) }
            asProfile?.profileToken?.let { conn.setRequestProperty("X-Profile-Token", it) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code >= 400) {
                val why = runCatching { JSONObject(text).let { it.optString("detail").ifBlank { it.optString("title") } } }.getOrNull()?.ifBlank { null }
                throw IOException("HTTP $code from ${URL(base).host}" + (why?.let { ": $it" } ?: ""))
            }
            return text.ifBlank { "{}" }
        } finally {
            conn.disconnect()
        }
    }

    private fun abs(s: MediaServer.Server, url: String): String =
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) url else s.url.trimEnd('/') + "/" + url.trimStart('/')

    companion object {
        /** Server.kind for a server reached through Silo's own connection. */
        const val KIND = "silo2"
        private const val ALL_FILMS = "silo:films"
        private const val ALL_SERIES = "silo:series"

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        internal fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

        internal fun hostName(base: String): String = runCatching { URL(base).host }.getOrDefault(base).removePrefix("www.")

        /** "2026-12-24T07:30:00.123Z" → ms (not java.time: the first Fire Stick runs Android 7). */
        internal fun parseTime(s: String): Long = runCatching {
            if (s.isBlank()) return 0L
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            f.parse(s.take(19))!!.time
        }.getOrDefault(0L)
    }
}
