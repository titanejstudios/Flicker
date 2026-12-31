package com.titanejstudios.tuner.integrations

import com.titanejstudios.tuner.data.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Plex: link your account with a 4-character code at plex.tv/link, then Tuner shows your
 * "Continue watching" (On Deck) and can play it, telling Plex how far you got.
 * Everything here blocks – call it off the main thread.
 */
class Plex(private val clientId: String) {
    class Pin(val id: Long, val code: String)
    class Server(
        val name: String,
        val machineId: String,
        val uri: String,
        val token: String,
        /** On this network (fast), or through Plex's relay (slow, limited to 2 Mbps). */
        val local: Boolean = false,
        val relay: Boolean = false,
    )
    class Item(
        val ratingKey: String,
        val title: String,
        val subtitle: String?,
        val image: String?,
        val playUrl: String?,
        val viewOffsetMs: Long,
        val durationMs: Long,
        val server: Server,
        /** When it was last watched (ms), for Carry on watching's order; 0 if unknown. */
        val lastViewedMs: Long = 0L,
    )

    private val PAGE = 200

    /**
     * The file address for a film or episode. Search results sometimes leave it out, so this
     * asks the server for the item itself. Null if Plex won't say.
     */
    fun playUrlFor(server: Server, ratingKey: String): String? {
        val root = JSONObject(read(open("${server.uri}/library/metadata/$ratingKey", token = server.token, timeoutMs = 10_000)))
        val m = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata")?.optJSONObject(0) ?: return null
        val part = m.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)?.optString("key")
        return part?.takeIf { it.isNotBlank() }?.let { "${server.uri}$it?X-Plex-Token=${server.token}" }
    }

    /**
     * A search that couldn't reach a server: logged once every few minutes per server, not for every
     * letter typed (one unreachable server used to fill the problem log).
     */
    private fun logSearchFailure(server: String, e: Exception) {
        val now = System.currentTimeMillis()
        synchronized(searchFailures) {
            val last = searchFailures[server] ?: 0L
            if (now - last < 5 * 60_000L) return
            searchFailures[server] = now
        }
        if (com.titanejstudios.tuner.data.Http.isOffline(e)) AppLog.warn("Plex: search couldn't reach $server (${e.message ?: e.javaClass.simpleName})")
        else AppLog.warn("Plex: search failed on $server", e)
    }

    /** One of a film's or episode's subtitles on the server. [key] is set for separate files (.srt). */
    class SubStream(
        val id: Long,
        val key: String?,
        val codec: String,
        /** ISO 639-1/2 code ("en", "eng"), if Plex knows it. */
        val language: String?,
        val label: String,
        val forced: Boolean,
        val hearingImpaired: Boolean,
    ) {
        /** A text file Flicker can add itself (pictures – PGS, VobSub – can't be). */
        val usable: Boolean get() = key != null && codec.lowercase() in setOf("srt", "subrip", "vtt", "webvtt", "ass", "ssa")
    }

    /** The subtitles Plex has for [ratingKey]: separate files and ones inside the film. */
    fun subtitleStreams(server: Server, ratingKey: String): List<SubStream> {
        val root = JSONObject(read(open("${server.uri}/library/metadata/$ratingKey", token = server.token, timeoutMs = 10_000)))
        val m = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata")?.optJSONObject(0) ?: return emptyList()
        val streams = m.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)?.optJSONArray("Stream") ?: return emptyList()
        return (0 until streams.length()).mapNotNull { streams.optJSONObject(it) }.filter { it.optInt("streamType") == 3 }.map { st ->
            SubStream(
                id = st.optLong("id"),
                key = st.optString("key").takeIf { it.startsWith("/") },
                codec = st.optString("codec"),
                language = (st.optString("languageTag").ifBlank { st.optString("languageCode") }).takeIf { it.isNotBlank() },
                label = st.optString("extendedDisplayTitle").ifBlank { st.optString("displayTitle") }.ifBlank { st.optString("language") }.ifBlank { "Subtitles" },
                forced = st.optBoolean("forced") || st.optInt("forced") == 1,
                hearingImpaired = st.optBoolean("hearingImpaired") || st.optInt("hearingImpaired") == 1,
            )
        }
    }

    /** A separate subtitle file's text (see [SubStream.usable]). */
    fun subtitleText(server: Server, stream: SubStream): String {
        val key = stream.key ?: throw java.io.IOException("That subtitle is inside the film")
        val conn = open("${server.uri}$key?encoding=utf-8", token = server.token, timeoutMs = 20_000)
        return try {
            if (conn.responseCode != 200) throw java.io.IOException("Plex said ${conn.responseCode}")
            conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    /** A film or episode's file, and how demanding it is. */
    class PlayInfo(val originalUrl: String, val bitrateKbps: Int, val height: Int)

    /** The original file's address, its bitrate (kbps, 0 if Plex doesn't say) and picture height. */
    fun playInfo(server: Server, ratingKey: String): PlayInfo? {
        val root = JSONObject(read(open("${server.uri}/library/metadata/$ratingKey", token = server.token, timeoutMs = 10_000)))
        val m = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata")?.optJSONObject(0) ?: return null
        val media = m.optJSONArray("Media")?.optJSONObject(0) ?: return null
        val part = media.optJSONArray("Part")?.optJSONObject(0)?.optString("key")?.takeIf { it.isNotBlank() } ?: return null
        return PlayInfo("${server.uri}$part?X-Plex-Token=${server.token}", media.optInt("bitrate"), media.optInt("height"))
    }

    /**
     * Plex converting the film as it plays, to at most [maxKbps] (what Plex's own app does away from
     * home). HLS, the whole length, so resuming and seeking work as usual.
     */
    fun transcodeUrl(server: Server, ratingKey: String, maxKbps: Int, session: String): String =
        "${server.uri}/video/:/transcode/universal/start.m3u8?" + transcodeParams(server, ratingKey, maxKbps, session)

    private fun transcodeParams(server: Server, ratingKey: String, maxKbps: Int, session: String): String {
        fun e(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        val res = when {
            maxKbps >= 12_000 -> "1920x1080"
            maxKbps >= 4_000 -> "1280x720"
            else -> "854x480"
        }
        return listOf(
            "path" to "/library/metadata/$ratingKey", "mediaIndex" to "0", "partIndex" to "0",
            "protocol" to "hls", "fastSeek" to "1", "directPlay" to "0", "directStream" to "1",
            "directStreamAudio" to "1", "copyts" to "1", "location" to "wan",
            "maxVideoBitrate" to maxKbps.toString(), "videoBitrate" to maxKbps.toString(),
            "videoQuality" to "100", "videoResolution" to res, "subtitles" to "none",
            "session" to session, "X-Plex-Session-Identifier" to session,
            "X-Plex-Client-Identifier" to clientId, "X-Plex-Product" to "Flicker", "X-Plex-Platform" to "Android",
            "X-Plex-Device" to "Android TV", "X-Plex-Token" to server.token,
        ).joinToString("&") { (k, v) -> "$k=${e(v)}" }
    }

    /** Whether this server will convert films for Flicker (its owner can turn that off). */
    fun canTranscode(server: Server, ratingKey: String, maxKbps: Int, session: String): Boolean = runCatching {
        val conn = open("${server.uri}/video/:/transcode/universal/decision?" + transcodeParams(server, ratingKey, maxKbps, session), token = server.token, timeoutMs = 10_000)
        val root = JSONObject(read(conn)).optJSONObject("MediaContainer") ?: return@runCatching true
        val code = root.optInt("generalDecisionCode", 0)
        // 1000s = fine; 2000s and up = Plex won't (conversion turned off, not allowed, server busy…).
        code == 0 || code < 2000
    }.getOrDefault(false)

    /** Tells the server Flicker's finished, so it stops converting. */
    fun stopTranscode(server: Server, session: String) {
        runCatching {
            val conn = open("${server.uri}/video/:/transcode/universal/stop?session=${java.net.URLEncoder.encode(session, "UTF-8")}", token = server.token, timeoutMs = 5_000)
            try { conn.responseCode } finally { conn.disconnect() }
        }
    }

    private fun open(url: String, method: String = "GET", token: String? = null, timeoutMs: Int = 10_000): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Plex-Client-Identifier", clientId)
            setRequestProperty("X-Plex-Product", "Flicker")
            setRequestProperty("X-Plex-Version", "5.2")
            setRequestProperty("X-Plex-Platform", "Android")
            setRequestProperty("X-Plex-Device", "Android TV")
            setRequestProperty("X-Plex-Device-Name", "Flicker")
            token?.let { setRequestProperty("X-Plex-Token", it) }
        }

    private fun read(conn: HttpURLConnection): String = try {
        val code = conn.responseCode
        if (code !in 200..299) throw IllegalStateException("Plex said $code")
        conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    } finally {
        conn.disconnect()
    }

    /** Someone in your Plex Home (Plex's own profiles). */
    class HomeUser(val uuid: String, val title: String, val protected: Boolean, val admin: Boolean, val id: Long = 0L)

    /** The people in your Plex Home (empty if you don't use Plex Home). */
    fun homeUsers(token: String): List<HomeUser> {
        val o = JSONObject(read(open("https://clients.plex.tv/api/v2/home/users", token = token)))
        val a = o.optJSONArray("users") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val u = a.optJSONObject(i) ?: return@mapNotNull null
            val uuid = u.optString("uuid").ifBlank { return@mapNotNull null }
            HomeUser(
                uuid,
                u.optString("title").ifBlank { u.optString("username") }.ifBlank { "Plex user" },
                u.optBoolean("protected"),
                u.optBoolean("admin"),
                u.optLong("id"),
            )
        }
    }

    /** Switches to a Plex Home user: their own token (their watched list, Continue watching and restrictions). */
    fun switchUser(token: String, uuid: String, pin: String?, id: Long = 0L): String {
        val q = pin?.takeIf { it.isNotBlank() }?.let { "?pin=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        val v2 = runCatching {
            JSONObject(read(open("https://clients.plex.tv/api/v2/home/users/$uuid/switch$q", "POST", token = token)))
                .optString("authToken").takeIf { it.isNotBlank() }
        }
        v2.getOrNull()?.let { return it }
        // The older way (by number), which some accounts still need.
        if (id > 0) {
            val text = read(open("https://plex.tv/api/home/users/$id/switch$q", "POST", token = token))
            val token2 = runCatching { JSONObject(text).let { it.optString("authToken").ifBlank { it.optJSONObject("user")?.optString("authToken").orEmpty() } } }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: Regex("authenticationToken=\"([^\"]+)\"").find(text)?.groupValues?.get(1)
            if (!token2.isNullOrBlank()) return token2
        }
        throw v2.exceptionOrNull() ?: IllegalStateException("Plex didn't switch user – wrong PIN?")
    }

    /** Step 1: get a code to type in at plex.tv/link. */
    fun createPin(): Pin {
        val o = JSONObject(read(open("https://plex.tv/api/v2/pins?strong=false", "POST")))
        return Pin(o.getLong("id"), o.getString("code"))
    }

    /** Step 2: ask until the code has been entered – returns the account token then, otherwise null. */
    fun checkPin(pin: Pin): String? {
        val o = JSONObject(read(open("https://plex.tv/api/v2/pins/${pin.id}")))
        return o.optString("authToken").takeIf { it.isNotBlank() && it != "null" }
    }

    /** Your Plex servers, each with the first address that answers (home network first). */
    fun servers(token: String): List<Server> {
        val arr = JSONArray(read(open("https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", token = token)))
        val out = ArrayList<Server>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (!r.optString("provides").contains("server")) continue
            val serverToken = r.optString("accessToken").ifBlank { token }
            val conns = r.optJSONArray("connections") ?: continue
            val list = (0 until conns.length()).map { conns.getJSONObject(it) }
                .sortedBy { (if (it.optBoolean("local")) 0 else 1) + (if (it.optBoolean("relay")) 2 else 0) }
            for (c in list) {
                val uri = c.optString("uri").trimEnd('/')
                if (uri.isBlank()) continue
                val ok = runCatching {
                    val conn = open("$uri/identity", token = serverToken, timeoutMs = 3_000)
                    try { conn.responseCode in 200..299 } finally { conn.disconnect() }
                }.getOrDefault(false)
                if (ok) {
                    out += Server(
                        r.optString("name", "Plex"), r.optString("clientIdentifier"), uri, serverToken,
                        local = c.optBoolean("local"), relay = c.optBoolean("relay"),
                    )
                    break
                }
            }
        }
        return out
    }

    /** "Continue watching" from every server, newest first. */
    fun onDeck(servers: List<Server>): List<Item> {
        val out = ArrayList<Triple<Long, String, Item>>()
        for (s in servers) {
            try {
                val root = JSONObject(read(open("${s.uri}/library/onDeck", token = s.token)))
                val md = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: continue
                for (i in 0 until md.length()) {
                    val m = md.getJSONObject(i)
                    val episode = m.optString("type") == "episode"
                    val title = if (episode) m.optString("grandparentTitle") else m.optString("title")
                    val sub = if (episode) "S${m.optInt("parentIndex")} E${m.optInt("index")}  ${m.optString("title")}" else m.optString("year").takeIf { it.isNotBlank() && it != "0" }
                    val thumb = m.optString("art").ifBlank { m.optString("thumb") }.ifBlank { m.optString("grandparentThumb") }
                    val image = thumb.takeIf { it.isNotBlank() }?.let {
                        "${s.uri}/photo/:/transcode?width=480&height=270&minSize=1&upscale=1&url=" +
                            URLEncoder.encode(it, "UTF-8") + "&X-Plex-Token=" + s.token
                    }
                    val part = m.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)?.optString("key")
                    val playUrl = part?.takeIf { it.isNotBlank() }?.let { "${s.uri}$it?X-Plex-Token=${s.token}" }
                    // The same film can be in several libraries (Films, Films 4K…) or on two servers:
                    // Plex gives them the same guid, so keep just the one watched most recently.
                    val same = m.optString("guid").takeIf { it.isNotBlank() && !it.startsWith("local://") }
                        ?: if (episode) "$title|${m.optInt("parentIndex")}|${m.optInt("index")}".lowercase()
                        else "$title|${m.optString("year")}".lowercase()
                    out += Triple(m.optLong("lastViewedAt"), same, Item(
                        m.optString("ratingKey"), title, sub, image, playUrl, m.optLong("viewOffset"), m.optLong("duration"), s,
                        lastViewedMs = m.optLong("lastViewedAt") * 1000,
                    ))
                }
            } catch (e: Exception) {
                AppLog.warn("Plex: couldn't read Continue watching from ${s.name}", e)
            }
        }
        return out.sortedByDescending { it.first }.distinctBy { it.second }.map { it.third }
    }

    // ---------------- Library browsing ----------------

    /** One Plex library ("Films", "TV Programmes"…) on one server. */
    class Section(val key: String, val title: String, val type: String, val server: Server) {
        val id: String get() = server.machineId + "/" + key
        val isShows: Boolean get() = type == "show"
    }

    /** A film, a show or an episode in a library. */
    class Entry(
        val ratingKey: String,
        val title: String,
        val year: String?,
        /** Poster for films and shows, a still for episodes. */
        val image: String?,
        val type: String,
        val playUrl: String?,
        val viewOffsetMs: Long,
        val durationMs: Long,
        val watched: Boolean,
        val summary: String?,
        val rating: String?,
        val season: Int,
        val episode: Int,
        /** Shows: how many episodes, and how many you've watched. */
        val leafCount: Int,
        val viewedLeafCount: Int,
        val server: Server,
        /** Which library it's in ("Movies (4K)") – shown in search results. */
        val library: String? = null,
        /** The library's key on its server (for kids' libraries). */
        val sectionKey: String? = null,
        /** Wide background picture (16:9), for Home's big top area and wide tiles. */
        val art: String? = null,
        /** The age rating Plex has ("PG", "gb/12A", "TV-14"…). */
        val contentRating: String? = null,
        /** Episodes: their show's key and name (to open the show from anywhere). */
        val showKey: String? = null,
        val showName: String? = null,
        /** Genres Plex knows ("Comedy", "Horror"…), for mood picks. */
        val genres: List<String> = emptyList(),
        /** IMDb or TMDB score out of 10, for "Highest rated" (null when Plex only has Rotten Tomatoes or nothing). */
        val score: Double? = null,
        /** What the file is, for the badges on its poster: "4K", "1080P", "5.1"… (see qualityOf). */
        val quality: List<String> = emptyList(),
    ) {
        val isShow: Boolean get() = type == "show"

        /**
         * A lighter copy for big in-memory indexes (matching titles across a whole library): without
         * the description and wide picture, which are most of an entry's size. Opening its info
         * card fetches those again.
         */
        fun slim(): Entry = Entry(
            ratingKey, title, year, image, type, playUrl, viewOffsetMs, durationMs, watched, null, rating, season, episode,
            leafCount, viewedLeafCount, server, library, sectionKey, null, contentRating, showKey, showName, genres, score, quality,
        )

        /** The same entry with someone else's progress (a profile that keeps its own, see PlexPrivate). */
        fun withProgress(offsetMs: Long, isWatched: Boolean, viewedLeaves: Int = viewedLeafCount): Entry = Entry(
            ratingKey, title, year, image, type, playUrl, offsetMs, durationMs, isWatched, summary, rating, season, episode,
            leafCount, viewedLeaves, server, library, sectionKey, art, contentRating, showKey, showName, genres, score, quality,
        )

        /** An episode's show, as an entry its page can open. */
        fun showEntry(): Entry? {
            val key = showKey?.takeIf { type == "episode" && it.isNotBlank() } ?: return null
            return Entry(key, showName ?: title, null, null, "show", null, 0L, 0L, false, null, null, 0, 0, 0, 0, server, library, sectionKey, null, contentRating)
        }

        /** For the player (which plays Plex.Item). */
        fun toItem(showTitle: String? = null): Item = Item(
            ratingKey,
            if (type == "episode" && showTitle != null) showTitle else title,
            if (type == "episode") "S$season E$episode  $title" else year,
            image, playUrl, viewOffsetMs, durationMs, server,
        )
    }

    /** A film or episode as Plex has it now (watched or not; an episode's show and season). Null if Plex doesn't answer. */
    fun entryFor(s: Server, ratingKey: String): Entry? = runCatching {
        val md = JSONObject(read(open("${s.uri}/library/metadata/$ratingKey", token = s.token)))
            .optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: return null
        entries(md, s, poster = false).firstOrNull()
    }.getOrNull()

    /** Film and TV libraries on every server (music and photos are left out). */
    fun sections(servers: List<Server>): List<Section> {
        val out = ArrayList<Section>()
        for (s in servers) {
            try {
                val root = JSONObject(read(open("${s.uri}/library/sections", token = s.token)))
                val dirs = root.optJSONObject("MediaContainer")?.optJSONArray("Directory") ?: continue
                for (i in 0 until dirs.length()) {
                    val d = dirs.getJSONObject(i)
                    val type = d.optString("type")
                    if (type != "movie" && type != "show") continue
                    out += Section(d.optString("key"), d.optString("title"), type, s)
                }
            } catch (e: Exception) {
                AppLog.warn("Plex: couldn't list the libraries on ${s.name}", e)
            }
        }
        return out
    }

    /**
     * Everything in a library, in Plex's own A–Z order. Fetched [PAGE] at a time: a big library
     * in one go is hundreds of MB of JSON, more than a TV app is allowed. [onPage] gets the list so far.
     */
    fun sectionItems(
        section: Section,
        sort: String? = null,
        title: String? = null,
        genre: String? = null,
        onPage: (List<Entry>) -> Unit = {},
    ): List<Entry> {
        val s = section.server
        val q = listOfNotNull(
            sort?.let { "sort=" + URLEncoder.encode(it, "UTF-8") },
            genre?.let { "genre=" + URLEncoder.encode(it, "UTF-8") },
            title?.takeIf { it.isNotBlank() }?.let { "title=" + URLEncoder.encode(it.trim(), "UTF-8") },
        ).joinToString("&")
        val url = "${s.uri}/library/sections/${section.key}/all" + (if (q.isEmpty()) "" else "?$q")
        return paged(url, s, poster = true, onPage = onPage)
    }

    /**
     * The episode after this one (the next season's first, at a season's end), wherever it was
     * started from – Home's Continue watching doesn't know the rest of the show. Null at the end.
     */
    fun nextEpisode(s: Server, ratingKey: String): Pair<Entry, String>? {
        val md = JSONObject(read(open("${s.uri}/library/metadata/$ratingKey", token = s.token)))
            .optJSONObject("MediaContainer")?.optJSONArray("Metadata")?.optJSONObject(0) ?: return null
        if (md.optString("type") != "episode") return null
        val show = md.optString("grandparentRatingKey").ifBlank { return null }
        val all = paged("${s.uri}/library/metadata/$show/allLeaves", s, poster = false)
            .sortedWith(compareBy({ it.season }, { it.episode }))
        val i = all.indexOfFirst { it.ratingKey == ratingKey }
        val next = (if (i >= 0) all.getOrNull(i + 1) else null) ?: return null
        return next to md.optString("grandparentTitle")
    }

    /** Every episode of a show, season by season. */
    fun episodes(show: Entry): List<Entry> {
        val s = show.server
        return paged("${s.uri}/library/metadata/${show.ratingKey}/allLeaves", s, poster = false)
            .sortedWith(compareBy({ it.season }, { it.episode }))
    }

    private fun paged(base: String, s: Server, poster: Boolean, onPage: (List<Entry>) -> Unit = {}): List<Entry> {
        val out = ArrayList<Entry>()
        var start = 0
        while (true) {
            val sep = if ('?' in base) '&' else '?'
            val url = "$base${sep}X-Plex-Container-Start=$start&X-Plex-Container-Size=$PAGE"
            val conn = open(url, token = s.token, timeoutMs = 30_000).apply {
                setRequestProperty("X-Plex-Container-Start", start.toString())
                setRequestProperty("X-Plex-Container-Size", PAGE.toString())
            }
            val root = JSONObject(read(conn))
            val page = entries(root, s, poster)
            out += page
            onPage(out.toList())
            val total = root.optJSONObject("MediaContainer")?.optInt("totalSize", -1) ?: -1
            start += PAGE
            if (page.isEmpty() || page.size < PAGE && total < 0 || total in 0..start) break
            if (Thread.currentThread().isInterrupted) break
        }
        return out
    }

    private fun entries(root: JSONObject, s: Server, poster: Boolean): List<Entry> {
        val md = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: return emptyList()
        return entries(md, s, poster)
    }

    /**
     * Searches every library on every server, the way the Plex app does: it copes with
     * missing words, typos and "the", and finds films by actor or director too.
     * Films and shows only; the same title in two libraries (Films and Films 4K) appears once.
     */
    fun search(servers: List<Server>, query: String, dedupe: Boolean = true, onFail: (Server) -> Unit = {}, only: (Entry) -> Boolean = { true }): List<Entry> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val found = ArrayList<Entry>()
        for (s in servers) {
            try {
                val url = "${s.uri}/hubs/search?query=" + URLEncoder.encode(q, "UTF-8") +
                    "&limit=40&includeCollections=0&includeExternalMedia=0"
                val hubs = JSONObject(read(open(url, token = s.token, timeoutMs = 20_000)))
                    .optJSONObject("MediaContainer")?.optJSONArray("Hub") ?: continue
                for (i in 0 until hubs.length()) {
                    val hub = hubs.optJSONObject(i) ?: continue
                    if (hub.optString("type") !in setOf("movie", "show")) continue
                    val md = hub.optJSONArray("Metadata") ?: continue
                    found += entries(md, s, poster = true).filter { it.type == "movie" || it.type == "show" }
                }
            } catch (e: Exception) {
                logSearchFailure(s.name, e)
                onFail(s)
            }
        }
        // Best matches first: exact title, then starts with, then has every word, then the rest (Plex's order).
        val words = norm(q).split(' ').filter { it.isNotBlank() }
        fun score(e: Entry): Int {
            val t = norm(e.title)
            return when {
                t == norm(q) -> 0
                t.startsWith(norm(q)) -> 1
                words.all { it in t } -> 2
                words.any { it in t } -> 3
                else -> 4
            }
        }
        // ([only] before copies are dropped: the one kept could be in a library a child can't see.)
        return found
            .filter(only)
            .withIndex()
            .sortedWith(compareBy({ score(it.value) }, { it.index }))
            .map { it.value }
            .let { list -> if (dedupe) list.distinctBy { "${it.type}|${norm(it.title)}|${it.year}" } else list }
    }

    /**
     * Every copy of a film across your libraries and servers (Films, Films 4K…), best first:
     * 4K, then the rest. Matches the title exactly (ignoring "The", punctuation) and the year if known.
     */
    fun copiesOf(servers: List<Server>, title: String, year: String?): List<Entry> {
        val want = norm(title)
        if (want.isEmpty()) return emptyList()
        return search(servers, title, dedupe = false)
            .filter { it.type == "movie" && norm(it.title) == want && (year == null || it.year == null || it.year == year) }
            .distinctBy { it.server.machineId + "/" + it.ratingKey }
            .sortedBy { if (it.library?.contains("4k", ignoreCase = true) == true || it.library?.contains("uhd", ignoreCase = true) == true) 0 else 1 }
    }

    /** A show in your Plex libraries with exactly this title (ignoring "The" and punctuation). */
    fun showNamed(servers: List<Server>, title: String): Entry? {
        val want = norm(title)
        return search(servers, title).firstOrNull { it.type == "show" && norm(it.title) == want }
    }

    /** Newest films and shows from every server, newest first (shows once, however many episodes arrived). */
    fun recentlyAdded(servers: List<Server>, limit: Int = 30): List<Entry> {
        val out = ArrayList<Pair<Long, Entry>>()
        for (s in servers) {
            try {
                val root = JSONObject(read(open("${s.uri}/library/recentlyAdded?X-Plex-Container-Start=0&X-Plex-Container-Size=60", token = s.token, timeoutMs = 20_000)))
                val md = root.optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: continue
                for (i in 0 until md.length()) {
                    val m = md.getJSONObject(i)
                    // Seasons and episodes stand for their show.
                    val show = when (m.optString("type")) {
                        "season" -> Triple(m.optString("parentRatingKey"), m.optString("parentTitle"), m.optString("parentThumb"))
                        "episode" -> Triple(m.optString("grandparentRatingKey"), m.optString("grandparentTitle"), m.optString("grandparentThumb"))
                        else -> null
                    }
                    val copy = JSONObject(m.toString())
                    if (show != null) {
                        if (show.first.isBlank()) continue
                        if (copy.optString("art").isBlank()) copy.put("art", m.optString("grandparentArt").ifBlank { m.optString("parentArt") })
                        copy.put("ratingKey", show.first).put("title", show.second).put("type", "show")
                            .put("thumb", show.third).put("year", "").put("summary", "")
                            .remove("Media")
                    } else if (m.optString("type") != "movie") continue
                    val arr = org.json.JSONArray().put(copy)
                    entries(arr, s, poster = true).firstOrNull()?.let { out += m.optLong("addedAt") to it }
                }
            } catch (e: Exception) {
                AppLog.warn("Plex: couldn't read recently added from ${s.name}", e)
            }
        }
        return out.sortedByDescending { it.first }.map { it.second }
            .distinctBy { "${it.type}|${norm(it.title)}|${it.year}" }
            .take(limit)
    }

    /** Films and shows like this one, from your own library (Plex's "More like this"). */
    fun similar(server: Server, ratingKey: String): List<Entry> {
        // Newer servers: related hubs; older ones: /similar.
        runCatching {
            val root = JSONObject(read(open("${server.uri}/hubs/metadata/$ratingKey/related?count=20", token = server.token, timeoutMs = 15_000)))
            val hubs = root.optJSONObject("MediaContainer")?.optJSONArray("Hub")
            val out = ArrayList<Entry>()
            if (hubs != null) for (i in 0 until hubs.length()) {
                val md = hubs.optJSONObject(i)?.optJSONArray("Metadata") ?: continue
                out += entries(md, server, poster = true).filter { it.type == "movie" || it.type == "show" }
            }
            if (out.isNotEmpty()) return out.distinctBy { it.ratingKey }.filter { it.ratingKey != ratingKey }
        }
        val root = JSONObject(read(open("${server.uri}/library/metadata/$ratingKey/similar?count=20", token = server.token, timeoutMs = 15_000)))
        return entries(root, server, poster = true).filter { it.ratingKey != ratingKey }
    }

    /** A library's genres: (Plex's id, name). */
    fun genres(section: Section): List<Pair<String, String>> {
        val s = section.server
        val root = JSONObject(read(open("${s.uri}/library/sections/${section.key}/genre", token = s.token, timeoutMs = 15_000)))
        val dirs = root.optJSONObject("MediaContainer")?.optJSONArray("Directory") ?: return emptyList()
        return (0 until dirs.length()).mapNotNull { i ->
            val d = dirs.optJSONObject(i) ?: return@mapNotNull null
            val key = d.optString("key").substringAfterLast('/').substringAfterLast('=')
            val title = d.optString("title")
            if (key.isBlank() || title.isBlank()) null else key to title
        }
    }

    /** Marks one item (by its key) watched or unwatched – an episode from Carry on watching. */
    fun setWatchedKey(s: Server, ratingKey: String, watched: Boolean) {
        val action = if (watched) "scrobble" else "unscrobble"
        read(open("${s.uri}/:/$action?identifier=com.plexapp.plugins.library&key=$ratingKey", token = s.token))
    }

    /** Marks a film, episode or whole show watched or unwatched on the Plex server. */
    fun setWatched(entry: Entry, watched: Boolean) {
        val s = entry.server
        val action = if (watched) "scrobble" else "unscrobble"
        read(open("${s.uri}/:/$action?identifier=com.plexapp.plugins.library&key=${entry.ratingKey}", token = s.token))
    }

    /** How long the server takes to answer, in milliseconds (for Check everything). */
    fun ping(s: Server): Long {
        val t = System.currentTimeMillis()
        read(open("${s.uri}/identity", token = s.token, timeoutMs = 8_000))
        return System.currentTimeMillis() - t
    }

    private fun norm(s: String) = com.titanejstudios.tuner.data.PlainText.run { withoutArticle(words(s)) }

    /**
     * A file's badges from what a library list says of it: its picture ("4K", "1080P", "720P", "SD")
     * and surround sound ("5.1", "7.1"). HDR and Atmos aren't in the list, so they're left off.
     */
    internal fun qualityOf(media: JSONObject?): List<String> {
        if (media == null) return emptyList()
        val res = when (media.optString("videoResolution").lowercase()) {
            "4k", "2160" -> "4K"
            "1080" -> "1080P"
            "720" -> "720P"
            "sd", "480", "576" -> "SD"
            else -> null
        }
        val audio = when (media.optInt("audioChannels")) {
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        }
        return listOfNotNull(res, audio)
    }

    private fun entries(md: org.json.JSONArray, s: Server, poster: Boolean): List<Entry> {
        val out = ArrayList<Entry>(md.length())
        for (i in 0 until md.length()) {
            val m = md.getJSONObject(i)
            val thumb = m.optString("thumb").ifBlank { m.optString("parentThumb") }.ifBlank { m.optString("grandparentThumb") }
            val (w, h) = if (poster) 300 to 450 else 480 to 270
            val image = thumb.takeIf { it.isNotBlank() }?.let {
                "${s.uri}/photo/:/transcode?width=$w&height=$h&minSize=1&upscale=1&url=" +
                    URLEncoder.encode(it, "UTF-8") + "&X-Plex-Token=" + s.token
            }
            val part = m.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)?.optString("key")
            val playUrl = part?.takeIf { it.isNotBlank() }?.let { "${s.uri}$it?X-Plex-Token=${s.token}" }
            val (rating, score) = ratingOf(m)
            out += Entry(
                ratingKey = m.optString("ratingKey"),
                title = m.optString("title"),
                year = m.optString("year").takeIf { it.isNotBlank() && it != "0" },
                image = image,
                type = m.optString("type"),
                playUrl = playUrl,
                viewOffsetMs = m.optLong("viewOffset"),
                durationMs = m.optLong("duration"),
                watched = m.optInt("viewCount") > 0,
                summary = m.optString("summary").takeIf { it.isNotBlank() }?.take(600),
                rating = rating,
                season = m.optInt("parentIndex"),
                episode = m.optInt("index"),
                leafCount = m.optInt("leafCount"),
                viewedLeafCount = m.optInt("viewedLeafCount"),
                server = s,
                library = m.optString("librarySectionTitle").takeIf { it.isNotBlank() },
                sectionKey = m.optString("librarySectionID").takeIf { it.isNotBlank() && it != "0" },
                contentRating = m.optString("contentRating").ifBlank { m.optString("grandparentContentRating") }.takeIf { it.isNotBlank() },
                art = m.optString("art").ifBlank { m.optString("grandparentArt") }.takeIf { it.isNotBlank() }?.let {
                    "${s.uri}/photo/:/transcode?width=960&height=540&minSize=1&upscale=1&url=" +
                        URLEncoder.encode(it, "UTF-8") + "&X-Plex-Token=" + s.token
                },
                showKey = m.optString("grandparentRatingKey").takeIf { it.isNotBlank() },
                showName = m.optString("grandparentTitle").takeIf { it.isNotBlank() },
                score = score,
                genres = m.optJSONArray("Genre")?.let { g -> (0 until g.length()).mapNotNull { g.optJSONObject(it)?.optString("tag")?.takeIf { t -> t.isNotBlank() } } } ?: emptyList(),
                quality = qualityOf(m.optJSONArray("Media")?.optJSONObject(0)),
            )
        }
        return out
    }

    /**
     * The IMDb score, when Plex has one: either in its list of ratings, or as the main
     * audience rating when the library's ratings source is IMDb.
     */
    private fun imdbRating(m: JSONObject): Double? {
        m.optJSONArray("Rating")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (r.optString("image").startsWith("imdb://")) r.optDouble("value", 0.0).takeIf { it > 0.0 }?.let { return it }
            }
        }
        if (m.optString("audienceRatingImage").startsWith("imdb://")) return m.optDouble("audienceRating", 0.0).takeIf { it > 0.0 }
        if (m.optString("ratingImage").startsWith("imdb://")) return m.optDouble("rating", 0.0).takeIf { it > 0.0 }
        return null
    }

    /**
     * The rating to show, and a score out of 10 to sort by. IMDb first, then TMDB; Rotten Tomatoes
     * is a percentage of reviews that liked it (a small film with five good reviews is "100%"),
     * so it's shown as 🍅 92% and never counted as a score out of 10. A rating from an unknown
     * source isn't shown at all.
     */
    private fun ratingOf(m: JSONObject): Pair<String?, Double?> {
        val uk = java.util.Locale.UK
        imdbRating(m)?.let { return "IMDb " + String.format(uk, "%.1f", it) to it }
        fun tmdb(): Double? {
            m.optJSONArray("Rating")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i) ?: continue
                    if (r.optString("image").startsWith("themoviedb://")) r.optDouble("value", 0.0).takeIf { it > 0.0 }?.let { return it }
                }
            }
            if (m.optString("audienceRatingImage").startsWith("themoviedb://")) return m.optDouble("audienceRating", 0.0).takeIf { it > 0.0 }
            if (m.optString("ratingImage").startsWith("themoviedb://")) return m.optDouble("rating", 0.0).takeIf { it > 0.0 }
            return null
        }
        tmdb()?.let { return "TMDB " + String.format(uk, "%.1f", it) to it }
        val rt = when {
            m.optString("ratingImage").contains("rottentomatoes") -> m.optDouble("rating", 0.0)
            m.optString("audienceRatingImage").contains("rottentomatoes") -> m.optDouble("audienceRating", 0.0)
            else -> 0.0
        }
        if (rt > 0.0) return "🍅 " + Math.round(rt * 10) + "%" to null
        return null to null
    }

    /** Tells Plex where you are, so Continue watching stays right in the Plex app too. */
    fun timeline(item: Item, state: String, positionMs: Long, durationMs: Long) {
        val url = "${item.server.uri}/:/timeline?ratingKey=${item.ratingKey}" +
            "&key=" + URLEncoder.encode("/library/metadata/${item.ratingKey}", "UTF-8") +
            "&state=$state&time=$positionMs&duration=${if (durationMs > 0) durationMs else item.durationMs}"
        runCatching { read(open(url, token = item.server.token, timeoutMs = 5_000)) }
    }
}

/** When each Plex server's search last failed (see Plex.logSearchFailure). */
private val searchFailures = HashMap<String, Long>()
