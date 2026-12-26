package com.titanejstudios.tuner.integrations

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Emby and Jellyfin servers (Jellyfin began as a copy of Emby, so they answer the same questions in
 * the same way). Shared with the PC app.
 *
 * Sign in with the server's address, a username and a password; after that everything goes with
 * the token it gives back. Films and episodes play straight from the server ("direct stream"), or
 * converted to fit a slower connection away from home.
 */
class MediaServer(private val deviceId: String, private val deviceName: String, private val version: String, tv: Boolean = true) {

    /** Silo's own connection, for [SiloApi.KIND] servers (every call below hands those over). */
    val silo = SiloApi(deviceId, deviceName, version, tv)

    /** Signed in to Silo, but which profile? (One with a PIN, or several to choose from.) */
    class NeedsProfile(val server: Server, val profiles: List<SiloApi.Profile>) : IOException("Choose a profile")

    /** A server you've signed in to. [token] never goes in backups (see Store). */
    data class Server(
        val id: String,
        val kind: String,
        val name: String,
        val url: String,
        val userId: String,
        val userName: String,
        val token: String,
        /** Signed in as the person watching; false: somebody else's (see [MediaWho]) – nothing of theirs is shown, or added to. */
        val own: Boolean = true,
    ) {
        /** "Emby" or "Jellyfin". */
        val label: String get() = labelOf(kind)

        /** On your home network (plays the original file; no conversion needed). */
        val local: Boolean get() = isLocalAddress(url)
    }

    /** A film, series or episode. */
    data class Item(
        val id: String,
        val serverId: String,
        /** "Movie", "Series", "Episode" (or "Season", "Folder"…). */
        val type: String,
        val name: String,
        val seriesName: String?,
        val seriesId: String?,
        val season: Int?,
        val episode: Int?,
        val year: Int?,
        val overview: String?,
        val image: String?,
        val backdrop: String?,
        val positionMs: Long,
        val durationMs: Long,
        val played: Boolean,
        val lastPlayedMs: Long,
        val rating: String?,
        /** Silo: what it says a title is, how it's scored and when it was added (for Films & TV's rows). */
        val genres: List<String> = emptyList(),
        val score: Double? = null,
        /** Whose score it is ("IMDb" or "TMDB"). */
        val scoreFrom: String? = null,
        val addedMs: Long = 0L,
        /** An episode: when it was first shown ("2026-11-03"), if the server says. */
        val aired: String? = null,
    ) {
        val isSeries: Boolean get() = type == "Series"
        val playable: Boolean get() = type == "Movie" || type == "Episode" || type == "Video" || type == "MusicVideo"

        /** "Breaking Bad · S2 E3" for an episode, the year for a film. */
        val subtitle: String?
            get() = if (type == "Episode") listOfNotNull(seriesName, if (season != null && episode != null) "S$season E$episode" else null).joinToString(" · ").ifEmpty { null }
            else year?.toString()

        /** The title to show: the episode's own name with its series in [subtitle]. */
        val title: String get() = name
    }

    /** A library on the server ("Films", "TV Programmes"…). */
    data class Library(val id: String, val name: String, val kind: String?)

    /** A server answering on the home network. */
    data class Found(val name: String, val url: String, val kind: String)

    // ---------------- Signing in ----------------

