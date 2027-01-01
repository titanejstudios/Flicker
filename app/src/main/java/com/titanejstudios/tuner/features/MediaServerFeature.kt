package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.KidsSilo
import com.titanejstudios.tuner.integrations.MediaWho
import com.titanejstudios.tuner.integrations.SiloApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Your Emby and Jellyfin servers: signing in, Carry on watching, what's new, browsing a library,
 * search, and keeping each server up to date with where you got to. Each profile is its own person
 * there (see MediaWho).
 */
class MediaServerFeature(private val store: Store, private val scope: CoroutineScope, private val cache: com.titanejstudios.tuner.data.VodCache) {
    val client = MediaServer(store.mediaDeviceId, "Flicker on " + android.os.Build.MODEL, com.titanejstudios.tuner.BuildConfig.VERSION_NAME)

    /** This device's sign-ins, whoever they're for (reading the library, posters and new keys go by these). */
    private var accounts = MediaServer.serversFromJson(store.mediaServersJson) { store.mediaServerToken(it) }

    /** Flicker's profile watching now. */
    private var profile = store.profiles.let { l -> l.firstOrNull { it.id == store.activeProfileId } ?: l.first() }

    private var who: Map<String, MediaWho.Who> = store.mediaWhoJson?.let { MediaWho.parse(it) } ?: run {
        // From before each profile had its own: the sign-in stays with whoever's name is on it.
        val grownUps = store.profiles.filter { !it.kids }.map { it.id to it.name }
        accounts.mapNotNull { s -> MediaWho.ownerOf(s, grownUps)?.let { MediaWho.key(it, s.id) to MediaWho.of(s) } }.toMap()
            .also { store.mediaWhoJson = MediaWho.toJson(it) }
    }

    /** This profile's places on servers that aren't told. */
    private var places by mutableStateOf(MediaWho.placesFrom(store.mediaPlaces(profile.id)))

    private fun mineOf(): List<MediaServer.Server> = accounts.map { MediaWho.asProfile(it, if (profile.kids) null else who[MediaWho.key(profile.id, it.id)]) }

    /** The servers, as the profile watching. */
    var servers by mutableStateOf(mineOf()); private set

    private fun saveWho(map: Map<String, MediaWho.Who>) {
        who = map
        store.mediaWhoJson = MediaWho.toJson(map)
        servers = mineOf()
    }

    /** Another profile: its own person on each server, and nothing left of the last one's. */
    fun useProfile(p: com.titanejstudios.tuner.data.Profile) {
        profile = p
        refreshJob?.cancel()
        refreshJob = null
        browseJob?.cancel()
        loading = false
        resume = emptyList()
        latest = emptyList()
        browsing = null
        library = null
        libraryItems = emptyList()
        show = null
        episodes = emptyList()
        requests = null
        cancelProfileChoice()
        places = MediaWho.placesFrom(store.mediaPlaces(p.id))
        servers = mineOf()
        refreshedAt = 0L
        libraries = emptyList()
        kidsSeen = KidsSilo.NONE
    }

    val profileId: String get() = profile.id

    /** The profile watching was renamed, or made a child's. */
    fun profileEdited(p: com.titanejstudios.tuner.data.Profile) {
        val before = profile
        profile = p
        servers = mineOf()
        if (before.id != p.id || (before.kids == p.kids && before.siloLibraries == p.siloLibraries)) return
        // What a child may see has changed: nothing from a library that's been unticked stays.
        kidsSeen = KidsSilo.NONE
        browseJob?.cancel()
        library = null
        libraryItems = emptyList()
        libraries = emptyList()
        libraryStatus = null
        latest = emptyList()
        changedWho()
        val open = browsing ?: return
        if (p.kids && KidsSilo.on(open, p.siloLibraries).isEmpty()) {
            browsing = null
            return
        }
        servers.firstOrNull { it.id == open.id }?.let { openServer(it) }
    }

    /** A deleted profile's sign-ins and places go with it. */
    fun forgetProfile(id: String) {
        saveWho(who.filterKeys { !it.startsWith(id + "\t") })
        store.setMediaPlaces(id, null)
    }

    /** [item] with this profile's own place on it (the server's, where it's signed in as itself). */
    fun mine(item: MediaServer.Item): MediaServer.Item = if (server(item.serverId)?.own == true) item else MediaWho.mine(places, item)

