package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.MediaServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Your Emby and Jellyfin servers: signing in, Carry on watching, what's new, browsing a library,
 * search, and keeping each server up to date with where you got to.
 */
class MediaServerFeature(private val store: Store, private val scope: CoroutineScope, private val cache: com.titanejstudios.tuner.data.VodCache) {
    val client = MediaServer(store.mediaDeviceId, "Flicker on " + android.os.Build.MODEL, com.titanejstudios.tuner.BuildConfig.VERSION_NAME)

    var servers by mutableStateOf(MediaServer.serversFromJson(store.mediaServersJson) { store.mediaServerToken(it) }); private set

    init {
        // Silo renews its keys by itself: keep the new one (it never goes in backups either).
        client.silo.onTokens = { id, token ->
            store.setMediaServerToken(id, token)
            scope.launch(Dispatchers.Main) { servers = servers.map { if (it.id == id) it.copy(token = token) else it } }
        }
    }

    /** Signed in to Silo: which profile (the server, and the account's profiles to choose from)? */
    var profileChoice by mutableStateOf<MediaServer.NeedsProfile?>(null); private set
    val linked: Boolean get() = servers.isNotEmpty()

    /** "Emby", "Jellyfin" or "Emby / Jellyfin" (for row titles). */
    val label: String get() = servers.map { it.label }.distinct().joinToString(" / ").ifEmpty { "Emby / Jellyfin" }

    fun server(id: String): MediaServer.Server? = servers.firstOrNull { it.id == id }

    // ---------------- Signing in ----------------

    var status by mutableStateOf<String?>(null); private set
    var signingIn by mutableStateOf(false); private set
    var found by mutableStateOf<List<MediaServer.Found>>(emptyList()); private set
    var looking by mutableStateOf(false); private set

    /** Looks for servers on the home network. */
    fun discover() {
        if (looking) return
        looking = true
        scope.launch {
            found = withContext(Dispatchers.IO) { client.discover() }
            looking = false
            if (found.isEmpty()) status = "No server answered on this network – type its address instead"
        }
    }

