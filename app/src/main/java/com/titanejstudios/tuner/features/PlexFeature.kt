package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.Plex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plex linking (plex.tv/link PIN) and the "Continue on Plex" list.
 * Moved out of TunerViewModel in 5.3; playing a Plex item still happens in the view model,
 * because it shares the player with everything else.
 */
class PlexFeature(private val store: Store, private val scope: CoroutineScope) {
    var linked by mutableStateOf(store.plexToken != null); private set
    var code by mutableStateOf<String?>(null); private set
    var status by mutableStateOf<String?>(null); private set
    var items by mutableStateOf<List<Plex.Item>>(emptyList()); private set
    /** Newest films and shows on Plex (Home's "New on Plex" row). */
    var recent by mutableStateOf<List<Plex.Entry>>(emptyList()); private set
    /** Plex's Continue watching hasn't come back yet since Flicker started (for "Loading Plex…" on Home). */
    var firstLoad by mutableStateOf(store.plexToken != null); private set
    var servers: List<Plex.Server> = emptyList(); private set
    private var job: Job? = null

    private fun client() = Plex(store.plexClientId)

    /** Looks for a server again (its address may have changed); null if it can't be reached. */
    suspend fun findServerAgain(machineId: String): Plex.Server? = withContext(Dispatchers.IO) {
        val token = activeToken() ?: return@withContext null
        val found = runCatching { client().servers(token) }.getOrNull() ?: return@withContext null
        if (found.isNotEmpty()) servers = found
        found.firstOrNull { it.machineId == machineId }
    }

    /** The Plex Home user this profile watches as (null = the main account). */
    var userToken: String? = null; private set

    private fun activeToken(): String? = if (store.plexToken == null) null else userToken ?: store.plexToken

    /** A different Flicker profile: its own Plex Home user (or the main account). */
    fun useUser(token: String?) {
        if (token == userToken) return
        userToken = token
        job?.cancel()
        servers = emptyList()
        items = emptyList()
        recent = emptyList()
        sections = emptyList()
        sectionItems = emptyMap()
        if (linked) refresh(force = true)
    }

    /** The next episode after [item] and the show's name (null for films, or the last episode). */
    suspend fun nextEpisode(item: Plex.Item): Pair<Plex.Entry, String>? =
        withContext(Dispatchers.IO) { runCatching { client().nextEpisode(item.server, item.ratingKey) }.getOrNull() }

    /** Plex Home users, for the profile editor. */
    suspend fun homeUsers(): List<Plex.HomeUser> {
        val token = store.plexToken ?: return emptyList()
        return withContext(Dispatchers.IO) { runCatching { client().homeUsers(token) }.getOrDefault(emptyList()) }
    }

    /** Signs in as a Plex Home user; their token, or an error message. */
    suspend fun switchTo(user: Plex.HomeUser, pin: String?): Result<String> {
        val token = store.plexToken ?: return Result.failure(IllegalStateException("Plex isn't linked"))
        return withContext(Dispatchers.IO) { runCatching { client().switchUser(token, user.uuid, pin, user.id) } }
    }

    /** Shows a code to type in at plex.tv/link, then waits for it to be used. */
    fun link() {
        job?.cancel()
        code = null
        status = "Getting a code from Plex…"
        job = scope.launch {
            val plex = client()
            val pin = withContext(Dispatchers.IO) { runCatching { plex.createPin() } }.getOrElse {
                status = "Couldn't reach Plex – ${com.titanejstudios.tuner.data.NetError.brief(it)}"
                return@launch
            }
            code = pin.code
            status = "On your phone or computer, go to plex.tv/link and enter the code"
            repeat(150) {
                delay(2_000)
                val token = withContext(Dispatchers.IO) { runCatching { plex.checkPin(pin) }.getOrNull() }
                if (token != null) {
                    store.plexToken = token
                    linked = true
                    code = null
                    status = "Linked ✓"
                    job = null
                    refresh(force = true)
                    return@launch
                }
            }
            code = null
            status = "The code expired – try again"
        }
    }

    fun unlink() {
        job?.cancel()
        firstLoad = false
        store.plexToken = null
        linked = false
        code = null
        items = emptyList()
        servers = emptyList()
        status = "Plex unlinked"
    }

