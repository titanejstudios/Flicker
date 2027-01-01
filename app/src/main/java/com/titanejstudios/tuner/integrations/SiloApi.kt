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
                Auth(o.getString("a"), o.getString("r"), o.text("p").takeIf { it.isNotBlank() && it != "null" }, o.text("pt").takeIf { it.isNotBlank() && it != "null" })
            }.getOrNull()

            /** [token]'s profile, with the key of [newer] (one sign-in, whoever's watching). */
            fun withKeysOf(token: String, newer: String): String {
                val mine = decode(token) ?: return token
                val keys = decode(newer) ?: return token
                return mine.copy(access = keys.access, refresh = keys.refresh).encode()
            }
        }
    }

    /** A household profile on the account. */
    data class Profile(val id: String, val name: String, val hasPin: Boolean, val primary: Boolean, val child: Boolean)

    /** Told when a server's key was renewed (to save it), by server id. */
    var onTokens: ((String, String) -> Unit)? = null

    /** The newest token of each server (a renewed key, before the saved Server catches up). */
    private val tokens = ConcurrentHashMap<String, String>()

    // (Only the key comes from a renewal: the profile is always the one [s] is for.)
    private fun auth(s: MediaServer.Server): Auth =
        Auth.decode(tokens[s.id]?.let { Auth.withKeysOf(s.token, it) } ?: s.token) ?: throw IOException("Sign in to ${s.name} again")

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
        val access = reply.text("access_token").ifBlank { throw IOException("The server didn't sign you in – check the username and password") }
        val refresh = reply.text("refresh_token")
        val user = reply.optJSONObject("user")
        val id = runCatching { JSONObject(request(base, "/api/v2/system/identity", null, null, "GET", null)).text("server_id") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: base
        // (Not a key left from last time.)
        tokens.remove(id)
        val server = MediaServer.Server(
            id = id,
            kind = KIND,
            name = hostName(base),
            url = base,
            userId = user?.text("id").orEmpty(),
            userName = user?.text("username")?.ifBlank { null } ?: username,
            token = Auth(access, refresh, null, null).encode(),
        )
        return server to profiles(server)
    }

    fun profiles(s: MediaServer.Server): List<Profile> {
        val a = JSONObject(get(s, "/api/v2/profiles", profile = false)).optJSONArray("items") ?: return emptyList()
        return objects(a).map { Profile(it.text("id"), it.text("name").ifBlank { "Profile" }, it.optBoolean("has_pin"), it.optBoolean("is_primary"), it.optBoolean("is_child")) }
    }

    /** The server acting as [p] ([pin] for a profile that has one); null if the PIN's wrong. */
    fun useProfile(s: MediaServer.Server, p: Profile, pin: String?): MediaServer.Server? {
        var proof: String? = null
        if (p.hasPin) {
            val o = JSONObject(send(s, "POST", "/api/v2/profiles/${enc(p.id)}/verify-pin", JSONObject().put("pin", pin.orEmpty()).toString(), profile = false))
            if (!o.optBoolean("valid")) return null
            proof = o.text("profile_token").ifBlank { null }
        }
        val token = auth(s).copy(profileId = p.id, profileToken = proof).encode()
        return s.copy(token = token, userName = s.userName.substringBefore(" · ") + " · " + p.name)
    }

    fun signOut(s: MediaServer.Server) {
        runCatching { send(s, "POST", "/api/v2/auth/logout", "{}") }
        tokens.remove(s.id)
    }

    // ---------------- Home and browsing ----------------

    /** Carry on watching and Next up, from the Home page's sections. */
    fun resume(s: MediaServer.Server): List<MediaServer.Item> = if (!s.own) emptyList() else
        homeCards(s).filter { it.second == "in_progress" }.map { it.first }

    fun nextUp(s: MediaServer.Server): List<MediaServer.Item> = if (!s.own) emptyList() else
        homeCards(s).filter { it.second == "next_up" }.map { it.first }

    fun latest(s: MediaServer.Server): List<MediaServer.Item> {
        val sections = objects(JSONObject(get(s, "/api/v2/home/sections?item_limit=30&poster_width=300&backdrop_width=960")).optJSONArray("sections"))
        return sections.filter { it.text("section_type").contains("recently_added") || it.text("section_type").contains("latest") }
            .flatMap { objects(it.optJSONArray("items")).mapNotNull { c -> item(s, c) } }
            .distinctBy { it.id }.take(30)
    }

    // Home's cards are read once for both rows (each row asks within a moment of the other).
    private fun homeKey(s: MediaServer.Server) = s.id + "|" + Auth.decode(s.token)?.profileId

    private val homeCache = ConcurrentHashMap<String, Pair<Long, List<Pair<MediaServer.Item, String>>>>()

    private fun homeCards(s: MediaServer.Server): List<Pair<MediaServer.Item, String>> {
        homeCache[homeKey(s)]?.let { (at, cards) -> if (System.currentTimeMillis() - at < 20_000) return cards }
        val sections = objects(JSONObject(get(s, "/api/v2/home/sections?item_limit=30&poster_width=300&backdrop_width=960")).optJSONArray("sections"))
        val cards = sections.flatMap { sec ->
            objects(sec.optJSONArray("items")).mapNotNull { c ->
                val source = c.text("item_source").ifBlank { null } ?: return@mapNotNull null
                item(s, c)?.let { it to source }
            }
        }.distinctBy { it.first.id }
        homeCache[homeKey(s)] = System.currentTimeMillis() to cards
        return cards
    }

    fun libraries(s: MediaServer.Server): List<MediaServer.Library> {
        val libs = runCatching {
            objects(JSONObject(get(s, "/api/v2/user/libraries")).optJSONArray("items"))
                .filter { it.text("type") in setOf("movies", "series", "mixed", "tvshows", "movie") }
                .map { MediaServer.Library(it.text("id"), it.text("name"), it.text("type")) }
        }.getOrDefault(emptyList())
        // Without the library list: everything, as films and series.
        return libs.ifEmpty { listOf(MediaServer.Library(ALL_FILMS, "Films", "movies"), MediaServer.Library(ALL_SERIES, "Series", "series")) }
    }

    // Silo pages by cursor; Flicker asks by position, so the cursor for each next page is kept.
    private val cursors = ConcurrentHashMap<String, String>()

    /** What the latest read of each library left out for not being a film or show, by Silo's kind ("collection" → 3). */
    private val skipped = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()

    /** See [skipped]: for a kids' search that's missing something, to say why. */
    fun skippedIn(s: MediaServer.Server, libraryId: String): Map<String, Int> = skipped["${s.id}|$libraryId"].orEmpty()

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
        val libKey = "${s.id}|$libraryId"
        if (start == 0) skipped.remove(libKey)
        val items = objects(o.optJSONArray("items")).mapNotNull { c ->
            item(s, c)?.takeIf { it.type == "Movie" || it.type == "Series" }
                ?: null.also { skipped.getOrPut(libKey) { ConcurrentHashMap() }.merge(c.text("type").ifBlank { "(none)" }, 1, Int::plus) }
        }
        val page = o.optJSONObject("page")
        val next = page?.text("next_cursor")?.takeIf { page.optBoolean("has_more") && it.isNotBlank() }
        val total = if (next != null) {
            cursors["${s.id}|$libraryId|${start + items.size}"] = next
            start + items.size + 1
        } else start + items.size
        return items to total
    }

    /**
     * Every film (or show), newest added first, up to [most]: a page at a time, waiting between them
     * while [busy] (something's playing). Fails as a whole, so half a library isn't taken for all of it.
     */
    fun titles(s: MediaServer.Server, series: Boolean, most: Int, busy: () -> Boolean = { false }): List<MediaServer.Item> {
        val out = ArrayList<MediaServer.Item>()
        var cursor: String? = null
        while (out.size < most) {
            while (busy()) Thread.sleep(5_000)
            val o = JSONObject(get(s, "/api/v2/catalog?type=${if (series) "series" else "movie"}&sort=-added_at&limit=200&poster_width=300&skip_total=true" + (cursor?.let { "&cursor=${enc(it)}" } ?: "")))
            // (Only what a poster needs: thousands of descriptions would fill a TV stick's memory.)
            objects(o.optJSONArray("items")).mapNotNullTo(out) { c -> item(s, c)?.takeIf { it.isSeries == series }?.copy(overview = null, backdrop = null) }
            val page = o.optJSONObject("page")
            cursor = page?.text("next_cursor")?.takeIf { page.optBoolean("has_more") && it.isNotBlank() && it != cursor } ?: break
        }
        return out.distinctBy { it.id }.take(most)
    }

    fun episodes(s: MediaServer.Server, seriesId: String): List<MediaServer.Item> {
        val seasons = objects(JSONObject(get(s, "/api/v2/catalog/series/${enc(seriesId)}/seasons")).optJSONArray("items"))
            .sortedBy { if (it.optBoolean("is_specials")) 9_999 else it.optInt("season_number") }
        val series = runCatching { JSONObject(get(s, "/api/v2/catalog/items/${enc(seriesId)}")) }.getOrNull()
        val seriesName = series?.text("title")?.ifBlank { null }
        val poster = series?.text("poster_url")?.ifBlank { null }?.let { abs(s, it) }
        // (Season by season is all it offers: a few at once, or a long show takes a long time.)
        val few = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            return seasons.map { season -> few.submit(java.util.concurrent.Callable { seasonEpisodes(s, seriesId, season.optInt("season_number"), seriesName, poster) }) }
                .flatMap { f -> try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
        } finally {
            few.shutdown()
        }
    }

    private fun seasonEpisodes(s: MediaServer.Server, seriesId: String, num: Int, seriesName: String?, poster: String?): List<MediaServer.Item> =
            objects(JSONObject(get(s, "/api/v2/catalog/series/${enc(seriesId)}/seasons/$num/episodes?still_width=480")).optJSONArray("items")).map { e ->
                val ud = e.optJSONObject("user_data")
                MediaServer.Item(
                    id = e.text("content_id"), serverId = s.id, type = "Episode", name = e.text("title").ifBlank { "Episode ${e.optInt("episode_number")}" },
                    seriesName = seriesName, seriesId = seriesId, season = e.optInt("season_number"), episode = e.optInt("episode_number"),
                    year = null, overview = e.text("overview").ifBlank { null },
                    image = e.text("still_url").ifBlank { null }?.let { abs(s, it) } ?: poster, backdrop = null,
                    // (Nobody's sign-in: where somebody else got to isn't yours to see.)
                    positionMs = if (!s.own) 0L else ((ud?.optDouble("position_seconds", 0.0) ?: 0.0) * 1000).toLong(),
                    durationMs = e.optLong("runtime") * 60_000L,
                    played = s.own && ud?.optBoolean("played") == true, lastPlayedMs = 0L, rating = null,
                    aired = e.text("air_date").take(10).takeIf { it.length == 10 },
                )
            }

    fun search(s: MediaServer.Server, query: String, limit: Int = 30): List<MediaServer.Item> =
        objects(JSONObject(get(s, "/api/v2/catalog?q=${enc(query)}&limit=$limit&poster_width=300&skip_total=true")).optJSONArray("items"))
            .mapNotNull { item(s, it) }.filter { it.type == "Movie" || it.type == "Series" || it.type == "Episode" }

    fun markWatched(s: MediaServer.Server, itemId: String) {
        send(s, "POST", "/api/v2/watched/${enc(itemId)}", "{}")
        homeCache.remove(homeKey(s))
    }

    fun markUnwatched(s: MediaServer.Server, itemId: String) {
        send(s, "DELETE", "/api/v2/watched/${enc(itemId)}", null)
        homeCache.remove(homeKey(s))
    }

    /**
     * For a problem report: the names of everything Silo says about a title, and the values of those
     * that could say where it's kept (library, collection, parent, type). Ids and kinds, nothing personal.
     */
    fun whereKept(s: MediaServer.Server, id: String): String {
        val o = JSONObject(get(s, "/api/v2/catalog/items/${enc(id)}"))
        val telling = Regex("librar|collection|parent|folder|group|type|rating", RegexOption.IGNORE_CASE)
        val values = o.keys().asSequence().filter { telling.containsMatchIn(it) }.map { k -> "$k=" + o.opt(k).toString().take(120) }.toList()
        return "fields: " + o.keys().asSequence().toList().sorted().joinToString(",") + (if (values.isEmpty()) "" else "; " + values.joinToString("; "))
    }

    fun itemById(s: MediaServer.Server, id: String): MediaServer.Item? =
        item(s, JSONObject(get(s, "/api/v2/catalog/items/${enc(id)}?poster_width=300")))

    // ---------------- Requests ----------------

    /** A series' season, for choosing what to ask for. */
    data class Season(val number: Int, val name: String, val episodes: Int, val have: Boolean, val requested: Boolean, val aired: Boolean)

    /** Where a film or show stands: on the server, asked for already, or yours to request. */
    data class RequestInfo(
        val tmdbId: Long,
        val series: Boolean,
        val title: String,
        val year: Int?,
        val overview: String?,
        val posterPath: String?,
        /** Its id on the server, when it's there. */
        val contentId: String?,
        val requestable: Boolean,
        /** "pending", "approved", "processing" – or "declined", when the last time you asked was turned down. */
        val state: String?,
        val percent: Int?,
        val seasons: List<Season>,
    ) {
        /** Seasons still to ask for (none: it isn't asked for by season). */
        val choices: List<Season> get() = if (requestable) seasons.filter { !it.have && !it.requested } else emptyList()

        /** What the button says. */
        val label: String get() = when {
            requestable && contentId != null -> "Request more seasons"
            requestable && state == "declined" -> "Declined – ask again"
            requestable -> "Request"
            else -> requestLabel(state, percent)
        }

        /** Worth a button at all: you can ask, or somebody has. */
        val shown: Boolean get() = requestable || state != null
    }

    /** One of your requests, for My requests. */
    data class Asked(val tmdbId: Long, val series: Boolean, val title: String, val year: Int?, val state: String, val percent: Int?, val reason: String?, val seasons: List<Int>) {
        val label: String get() = requestLabel(state, percent) + (reason?.let { ": $it" } ?: "")
    }

    /** Whether you may request here, and by season (asked again every 10 minutes). */
    private val requestRules = ConcurrentHashMap<String, Triple<Long, Boolean, Boolean>>()

    private fun rules(s: MediaServer.Server): Pair<Boolean, Boolean> {
        val key = s.id + "|" + auth(s).profileId
        requestRules[key]?.let { (at, may, bySeason) -> if (System.currentTimeMillis() - at < 600_000) return may to bySeason }
        val o = JSONObject(get(s, "/api/v2/requests/status"))
        val may = o.optBoolean("requests_enabled") && o.optBoolean("allowed")
        val bySeason = o.optBoolean("season_requests_supported")
        requestRules[key] = Triple(System.currentTimeMillis(), may, bySeason)
        return may to bySeason
    }

    /** Where TMDB's [tmdbId] stands on the server; null when it doesn't take requests from you. */
    fun requestInfo(s: MediaServer.Server, tmdbId: Long, series: Boolean): RequestInfo? {
        val (may, bySeason) = rules(s)
        if (!may) return null
        val r = parseRequestInfo(JSONObject(get(s, "/api/v2/requests/detail/${if (series) "series" else "movie"}/$tmdbId")), bySeason)
        // The server only says who's asking now, so a "no" comes from your own list.
        if (r.requestable && r.contentId == null && r.state == null) {
            val last = runCatching { myRequests(s) }.getOrDefault(emptyList()).firstOrNull { it.tmdbId == tmdbId && it.series == series }
            if (last?.state == "declined") return r.copy(state = "declined")
        }
        return r
    }

    /** Asks for [r]; [seasons] empty for a film, or for every season that's missing. */
    fun request(s: MediaServer.Server, r: RequestInfo, seasons: List<Int>) {
        send(s, "POST", "/api/v2/requests", requestBody(r, seasons).toString())
    }

    /** What you've asked for, newest first. */
    fun myRequests(s: MediaServer.Server): List<Asked> =
        objects(JSONObject(get(s, "/api/v2/requests/mine?limit=50")).optJSONArray("items")).map { parseAsked(it) }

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
        val installation = caps.text("installation_id").ifBlank { throw IOException("${s.name} can't play to apps yet") }
        val versions = objects(JSONObject(get(s, "/api/v2/catalog/items/${enc(itemId)}/versions")).optJSONArray("items"))
        val file = versions.firstOrNull()?.text("file_id")?.ifBlank { null } ?: throw IOException("${s.name} has no file for that")
        val body = startBody(installation, file, profile, positionMs, keep = s.own)
        val d = JSONObject(send(s, "POST", "/api/v2/playback/start", body.toString()))
        if (d.text("outcome") != "playable") {
            val t = d.optJSONObject("terminal")
            throw IOException(t?.text("message")?.ifBlank { null } ?: "${s.name} couldn't play that (${t?.text("reason") ?: "no reason given"})")
        }
        val plan = d.optJSONObject("playback_plan") ?: throw IOException("${s.name} answered without a stream")
        val stream = plan.optJSONObject("stream") ?: throw IOException("${s.name} answered without a stream")
        val session = d.text("session_id").ifBlank { plan.text("session_id") }
        if ((stream.optJSONObject("headers")?.length() ?: 0) > 0) {
            com.titanejstudios.tuner.data.AppLog.warn("Silo: the stream asks for headers Flicker doesn't send – it may not play")
        }
        val tl = plan.optJSONObject("timeline")
        val offsetMs = ((tl?.optDouble("timeline_offset_seconds", 0.0) ?: 0.0) * 1000).toLong()
        val startMs = ((tl?.optDouble("player_start_seconds", positionMs / 1000.0) ?: (positionMs / 1000.0)) * 1000).toLong()
        running[session] = Running(installation, offsetMs)
        val delivery = plan.text("delivery")
        val note = if (delivery == "original_http") "original file" else "converted by the server (${delivery.removePrefix("server_").replace('_', ' ')})"
        return Play(abs(s, stream.text("url")), startMs, session, note)
    }

    /** How far into the title the playing [session]'s stream starts. */
    fun offsetMs(session: String): Long = running[session]?.offsetMs ?: 0L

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
        homeCache.remove(homeKey(s))
    }

    /** The start request: this device and what it plays (protocol 3, as Silo's own Android TV app sends). */
    internal fun startBody(installation: String, fileId: String, profileId: String, positionMs: Long, keep: Boolean = true): JSONObject {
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
            // ("client": Silo saves no place or history for this play – Flicker keeps it.)
            .put("progress_persistence", if (keep) "server" else "client")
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
        val raw = c.text("type")
        val playId = c.text("play_content_id").ifBlank { null }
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
            id = c.text("content_id").ifBlank { return null },
            serverId = s.id,
            type = type,
            name = c.text("title").ifBlank { "Untitled" },
            seriesName = c.text("series_title").ifBlank { null },
            seriesId = c.text("series_id").ifBlank { null } ?: if (type == "Series" && playId != null) c.text("content_id") else null,
            season = c.optInt("season_number").takeIf { it > 0 },
            episode = c.optInt("episode_number").takeIf { it > 0 },
            year = c.optInt("year").takeIf { it > 0 },
            overview = c.text("overview").ifBlank { null },
            image = (c.text("series_poster_url").takeIf { episode && it.isNotBlank() } ?: c.text("poster_url").ifBlank { null })?.let { abs(s, it) },
            backdrop = c.text("backdrop_url").ifBlank { null }?.let { abs(s, it) },
            // (A title's own page has where you got to under "user_data".)
            positionMs = if (!s.own) 0L else ((if (c.has("position_seconds")) c else c.optJSONObject("user_data") ?: c).optDouble("position_seconds", 0.0) * 1000).toLong(),
            durationMs = (c.optDouble("duration_seconds", 0.0) * 1000).toLong().takeIf { it > 0 } ?: c.optLong("runtime") * 60_000L,
            played = s.own && state?.optBoolean("played") == true,
            lastPlayedMs = if (!s.own) 0L else parseTime(c.text("progress_updated_at")),
            rating = c.text("content_rating").ifBlank { null },
            genres = c.optJSONArray("genres")?.let { a -> (0 until a.length()).map { if (a.isNull(it)) "" else a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
            score = c.optDouble("rating_imdb", 0.0).takeIf { it > 0 } ?: c.optDouble("rating_tmdb", 0.0).takeIf { it > 0 },
            scoreFrom = if (c.optDouble("rating_imdb", 0.0) > 0) "IMDb" else if (c.optDouble("rating_tmdb", 0.0) > 0) "TMDB" else null,
            addedMs = parseTime(c.text("added_at")),
        )
    }

    // ---------------- Requests to the server ----------------

    /** Servers too old for [OPTIONAL] (Silo turns down a whole request over one option it doesn't know). */
    private val older: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun get(s: MediaServer.Server, path: String, profile: Boolean = true): String {
        val plain = withoutOptions(path)
        if (plain == path) return send(s, "GET", path, null, profile)
        if (s.id in older) return send(s, "GET", plain, null, profile)
        return try {
            send(s, "GET", path, null, profile)
        } catch (e: IOException) {
            val m = e.message.orEmpty()
            if (!m.startsWith("HTTP 422") && !m.startsWith("HTTP 400")) throw e
            send(s, "GET", plain, null, profile).also {
                older += s.id
                com.titanejstudios.tuner.data.AppLog.info("Silo: an older server – asking it more simply")
            }
        }
    }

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
        val fresh = old.copy(access = o.getString("access_token"), refresh = o.text("refresh_token").ifBlank { old.refresh })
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
                val why = runCatching { JSONObject(text).let { it.text("detail").ifBlank { it.text("title") } } }.getOrNull()?.ifBlank { null }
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

        /** Not one library but the whole server (what's shown when Silo doesn't list its libraries). */
        /** A film that stopped at [atMs] of [lengthMs]: too soon to be its end (not known: no). */
        fun stoppedShort(atMs: Long, lengthMs: Long): Boolean = lengthMs > 0 && atMs in 1 until lengthMs - maxOf(60_000L, lengthMs / 20)

        internal fun isEverything(libraryId: String): Boolean = libraryId == ALL_FILMS || libraryId == ALL_SERIES

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** Options that only save data or time: left out for servers that don't know them. */
        private val OPTIONAL = setOf("poster_width", "backdrop_width", "skip_total", "item_limit")

        internal fun withoutOptions(path: String): String {
            val q = path.substringAfter('?', "")
            if (q.isEmpty()) return path
            val kept = q.split('&').filter { it.substringBefore('=') !in OPTIONAL }
            return path.substringBefore('?') + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
        }

        /** How a request's getting on, in words. */
        fun requestLabel(state: String?, percent: Int?): String = when (state) {
            "pending" -> "Requested"
            "approved" -> "Requested – approved"
            "processing" -> if (percent != null) "Requested – $percent% there" else "Requested – on its way"
            "partially_available" -> "Some seasons are in"
            "available" -> "In library"
            "declined" -> "Declined"
            "cancelled" -> "Cancelled"
            "failed" -> "Failed on the server"
            else -> "Requested"
        }

        /** Why the server said no, in its own words where it gives them. */
        fun reason(e: Throwable): String {
            val m = e.message.orEmpty()
            return if (m.startsWith("HTTP ")) m.substringAfter(": ", "the server said no (${m.substringBefore(" from")})") else MediaServer.reason(e)
        }

        internal fun parseRequestInfo(o: JSONObject, bySeason: Boolean, today: String = today()): RequestInfo {
            val q = o.optJSONObject("request")
            val active = q?.text("request_id")?.isNotBlank() == true
            return RequestInfo(
                tmdbId = o.optLong("tmdb_id"),
                series = o.text("media_type") == "series",
                title = o.text("title"),
                year = o.optInt("year").takeIf { it > 0 },
                overview = o.text("overview").ifBlank { null },
                posterPath = o.text("poster_path").ifBlank { null },
                contentId = o.text("library_content_id").ifBlank { null }?.takeIf { o.text("availability") == "available" },
                requestable = q?.optBoolean("requestable") == true,
                state = if (active) q!!.text("state").ifBlank { "pending" } else null,
                percent = percentOf(q),
                seasons = if (!bySeason) emptyList() else objects(o.optJSONArray("seasons")).filter { it.optInt("season_number") > 0 }.map {
                    val n = it.optInt("season_number")
                    val air = it.text("air_date")
                    Season(
                        n, it.text("name").ifBlank { "Season $n" }, it.optInt("episode_count"),
                        have = it.text("availability") == "available", requested = it.optBoolean("requested"),
                        aired = air.isNotBlank() && air <= today && it.optInt("episode_count") > 0,
                    )
                },
            )
        }

        internal fun parseAsked(o: JSONObject): Asked = Asked(
            tmdbId = o.optLong("tmdb_id"), series = o.text("media_type") == "series", title = o.text("title"),
            year = o.optInt("year").takeIf { it > 0 }, state = o.text("state").ifBlank { "pending" }, percent = percentOf(o),
            reason = o.text("outcome_reason").ifBlank { null },
            seasons = o.optJSONArray("seasons")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty(),
        )

        private fun percentOf(o: JSONObject?): Int? = o?.optJSONObject("download")?.takeIf { it.has("percent") }?.optInt("percent")

        internal fun requestBody(r: RequestInfo, seasons: List<Int>): JSONObject = JSONObject()
            .put("media_type", if (r.series) "series" else "movie").put("tmdb_id", r.tmdbId).put("title", r.title)
            .apply {
                r.year?.let { put("year", it) }
                r.overview?.let { put("overview", it) }
                r.posterPath?.let { put("poster_path", it) }
                if (r.series && seasons.isNotEmpty()) put("seasons", JSONArray(seasons.sorted()))
            }

        private fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())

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

/** The text of [key]: empty if it's missing or null (Android's optString would say "null"). */
private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)