    /** Signs in; [done] is told when it worked. */
    fun signIn(address: String, username: String, password: String, done: () -> Unit) {
        if (signingIn) return
        signingIn = true
        status = "Signing in…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.signIn(address, username, password) } }
            signingIn = false
            r.onSuccess { s ->
                signedIn(s)
                done()
            }.onFailure {
                if (it is MediaServer.NeedsProfile) {
                    profileChoice = it
                    pendingDone = done
                    status = "Signed in – now choose your profile"
                    return@onFailure
                }
                status = it.message ?: "Couldn't sign in"
                AppLog.info("${if (address.isBlank()) "Media server" else "Emby/Jellyfin"} sign-in failed: ${it.message}")
            }
        }
    }

    private var pendingDone: (() -> Unit)? = null

    private fun signedIn(s: MediaServer.Server) {
        store.setMediaServerToken(s.id, s.token)
        servers = servers.filter { it.id != s.id } + s
        save()
        forgetTitles()
        status = null
        AppLog.info("${s.label}: signed in to ${s.name} as ${s.userName}")
        tellTitles = true
        onNotice("Signed in to ${s.label} as ${s.userName.substringAfter(" · ")}" + " – now reading its films and shows")
        refresh(force = true)
    }

    /** The Silo profile to use ([pin] for one that has one). */
    fun chooseProfile(p: com.titanejstudios.tuner.integrations.SiloApi.Profile, pin: String?) {
        val choice = profileChoice ?: return
        if (openingProfile) return
        openingProfile = true
        status = "Opening ${p.name}…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.silo.useProfile(choice.server, p, pin) } }
            openingProfile = false
            // Given up (Back) meanwhile.
            if (profileChoice !== choice) return@launch
            r.onSuccess { s ->
                if (s == null) {
                    status = "That PIN isn't right – try again"
                    return@onSuccess
                }
                profileChoice = null
                signedIn(s)
                pendingDone?.invoke()
                pendingDone = null
            }.onFailure {
                AppLog.warn("Silo: couldn't open the profile", it)
                status = "Couldn't open ${p.name}: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}"
            }
        }
    }

    private var openingProfile = false

    fun cancelProfileChoice() {
        profileChoice?.let { c -> scope.launch(Dispatchers.IO) { client.silo.signOut(c.server) } }
        profileChoice = null
        status = null
    }

    fun remove(s: MediaServer.Server) {
        scope.launch(Dispatchers.IO) { client.signOut(s) }
        store.setMediaServerToken(s.id, null)
        servers = servers.filter { it.id != s.id }
        save()
        resume = resume.filter { it.serverId != s.id }
        latest = latest.filter { it.serverId != s.id }
        forgetTitles()
        loadTitles()
    }

    private fun save() {
        store.mediaServersJson = MediaServer.serversToJson(servers, withTokens = false)
    }

    fun clearStatus() {
        status = null
    }

    // ---------------- Home ----------------

    /** Carry on watching (and the next episode of series you're part-way through), newest first. */
    var resume by mutableStateOf<List<MediaServer.Item>>(emptyList()); private set
    /** Recently added. */
    var latest by mutableStateOf<List<MediaServer.Item>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    private var refreshJob: Job? = null
    private var refreshedAt = 0L

    /** Re-reads Carry on watching and what's new (at most every 2 minutes unless [force]). */
    fun refresh(force: Boolean = false) {
        if (servers.isEmpty() || refreshJob?.isActive == true) return
        if (!force && System.currentTimeMillis() - refreshedAt < 120_000) return
        refreshedAt = System.currentTimeMillis()
        loading = true
        refreshJob = scope.launch {
            val list = servers
            val (r, l) = withContext(Dispatchers.IO) {
                val r = ArrayList<MediaServer.Item>()
                val l = ArrayList<MediaServer.Item>()
                for (s in list) {
                    runCatching {
                        val part = client.resume(s)
                        val next = runCatching { client.nextUp(s) }.getOrDefault(emptyList())
                            .filter { n -> part.none { it.seriesId != null && it.seriesId == n.seriesId } }
                        r += part
                        r += next
                    }.onFailure { AppLog.warn("${s.label}: couldn't read Carry on watching from ${s.name}", it) }
                    runCatching { l += client.latest(s) }.onFailure { AppLog.warn("${s.label}: couldn't read what's new on ${s.name}", it) }
                }
                r to l
            }
            resume = r.distinctBy { it.serverId + it.id }.sortedByDescending { it.lastPlayedMs }
            latest = l.distinctBy { it.serverId + it.id }
            loading = false
        }
        loadTitles()
    }

    // ---------------- Silo: all its films and shows, for Films & TV ----------------

    /** Everything on your Silo server(s), as last read (saved, so Films & TV never waits for it). */
    var titles by mutableStateOf(com.titanejstudios.tuner.integrations.SiloTitles.NONE); private set
    /** How reading them is going, or why it couldn't be done (null without a Silo). */
    var titlesStatus by mutableStateOf<String?>(null); private set
    /** Just signed in: say how many were found. */
    private var tellTitles = false
    /** Shows a message (set by the view model). */
    var onNotice: (String) -> Unit = {}

    private fun countOf(t: com.titanejstudios.tuner.integrations.SiloTitles): String =
        String.format(java.util.Locale.UK, "%,d %s and %,d %s", t.films.size, if (t.films.size == 1) "film" else "films", t.shows.size, if (t.shows.size == 1) "show" else "shows")

    private var titlesJob: Job? = null
    private var titlesAt = 0L
    private var titlesTriedAt = 0L

    /** True while something's playing: reading the library waits. */
    var pauseWhile: () -> Boolean = { false }

    private fun forgetTitles() {
        titlesJob?.cancel()
        titlesJob = null
        titles = com.titanejstudios.tuner.integrations.SiloTitles.NONE
        titlesAt = 0L
        titlesTriedAt = 0L
        titlesStatus = null
        com.titanejstudios.tuner.integrations.SiloPosters.forget()
        scope.launch(Dispatchers.IO) { cache.forgetSilo() }
    }

    /** The saved titles straight away, then the server's if they're over 6 hours old. */
    fun loadTitles() {
        val from = servers
        if (from.isEmpty() || titlesJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (now - titlesAt < TITLES_FOR_MS || now - titlesTriedAt < 10 * 60_000L) return
        com.titanejstudios.tuner.integrations.SiloPosters.ask = { on, id -> servers.firstOrNull { it.id == on }?.let { client.itemById(it, id)?.image } }
        // Boxes that give Flicker little memory keep the newest few thousand.
        val most = if (com.titanejstudios.tuner.smallMemory) 3_000 else 20_000
        val what = from.map { it.label }.distinct().joinToString(" and ")
        titlesJob = scope.launch {
            fun key(s: MediaServer.Server, series: Boolean): String =
                Integer.toHexString((s.id + "|" + com.titanejstudios.tuner.integrations.SiloApi.Auth.decode(s.token)?.profileId).hashCode()) + if (series) "_shows" else "_films"
            fun together(l: List<Pair<List<MediaServer.Item>, List<MediaServer.Item>>>) = com.titanejstudios.tuner.integrations.SiloTitles(
                l.flatMap { it.first }.sortedByDescending { it.addedMs }, l.flatMap { it.second }.sortedByDescending { it.addedMs },
            )
            val saved = withContext(Dispatchers.IO) { from.map { s -> cache.loadSilo(key(s, false)) to cache.loadSilo(key(s, true)) } }
            if (titles.isEmpty && saved.any { it.first != null || it.second != null }) {
                val read = together(saved.map { (f, t) -> f?.items.orEmpty() to t?.items.orEmpty() })
                withContext(Dispatchers.Default) { read.warm() }
                titles = read
                titlesStatus = "$what: ${countOf(read)} in Films & TV"
                // (A server added since isn't in there yet: read it now.)
                if (saved.all { it.first != null && it.second != null }) titlesAt = saved.minOf { minOf(it.first!!.savedAt, it.second!!.savedAt) }
                if (System.currentTimeMillis() - titlesAt < TITLES_FOR_MS) return@launch
            }
            titlesTriedAt = System.currentTimeMillis()
            if (titles.isEmpty) titlesStatus = "$what: reading its films and shows… (a few minutes for a big library)"
            // One server that can't be reached doesn't stop the others: its last list stays.
            val fresh = withContext(Dispatchers.IO) {
                from.map { s ->
                    runCatching {
                        fun read(series: Boolean) = client.titles(s, series, most, pauseWhile).map { com.titanejstudios.tuner.integrations.SiloPosters.named(it) }
                            .also { list -> runCatching { cache.saveSilo(key(s, series), list) } }
                        read(false) to read(true)
                    }.onFailure { AppLog.warn("${s.label}: couldn't read its films and shows for Films & TV", it) }
                }
            }
            ensureActive()
            val failed = fresh.indices.firstOrNull { fresh[it].isFailure }
            val why = failed?.let { "${from[it].label}: couldn't read its films and shows – ${com.titanejstudios.tuner.integrations.SiloApi.reason(fresh[it].exceptionOrNull()!!)}" }
            if (fresh.any { it.isSuccess }) {
                val read = together(fresh.mapIndexed { i, r -> r.getOrNull() ?: (saved[i].first?.items.orEmpty() to saved[i].second?.items.orEmpty()) })
                withContext(Dispatchers.Default) { read.warm() }
                titles = read
                if (failed == null) titlesAt = System.currentTimeMillis()
                titlesStatus = why ?: if (read.isEmpty) "$what: this profile has no films or shows it can see" else "$what: ${countOf(read)} in Films & TV"
                if (tellTitles) onNotice(why ?: if (read.isEmpty) "$what has no films or shows this profile can see" else "$what's ${countOf(read)} are now in Films & TV")
                AppLog.info("$what: ${countOf(read)} for Films & TV")
            } else {
                titlesStatus = why
                if (tellTitles && why != null) onNotice(why)
            }
            tellTitles = false
        }
    }

    // ---------------- Browsing ----------------

    var browsing by mutableStateOf<MediaServer.Server?>(null); private set
    var libraries by mutableStateOf<List<MediaServer.Library>>(emptyList()); private set
    var library by mutableStateOf<MediaServer.Library?>(null); private set
    var libraryItems by mutableStateOf<List<MediaServer.Item>>(emptyList()); private set
    var libraryStatus by mutableStateOf<String?>(null); private set
    var show by mutableStateOf<MediaServer.Item?>(null); private set
    var episodes by mutableStateOf<List<MediaServer.Item>>(emptyList()); private set
    private var browseJob: Job? = null

    fun openServer(s: MediaServer.Server) {
        browsing = s
        library = null
        libraryItems = emptyList()
        libraryStatus = "Loading…"
        browseJob?.cancel()
        browseJob = scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.libraries(s) } }
            r.onSuccess { libs ->
                libraries = libs
                libraryStatus = if (libs.isEmpty()) "No film or TV libraries on ${s.name}" else null
                libs.firstOrNull()?.let { openLibrary(it) }
            }.onFailure { libraryStatus = "Couldn't reach ${s.name}: ${MediaServer.reason(it)}" }
        }
    }

    fun openLibrary(l: MediaServer.Library) {
        val s = browsing ?: return
        library = l
        libraryItems = emptyList()
        libraryStatus = "Loading ${l.name}…"
        browseJob?.cancel()
        browseJob = scope.launch {
            // A page at a time, so the first films show quickly even in a big library.
            var start = 0
            while (true) {
                val r = withContext(Dispatchers.IO) { runCatching { client.libraryItems(s, l.id, start, 300) } }
                val (page, total) = r.getOrElse {
                    libraryStatus = "Couldn't load ${l.name}: ${MediaServer.reason(it)}"
                    return@launch
                }
                libraryItems = libraryItems + page
                libraryStatus = if (libraryItems.isEmpty()) "${l.name} is empty" else null
                start += page.size
                if (page.isEmpty() || start >= total || start >= 5_000) break
            }
        }
    }

    fun openShow(item: MediaServer.Item) {
        val s = server(item.serverId) ?: return
        val seriesId = if (item.isSeries) item.id else item.seriesId ?: return
        show = if (item.isSeries) item else item.copy(id = seriesId, type = "Series", name = item.seriesName ?: item.name)
        episodes = emptyList()
        scope.launch {
            episodes = withContext(Dispatchers.IO) { runCatching { client.episodes(s, seriesId) }.getOrDefault(emptyList()) }
        }
    }

    // ---------------- Silo: what you've asked for ----------------

    /** My requests on the open Silo server (null: not looked yet). */
    var requests by mutableStateOf<List<com.titanejstudios.tuner.integrations.SiloApi.Asked>?>(null); private set
    var requestsStatus by mutableStateOf<String?>(null); private set

    fun loadRequests(s: MediaServer.Server) {
        requests = null
        requestsStatus = "Loading…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.silo.myRequests(s) } }
            requests = r.getOrDefault(emptyList())
            requestsStatus = r.exceptionOrNull()?.let { "Couldn't load your requests: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}" }
                ?: if (requests.isNullOrEmpty()) "Nothing asked for yet – ＋ Request is on the info card of films and shows this server doesn't have" else null
        }
    }

    // ---------------- Search ----------------

    /** Films, series and episodes on every server matching [q] (on the IO thread). */
    fun searchNow(q: String): List<MediaServer.Item> = servers.flatMap { s ->
        runCatching { client.search(s, q) }.onFailure { AppLog.warn("${s.label}: search failed on ${s.name}", it) }.getOrDefault(emptyList())
    }

    // ---------------- Playing ----------------

    /** What's playing now: (server, item, session id). */
    var playing: Triple<MediaServer.Server, MediaServer.Item, String>? = null
        private set

    /** The address to play [item] at: the original file at home, converted to fit away (Settings). */
    fun urlFor(s: MediaServer.Server, item: MediaServer.Item, session: String): Pair<String, List<String>> {
        val direct = client.directUrl(s, item.id)
        if (store.mediaServerQuality == "original" || s.local) return direct to emptyList()
        // Away from home: converted to 8 Mbps, then 4 and 2 if it keeps stopping, the original last.
        return client.convertedUrl(s, item.id, 8_000, session) to listOf(
            client.convertedUrl(s, item.id, 4_000, session),
            client.convertedUrl(s, item.id, 2_000, session),
            direct,
        )
    }

    fun startedPlaying(s: MediaServer.Server, item: MediaServer.Item, session: String, positionMs: Long) {
        playing = Triple(s, item, session)
        scope.launch(Dispatchers.IO) { client.started(s, item.id, positionMs, session) }
    }

    /** Where you've got to; [stopped] when you've finished or left it. */
    fun report(positionMs: Long, durationMs: Long, paused: Boolean, stopped: Boolean) {
        val (s, item, session) = playing ?: return
        scope.launch(Dispatchers.IO) {
            if (stopped) {
                client.stopped(s, item.id, positionMs, session)
                // Got to the end (the last 5%): watched, even if the server's own rule is stricter.
                if (durationMs > 0 && positionMs > durationMs * 95 / 100) client.markWatched(s, item.id)
            } else client.progress(s, item.id, positionMs, paused, session)
        }
        if (stopped) {
            playing = null
            refreshedAt = 0L
            scope.launch {
                kotlinx.coroutines.delay(1_500)
                refresh(force = true)
            }
        }
    }

    fun markWatched(item: MediaServer.Item, watched: Boolean) {
        val s = server(item.serverId) ?: return
        scope.launch {
            withContext(Dispatchers.IO) { if (watched) client.markWatched(s, item.id) else client.markUnwatched(s, item.id) }
            if (watched) resume = resume.filter { it.id != item.id }
            refresh(force = true)
        }
    }

    var quality by mutableStateOf(store.mediaServerQuality); private set

    fun toggleQuality() {
        quality = if (quality == "auto") "original" else "auto"
        store.mediaServerQuality = quality
    }

    private companion object {
        const val TITLES_FOR_MS = 6 * 3_600_000L
    }
}