    /** Re-reads Continue watching from each server. */
    fun refresh(force: Boolean = false) {
        val token = activeToken() ?: run {
            firstLoad = false
            return
        }
        if (!force && job?.isActive == true) return
        job = scope.launch {
            val plex = client()
            val known = servers
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val srv = if (known.isEmpty() || force) plex.servers(token) else known
                    val deck = plex.onDeck(srv)
                    Triple(srv, deck, runCatching { plex.recentlyAdded(srv) }.getOrNull())
                }.onFailure { AppLog.warn("Plex: couldn't load Continue watching", it) }.getOrNull()
            }
            // Plex answered (or couldn't be reached): either way, stop saying it's loading.
            firstLoad = false
            // Switched Plex user meanwhile: this answer is for someone else.
            if (token != activeToken()) return@launch
            if (result != null) {
                servers = result.first
                items = result.second
                result.third?.let { recent = it }
                if (force) {
                    status = if (servers.isEmpty()) "Linked, but no Plex server answered on this network"
                    else "Linked ✓ · ${servers.joinToString { it.name }}"
                }
            }
        }
    }

    /** Settings were restored from a backup or another TV. */
    fun reload() {
        linked = store.plexToken != null
        servers = emptyList()
        items = emptyList()
        recent = emptyList()
        if (linked) refresh(force = true)
    }

    // ---------------- Library browsing ----------------

    var sections by mutableStateOf<List<Plex.Section>>(emptyList()); private set
    /** Section id → its films or shows (loaded when you open it, then kept). */
    var sectionItems by mutableStateOf<Map<String, List<Plex.Entry>>>(emptyMap()); private set
    var libraryStatus by mutableStateOf<String?>(null); private set
    var show by mutableStateOf<Plex.Entry?>(null); private set
    var showEpisodes by mutableStateOf<List<Plex.Entry>?>(null); private set
    private var libraryJob: Job? = null

    /** Finds the film and TV libraries on your servers. */
    fun loadSections(force: Boolean = false) {
        val token = activeToken() ?: return
        if (sections.isNotEmpty() && !force) return
        libraryStatus = "Looking for your Plex libraries…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (servers.isEmpty() || force) servers = client().servers(token)
                    client().sections(servers)
                }
            }
            result.onSuccess { list ->
                sections = list
                if (force) sectionItems = emptyMap()
                libraryStatus = if (list.isEmpty()) {
                    if (servers.isEmpty()) "No Plex server answered on this network" else "No film or TV libraries found"
                } else null
            }.onFailure { libraryStatus = "Couldn't reach Plex – ${com.titanejstudios.tuner.data.NetError.brief(it)}" }
        }
    }

    /** A film for mood picks: name, wide picture, genres and length (small, so a whole library fits). */
    class MoodFilm(val title: String, val picture: String?, val poster: String?, val genres: List<String>, val minutes: Int?, val kids: Boolean)

    /**
     * Every film in your Plex film libraries, cut down to what mood picks need. Blocking; call
     * off the main thread (about once a day).
     */
    fun allFilmsForMoods(): List<MoodFilm> {
        val token = activeToken() ?: return emptyList()
        val c = client()
        if (servers.isEmpty()) servers = runCatching { c.servers(token) }.getOrDefault(emptyList())
        val secs = sections.ifEmpty { runCatching { c.sections(servers) }.getOrDefault(emptyList()) }
        return secs.filter { !it.isShows }.flatMap { sec ->
            runCatching { c.sectionItems(sec) }.onFailure { AppLog.warn("Mood picks: couldn't read ${sec.title}", it) }.getOrDefault(emptyList())
                .filter { it.type == "movie" }
                .map { e -> MoodFilm(e.title, e.art, e.image, e.genres, e.durationMs.takeIf { it > 0 }?.let { (it / 60_000).toInt() }, isKidsEntry(e)) }
        }
    }

    /** The library picked on the left of the Plex screen – kept while you open shows and films. */
    var libraryCategory by mutableStateOf<String?>(null)

    /** Library order: Title A–Z, Newly added, … */
    var sort by mutableStateOf(store.plexSort.takeIf { k -> SORTS.any { it.key == k } } ?: "title"); private set
    /** Search text for the library being shown ("" = everything). */
    var query by mutableStateOf(""); private set

    fun changeSort(key: String) { sort = key; store.plexSort = key }
    /** Search results from every library, or null while searching. */
    var searchResults by mutableStateOf<List<Plex.Entry>?>(null); private set
    private var searchJob: Job? = null

    /** Searches all your Plex libraries at once ("" clears the search). */
    fun changeQuery(text: String, kids: Boolean = false) {
        query = text.trim()
        searchJob?.cancel()
        searchResults = null
        if (query.isEmpty()) return
        val q = query
        searchJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
                    client().search(servers, q, only = kidsOnly(kids))
                }
            }
            searchResults = result.getOrElse {
                AppLog.warn("Plex search failed", it)
                emptyList()
            }
        }
    }

    /** What a search found, and whether part (or all) of Plex couldn't be asked. */
    class Found(val entries: List<Plex.Entry>, val missed: Boolean)

    private var lookedAgainAt = 0L

    /**
     * Search's look through Plex (for a child, only the kids' libraries). Finds the servers first if
     * they aren't known yet, and once more if none of them answers: an address may have changed.
     */
    suspend fun find(q: String, kids: Boolean): Found = withContext(Dispatchers.IO) {
        val token = activeToken() ?: return@withContext Found(emptyList(), false)
        fun look(): List<Plex.Server> {
            // (Not for every letter typed while Plex is away.)
            if (System.currentTimeMillis() - lookedAgainAt < 30_000L) return emptyList()
            lookedAgainAt = System.currentTimeMillis()
            val found = runCatching { client().servers(token) }.onFailure { AppLog.warn("Plex: search couldn't find your servers", it) }.getOrDefault(emptyList())
            // (Unless the profile's changed to another Plex user meanwhile.)
            if (found.isNotEmpty() && token == activeToken()) servers = found
            return found
        }
        fun ask(from: List<Plex.Server>): Pair<List<Plex.Entry>, Int> {
            var failed = 0
            val l = client().search(from, q, onFail = { failed++ }, only = kidsOnly(kids))
            return l to failed
        }
        val from = servers.ifEmpty { look() }
        if (from.isEmpty()) return@withContext Found(emptyList(), true)
        var (l, failed) = ask(from)
        if (failed == from.size) look().takeIf { it.isNotEmpty() }?.let { again ->
            val r = ask(again)
            l = r.first
            failed = r.second
        }
        Found(l, failed > 0)
    }

    /** Films (or [shows]) on your Plex matching [q], for the Films & TV search – kids' libraries only if [kidsOnly]. */
    suspend fun searchTitles(q: String, shows: Boolean, kidsOnly: Boolean): List<Plex.Entry> = withContext(Dispatchers.IO) {
        runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            client().search(servers, q, only = kidsOnly(kidsOnly)).filter { it.type == (if (shows) "show" else "movie") }
        }.getOrElse {
            AppLog.warn("Plex search failed", it)
            emptyList()
        }
    }

    // ---------------- Because you watched ----------------

    /** Plex films/shows like the last one you watched, and its title. */
    var similar by mutableStateOf<List<Plex.Entry>>(emptyList()); private set
    var similarTo by mutableStateOf<String?>(null); private set

    fun loadSimilar(serverId: String, ratingKey: String, title: String) {
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
                    val s = servers.firstOrNull { it.machineId == serverId } ?: return@runCatching emptyList()
                    client().similar(s, ratingKey)
                }.getOrDefault(emptyList())
            }
            if (found.isNotEmpty()) {
                similar = found
                similarTo = title
            }
        }
    }

    // ---------------- Genres ----------------

    /** The genre picked for each library (Plex's genre id and name); none = everything. */
    var genreFor by mutableStateOf<Map<String, Pair<String, String>>>(emptyMap()); private set
    /** Genres of the library the genre menu was opened for, or null while loading. */
    var genres by mutableStateOf<List<Pair<String, String>>?>(null); private set

    fun loadGenres(section: Plex.Section) {
        genres = null
        scope.launch {
            genres = withContext(Dispatchers.IO) { runCatching { client().genres(section) }.getOrDefault(emptyList()) }
        }
    }

    fun changeGenre(section: Plex.Section, genre: Pair<String, String>?) {
        genreFor = if (genre == null) genreFor - section.id else genreFor + (section.id to genre)
    }

    // ---------------- Watched / unwatched ----------------

    /** Marks something watched or unwatched on Plex, then runs [then] (to reload what's on screen). */
    fun setWatched(entry: Plex.Entry, watched: Boolean, onNotice: (String) -> Unit, then: () -> Unit) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { client().setWatched(entry, watched) }.isSuccess }
            if (ok) {
                onNotice((if (watched) "Marked watched: " else "Marked unwatched: ") + entry.title)
                // Lists that show it are now out of date.
                sectionItems = emptyMap()
                then()
                refresh()
            } else onNotice("Plex didn't accept that – try again")
        }
    }

    /** An episode (by its key) watched or unwatched. */
    fun setWatchedKey(server: Plex.Server, ratingKey: String, title: String, watched: Boolean, onNotice: (String) -> Unit) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { client().setWatchedKey(server, ratingKey, watched) }.isSuccess }
            if (ok) {
                onNotice((if (watched) "Marked watched: " else "Marked unwatched: ") + title)
                sectionItems = emptyMap()
                refresh()
            } else onNotice("Plex didn't accept that – try again")
        }
    }

    // ---------------- Copies (Films / Films 4K) ----------------

    /** Every copy of a film on your Plex servers, 4K first. Empty if none (or Plex isn't answering). */
    suspend fun copiesOf(title: String, year: String?): List<Plex.Entry> = withContext(Dispatchers.IO) {
        runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            client().copiesOf(servers, title, year)
        }.getOrDefault(emptyList())
    }

    /** Every film (or every show) in all your Plex libraries – for the combined library. */
    suspend fun allOf(shows: Boolean, slim: Boolean = false): List<Plex.Entry> = withContext(Dispatchers.IO) {
        runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            val secs = sections.ifEmpty { client().sections(servers) }
            secs.filter { it.isShows == shows }.flatMap { sec ->
                // [slim]: each library made lighter as it's read, so a big one doesn't sit in memory in full.
                runCatching { client().sectionItems(sec).let { l -> if (slim) l.map { it.slim() } else l } }
                    .onFailure { AppLog.warn("Plex: couldn't load ${sec.title}", it) }.getOrDefault(emptyList())
            }
        }.getOrDefault(emptyList())
    }

    /** Your Plex copy of a film or show called [title] (from [year], or a year either side – never another film of the same name), found by searching Plex. */
    suspend fun findTitle(title: String, year: String?, shows: Boolean, kidsOnly: Boolean = false): Plex.Entry? = withContext(Dispatchers.IO) {
        fun n(s: String) = com.titanejstudios.tuner.data.PlainText.letters(com.titanejstudios.tuner.data.FilmName.parse(s).first)
        runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            val want = n(title)
            val hits = client().search(servers, title, only = kidsOnly(kidsOnly)).filter { (if (shows) it.isShow else it.type == "movie") && n(it.title) == want }
                .filter { !kidsOnly || isKidsEntry(it) }
            hits.firstOrNull { it.year == year } ?: com.titanejstudios.tuner.sameYear(hits, year) { it.year }
        }.getOrNull()
    }

    suspend fun entryFor(server: Plex.Server, ratingKey: String): Plex.Entry? = withContext(Dispatchers.IO) { client().entryFor(server, ratingKey) }

    /** The season to open a show at ("Go to Season 29"), used once. */
    var openAtSeason by mutableStateOf<Int?>(null)

    suspend fun showNamed(title: String): Plex.Entry? = withContext(Dispatchers.IO) {
        runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            client().showNamed(servers, title)
        }.getOrNull()
    }

    // ---------------- Kids ----------------

    /** Libraries (section ids) kids' profiles may see. */
    var kidsSections by mutableStateOf(store.plexKidsSections); private set

    fun toggleKids(section: Plex.Section) =
        setKids(if (section.id in kidsSections) kidsSections - section.id else kidsSections + section.id)

    fun setKids(ids: Set<String>) {
        kidsSections = ids
        store.plexKidsSections = ids
        store.setSyncStamp(com.titanejstudios.tuner.integrations.LinkSync.PLEX_KIDS, System.currentTimeMillis())
        kidsLibraryCache = null // so nothing from a library just hidden is still suggested
    }

    /** Kids' libraries changed on another device (synced with the profiles). */
    fun reloadKids() {
        kidsSections = store.plexKidsSections
        kidsLibraryCache = null
    }

    private var kidsLibraryCache: Pair<Long, List<Plex.Entry>>? = null

    /** Everything in the kids' libraries (kept for an hour). */
    suspend fun kidsLibrary(): List<Plex.Entry> = withContext(Dispatchers.IO) {
        kidsLibraryCache?.let { (at, list) -> if (System.currentTimeMillis() - at < 3_600_000L && list.isNotEmpty()) return@withContext list }
        val list = runCatching {
            if (servers.isEmpty()) activeToken()?.let { servers = client().servers(it) }
            val secs = sections.ifEmpty { client().sections(servers) }
            secs.filter { it.id in kidsSections }.flatMap { sec ->
                runCatching { client().sectionItems(sec) }.onFailure { AppLog.warn("Plex: couldn't load ${sec.title}", it) }.getOrDefault(emptyList())
            }
        }.getOrDefault(emptyList())
        kidsLibraryCache = System.currentTimeMillis() to list
        list
    }

    /** For search results and recently added: is this from a kids' library? */
    fun isKidsEntry(e: Plex.Entry): Boolean = e.sectionKey != null && (e.server.machineId + "/" + e.sectionKey) in kidsSections

    /** What a search may find: anything, or for a child only what's in the kids' libraries. */
    fun kidsOnly(kids: Boolean): (Plex.Entry) -> Boolean = if (kids) ({ isKidsEntry(it) }) else ({ true })

    private fun cacheKey(section: Plex.Section) = "${section.id}|$sort|${genreFor[section.id]?.first ?: ""}"

    /** What's loaded for [section] with the current order and search, or null while loading. */
    fun itemsFor(section: Plex.Section): List<Plex.Entry>? = sectionItems[cacheKey(section)]

    /** Loads one library's contents in the current order/search (once; [force] reloads). */
    fun loadSection(section: Plex.Section, force: Boolean = false) {
        val key = cacheKey(section)
        if (sectionItems.containsKey(key) && !force) return
        libraryJob?.cancel()
        libraryStatus = "Loading ${section.title}" + (genreFor[section.id]?.let { " · ${it.second}" } ?: "") + "…"
        val plexSort = SORTS.firstOrNull { it.key == sort }?.let { if (section.isShows) it.shows else it.films }
        val title: String? = null
        libraryJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    client().sectionItems(section, plexSort, title, genreFor[section.id]?.first) { soFar ->
                        // Show posters as each page arrives instead of waiting for the whole library.
                        scope.launch { if (libraryJob?.isActive == true) sectionItems = keepRecent(sectionItems, key, soFar) }
                    }
                }
            }
            result.onSuccess { list ->
                sectionItems = keepRecent(sectionItems, key, list)
                libraryStatus = null
            }.onFailure {
                AppLog.warn("Plex: couldn't load ${section.title}", it)
                libraryStatus = "Couldn't load ${section.title} – ${com.titanejstudios.tuner.data.NetError.brief(it)}"
            }
        }
    }

    /** Keeps the last few libraries in memory – they can be thousands of titles each. */
    private fun keepRecent(map: Map<String, List<Plex.Entry>>, id: String, list: List<Plex.Entry>): Map<String, List<Plex.Entry>> {
        val m = LinkedHashMap(map)
        m.remove(id)
        m[id] = list
        while (m.size > 4) m.remove(m.keys.first())
        return m
    }

    /** Opens a show: loads all its episodes. */
    fun openShow(entry: Plex.Entry) {
        show = entry
        showEpisodes = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { client().episodes(entry) } }
            showEpisodes = result.getOrElse {
                AppLog.warn("Plex: couldn't load episodes of ${entry.title}", it)
                emptyList()
            }
        }
    }

    /** Tells Plex where you got to (so its own apps carry on from there). */
    fun reportProgress(item: Plex.Item, stopped: Boolean, positionMs: Long, durationMs: Long) {
        scope.launch(Dispatchers.IO) {
            runCatching { client().timeline(item, if (stopped) "stopped" else "playing", positionMs, durationMs) }
        }
    }

    /** One way of ordering a library; [films]/[shows] are Plex's sort values. */
    class SortOption(val key: String, val label: String, val films: String, val shows: String)

    companion object {
        val SORTS = listOf(
            SortOption("title", "Title A–Z", "titleSort", "titleSort"),
            SortOption("added", "Newly added", "addedAt:desc", "episode.addedAt:desc"),
            SortOption("released", "Newest releases", "originallyAvailableAt:desc", "originallyAvailableAt:desc"),
            SortOption("rating", "Highest rated", "audienceRating:desc", "audienceRating:desc"),
            SortOption("watched", "Recently watched", "lastViewedAt:desc", "lastViewedAt:desc"),
            SortOption("unwatched", "Unwatched first", "viewCount,titleSort", "unviewedLeafCount:desc,titleSort"),
        )
    }
}