    /**
     * Signs in. Returns the server, or throws with a plain reason ("Wrong username or password",
     * "Can't find that server"…).
     */
    fun signIn(address: String, username: String, password: String): Server {
        val tries = addressesToTry(address)
        // Silo's own connection (hosted Silo servers often offer only that): where the web page is.
        for (base in siloAddressesToTry(address)) {
            if (!silo.answers(base)) continue
            val (server, profiles) = silo.signIn(base, username, password)
            val only = profiles.singleOrNull() ?: profiles.firstOrNull { it.primary }.takeIf { profiles.size == 1 }
            if (only != null && !only.hasPin) return silo.useProfile(server, only, null) ?: server
            if (profiles.isEmpty()) return server
            throw NeedsProfile(server, profiles)
        }
        var url = tries.last()
        var info: JSONObject? = null
        var problem: IOException? = null
        for (t in tries) {
            try {
                info = JSONObject(get(t, "/System/Info/Public", null))
                url = t
                break
            } catch (e: IOException) {
                if (problem == null) problem = IOException(reason(e), e)
            } catch (e: org.json.JSONException) {
                problem = IOException("That address answered, but not like an Emby, Jellyfin or Silo server – check it (and the port, usually :8096)")
            }
        }
        if (info == null) throw problem ?: IOException("Couldn't reach that server")
        val kind = kindOf(info.optString("ProductName"), info.has("StartupWizardCompleted"))
        val body = JSONObject().put("Username", username).put("Pw", password).toString()
        val reply = try {
            JSONObject(post(url, "/Users/AuthenticateByName", null, body))
        } catch (e: IOException) {
            val code = Regex("HTTP (\\d{3})").find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            throw IOException(if (code == 401 || code == 400 || code == 403) "Wrong username or password" else reason(e), e)
        }
        val user = reply.optJSONObject("User") ?: throw IOException("The server didn't sign you in – check the username and password")
        val token = reply.optString("AccessToken").ifEmpty { throw IOException("The server didn't sign you in – check the username and password") }
        return Server(
            id = info.optString("Id").ifEmpty { reply.optString("ServerId") }.ifEmpty { url },
            kind = kind,
            name = info.optString("ServerName").ifEmpty { labelOf(kind) },
            url = url,
            userId = user.optString("Id"),
            userName = user.optString("Name").ifEmpty { username },
            token = token,
        )
    }

    /** Tells the server this device has signed out (the token stops working). */
    fun signOut(s: Server) {
        if (s.kind == SiloApi.KIND) return silo.signOut(s)
        runCatching { post(s.url, "/Sessions/Logout", s.token, "") }
    }

    // ---------------- What's on the server ----------------

    /** Carry on watching: part-watched films and episodes, most recent first. */
    fun resume(s: Server, limit: Int = 20): List<Item> = if (!s.own) emptyList() else if (s.kind == SiloApi.KIND) silo.resume(s) else
        items(s, JSONObject(get(s.url, "/Users/${s.userId}/Items/Resume?Limit=$limit&MediaTypes=Video&Recursive=true&Fields=$FIELDS&EnableImageTypes=Primary,Backdrop,Thumb", s.token)))

    /** Next up: the next episode of series you're part-way through. */
    fun nextUp(s: Server, limit: Int = 20): List<Item> = if (!s.own) emptyList() else if (s.kind == SiloApi.KIND) silo.nextUp(s) else
        items(s, JSONObject(get(s.url, "/Shows/NextUp?UserId=${s.userId}&Limit=$limit&Fields=$FIELDS", s.token)))