    /** One title as it is now, with this profile's place (on the IO thread). */
    fun itemNow(s: MediaServer.Server, id: String): MediaServer.Item? = client.itemById(s, id)?.let { mine(it) }

    /** Once for each profile: where to pick who it is on a server. */
    private fun tellAboutWho() {
        if (profile.kids) return
        val s = servers.firstOrNull { !it.own && MediaWho.key(profile.id, it.id) !in store.mediaWhoTold } ?: return
        store.mediaWhoTold = store.mediaWhoTold + MediaWho.key(profile.id, s.id)
        onNotice("${profile.name} hasn't picked who they are on ${s.label} – Settings › Emby, Jellyfin & Silo")
    }

    init {
        // Silo renews its keys by itself: keep the new one (it never goes in backups either).
        client.silo.onTokens = { id, token ->
            val kept = store.mediaServerToken(id)?.let { SiloApi.Auth.withKeysOf(it, token) } ?: token
            store.setMediaServerToken(id, kept)
            scope.launch(Dispatchers.Main) {
                accounts = accounts.map { if (it.id == id) it.copy(token = SiloApi.Auth.withKeysOf(it.token, token)) else it }
                servers = mineOf()
            }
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
        val before = accounts.firstOrNull { it.id == s.id }
        val silo = s.kind == SiloApi.KIND
        status = null
        AppLog.info("${s.label}: signed in to ${s.name}")
        val others = who.filterKeys { it != MediaWho.key(profile.id, s.id) }
        val mine = if (profile.kids) emptyMap() else mapOf(MediaWho.key(profile.id, s.id) to MediaWho.of(s))
        // Somebody else's own user on a Jellyfin or Emby that's here already: just theirs.
        if (before != null && !silo && before.userId != s.userId) {
            saveWho(others + mine)
            onNotice("${profile.name} now watches on ${s.label} as ${s.userName}")
            refresh(force = true)
            return
        }
        store.setMediaServerToken(s.id, s.token)
        accounts = accounts.filter { it.id != s.id } + s
        save()
        saveWho(
            others.filter { (k, w) ->
                // (A PIN only counts for the sign-in it was given to; another account's profiles aren't on this one.)
                !silo || !k.endsWith("\t" + s.id) || (w.userId == s.userId && SiloApi.Auth.decode(w.token)?.profileToken == null)
            }.mapValues { (k, w) -> if (!silo && k.endsWith("\t" + s.id) && w.userId == s.userId) MediaWho.of(s) else w } + mine,
        )
        forgetTitles()
        tellTitles = true
        onNotice("Signed in to ${s.label} as ${s.userName.substringAfter(" · ")}" + " – now reading its films and shows")
        refresh(force = true)
    }

    /** Choosing for somebody already signed in (so giving up doesn't sign the device out). */
    var changing by mutableStateOf(false); private set

    /** Which of the account's Silo profiles is this Flicker profile? */
    fun pickProfile(s: MediaServer.Server) {
        val account = accounts.firstOrNull { it.id == s.id } ?: return
        val asking = profile.id
        status = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.silo.profiles(account) } }
            if (profile.id != asking) return@launch
            r.onSuccess {
                status = null
                changing = true
                profileChoice = MediaServer.NeedsProfile(account, it)
            }.onFailure {
                AppLog.warn("Silo: couldn't read the profiles", it)
                status = "Couldn't read the profiles: ${SiloApi.reason(it)}"
            }
        }
    }

    /** This profile is nobody on [serverId]: its place is kept in Flicker. */
    fun beNobody(serverId: String) {
        profileChoice = null
        changing = false
        status = null
        saveWho(who - MediaWho.key(profile.id, serverId))
        store.mediaWhoTold = store.mediaWhoTold + MediaWho.key(profile.id, serverId)
        changedWho()
    }

    /** Jellyfin or Emby: this profile is the user the device signed in as. */
    fun useSignIn(s: MediaServer.Server) {
        val account = accounts.firstOrNull { it.id == s.id } ?: return
        saveWho(who + (MediaWho.key(profile.id, s.id) to MediaWho.of(account)))
        changedWho()
    }

    private fun changedWho() {
        refreshJob?.cancel()
        refreshJob = null
        resume = emptyList()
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
                if (changing) {
                    changing = false
                    status = null
                    saveWho(who + (MediaWho.key(profile.id, s.id) to MediaWho.of(s)))
                    onNotice("${profile.name} now watches on ${s.label} as ${p.name}")
                    changedWho()
                    return@onSuccess
                }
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
        if (!changing) profileChoice?.let { c -> scope.launch(Dispatchers.IO) { client.silo.signOut(c.server) } }
        changing = false
        profileChoice = null
        status = null
    }

    fun remove(s: MediaServer.Server) {
        // (For everybody: each Jellyfin or Emby user's own sign-in too.)
        val all = (listOfNotNull(accounts.firstOrNull { it.id == s.id }) + if (s.kind == SiloApi.KIND) emptyList() else
            who.filterKeys { it.endsWith("\t" + s.id) }.values.map { MediaWho.asProfile(s, it) }).distinctBy { it.token }
        scope.launch(Dispatchers.IO) { all.forEach { client.signOut(it) } }
        store.setMediaServerToken(s.id, null)
        accounts = accounts.filter { it.id != s.id }
        save()
        saveWho(who.filterKeys { !it.endsWith("\t" + s.id) })
        resume = resume.filter { it.serverId != s.id }
        latest = latest.filter { it.serverId != s.id }
        forgetTitles()
        loadTitles()
    }

    private fun save() {
        store.mediaServersJson = MediaServer.serversToJson(accounts, withTokens = false)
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
        if (profile.kids) {
            refreshKids()
            loadTitles()
            return
        }
        if (!force && System.currentTimeMillis() - refreshedAt < 120_000) return
        refreshedAt = System.currentTimeMillis()
        loading = true
        tellAboutWho()
        val kept = places
        refreshJob = scope.launch {
            val list = servers
            val (r, l) = withContext(Dispatchers.IO) {
                val r = ArrayList<MediaServer.Item>()
                val l = ArrayList<MediaServer.Item>()
                for (s in list) {
                    if (!s.own) r += MediaWho.going(kept, s.id) else runCatching {
                        val part = client.resume(s)
                        val next = runCatching { client.nextUp(s) }.getOrDefault(emptyList())
                            .filter { n -> part.none { it.seriesId != null && it.seriesId == n.seriesId } }
                        r += part
                        r += next
                    }.onFailure { AppLog.warn("${s.label}: couldn't read Carry on watching from ${s.name}", it) }
                    runCatching { l += client.latest(s).map { if (s.own) it else MediaWho.mine(kept, it) } }.onFailure { AppLog.warn("${s.label}: couldn't read what's new on ${s.name}", it) }
                }
                r to l
            }
            resume = r.distinctBy { it.serverId + it.id }.sortedByDescending { it.lastPlayedMs }
            latest = l.distinctBy { it.serverId + it.id }
            loading = false
        }
        loadTitles()
    }

    // ---------------- Silo on a child's profile: only the libraries ticked for them ----------------

    /** The last read of a child's libraries: which were ticked, when, and what's in them. */
    private class KidsRead(val chosen: Set<String>, val at: Long, val read: KidsSilo.Read)

    private var kidsRead: KidsRead? = null
    /** Films and shows of theirs already on screen (a library opened before they'd all been read). */
    private var kidsSeen = KidsSilo.NONE
    private val kidsReading = Mutex()

    /** Everything in the libraries ticked for the child watching (kept for an hour; tried again after a minute if some couldn't be read). */
    suspend fun readKidsTitles(again: Boolean = false): KidsSilo.Titles =
        // (In a job of its own: typing another letter gives up on that search, not on a big library half read.)
        scope.async {
            kidsBusy = true
            try { readKidsNow(again) } finally { kidsBusy = false }
        }.await()

    /** Some of their libraries couldn't be read, so a search may be missing things. */
    val kidsIncomplete: Boolean get() = kidsRead?.takeIf { it.chosen == profile.siloLibraries }?.read?.complete == false

    /** Their libraries are being read, so a search may not have everything yet. */
    var kidsBusy by mutableStateOf(false); private set

    private suspend fun readKidsNow(again: Boolean): KidsSilo.Titles = kidsReading.withLock {
        val chosen = profile.siloLibraries
        if (!profile.kids || chosen.isEmpty()) return@withLock KidsSilo.NONE
        val last = kidsRead?.takeIf { it.chosen == chosen }
        val now = System.currentTimeMillis()
        if (!again && last != null && now - last.at < if (last.read.complete) 3_600_000L else 60_000L) return@withLock last.read.titles
        val from = servers
        val fresh = withContext(Dispatchers.IO) { KidsSilo.read(client, from, chosen) }
        // (Silo's picture links run out: kept by name.)
        val named = KidsSilo.Titles(fresh.titles.items.map { com.titanejstudios.tuner.integrations.SiloPosters.named(it) })
        // Some of it couldn't be read just now: what was there before is still theirs.
        val titles = if (fresh.complete || last == null) named else named + last.read.titles.items
        kidsRead = KidsRead(chosen, System.currentTimeMillis(), KidsSilo.Read(titles, fresh.complete, fresh.libraries))
        titles
    }

    private fun kidsKnown(): List<KidsSilo.Titles> = listOfNotNull(kidsRead?.takeIf { it.chosen == profile.siloLibraries }?.read?.titles, kidsSeen)

    /** [item] is in a library ticked for the child watching (as far as is known: see [readKidsTitles]). */
    fun kidsMay(item: MediaServer.Item): Boolean = !profile.kids || kidsKnown().any { it.has(item) }

    /** [item]'s age rating (an episode: its show's), as the server says it. */
    fun kidsRating(item: MediaServer.Item): String? = kidsKnown().firstOrNull { it.has(item) }?.ratingOf(item) ?: item.rating

    /** What this profile has played on your servers (kept in Flicker), newest first: for a child's "Picked for you". */
    val watchedHere: List<MediaServer.Item> get() = places.values.sortedByDescending { it.lastPlayedMs }

    /** A child's search: only what's in their libraries. */
    suspend fun kidsSearch(q: String): List<MediaServer.Item> {
        val titles = readKidsTitles()
        return withContext(Dispatchers.Default) { titles.search(q) }.map { mine(it) }
    }

    /** What Silo's own search finds besides (other spellings and names) – still only what's in their libraries. */
    suspend fun kidsSearchAtServer(q: String): List<MediaServer.Item> {
        val from = servers
        val found = withContext(Dispatchers.IO) {
            from.flatMap { s -> runCatching { client.search(s, q, 100) }.onFailure { AppLog.warn("${s.label}: search failed on ${s.name}", it) }.getOrDefault(emptyList()) }
        }.filter { it.type == "Movie" || it.isSeries }
        var titles = readKidsTitles()
        // Added to Silo since their libraries were read: read them again.
        val readAt = kidsRead?.at ?: 0L
        if (found.any { it.addedMs > readAt && !titles.has(it) }) titles = readKidsTitles(again = true)
        val missing = found.filter { !titles.has(it) }
        if (missing.isNotEmpty()) reportKidsMissing(q, missing, from)
        return found.filter { titles.has(it) }.map { mine(it) }
    }

    /** Searches already reported this run (each once), and how many: a handful is enough to see why. */
    private val kidsReported = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Silo's own search found films or shows that aren't among the titles read from the child's
     * libraries. They may simply be in a library that isn't ticked – or the read may have missed them
     * (a collection, a library left out, a read that stopped early). Sends a report saying which, to
     * the problem log and (if crash reports are on) Sentry: how each library's read went, which
     * libraries Silo has, and where Silo says the missing titles are kept. No names or personal details.
     */
    private fun reportKidsMissing(q: String, missing: List<MediaServer.Item>, from: List<MediaServer.Server>) {
        val asked = q.trim().lowercase()
        if (kidsReported.size >= 5 || !kidsReported.add(asked)) return
        val read = kidsRead?.read
        val chosen = profile.siloLibraries
        scope.launch(Dispatchers.IO) {
            runCatching {
                val silos = from.filter { KidsSilo.isSilo(it) && it.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND }
                val libraries = silos.joinToString("; ") { s ->
                    runCatching { client.libraries(s).joinToString(", ") { "${it.id} ${it.name} (${it.kind})" } }.getOrDefault("couldn't list")
                }
                val titles = missing.take(5).joinToString("\n") { m ->
                    val s = silos.firstOrNull { it.id == m.serverId }
                    val where = s?.let { runCatching { client.silo.whereKept(it, m.id) }.getOrElse { e -> "couldn't look it up (${e.message})" } } ?: "not Silo"
                    "- ${m.name} (${m.year ?: "?"}, ${m.type}, rated ${m.rating ?: "?"}, id ${m.id}): $where"
                }
                val message = "Kids' Silo search for \"$asked\": Silo found ${missing.size} title(s) that aren't in the child's libraries as read\n" +
                    "Missing:\n$titles\n" +
                    "Ticked: ${chosen.sorted().joinToString(", ")}\n" +
                    "Silo's libraries: $libraries\n" +
                    "Read (complete: ${read?.complete}): " + (read?.libraries?.joinToString("; ") ?: "not read")
                AppLog.warn(message)
                com.titanejstudios.tuner.data.CrashReports.reportProblem(message, null)
            }.onFailure { AppLog.warn("Kids' Silo search: couldn't put the report together", it) }
        }
    }

    /** A child's Carry on watching: kept in Flicker, and only from libraries still ticked. */
    private fun refreshKids() {
        val child = profile.id
        refreshJob = scope.launch {
            val titles = readKidsTitles()
            if (profile.id != child) return@launch
            resume = servers.flatMap { MediaWho.going(places, it.id) }.filter { titles.has(it) }.sortedByDescending { it.lastPlayedMs }
        }
    }

    /** A Silo library that can be ticked for a child. */
    data class KidsChoice(val key: String, val name: String, val shows: Boolean)

    /** This device is signed in to a Silo. */
    val hasSilo: Boolean get() = servers.any { KidsSilo.isSilo(it) }

    /** Every Silo library, for ticking in a child's profile. */
    var kidsChoices by mutableStateOf<List<KidsChoice>>(emptyList()); private set
    /** Why there's nothing to tick, if there isn't. */
    var kidsChoicesStatus by mutableStateOf<String?>(null); private set

    fun loadKidsChoices() {
        kidsChoicesStatus = null
        // (As the device's own sign-in, which is what children's profiles watch through.)
        val silos = accounts.filter { KidsSilo.isSilo(it) }
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                silos.flatMap { s ->
                    KidsSilo.choices(runCatching { client.libraries(s) }.getOrDefault(emptyList()))
                        .map { KidsChoice(KidsSilo.key(s.id, it.id), it.name + if (silos.size > 1) " (${s.name})" else "", it.kind == "series" || it.kind == "tvshows") }
                }
            }
            if (found.isNotEmpty()) kidsChoices = found
            kidsChoicesStatus = if (found.isEmpty()) "Couldn't read Silo's libraries" else null
        }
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
        val from = accounts
        if (from.isEmpty() || titlesJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (now - titlesAt < TITLES_FOR_MS || now - titlesTriedAt < 10 * 60_000L) return
        com.titanejstudios.tuner.integrations.SiloPosters.ask = { on, id -> accounts.firstOrNull { it.id == on }?.let { client.itemById(it, id)?.image } }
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
            r.onSuccess { all ->
                val theirs = KidsSilo.on(s, profile.siloLibraries)
                val libs = if (profile.kids) all.filter { it.id in theirs } else all
                libraries = libs
                libraryStatus = if (libs.isEmpty()) (if (profile.kids) "None of ${s.name}'s libraries could be opened for ${profile.name}" else "No film or TV libraries on ${s.name}") else null
                libs.firstOrNull()?.let { openLibrary(it) }
            }.onFailure { libraryStatus = "Couldn't reach ${s.name}: ${MediaServer.reason(it)}" }
        }
    }

    fun openLibrary(l: MediaServer.Library) {
        val s = browsing ?: return
        val child = profile.kids
        if (child && l.id !in KidsSilo.on(s, profile.siloLibraries)) return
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
                if (child) kidsSeen += page
                libraryItems = libraryItems + page.map { mine(it) }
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
            episodes = withContext(Dispatchers.IO) { runCatching { client.episodes(s, seriesId) }.getOrDefault(emptyList()) }.map { mine(it) }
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
    }.map { mine(it) }

    // ---------------- Playing ----------------

    /** What's playing now: (server, item, session id), and whose it is (it stays theirs if the profile changes). */
    var playing: Triple<MediaServer.Server, MediaServer.Item, String>? = null
        private set
    private var playingFor = ""

    /** Keeps where [profileId] has got to in Flicker, for a server that isn't told. */
    private fun keepPlace(profileId: String, change: (Map<String, MediaServer.Item>) -> Map<String, MediaServer.Item>) {
        val all = change(if (profileId == profile.id) places else MediaWho.placesFrom(store.mediaPlaces(profileId)))
        store.setMediaPlaces(profileId, MediaWho.placesToJson(all))
        if (profileId == profile.id) places = all
    }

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

    /** Where [positionMs] of the stream is in the title itself, and how long that is (a converted stream can start part-way). */
    fun placeNow(positionMs: Long, durationMs: Long): Pair<Long, Long> {
        val (s, item, session) = playing ?: return positionMs to durationMs
        val offset = if (s.kind == SiloApi.KIND) client.silo.offsetMs(session) else 0L
        return positionMs + offset to (item.durationMs.takeIf { it > 0 } ?: (durationMs + offset))
    }

    fun startedPlaying(s: MediaServer.Server, item: MediaServer.Item, session: String, positionMs: Long) {
        playing = Triple(s, item, session)
        playingFor = profile.id
        scope.launch(Dispatchers.IO) { client.started(s, item.id, positionMs, session) }
    }

    /** Paused: Silo closes a session it hears nothing from, and its link with it, so it's told you're still there. */
    fun stillPaused(positionMs: Long) {
        val (s, item, session) = playing?.takeIf { it.first.kind == SiloApi.KIND } ?: return
        scope.launch(Dispatchers.IO) { client.progress(s, item.id, positionMs, true, session) }
    }

    /**
     * A new session (and link) for [item], carrying on from [positionMs] in the title; [old] is ended
     * first, in case it's still counted as playing.
     */
    suspend fun renewSilo(s: MediaServer.Server, item: MediaServer.Item, old: String, positionMs: Long): Result<SiloApi.Play> = withContext(Dispatchers.IO) {
        val offset = client.silo.offsetMs(old)
        client.stopped(s, item.id, (positionMs - offset).coerceAtLeast(0L), old)
        runCatching { client.siloStart(s, item.id, positionMs) }
    }

    /** Where you've got to; [stopped] when you've finished or left it. */
    fun report(positionMs: Long, durationMs: Long, paused: Boolean, stopped: Boolean) {
        val (s, item, session) = playing ?: return
        if (!s.own) {
            val at = positionMs + if (s.kind == SiloApi.KIND) client.silo.offsetMs(session) else 0L
            // (Silo's picture links run out: kept by name.)
            val i = if (s.kind == SiloApi.KIND && item.image?.startsWith("http") == true) com.titanejstudios.tuner.integrations.SiloPosters.named(item) else item
            keepPlace(playingFor) { MediaWho.mark(it, i, at, durationMs, System.currentTimeMillis()) }
        }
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
        if (!s.own) keepPlace(profile.id) { MediaWho.watched(it, item, watched, System.currentTimeMillis()) }
        scope.launch {
            withContext(Dispatchers.IO) { if (watched) client.markWatched(s, item.id) else client.markUnwatched(s, item.id) }
            if (watched) resume = resume.filter { it.id != item.id }
            refresh(force = true)
        }
    }

    /** A season or a whole show at once: one look at the servers when they're all done, then [done]. */
    fun markAllWatched(items: List<MediaServer.Item>, watched: Boolean, done: () -> Unit) {
        val now = System.currentTimeMillis()
        val byServer = items.mapNotNull { i -> server(i.serverId)?.let { it to i } }
        val kept = byServer.filter { (s, _) -> !s.own }.map { it.second }
        if (kept.isNotEmpty()) keepPlace(profile.id) { places -> kept.fold(places) { all, i -> MediaWho.watched(all, i, watched, now) } }
        scope.launch {
            withContext(Dispatchers.IO) { for ((s, i) in byServer) if (watched) client.markWatched(s, i.id) else client.markUnwatched(s, i.id) }
            if (watched) resume = resume.filter { r -> items.none { it.serverId == r.serverId && it.id == r.id } }
            done()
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