    /** Recently added films and series. */
    fun latest(s: Server, limit: Int = 30): List<Item> {
        if (s.kind == SiloApi.KIND) return silo.latest(s)
        val a = JSONArray(get(s.url, "/Users/${s.userId}/Items/Latest?Limit=$limit&IncludeItemTypes=Movie,Series&Fields=$FIELDS&GroupItems=true", s.token))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> item(s, o) } }
    }

    /** Your libraries (films and TV only). */
    fun libraries(s: Server): List<Library> {
        if (s.kind == SiloApi.KIND) return silo.libraries(s)
        val o = JSONObject(get(s.url, "/Users/${s.userId}/Views", s.token))
        val a = o.optJSONArray("Items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val v = a.optJSONObject(i) ?: return@mapNotNull null
            val kind = v.optString("CollectionType").ifEmpty { null }
            if (kind != null && kind !in setOf("movies", "tvshows", "homevideos", "mixed", "boxsets")) return@mapNotNull null
            Library(v.optString("Id"), v.optString("Name"), kind)
        }
    }

    /** A library's films and series, A–Z, a page at a time. */
    fun libraryItems(s: Server, libraryId: String, start: Int = 0, limit: Int = 200): Pair<List<Item>, Int> {
        if (s.kind == SiloApi.KIND) return silo.libraryItems(s, libraryId, start, limit)
        val o = JSONObject(get(s.url, "/Users/${s.userId}/Items?ParentId=$libraryId&Recursive=true&IncludeItemTypes=Movie,Series,Video&SortBy=SortName&SortOrder=Ascending&StartIndex=$start&Limit=$limit&Fields=$FIELDS", s.token))
        return items(s, o) to o.optInt("TotalRecordCount", 0)
    }

    /** Every episode of a series, in order. */
    fun episodes(s: Server, seriesId: String): List<Item> = if (s.kind == SiloApi.KIND) silo.episodes(s, seriesId) else
        items(s, JSONObject(get(s.url, "/Shows/$seriesId/Episodes?UserId=${s.userId}&Fields=$FIELDS", s.token)))
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

    /** Every film (or show), newest added first, up to [most] (see [SiloApi.titles]). */
    fun titles(s: Server, series: Boolean, most: Int, busy: () -> Boolean = { false }): List<Item> {
        if (s.kind == SiloApi.KIND) return silo.titles(s, series, most, busy)
        val out = ArrayList<Item>()
        while (out.size < most) {
            while (busy()) Thread.sleep(5_000)
            val o = JSONObject(get(s.url, "/Users/${s.userId}/Items?Recursive=true&IncludeItemTypes=${if (series) "Series" else "Movie"}" +
                "&SortBy=DateCreated,SortName&SortOrder=Descending&StartIndex=${out.size}&Limit=200&Fields=Genres,DateCreated,ProductionYear,OfficialRating&EnableImageTypes=Primary", s.token))
            val page = items(s, o)
            if (page.isEmpty()) break
            // (Where you'd got to is asked for when it's played: this list is hours old by then.)
            page.mapTo(out) { it.copy(overview = null, backdrop = null, positionMs = 0L, played = false, lastPlayedMs = 0L) }
            if (out.size >= o.optInt("TotalRecordCount", 0)) break
        }
        return out.distinctBy { it.id }.take(most)
    }

    /** One title as it is now (where you've got to, a fresh poster). */
    fun itemById(s: Server, id: String): Item? = if (s.kind == SiloApi.KIND) silo.itemById(s, id) else
        item(s, JSONObject(get(s.url, "/Users/${s.userId}/Items/${enc(id)}?Fields=$FIELDS", s.token)))

    /** Films, series and episodes matching [query]. */
    fun search(s: Server, query: String, limit: Int = 30): List<Item> {
        if (s.kind == SiloApi.KIND) return silo.search(s, query, limit)
        val q = URLEncoder.encode(query, "UTF-8")
        return items(s, JSONObject(get(s.url, "/Users/${s.userId}/Items?SearchTerm=$q&Recursive=true&IncludeItemTypes=Movie,Series,Episode&Limit=$limit&Fields=$FIELDS", s.token)))
    }

    // ---------------- Playing ----------------

    /** Where a film or show stands on your Silo: the first server that takes requests from you (blocking). */
    fun requestInfo(servers: List<Server>, tmdbId: Long, series: Boolean): Pair<Server, SiloApi.RequestInfo>? =
        servers.filter { it.kind == SiloApi.KIND }.firstNotNullOfOrNull { s ->
            runCatching { silo.requestInfo(s, tmdbId, series) }
                .onFailure { com.titanejstudios.tuner.data.AppLog.warn("Silo: couldn't check requests", it) }
                .getOrNull()?.let { s to it }
        }

    /** Silo's own connection: asks it to play [itemId] (blocking) – the address, start and its session. */
    fun siloStart(s: Server, itemId: String, positionMs: Long): SiloApi.Play = silo.start(s, itemId, positionMs)

    /** The original file, straight from the server. */
    fun directUrl(s: Server, itemId: String): String =
        "${s.url}/Videos/$itemId/stream?static=true&MediaSourceId=$itemId&api_key=${enc(s.token)}&DeviceId=${enc(deviceId)}"

    /**
     * Converted by the server to fit [kbps] (for away from home on a slower connection): HLS, so it
     * can start quickly and cope with the connection changing.
     */
    fun convertedUrl(s: Server, itemId: String, kbps: Int, session: String): String =
        "${s.url}/Videos/$itemId/master.m3u8?MediaSourceId=$itemId&VideoCodec=h264&AudioCodec=aac,mp3&MaxAudioChannels=2" +
            "&VideoBitrate=${kbps * 1000}&AudioBitrate=192000&TranscodingMaxAudioChannels=2&SegmentContainer=ts" +
            "&PlaySessionId=${enc(session)}&DeviceId=${enc(deviceId)}&api_key=${enc(s.token)}"

    /** Started playing (so the server shows it as playing and keeps your place). */
    fun started(s: Server, itemId: String, positionMs: Long, session: String) {
        // (Silo's start already told it.)
        if (s.kind == SiloApi.KIND || !s.own) return
        runCatching { post(s.url, "/Sessions/Playing", s.token, progressJson(itemId, positionMs, false, session).toString()) }
    }

    /** Where you've got to (every so often while playing, and when paused). */
    fun progress(s: Server, itemId: String, positionMs: Long, paused: Boolean, session: String) {
        if (s.kind == SiloApi.KIND) return runCatching { silo.progress(s, session, positionMs, paused) }.let { }
        if (!s.own) return
        runCatching { post(s.url, "/Sessions/Playing/Progress", s.token, progressJson(itemId, positionMs, paused, session).toString()) }
    }

    /** Stopped: the server saves your place (or marks it watched if you got to the end). */
    fun stopped(s: Server, itemId: String, positionMs: Long, session: String) {
        if (s.kind == SiloApi.KIND) return runCatching { silo.stopped(s, session, positionMs) }.let { }
        if (!s.own) return
        runCatching { post(s.url, "/Sessions/Playing/Stopped", s.token, progressJson(itemId, positionMs, false, session).toString()) }
    }

    /** Marks a film or episode as watched. */
    fun markWatched(s: Server, itemId: String) {
        if (!s.own) return
        if (s.kind == SiloApi.KIND) return runCatching { silo.markWatched(s, itemId) }.let { }
        runCatching { post(s.url, "/Users/${s.userId}/PlayedItems/$itemId", s.token, "") }
    }

    /** Marks a film or episode as not watched. */
    fun markUnwatched(s: Server, itemId: String) {
        if (!s.own) return
        if (s.kind == SiloApi.KIND) return runCatching { silo.markUnwatched(s, itemId) }.let { }
        runCatching { request(s.url, "/Users/${s.userId}/PlayedItems/$itemId", s.token, "DELETE", null) }
    }

    private fun progressJson(itemId: String, positionMs: Long, paused: Boolean, session: String) = JSONObject()
        .put("ItemId", itemId)
        .put("MediaSourceId", itemId)
        .put("PositionTicks", positionMs * 10_000L)
        .put("IsPaused", paused)
        .put("CanSeek", true)
        .put("PlayMethod", "DirectStream")
        .put("PlaySessionId", session)

    // ---------------- Finding servers on the home network ----------------

    /** Asks the home network for Emby and Jellyfin servers (they answer within a second or two). */
    fun discover(waitMs: Int = 2_500): List<Found> {
        val found = LinkedHashMap<String, Found>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 400
                val to = InetAddress.getByName("255.255.255.255")
                for (ask in listOf("who is JellyfinServer?", "who is EmbyServer?")) {
                    val bytes = ask.toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, to, 7359))
                }
                val until = System.currentTimeMillis() + waitMs
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < until) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(p)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    runCatching {
                        val o = JSONObject(String(p.data, 0, p.length, Charsets.UTF_8))
                        val address = o.optString("Address").ifEmpty { "http://${p.address.hostAddress}:8096" }
                        val kind = if (o.has("EndpointAddress") || o.optString("Name").contains("emby", true)) "emby" else "jellyfin"
                        found[normalise(address)] = Found(o.optString("Name").ifEmpty { "Media server" }, normalise(address), kind)
                    }
                }
            }
        }
        return found.values.toList()
    }

    // ---------------- Reading replies ----------------

    private fun items(s: Server, o: JSONObject): List<Item> {
        val a = o.optJSONArray("Items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { i -> item(s, i) } }
    }

    private fun item(s: Server, o: JSONObject): Item? {
        val id = o.optString("Id").ifEmpty { return null }
        val type = o.optString("Type")
        val user = o.optJSONObject("UserData")
        val tags = o.optJSONObject("ImageTags")
        val image = when {
            type == "Episode" && tags?.has("Primary") == true -> image(s, id, "Primary", tags.optString("Primary"), 480)
            tags?.has("Primary") == true -> image(s, id, "Primary", tags.optString("Primary"), 480)
            o.optString("SeriesPrimaryImageTag").isNotEmpty() -> image(s, o.optString("SeriesId"), "Primary", o.optString("SeriesPrimaryImageTag"), 480)
            else -> null
        }
        val backdrop = o.optJSONArray("BackdropImageTags")?.optString(0)?.takeIf { it.isNotEmpty() }?.let { image(s, id, "Backdrop", it, 1280) }
            ?: o.optJSONArray("ParentBackdropImageTags")?.optString(0)?.takeIf { it.isNotEmpty() }?.let { tag ->
                image(s, o.optString("ParentBackdropItemId").ifEmpty { o.optString("SeriesId") }, "Backdrop", tag, 1280)
            }
        return Item(
            id = id,
            serverId = s.id,
            type = type,
            name = o.optString("Name"),
            seriesName = o.optString("SeriesName").ifEmpty { null },
            seriesId = o.optString("SeriesId").ifEmpty { null },
            season = o.optInt("ParentIndexNumber", -1).takeIf { it >= 0 },
            episode = o.optInt("IndexNumber", -1).takeIf { it >= 0 },
            year = o.optInt("ProductionYear", 0).takeIf { it > 0 },
            overview = o.optString("Overview").ifEmpty { null },
            image = image,
            backdrop = backdrop,
            positionMs = if (!s.own) 0L else (user?.optLong("PlaybackPositionTicks") ?: 0L) / 10_000L,
            durationMs = o.optLong("RunTimeTicks") / 10_000L,
            played = s.own && user?.optBoolean("Played") == true,
            lastPlayedMs = user?.takeIf { s.own }?.optString("LastPlayedDate")?.let { parseDate(it) } ?: 0L,
            rating = o.optString("OfficialRating").ifEmpty { null },
            genres = o.optJSONArray("Genres")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
            score = o.optDouble("CommunityRating", 0.0).takeIf { it > 0 },
            addedMs = o.optString("DateCreated").takeIf { it.isNotEmpty() }?.let { parseDate(it) } ?: 0L,
            aired = if (type == "Episode") o.optString("PremiereDate").take(10).takeIf { it.length == 10 } else null,
        )
    }

    private fun image(s: Server, id: String, type: String, tag: String, width: Int): String =
        "${s.url}/Items/$id/Images/$type?tag=${enc(tag)}&maxWidth=$width&quality=85"

    // ---------------- Talking to the server ----------------

    private fun authHeader(token: String?): String =
        "MediaBrowser Client=\"Flicker\", Device=\"${deviceName.replace("\"", "")}\", DeviceId=\"$deviceId\", Version=\"$version\"" +
            (token?.let { ", Token=\"$it\"" } ?: "")

    private fun get(base: String, path: String, token: String?): String = request(base, path, token, "GET", null)

    private fun post(base: String, path: String, token: String?, body: String): String = request(base, path, token, "POST", body)

    private fun request(base: String, path: String, token: String?, method: String, body: String?): String {
        val conn = (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
            val auth = authHeader(token)
            // Jellyfin reads Authorization; Emby reads X-Emby-Authorization (both are sent).
            setRequestProperty("Authorization", auth)
            setRequestProperty("X-Emby-Authorization", auth)
            if (token != null) setRequestProperty("X-Emby-Token", token)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code from ${URL(base).host}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val FIELDS = "Overview,ProductionYear,OfficialRating,UserData,RunTimeTicks,SeriesPrimaryImageTag,ParentBackdropImageTags,BackdropImageTags"

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** "emby", "silo" or "jellyfin", from what the server calls itself. */
        fun kindOf(product: String, hasStartupWizard: Boolean): String = when {
            product.contains("silo", true) -> "silo"
            product.contains("jellyfin", true) -> "jellyfin"
            product.contains("emby", true) -> "emby"
            hasStartupWizard -> "jellyfin"
            else -> "emby"
        }

        fun labelOf(kind: String): String = when (kind) {
            "emby" -> "Emby"
            "silo", SiloApi.KIND -> "Silo"
            else -> "Jellyfin"
        }

        /** Where Silo's own connection may be for what was typed: https first for a hosted one, the web page port at home. */
        fun siloAddressesToTry(address: String): List<String> {
            val tries = addressesToTry(address)
            // The Jellyfin-style port isn't Silo's own: its web page (8090) is.
            return tries.flatMap { t ->
                val hostPort = t.substringAfter("://").substringBefore('/')
                if (hostPort.endsWith(":8096")) listOf(t.replace(":8096", ":8090"), t) else listOf(t)
            }.distinct()
        }

        /** Silo's web page address (port 8090) → the one its apps use (8096); null for anything else. */
        fun siloAppAddress(url: String): String? {
            val afterScheme = url.substringAfter("://")
            val hostPort = afterScheme.substringBefore('/')
            if (!hostPort.endsWith(":8090")) return null
            return url.substringBefore("://") + "://" + hostPort.removeSuffix(":8090") + ":8096"
        }

        /**
         * The addresses to try for what was typed, best first: a server on the internet typed without
         * "https://" is tried with https (the normal port) and then like a home one (http, :8096);
         * Silo's web page port (8090) is swapped for its apps' (8096) first.
         */
        fun addressesToTry(address: String): List<String> {
            val typed = address.trim()
            val bare = !typed.startsWith("http://", true) && !typed.startsWith("https://", true)
            val home = normalise(typed)
            val hostPort = typed.substringBefore('/')
            val list = ArrayList<String>()
            // No scheme or port, and not on the home network: probably hosted, behind https.
            if (bare && !hostPort.contains(':') && !isLocalAddress(home)) list += normalise("https://$typed")
            list += home
            return list.flatMap { listOfNotNull(siloAppAddress(it), it) }.distinct()
        }

        /** "192.168.1.5" → "http://192.168.1.5:8096"; trailing slashes and "/web/…" taken off. */
        fun normalise(address: String): String {
            var a = address.trim().trimEnd('/')
            if (!a.startsWith("http://", true) && !a.startsWith("https://", true)) a = "http://$a"
            a = a.replace(Regex("/web(/.*)?$", RegexOption.IGNORE_CASE), "")
            // No port given and plain http: Emby and Jellyfin both use 8096.
            val afterScheme = a.substringAfter("://")
            if (!afterScheme.contains(':') && !afterScheme.contains('/') && a.startsWith("http://", true)) a = "$a:8096"
            return a
        }

        /** An address on the home network (192.168…, 10…, 172.16–31…, .local). */
        fun isLocalAddress(url: String): Boolean {
            val host = runCatching { URL(url).host }.getOrDefault("").lowercase()
            if (host.endsWith(".local") || host == "localhost") return true
            val p = host.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return false
            return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || p[0] == 127
        }

        /** A plain reason for not reaching the server. */
        fun reason(e: Throwable): String {
            val code = Regex("HTTP (\\d{3})").find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            return when {
                e is java.net.UnknownHostException -> "Can't find that server – check the address"
                e is java.net.ConnectException -> "That server isn't answering – is it on? Check the address and port (usually :8096)"
                e is SocketTimeoutException -> "That server took too long to answer – check the address"
                e is javax.net.ssl.SSLException -> "Couldn't connect securely – try http:// instead of https://"
                code == 401 || code == 403 -> "Wrong username or password"
                code == 404 -> "Nothing at that address – check it (and the port, usually :8096)"
                code != null -> "The server answered with an error ($code)"
                else -> "Couldn't connect: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        private fun parseDate(s: String): Long = runCatching {
            // "2026-12-05T15:10:11.1234567Z" – to the second is plenty.
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.UK).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            f.parse(s.take(19))?.time ?: 0L
        }.getOrDefault(0L)

        fun serversToJson(list: List<Server>, withTokens: Boolean): String = JSONArray().also { a ->
            list.forEach { s ->
                a.put(JSONObject().put("id", s.id).put("kind", s.kind).put("name", s.name).put("url", s.url)
                    .put("user", s.userId).put("userName", s.userName).apply { if (withTokens) put("token", s.token) })
            }
        }.toString()

        fun serversFromJson(json: String?, tokenOf: (String) -> String?): List<Server> = runCatching {
            val a = JSONArray(json ?: "[]")
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                val id = o.getString("id")
                val token = o.optString("token").ifEmpty { null } ?: tokenOf(id) ?: return@mapNotNull null
                Server(id, o.optString("kind"), o.optString("name"), o.getString("url"), o.optString("user"), o.optString("userName"), token)
            }
        }.getOrDefault(emptyList())
    }
}
