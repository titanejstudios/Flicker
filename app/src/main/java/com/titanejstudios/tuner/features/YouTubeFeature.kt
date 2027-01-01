package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.BuildConfig
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.GoogleDrive
import com.titanejstudios.tuner.integrations.YouTube
import com.titanejstudios.tuner.integrations.YouTubeBudget
import com.titanejstudios.tuner.integrations.YouTubeExplore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * YouTube in Flicker: search (with the built-in API key, or your sign-in) and – once you've signed
 * in to YouTube on this device – the latest videos from the channels you subscribe to.
 */
class YouTubeFeature(private val store: Store, private val scope: CoroutineScope, startProfile: String) {
    /** Each profile has its own YouTube sign-in and subscriptions. */
    private var pid = startProfile

    private val google = GoogleDrive(BuildConfig.GOOGLE_CLIENT_ID, BuildConfig.GOOGLE_CLIENT_SECRET)
    private val apiKey: String? = BuildConfig.YOUTUBE_KEY.takeIf { it.isNotBlank() }

    init {
        // The day's allowance as this device has used it, and searches kept from the last few hours.
        YouTubeBudget.attach(store.ytBudget) { store.ytBudget = it }
        scope.launch(Dispatchers.IO) { YouTubeBudget.attachSearches(store.ytSearchesSaved(), { store.saveYtSearches(it) }) }
    }

    /** YouTube said the day's allowance is used up (search results can't come until it starts again). */
    var usedUp by mutableStateOf(YouTubeBudget.isOut()); private set

    /** For YouTube's settings: roughly how many searches are left today. */
    fun budgetLabel(): String = YouTubeBudget.label()

    /** Search works (an API key is built in, or you're signed in). */
    val canSearch: Boolean get() = apiKey != null || signedIn
    /** Signing in is possible (the Google sign-in is set up). */
    val canSignIn: Boolean get() = google.configured

    var signedIn by mutableStateOf(store.ytRefreshOf(pid) != null); private set
    var email by mutableStateOf(store.ytEmailOf(pid)); private set
    var code by mutableStateOf<GoogleDrive.DeviceCode?>(null); private set
    var status by mutableStateOf<String?>(null); private set

    var query by mutableStateOf(""); private set
    var results by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    var feed by mutableStateOf(YouTube.fromJson(store.ytFeedOf(pid))); private set
    var loadingFeed by mutableStateOf(false); private set

    /** One video watched here: where you got to, and how often. */
    class Watched(val video: YouTube.Video, val at: Long, val position: Float, val length: Float, val plays: Int) {
        /** Stopped part way (worth carrying on). */
        val unfinished: Boolean get() = length > 60f && position > 20f && position < length - 30f
    }

    var history by mutableStateOf(loadHistory(startProfile)); private set
    /** Videos picked for this profile from what it watches here. */
    var recommended by mutableStateOf(YouTube.fromJson(store.ytRecsOf(startProfile))); private set
    var loadingRecs by mutableStateOf(false); private set

    private fun loadHistory(profileId: String): List<Watched> = runCatching {
        val a = org.json.JSONArray(store.ytHistoryOf(profileId) ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Watched(YouTube.videoFromJson(o.getJSONObject("v")), o.optLong("at"), o.optDouble("pos", 0.0).toFloat(), o.optDouble("len", 0.0).toFloat(), o.optInt("n", 1))
        }
    }.getOrDefault(emptyList())

    private fun saveHistory() {
        val a = org.json.JSONArray()
        history.forEach { w ->
            a.put(org.json.JSONObject().put("v", YouTube.videoJson(w.video)).put("at", w.at).put("pos", w.position.toDouble()).put("len", w.length.toDouble()).put("n", w.plays))
        }
        store.saveYtHistory(pid, a.toString())
    }

    /** Something worth telling the other devices about (a sign-in, a video watched…). */
    var onSyncWorthy: (() -> Unit)? = null

    /**
     * A video was closed (or, every half minute, is still playing) at [position] of [length]
     * seconds. Trailers and quick looks aren't kept. [closed]: counts as one more viewing.
     */
    fun watched(v: YouTube.Video, position: Float, length: Float, closed: Boolean = true) {
        if (v.channel.isBlank() || position < 15f) return
        val before = history.firstOrNull { it.video.id == v.id }
        // A new viewing (not seen for half an hour) counts once; saves during it just move the place.
        val fresh = before == null || System.currentTimeMillis() - before.at > 30 * 60_000L
        val plays = (before?.plays ?: 0) + if (fresh) 1 else 0
        val w = Watched(v, System.currentTimeMillis(), position, length, plays)
        history = (listOf(w) + history.filter { it.video.id != v.id }).take(300)
        saveHistory()
        // Something new to go on: freshen the picks (soon, not on every video).
        if (closed && System.currentTimeMillis() - store.ytRecsAtOf(pid) > 30 * 60_000L) loadRecommended(force = true)
    }

    /** Where to start [id] (carry on part-watched videos). */
    fun resumeAt(id: String): Float = history.firstOrNull { it.video.id == id }?.takeIf { it.unfinished }?.position?.minus(3f)?.coerceAtLeast(0f) ?: 0f

    fun forget(id: String) {
        history = history.filter { it.video.id != id }
        saveHistory()
    }

    /** "Mark as watched": counts as seen all the way through (drops out of Carry on and Hide watched). */
    fun markWatched(v: YouTube.Video) {
        val len = maxOf(v.seconds, 16).toFloat()
        watched(v, len, len, closed = false)
    }

    fun isWatched(id: String): Boolean = history.any { it.video.id == id && !it.unfinished }

    // ---------------- Your queue (per profile) ----------------

    /** Videos lined up with "Play next": they play after the current video, in order. */
    var queue by mutableStateOf(YouTube.fromJson(store.ytData("queue", startProfile))); private set

    fun inQueue(id: String) = queue.any { it.id == id }

    fun toggleQueue(v: YouTube.Video) {
        queue = if (inQueue(v.id)) queue.filter { it.id != v.id } else queue + v
        store.saveYtData("queue", pid, YouTube.toJson(queue.take(100)))
    }

    /** [id] is playing now: it comes off the queue. */
    fun dequeue(id: String) {
        if (!inQueue(id)) return
        queue = queue.filter { it.id != id }
        store.saveYtData("queue", pid, YouTube.toJson(queue))
    }

    fun clearQueue() {
        queue = emptyList()
        store.saveYtData("queue", pid, "[]")
    }

    // ---------------- The channels you watch most ----------------

    /**
     * Your subscriptions, the ones you actually watch most first (recently watched counts more),
     * then any with new videos, then the rest.
     */
    fun favouriteChannels(): List<YouTube.Channel> {
        val now = System.currentTimeMillis()
        val score = HashMap<String, Double>()
        for (w in history) {
            val cid = w.video.channelId ?: continue
            val ageDays = (now - w.at) / 86_400_000.0
            score[cid] = (score[cid] ?: 0.0) + w.plays / (1.0 + ageDays / 14.0)
        }
        return subs.sortedWith(compareByDescending<YouTube.Channel> { score[it.id] ?: 0.0 }.thenByDescending { hasNew(it.id) })
    }

    /** True when there's enough watched to say which channels are your favourites. */
    val knowsFavourites: Boolean get() = history.any { w -> w.video.channelId != null && subs.any { it.id == w.video.channelId } }

    /** Subscriptions page: leave out videos you've already watched. */
    var hideWatched by mutableStateOf(store.ytData("hide_watched", startProfile) == "1"); private set

    fun toggleHideWatched() {
        hideWatched = !hideWatched
        store.saveYtData("hide_watched", pid, if (hideWatched) "1" else "0")
    }

    /**
     * Picks from what this profile watches: the newest from the channels it watches most (that it
     * hasn't seen), plus YouTube's results for its most-watched kinds of video. Every 6 hours.
     */
    fun loadRecommended(force: Boolean = false) {
        if (loadingRecs || history.isEmpty()) return
        if (!force && recommended.isNotEmpty() && System.currentTimeMillis() - store.ytRecsAtOf(pid) < 6 * 3_600_000L) return
        val forProfile = pid
        val seen = history.map { it.video.id }.toSet()
        // Channels by how much they're watched (recent viewing counts more).
        val now = System.currentTimeMillis()
        val channelScore = HashMap<String, Double>()
        val channelName = HashMap<String, String>()
        for (w in history) {
            val cid = w.video.channelId ?: continue
            val ageDays = (now - w.at) / 86_400_000.0
            channelScore[cid] = (channelScore[cid] ?: 0.0) + w.plays * (if (w.length > 0f) (w.position / w.length).coerceIn(0.2f, 1f) else 0.5f) / (1.0 + ageDays / 14.0)
            channelName[cid] = w.video.channel
        }
        val topChannels = channelScore.entries.filter { it.key !in blocked }.sortedByDescending { it.value }.take(8).map { it.key }
        // A search on the latest few things watched, by their channel names and a title word or two.
        val queries = history.take(12).map { it.video.channel }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(2).map { it.key }
        loadingRecs = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val token = runCatching { accessToken() }.getOrNull()
                    val key = apiKey
                    val fromChannels = YouTube.uploads(topChannels, 6, key, if (key == null) token else null)
                    val fromSearch = queries.flatMap { q ->
                        runCatching { YouTube.search(q, key, if (key == null) token else null) }.getOrDefault(emptyList())
                            .filter { it.channelId == null || it.channelId !in topChannels }.take(6)
                    }
                    // Mix: two from the channels you watch, then one new find, and so on.
                    val a = fromChannels.filter { it.id !in seen }.sortedByDescending { it.publishedAt }
                    val b = fromSearch.filter { it.id !in seen }
                    val out = ArrayList<YouTube.Video>()
                    var i = 0
                    var j = 0
                    while (i < a.size || j < b.size) {
                        repeat(2) { if (i < a.size) out += a[i++] }
                        if (j < b.size) out += b[j++]
                    }
                    out.distinctBy { it.id }.filter { keep(it) }.take(40)
                }
            }
            loadingRecs = false
            r.onSuccess { list ->
                store.saveYtRecs(forProfile, YouTube.toJson(list))
                if (forProfile == pid) recommended = list
            }.onFailure { AppLog.warn("YouTube recommendations failed", it) }
        }
    }

    /** Kids' approved channels: their newest videos. */
    var approvedFeed by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    var loadingApproved by mutableStateOf(false); private set
    private var approvedFor: List<String> = emptyList()
    private var approvedAt = 0L
    /** Channel search, for a grown-up choosing a kids' profile's channels. */
    var channelResults by mutableStateOf<List<YouTube.Channel>>(emptyList()); private set
    var searchingChannels by mutableStateOf(false); private set
    var channelStatus by mutableStateOf<String?>(null); private set

    private var access: GoogleDrive.Tokens? = null
    private var signInJob: Job? = null

    /** Another profile is watching now: their own YouTube (or none). */
    fun useProfile(profileId: String) {
        if (profileId == pid) return
        signInJob?.cancel()
        pid = profileId
        access = null
        code = null
        status = null
        signedIn = store.ytRefreshOf(pid) != null
        email = store.ytEmailOf(pid)
        feed = YouTube.fromJson(store.ytFeedOf(pid))
        history = loadHistory(pid)
        loadLists()
        recommended = YouTube.fromJson(store.ytRecsOf(pid)).filter { keep(it) }
        results = emptyList()
        query = ""
        liked = YouTube.fromJson(store.ytData("liked", pid))
        playlists = YouTube.playlistsFromJson(store.ytData("playlists", pid))
        mineAt = 0L
        queue = YouTube.fromJson(store.ytData("queue", pid))
        hideWatched = store.ytData("hide_watched", pid) == "1"
        subs = YouTube.channelsFromJson(store.ytData("subs", pid))
        seen = loadSeen()
        live = cachedLive()
        liveAt = 0L
        details = null
        related = emptyList()
        because = loadBecause()
        autoplay = store.ytData("autoplay", pid) != "0"
        canChange = null
        ratedVideo = null
        exploreOpen = null
    }

    /** Lists synced from another device: read them again. */
    fun reload() {
        history = loadHistory(pid)
        loadLists()
        // Picks and the sign-in may have come from another device too.
        val recs = YouTube.fromJson(store.ytRecsOf(pid)).filter { keep(it) }
        recommended = recs.ifEmpty { recommended.filter { keep(it) } }
        val wasSignedIn = signedIn
        signedIn = store.ytRefreshOf(pid) != null
        email = store.ytEmailOf(pid)
        if (signedIn && !wasSignedIn) {
            access = null
            loadFeed(force = true)
            loadMine(force = true)
        }
        if (recommended.isEmpty() && history.isNotEmpty()) loadRecommended(force = true)
    }

    // ---------------- Watch later, "not interested", recent searches (per profile) ----------------

    var later by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    // (State, so rows on screen lose a video as soon as it's "Not interested".)
    private var hidden by mutableStateOf<Set<String>>(emptySet())
    private var blocked by mutableStateOf<Set<String>>(emptySet())
    var recentSearches by mutableStateOf<List<String>>(emptyList()); private set
    /** Explore categories this profile has pinned to YouTube's Home (their ids). */
    var pinned by mutableStateOf<List<String>>(emptyList()); private set

    init {
        loadLists()
    }

    private fun strings(kind: String): List<String> = runCatching {
        val a = org.json.JSONArray(store.ytData(kind, pid) ?: "[]")
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    private fun saveStrings(kind: String, list: Collection<String>) = store.saveYtData(kind, pid, org.json.JSONArray(list.toList()).toString())

    private fun loadLists() {
        later = YouTube.fromJson(store.ytData("later", pid))
        hidden = strings("hide").toSet()
        blocked = strings("block").toSet()
        recentSearches = strings("recent")
        pinned = strings("pinned").filter { YouTubeExplore.byId(it) != null }
    }

    /** Not one you've said "Not interested" or "Fewer from this channel" to. */
    fun keep(v: YouTube.Video) = v.id !in hidden && (v.channelId == null || v.channelId !in blocked)

    fun isLater(id: String) = later.any { it.id == id }

    fun toggleLater(v: YouTube.Video) {
        later = if (isLater(v.id)) later.filter { it.id != v.id } else listOf(v) + later
        store.saveYtData("later", pid, YouTube.toJson(later.take(200)))
        store.saveYtData("later_at", pid, System.currentTimeMillis().toString())
    }

    /** "Not interested": never recommend this one again. */
    fun notInterested(v: YouTube.Video) {
        hidden = (hidden + v.id).toList().takeLast(500).toSet()
        saveStrings("hide", hidden)
        // Gone from everywhere on the page, not just the picks.
        feed = feed.filter { it.id != v.id }
        trending = trending.filter { it.id != v.id }
        results = results.filter { it.id != v.id }
        recommended = recommended.filter { keep(it) }
        store.saveYtRecs(pid, YouTube.toJson(recommended))
    }

    /** "Fewer from this channel": its videos stop being recommended. */
    fun lessFromChannel(v: YouTube.Video) {
        val cid = v.channelId ?: return notInterested(v)
        blocked = blocked + cid
        saveStrings("block", blocked)
        recommended = recommended.filter { keep(it) }
        store.saveYtRecs(pid, YouTube.toJson(recommended))
    }

    private fun rememberSearch(q: String) {
        recentSearches = (listOf(q) + recentSearches.filterNot { it.equals(q, ignoreCase = true) }).take(10)
        saveStrings("recent", recentSearches)
    }

    fun clearRecentSearches() {
        recentSearches = emptyList()
        saveStrings("recent", recentSearches)
    }

    /** Search filter: "" any, "long", "live", "week". */
    var searchFilter by mutableStateOf(""); private set
    private var lastKids = false

    fun setFilterAndSearch(filter: String) {
        searchFilter = filter
        if (query.length >= 2) search(query, lastKids)
    }

    // ---------------- Liked videos and your playlists ----------------

    // Kept from last time, so the page shows them straight away while they're checked again.
    var liked by mutableStateOf(YouTube.fromJson(store.ytData("liked", startProfile))); private set
    var playlists by mutableStateOf(YouTube.playlistsFromJson(store.ytData("playlists", startProfile))); private set
    private var mineAt = 0L

    fun loadMine(force: Boolean = false) {
        if (!signedIn) return
        if (!force && System.currentTimeMillis() - mineAt < 3_600_000L) return
        mineAt = System.currentTimeMillis()
        val forProfile = pid
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val token = accessToken() ?: throw GoogleDrive.SignedOut()
                    YouTube.liked(token) to runCatching { YouTube.myPlaylists(token) }.getOrDefault(emptyList())
                }
            }
            if (forProfile != pid) return@launch
            r.onSuccess { (l, p) ->
                liked = l
                playlists = p
                store.saveYtData("liked", pid, YouTube.toJson(l.take(50)))
                store.saveYtData("playlists", pid, YouTube.playlistsToJson(p))
            }.onFailure { AppLog.warn("YouTube liked/playlists failed", it) }
        }
    }

    // ---------------- A list page: a channel, a playlist, or Watch later ----------------

    var listTitle by mutableStateOf(""); private set
    var listVideos by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    var listLoading by mutableStateOf(false); private set
    var listStatus by mutableStateOf<String?>(null); private set
    /** A channel page (with Newest / Most popular), else null. */
    var listChannelId by mutableStateOf<String?>(null); private set
    var listPopular by mutableStateOf(false); private set
    /** A channel page's tab: "new", "popular", "live" or "playlists". */
    var listTab by mutableStateOf("new"); private set
    /** The channel's own playlists (its Playlists tab). */
    var listPlaylists by mutableStateOf<List<YouTube.Playlist>>(emptyList()); private set
    var listIsLater by mutableStateOf(false); private set
    private var listJob: Job? = null
    /** A channel's newest videos load 50 at a time: where the next 50 are (null = no more). */
    private var listNext: Pair<String, String>? = null
    var listMoreLoading by mutableStateOf(false); private set
    val listHasMore: Boolean get() = listNext != null

    fun openChannel(channelId: String, name: String, kids: Boolean, popular: Boolean = false) =
        openChannelTab(channelId, name, kids, if (popular) "popular" else "new")

    fun openChannelTab(channelId: String, name: String, kids: Boolean, tab: String) {
        val popular = tab == "popular"
        backToChannel = null
        listTitle = name
        listChannelId = channelId
        listPopular = popular
        listTab = tab
        listPlaylists = emptyList()
        listIsLater = false
        markSeen(channelId)
        if (tab == "live") {
            // Live now and coming up (from the channel's own live list).
            loadList {
                val token = runCatching { accessToken() }.getOrNull()
                YouTube.liveNow(listOf(channelId), if (token == null) apiKey else null, token).filter { keep(it) }
                    .also { if (it.isEmpty()) listStatus = "Nothing live on $name right now" }
            }
            return
        }
        if (tab == "playlists") {
            listJob?.cancel()
            listNext = null
            listVideos = emptyList()
            listStatus = null
            listLoading = true
            listJob = scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { YouTube.channelPlaylists(channelId, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
                }
                listLoading = false
                r.onSuccess {
                    listPlaylists = it
                    if (it.isEmpty()) listStatus = "$name has no playlists"
                }.onFailure { listStatus = it.message ?: "Couldn't load the playlists" }
            }
            return
        }
        if (popular) {
            loadList { YouTube.channelVideos(channelId, true, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null, kids) }
            return
        }
        // Newest: the first 50, then more as you scroll (see loadMoreList).
        loadList {
            val page = YouTube.uploadsPage(channelId, null, null, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null)
            listNext = page.next?.let { page.playlistId to it }
            page.videos.filter { keep(it) }
        }
    }

    /** Scrolled near the end of a channel's videos: the next 50 (about 2 units). */
    fun loadMoreList() {
        val (playlist, token) = listNext ?: return
        if (listMoreLoading || listLoading) return
        val forChannel = listChannelId
        listMoreLoading = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { YouTube.uploadsPage(forChannel ?: "", playlist, token, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            }
            listMoreLoading = false
            if (listChannelId != forChannel || listPopular) return@launch
            r.onSuccess { page ->
                listNext = page.next?.let { page.playlistId to it }
                val have = listVideos.map { it.id }.toHashSet()
                listVideos = listVideos + page.videos.filter { it.id !in have && keep(it) }
            }.onFailure {
                AppLog.warn("YouTube: couldn't load more from the channel", it)
                listNext = null
            }
        }
    }

    /** A playlist opened from a channel's Playlists tab: (channel id, name, tab) to go back to. */
    var backToChannel: Triple<String, String, String>? = null

    /** Back from a playlist to the channel it came from. True when it did. */
    fun backFromPlaylist(kids: Boolean): Boolean {
        val (cid, name, tab) = backToChannel ?: return false
        backToChannel = null
        openChannelTab(cid, name, kids, tab)
        return true
    }

    fun openPlaylist(p: YouTube.Playlist) {
        listTitle = p.title
        listChannelId = null
        listPlaylists = emptyList()
        listIsLater = false
        loadList { YouTube.playlistVideos(p.id, apiKey, runCatching { accessToken() }.getOrNull()) }
    }

    fun openLater() {
        listJob?.cancel()
        backToChannel = null
        listTitle = "Watch later"
        listChannelId = null
        listPlaylists = emptyList()
        listIsLater = true
        listStatus = null
        listLoading = false
        listVideos = later
    }

    /** Watch later changed while its page is open. */
    fun refreshLaterPage() {
        if (listIsLater) listVideos = later
    }

    private fun loadList(load: () -> List<YouTube.Video>) {
        listJob?.cancel()
        listNext = null
        listMoreLoading = false
        listVideos = emptyList()
        listStatus = null
        listLoading = true
        listJob = scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { load() } }
            listLoading = false
            r.onSuccess {
                listVideos = it
                if (it.isEmpty() && listStatus == null) listStatus = "No videos here"
            }.onFailure { listStatus = it.message ?: "Couldn't load this" }
        }
    }

    // ---------------- For the player and sharing ----------------

    var skipSponsors by mutableStateOf(store.ytSkipSponsors); private set

    fun toggleSkipSponsors() {
        skipSponsors = !skipSponsors
        store.ytSkipSponsors = skipSponsors
    }

    /** A video's chapters and its skippable sponsor parts (each may be empty). */
    suspend fun extras(id: String): Pair<List<YouTube.Chapter>, List<YouTube.Segment>> = withContext(Dispatchers.IO) {
        val chapters = runCatching {
            if (!canSearch) emptyList() else YouTube.chapters(YouTube.videoInfo(id, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null).second)
        }.getOrDefault(emptyList())
        val segments = if (skipSponsors) runCatching { YouTube.sponsorSegments(id) }.getOrDefault(emptyList()) else emptyList()
        chapters to segments
    }

    /** A shared link's video, with its title (or a plain one if YouTube can't say). */
    suspend fun lookup(id: String): YouTube.Video = withContext(Dispatchers.IO) {
        runCatching { YouTube.videoInfo(id, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null).first }.getOrNull()
            ?: YouTube.Video(id, "YouTube video", "", "https://i.ytimg.com/vi/$id/hqdefault.jpg", 0L)
    }

    // ---------------- Signing in ----------------

    fun signIn() {
        if (!canSignIn) {
            status = "This copy of Flicker hasn't been set up for Google sign-in yet"
            return
        }
        signInJob?.cancel()
        status = "Getting a code…"
        signInJob = scope.launch {
            val d = withContext(Dispatchers.IO) {
                runCatching {
                    // With liking and subscribing; if this Google project doesn't allow that, just looking.
                    try {
                        google.startSignIn("${YouTube.SCOPE_CHANGE} email")
                    } catch (e: IllegalStateException) {
                        AppLog.warn("YouTube sign-in without likes", e)
                        google.startSignIn("${YouTube.SCOPE} email")
                    }
                }
            }.getOrElse {
                status = "Couldn't reach Google – ${com.titanejstudios.tuner.data.NetError.brief(it)}"
                return@launch
            }
            code = d
            status = null
            var interval = d.intervalSec.coerceAtLeast(3) * 1000L
            while (System.currentTimeMillis() < d.expiresAt) {
                delay(interval)
                val r = withContext(Dispatchers.IO) {
                    runCatching { google.poll(d, YouTube.SCOPE_CHANGE, YouTube.NO_YOUTUBE) }.getOrElse { GoogleDrive.Poll.Waiting }
                }
                when (r) {
                    is GoogleDrive.Poll.Waiting -> Unit
                    is GoogleDrive.Poll.SlowDown -> interval += 5_000L
                    is GoogleDrive.Poll.Failed -> {
                        code = null
                        status = r.reason
                        return@launch
                    }
                    is GoogleDrive.Poll.Done -> {
                        code = null
                        access = r.tokens
                        canChange = YouTube.canChange(r.tokens.scope)
                        store.saveYtRefresh(pid, r.tokens.refresh)
                        store.saveYtEmail(pid, r.tokens.email)
                        email = r.tokens.email
                        signedIn = r.tokens.refresh != null
                        status = "✓ Signed in to YouTube" + (r.tokens.email?.let { " as $it" } ?: "")
                        store.saveYtData("tok_at", pid, System.currentTimeMillis().toString())
                        onSyncWorthy?.invoke()
                        loadFeed(force = true)
                        return@launch
                    }
                }
            }
            code = null
            status = "The code ran out – start again"
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        code = null
        status = null
    }

    fun signOut() {
        val r = store.ytRefreshOf(pid)
        store.saveYtRefresh(pid, null)
        store.saveYtEmail(pid, null)
        store.saveYtFeed(pid, null)
        // Signed out everywhere (the sign-in is shared between your devices).
        store.saveYtData("tok_at", pid, System.currentTimeMillis().toString())
        onSyncWorthy?.invoke()
        access = null
        canChange = null
        ratedVideo = null
        signedIn = false
        email = null
        feed = emptyList()
        status = "Signed out of YouTube on this profile"
        if (r != null) scope.launch(Dispatchers.IO) { google.revoke(r) }
    }

    private fun accessToken(): String? {
        access?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.access }
        val refresh = store.ytRefreshOf(pid) ?: return null
        val t = google.refresh(refresh)
        access = t
        if (t.scope != null) scope.launch(Dispatchers.Main) { canChange = YouTube.canChange(t.scope) }
        return t.access
    }

    fun clearSearch() {
        query = ""
        results = emptyList()
        status = null
        usedUp = YouTubeBudget.isOut()
    }

    // ---------------- Kids: approved channels ----------------

    /** A search for Flicker's main Search (no Shorts – search leaves them out; empty without a key or sign-in). */
    suspend fun quickSearch(q: String, kids: Boolean): List<YouTube.Video> {
        if (!canSearch) return emptyList()
        keptSearch(q, kids)?.let { return it }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                YouTube.search(q, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null, strict = kids).filter { keep(it) }.take(20)
            }.getOrDefault(emptyList())
        }
        usedUp = YouTubeBudget.isOut()
        return found
    }

    /** The main Search's YouTube results if [q] was searched in the last few hours (free), else null. */
    fun keptSearch(q: String, kids: Boolean): List<YouTube.Video>? =
        YouTube.searchKept(q.trim(), strict = kids)?.filter { keep(it) }?.take(20)

    fun searchChannels(q: String) {
        val text = q.trim()
        if (text.length < 2) return
        if (!canSearch) {
            channelStatus = "Searching needs the YouTube key (see README › YouTube)"
            return
        }
        searchingChannels = true
        channelStatus = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { YouTube.searchChannels(text, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            }
            searchingChannels = false
            r.onSuccess {
                channelResults = it
                if (it.isEmpty()) channelStatus = "No channels found for \"$text\""
            }.onFailure { channelStatus = it.message ?: "Couldn't search YouTube" }
        }
    }

    fun clearChannelSearch() {
        channelResults = emptyList()
        channelStatus = null
    }

    /** The newest videos from [channelIds] (every hour, or now when [force] or the list changed). */
    fun loadApproved(channelIds: List<String>, force: Boolean = false) {
        if (channelIds.isEmpty()) {
            approvedFeed = emptyList()
            approvedFor = emptyList()
            return
        }
        if (loadingApproved) return
        if (!force && channelIds == approvedFor && approvedFeed.isNotEmpty() && System.currentTimeMillis() - approvedAt < 3_600_000L) return
        if (channelIds != approvedFor) approvedFeed = emptyList()
        loadingApproved = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val token = if (apiKey == null) runCatching { accessToken() }.getOrNull() else null
                    YouTube.uploads(channelIds.take(40), 8, apiKey, token)
                }
            }
            loadingApproved = false
            r.onSuccess {
                approvedFeed = it
                approvedFor = channelIds
                approvedAt = System.currentTimeMillis()
            }.onFailure { AppLog.warn("Kids' YouTube channels failed", it) }
        }
    }

    // ---------------- Tabs, your channels and their new videos ----------------

    /** Which part of the YouTube section is showing: "home", "subs" or "library". */
    var tab by mutableStateOf("home")

    /** The channels you subscribe to (for the row of channel pictures). */
    var subs by mutableStateOf(YouTube.channelsFromJson(store.ytData("subs", startProfile))); private set

    /** When each channel's videos were last looked at: anything newer gets a dot. */
    private var seen by mutableStateOf(loadSeen())

    private fun loadSeen(): Map<String, Long> = runCatching {
        val o = org.json.JSONObject(store.ytData("seen", pid) ?: "{}")
        o.keys().asSequence().associateWith { o.optLong(it) }
    }.getOrDefault(emptyMap())

    /** [channelId] has uploaded since you last looked. */
    fun hasNew(channelId: String): Boolean {
        val since = seen[channelId] ?: store.ytData("seen_base", pid)?.toLongOrNull() ?: return false
        return feed.any { it.channelId == channelId && it.publishedAt > since }
    }

    /** You've looked at [channelId]'s videos (or watched one): its dot goes. */
    fun markSeen(channelId: String?) {
        if (channelId == null) return
        seen = seen + (channelId to System.currentTimeMillis())
        store.saveYtData("seen", pid, org.json.JSONObject(seen as Map<*, *>).toString())
    }

    // ---------------- Trending in the UK, by topic ----------------

    var trendingTopic by mutableStateOf(""); private set
    var trending by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    var loadingTrending by mutableStateOf(false); private set
    private val trendingCache = HashMap<String, Pair<Long, List<YouTube.Video>>>()

    init {
        // Last time's "Trending in the UK" (all topics), shown at once while it's checked again.
        runCatching {
            val o = org.json.JSONObject(store.ytData("trending", "") ?: "{}")
            val list = YouTube.fromJson(o.optString("list", "[]"))
            if (list.isNotEmpty()) {
                trending = list
                // Under an hour old: good enough, no need to ask YouTube again.
                trendingCache[""] = o.optLong("at") to list
            }
        }
    }

    fun loadTrending(topic: String = trendingTopic, kids: Boolean = false) {
        trendingTopic = topic
        if (!canSearch) return
        trendingCache[topic]?.takeIf { System.currentTimeMillis() - it.first < 3_600_000L }?.let {
            trending = it.second
            return
        }
        loadingTrending = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { YouTube.trending(topic, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            }
            loadingTrending = false
            if (topic != trendingTopic) return@launch
            r.onSuccess {
                // Kids' profiles: nothing YouTube marks as for grown-ups gets this far, but keep to family topics.
                val list = it.filter { v -> keep(v) }.let { l -> if (kids) l.filter { v -> topic != "25" } else l }
                trendingCache[topic] = System.currentTimeMillis() to list
                trending = list
                if (topic.isEmpty()) store.saveYtData("trending", "", org.json.JSONObject().put("at", System.currentTimeMillis()).put("list", YouTube.toJson(list)).toString())
            }.onFailure {
                trending = emptyList()
                AppLog.warn("YouTube trending failed", it)
            }
        }
    }

    // ---------------- Kids' Home: educational shows' own channels ----------------

    /** Each show's newest videos from its official channel (kept for 12 hours), by channel id. */
    private val officialFound = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<YouTube.Video>>>()

    /**
     * The official channel for [handle] if its name is the show's ([isTheShow] checks), remembered
     * for a month (1 unit the first time). Null if there isn't one, or it's someone else's.
     */
    suspend fun officialChannel(handle: String, isTheShow: (String) -> Boolean): String? = withContext(Dispatchers.IO) {
        if (!canSearch) return@withContext null
        val key = "official_" + handle.lowercase().removePrefix("@")
        store.ytData(key, "")?.split('|')?.takeIf { it.size == 2 && System.currentTimeMillis() - (it[1].toLongOrNull() ?: 0L) < 30 * 86_400_000L }
            ?.let { return@withContext it[0].ifEmpty { null } }
        val found = runCatching { YouTube.channelByHandle(handle, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            .onFailure { AppLog.warn("YouTube: couldn't look up $handle", it) }.getOrElse { return@withContext null }
        val id = found?.takeIf { isTheShow(it.title) }?.id
        if (found != null && id == null) AppLog.warn("YouTube: $handle is \"${found.title}\", not the show's own channel – left out")
        store.saveYtData(key, "", (id ?: "") + "|" + System.currentTimeMillis())
        id
    }

    /** A channel's newest videos (no Shorts), kept for 12 hours (about 2 units). */
    suspend fun newestFrom(channelId: String, max: Int = 8): List<YouTube.Video> = withContext(Dispatchers.IO) {
        officialFound[channelId]?.takeIf { System.currentTimeMillis() - it.first < 12 * 3_600_000L }?.let { return@withContext it.second }
        if (!canSearch) return@withContext emptyList()
        runCatching { YouTube.uploads(listOf(channelId), max, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            .onSuccess { officialFound[channelId] = System.currentTimeMillis() to it }
            .getOrDefault(emptyList())
    }

    // ---------------- Explore: categories to browse ----------------

    /** The category open on the Explore tab (null: the tiles for all of them). */
    var exploreOpen by mutableStateOf<YouTubeExplore.Category?>(null); private set
    /** Explore's "Long videos" switch (20 minutes or more). */
    var exploreLong by mutableStateOf(false); private set

    /** One row of a category's page, as far as it's got. */
    class ExploreRow(val loading: Boolean, val videos: List<YouTube.Video>, val failed: String? = null, val at: Long = System.currentTimeMillis())

    /** Each category's rows, by [exploreKey]. */
    var exploreRows by mutableStateOf<Map<String, ExploreRow>>(emptyMap()); private set
    /** YouTube's UK trending list for each of its categories, for an hour (1 unit each). */
    private val charts = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<YouTube.Video>>>()
    /** Categories YouTube keeps no UK trending list for: a search stands in. */
    private val noChart: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    fun exploreKey(c: YouTubeExplore.Category, row: String, kids: Boolean) = (if (kids) "k|" else "") + c.id + "|" + row

    /** The categories for this profile, the kinds of video it watches most first. */
    fun exploreCategories(kids: Boolean): List<YouTubeExplore.Category> =
        YouTubeExplore.yoursFirst(YouTubeExplore.forProfile(kids), history.map { Triple(kindOf(it.video), it.at, it.plays) })

    /**
     * A category page's rows: (row, title). "yours" is what your own channels, likes and Watch later
     * have in it (free); the rest ask YouTube as they come into view – "trend" 1 unit where YouTube
     * has a trending list, the others a search (kept for most of a day).
     */
    fun exploreRowsFor(c: YouTubeExplore.Category, kids: Boolean): List<Pair<String, String>> = buildList {
        val chart = c.ytCategory != null && !kids && c.ytCategory !in noChart
        when {
            kids -> {
                add("trend" to "Popular this week")
                add("yours" to "From your channels")
            }
            c.long -> {
                add("trend" to "Popular ${c.label.lowercase()}")
                add("yours" to "From your channels")
                add("new" to "Newest ${c.label.lowercase()}")
            }
            else -> {
                add("trend" to if (chart) "Trending now in the UK" else "Popular this week")
                add("yours" to "From your channels")
                add("new" to "New this week")
                add("popular" to "Most popular this month")
                if (c.hasLive) add("live" to "● Live now")
            }
        }
    }

    fun openCategory(c: YouTubeExplore.Category, kids: Boolean) {
        exploreOpen = c
        exploreLong = c.long
        // Rows that failed, or are over an hour old, are asked again (kept searches still cost nothing).
        val old = System.currentTimeMillis() - 3_600_000L
        exploreRows = exploreRows.filterValues { r -> r.loading || (r.failed == null && r.at > old) }
        loadExploreRow(c, "trend", kids)
    }

    fun closeCategory() {
        exploreOpen = null
    }

    fun toggleExploreLong() {
        exploreLong = !exploreLong
    }

    fun isPinned(c: YouTubeExplore.Category) = c.id in pinned

    /** 📌 A category's trending row on YouTube's Home (or not). */
    fun togglePin(c: YouTubeExplore.Category) {
        pinned = if (isPinned(c)) pinned - c.id else pinned + c.id
        saveStrings("pinned", pinned)
    }

    /** What your subscriptions' new videos, likes, Watch later and history have in [c] (nothing's asked of YouTube). */
    fun exploreFromYours(c: YouTubeExplore.Category): List<YouTube.Video> {
        val pool = feed + liked + later + recommended + history.map { it.video.withKind(kindOf(it.video)) }
        return YouTubeExplore.fromYours(c, pool).filter { keep(it) }.take(30)
    }

    /** Fetches one of [c]'s rows, once (see [exploreRowsFor]). */
    fun loadExploreRow(c: YouTubeExplore.Category, row: String, kids: Boolean) {
        if (row == "yours" || !canSearch) return
        val key = exploreKey(c, row, kids)
        if (exploreRows[key] != null) return
        exploreRows = exploreRows + (key to ExploreRow(true, emptyList()))
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { exploreFetch(c, row, kids) } }
            usedUp = YouTubeBudget.isOut()
            exploreRows = exploreRows + (key to ExploreRow(
                false, r.getOrNull().orEmpty().filter { keep(it) },
                r.exceptionOrNull()?.let { e ->
                    AppLog.warn("YouTube Explore: ${c.label} $row failed", e)
                    if (e.message == YouTubeBudget.USED_UP) YouTubeBudget.label() else e.message ?: "Couldn't load this"
                },
            ))
        }
    }

    private fun exploreFetch(c: YouTubeExplore.Category, row: String, kids: Boolean): List<YouTube.Video> {
        val token = if (apiKey == null) runCatching { accessToken() }.getOrNull() else null
        // Kids (and the Kids category): strict SafeSearch.
        val strict = kids || c.id == "kids"
        fun search(order: String?, filter: String) =
            YouTube.search(c.query.orEmpty(), apiKey, token, strict = strict, filter = filter, order = order, category = c.ytCategory, local = true)
        val span = if (c.long) "long" else "week"
        return when (row) {
            // YouTube's trending lists have no SafeSearch, so kids get a strict search instead.
            "trend" -> c.ytCategory?.takeIf { !kids }?.let { chart(it, token) } ?: search("viewCount", span)
            "new" -> search("date", span)
            "popular" -> search("viewCount", if (c.long) "long" else "month")
            "live" -> search(null, "live")
            else -> emptyList()
        }
    }

    /** YouTube's UK trending list for [category] (kept an hour), or null if it hasn't one. */
    private fun chart(category: String, token: String?): List<YouTube.Video>? {
        if (category in noChart) return null
        charts[category]?.takeIf { System.currentTimeMillis() - it.first < 3_600_000L }?.let { return it.second }
        val list = try {
            YouTube.trending(category, apiKey, token)
        } catch (e: Exception) {
            if (e.message == YouTubeBudget.USED_UP) throw e
            AppLog.info("YouTube has no UK trending list for category $category (${e.message}) – searching instead")
            noChart += category
            return null
        }
        if (list.isEmpty()) {
            noChart += category
            return null
        }
        charts[category] = System.currentTimeMillis() to list
        return list
    }

    // ---------------- Live now on your channels ----------------

    var live by mutableStateOf(cachedLive()); private set
    private var liveAt = 0L

    /** What was live at the last check, if that was under 45 minutes ago (it's checked again anyway). */
    private fun cachedLive(): List<YouTube.Video> = runCatching {
        val o = org.json.JSONObject(store.ytData("live", pid) ?: "{}")
        if (System.currentTimeMillis() - o.optLong("at") > 45 * 60_000L) emptyList() else YouTube.fromJson(o.optString("list", "[]"))
    }.getOrDefault(emptyList())
    private var loadingLive = false

    /** Streams live now on the channels you subscribe to (every 30 minutes; about 1 unit per channel). */
    fun loadLive(force: Boolean = false) {
        if (!signedIn || loadingLive || subs.isEmpty()) return
        if (!force && System.currentTimeMillis() - liveAt < 30 * 60_000L) return
        liveAt = System.currentTimeMillis()
        loadingLive = true
        val forProfile = pid
        val ids = subs.map { it.id }.take(30)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { YouTube.liveNow(ids, null, accessToken() ?: throw GoogleDrive.SignedOut()) }
            }
            loadingLive = false
            if (forProfile != pid) return@launch
            r.onSuccess {
                live = it.filter { v -> keep(v) }
                store.saveYtData("live", pid, org.json.JSONObject().put("at", System.currentTimeMillis()).put("list", YouTube.toJson(live)).toString())
            }.onFailure { AppLog.warn("YouTube live check failed", it) }
        }
    }

    // ---------------- A video's page, and what to watch next ----------------

    var details by mutableStateOf<YouTube.Details?>(null); private set
    var detailsLoading by mutableStateOf(false); private set
    var related by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    var moreFromChannel by mutableStateOf<List<YouTube.Video>>(emptyList()); private set
    private var detailsJob: Job? = null

    /** Opens [v]'s page: its description and views, more from its channel and videos like it. */
    fun openDetails(v: YouTube.Video, kids: Boolean) {
        detailsJob?.cancel()
        details = YouTube.Details(v, "", v.views, 0L)
        related = emptyList()
        relatedNone = false
        moreFromChannel = emptyList()
        comments = null
        detailsLoading = true
        // Found earlier (in the player, say): shown straight away.
        cachedRelated(v.id, kids)?.let { l -> related = l.filter { keep(it) } }
        if (!kids) loadComments(v.id)
        loadRating(v, kids)
        detailsJob = scope.launch {
            val token = withContext(Dispatchers.IO) { if (apiKey == null) runCatching { accessToken() }.getOrNull() else null }
            val d = withContext(Dispatchers.IO) { runCatching { YouTube.details(v.id, apiKey, token) }.getOrNull() }
            if (d != null) details = YouTube.Details(if (d.video.thumb == null) v else d.video, d.description, d.views, d.likes)
            detailsLoading = false
            val cid = v.channelId ?: d?.video?.channelId
            if (cid != null) {
                moreFromChannel = withContext(Dispatchers.IO) {
                    runCatching { YouTube.uploads(listOf(cid), 20, apiKey, token) }.getOrDefault(emptyList())
                }.filter { it.id != v.id }
            }
        }
    }

    var loadingRelated by mutableStateOf(false); private set

    /**
     * "More like this" for the open video: a YouTube search on its title, run only when asked
     * (a search uses 100 of the day's 10,000 YouTube units, so not on every page).
     */
    fun loadRelated(kids: Boolean) {
        val v = details?.video ?: return
        if (!canSearch || loadingRelated) return
        loadingRelated = true
        scope.launch {
            val found = relatedTo(v, kids)
            loadingRelated = false
            if (details?.video?.id != v.id) return@launch
            related = found.filter { keep(it) }
            if (related.isEmpty()) relatedNone = true
        }
    }

    /** "More like this" was looked for and found nothing. */
    var relatedNone by mutableStateOf(false); private set

    /**
     * What to offer when [v] ends and its list has nothing after it: newer videos from its channel
     * you haven't watched, videos like it, then your recommendations.
     */
    suspend fun upNextFor(v: YouTube.Video, kids: Boolean): List<YouTube.Video> = withContext(Dispatchers.IO) {
        val watched = history.map { it.video.id }.toSet()
        val fromChannel = v.channelId?.let { cid ->
            runCatching { YouTube.uploads(listOf(cid), 8, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }.getOrDefault(emptyList())
        }.orEmpty()
        fun ok(l: List<YouTube.Video>) = l.filter { it.id != v.id && it.id !in watched && keep(it) }
        // A search costs a lot of the day's YouTube allowance: only so many a day by themselves.
        val like = cachedRelated(v.id, kids) ?: if (searchByItself()) relatedTo(v, kids) else emptyList()
        val of = v.withKind(kindOf(v))
        val alike = com.titanejstudios.tuner.integrations.YouTubeLike
        // The same kind of thing first, but anything of yours rather than stopping.
        YouTube.upNextMix(alike.withoutSameSong(ok(fromChannel), of), ok(like), ok(alike.sameKind(recommended, of)).ifEmpty { ok(recommended) })
    }

    // ---------------- Videos like this one (the player's ▼ rows, Up next, a video's page) ----------------

    /** What was found for each video, so it's only looked for once ("k|" for kids: a stricter search). */
    private val relatedFound = object : LinkedHashMap<String, List<YouTube.Video>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<YouTube.Video>>?) = size > 40
    }

    fun cachedRelated(id: String, kids: Boolean): List<YouTube.Video>? = synchronized(relatedFound) { relatedFound[(if (kids) "k|" else "") + id] }

    /** What kind of video each one played is, once it's been looked up. */
    private val kinds = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun kindOf(v: YouTube.Video): String? = v.kind ?: kinds[v.id]

    /**
     * [v] with its kind (so what's offered can be the same sort of thing), and the recommendations'
     * kinds too if they were saved without: a unit each, once.
     */
    suspend fun withKind(v: YouTube.Video): YouTube.Video {
        val old = recommended
        if (canSearch && (kindOf(v) == null || old.any { it.kind == null })) {
            val forProfile = pid
            val all = withContext(Dispatchers.IO) {
                YouTube.withKinds(listOf(v.withKind(kindOf(v))) + old, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null)
            }
            all.first().kind?.let { kinds[v.id] = it }
            if (forProfile == pid && recommended === old) {
                recommended = all.drop(1)
                store.saveYtRecs(forProfile, YouTube.toJson(recommended))
            }
        }
        return v.withKind(kindOf(v))
    }

    /**
     * Videos like [v]: for a song, similar artists; else its subject (see YouTubeLike). One search,
     * 100 of the day's 10,000 units, remembered per video.
     */
    suspend fun relatedTo(v: YouTube.Video, kids: Boolean): List<YouTube.Video> {
        cachedRelated(v.id, kids)?.let { return it }
        if (!canSearch) return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching {
                val r = com.titanejstudios.tuner.integrations.YouTubeLike.find(v.withKind(kindOf(v)), apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null, strict = kids)
                r.of.kind?.let { kinds[v.id] = it }
                r.videos
            }.onSuccess { l -> synchronized(relatedFound) { relatedFound[(if (kids) "k|" else "") + v.id] = l } }
                .onFailure { AppLog.warn("YouTube: couldn't look for videos like it", it) }.getOrDefault(emptyList())
        }
    }

    /** [v]'s channel's newest videos (1 unit or so), without [v]. */
    suspend fun fromChannelOf(v: YouTube.Video): List<YouTube.Video> = withContext(Dispatchers.IO) {
        val cid = v.channelId ?: return@withContext emptyList()
        // The rows are opened and closed a lot during one video: asked once.
        channelFound?.takeIf { it.first == cid }?.let { (_, l) -> return@withContext l.filter { it.id != v.id } }
        runCatching { YouTube.uploads(listOf(cid), 20, apiKey, if (apiKey == null) runCatching { accessToken() }.getOrNull() else null) }
            .onSuccess { channelFound = cid to it }.getOrDefault(emptyList()).filter { it.id != v.id }
    }

    @Volatile private var channelFound: Pair<String, List<YouTube.Video>>? = null

    /** Searches Flicker does without being asked (Up next, Because you watched): at most 15 a day on this device. */
    private fun searchByItself(): Boolean {
        if (!canSearch) return false
        val today = (System.currentTimeMillis() / 86_400_000L).toString()
        val used = store.ytData("auto_searches", "")?.split(':')?.takeIf { it.firstOrNull() == today }?.getOrNull(1)?.toIntOrNull() ?: 0
        if (used >= 15) return false
        store.saveYtData("auto_searches", "", "$today:${used + 1}")
        return true
    }

    /** At the end of a video, the next one starts by itself (per profile). */
    var autoplay by mutableStateOf(store.ytData("autoplay", startProfile) != "0"); private set

    fun toggleAutoplay() {
        autoplay = !autoplay
        store.saveYtData("autoplay", pid, if (autoplay) "1" else "0")
    }

    // ---------------- "Because you watched…" ----------------

    class Because(val of: YouTube.Video, val videos: List<YouTube.Video>)

    var because by mutableStateOf(loadBecause()); private set
    private var loadingBecause = false

    private fun loadBecause(): List<Because> = runCatching {
        val a = org.json.JSONArray(store.ytData("because", pid) ?: "[]")
        (0 until a.length()).map { i -> a.getJSONObject(i).let { Because(YouTube.videoFromJson(it.getJSONObject("of")), YouTube.fromJson(it.getString("list"))) } }
    }.getOrDefault(emptyList())

    /** Rows based on the last couple of videos watched (worked out again after 12 hours, if you've watched something else). */
    fun loadBecauseYouWatched(kids: Boolean) {
        if (loadingBecause || !canSearch) return
        val at = store.ytData("because_at", pid)?.toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - at < 12 * 3_600_000L) return
        // Properly watched: at least 2 minutes, or a third of a short one.
        val of = YouTube.becauseOf(history.filter { w -> w.position >= 120f || (w.length > 0f && w.position >= w.length / 3) }.map { it.video })
        if (of.isEmpty() || of.map { it.id } == because.map { it.of.id }) return
        loadingBecause = true
        val forProfile = pid
        scope.launch {
            val rows = of.mapNotNull { v ->
                val like = cachedRelated(v.id, kids) ?: if (searchByItself()) relatedTo(v, kids) else emptyList()
                Because(v, like).takeIf { like.size >= 4 }
            }
            loadingBecause = false
            if (forProfile != pid || rows.isEmpty()) return@launch
            because = rows
            store.saveYtData("because_at", pid, System.currentTimeMillis().toString())
            store.saveYtData("because", pid, org.json.JSONArray(rows.map { org.json.JSONObject().put("of", YouTube.videoJson(it.of)).put("list", YouTube.toJson(it.videos)) }).toString())
        }
    }

    // ---------------- Comments (a video's page; not for kids) ----------------

    /** The open video's top comments: null while they load, or when they can't be had. */
    var comments by mutableStateOf<List<YouTube.Comment>?>(null); private set

    private fun loadComments(id: String) {
        val key = apiKey ?: return
        scope.launch {
            val l = withContext(Dispatchers.IO) { runCatching { YouTube.comments(id, key) }.onFailure { AppLog.warn("YouTube comments failed", it) }.getOrNull() }
            if (details?.video?.id == id) comments = l
        }
    }

    // ---------------- Like and subscribe ----------------

    /** This sign-in may like and subscribe: null until Google's said (sign-ins from before v6.47 may not). */
    var canChange by mutableStateOf<Boolean?>(null); private set

    /** Whether [video] is liked, and its channel subscribed to. */
    class Rated(val video: String, val liked: Boolean, val subscribed: Boolean)

    var ratedVideo by mutableStateOf<Rated?>(null); private set
    private var changing = false

    /** Finds out if [v] is liked and its channel subscribed to (2 units; only when signed in, never for kids). */
    fun loadRating(v: YouTube.Video, kids: Boolean) {
        if (!signedIn || kids || ratedVideo?.video == v.id) return
        ratedVideo = null
        val forProfile = pid
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val token = accessToken() ?: throw GoogleDrive.SignedOut()
                    val liked = runCatching { YouTube.isLiked(v.id, token) }.getOrElse { this@YouTubeFeature.liked.any { l -> l.id == v.id } }
                    Rated(v.id, liked, v.channelId?.let { YouTube.subscriptionTo(it, token) != null } ?: false)
                }
            }
            if (forProfile == pid) r.onSuccess { ratedVideo = it }.onFailure { AppLog.warn("YouTube: couldn't check the like", it) }
        }
    }

    /** 👍 on or off. [say] gets what happened; [askAgain] when Google needs a fresh sign-in first. */
    fun toggleLike(v: YouTube.Video, say: (String) -> Unit, askAgain: () -> Unit) = change(v, say, askAgain) { now, token ->
        YouTube.like(v.id, !now.liked, token)
        Rated(v.id, !now.liked, now.subscribed) to if (now.liked) "Like removed" else "👍 Liked"
    }

    /** Subscribe to [v]'s channel, or stop. */
    fun toggleSubscribe(v: YouTube.Video, say: (String) -> Unit, askAgain: () -> Unit) = change(v, say, askAgain) { now, token ->
        val cid = v.channelId ?: throw IllegalStateException("YouTube didn't say which channel this is")
        if (now.subscribed) YouTube.subscriptionTo(cid, token)?.let { YouTube.unsubscribe(it, token) } else YouTube.subscribe(cid, token)
        Rated(v.id, now.liked, !now.subscribed) to if (now.subscribed) "Unsubscribed from ${v.channel}" else "✓ Subscribed to ${v.channel}"
    }

    private fun change(v: YouTube.Video, say: (String) -> Unit, askAgain: () -> Unit, what: (Rated, String) -> Pair<Rated, String>) {
        if (!signedIn || canChange == false) return askAgain()
        // Not known yet whether it's liked: a press now could do the opposite of what's meant.
        val now = ratedVideo?.takeIf { it.video == v.id } ?: return say("Still checking with YouTube – try again in a moment")
        if (changing) return
        changing = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { what(now, accessToken() ?: throw GoogleDrive.SignedOut()) } }
            changing = false
            r.onSuccess { (after, words) ->
                if (ratedVideo?.video == v.id) ratedVideo = after
                say(words)
                if (after.liked != now.liked) {
                    liked = if (after.liked) listOf(v) + liked.filter { it.id != v.id } else liked.filter { it.id != v.id }
                    store.saveYtData("liked", pid, YouTube.toJson(liked.take(50)))
                }
                if (after.subscribed != now.subscribed) loadFeed(force = true)
            }.onFailure {
                AppLog.warn("YouTube: couldn't change that", it)
                if (it is YouTube.NeedsPermission) {
                    canChange = false
                    askAgain()
                } else say(it.message ?: "YouTube didn't take that – try again")
            }
        }
    }

    /** Search suggestions as you type (empty if Google can't be reached). */
    suspend fun suggest(q: String): List<String> = withContext(Dispatchers.IO) {
        runCatching { YouTube.suggestions(q) }.getOrDefault(emptyList())
    }

    /** Picture quality: "auto", "1080" or "720" (this device). */
    var quality by mutableStateOf(store.ytQuality); private set

    fun cycleQuality() {
        quality = when (quality) {
            "auto" -> "1080"
            "1080" -> "720"
            else -> "auto"
        }
        store.ytQuality = quality
    }

    // ---------------- Search & subscriptions ----------------

    fun search(q: String, kids: Boolean) {
        val text = q.trim()
        query = text
        lastKids = kids
        if (text.length < 2) {
            results = emptyList()
            return
        }
        if (!canSearch) {
            status = "YouTube search needs the YouTube key (or sign in to YouTube)"
            return
        }
        searching = true
        status = null
        val filter = searchFilter
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    // Searched lately: free, and no sign-in needed to answer it.
                    YouTube.searchKept(text, strict = kids, filter = filter) ?: run {
                        val token = runCatching { accessToken() }.getOrNull()
                        YouTube.search(text, apiKey, if (apiKey == null) token else null, strict = kids, filter = filter)
                    }
                }
            }
            searching = false
            if (query != text || searchFilter != filter) return@launch
            usedUp = YouTubeBudget.isOut()
            r.onSuccess {
                results = it.filter { v -> keep(v) }
                rememberSearch(text)
            }.onFailure {
                status = if (it.message == YouTubeBudget.USED_UP) YouTubeBudget.label() else it.message ?: "Couldn't search YouTube"
                AppLog.warn("YouTube search failed", it)
            }
        }
    }

    /** Your subscriptions' newest videos (every 3 hours, or now when [force]). */
    fun loadFeed(force: Boolean = false) {
        if (!signedIn || loadingFeed) return
        if (!force && feed.isNotEmpty() && System.currentTimeMillis() - store.ytFeedAtOf(pid) < 3 * 3_600_000L) return
        loadingFeed = true
        val forProfile = pid
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val token = accessToken() ?: throw GoogleDrive.SignedOut()
                    try {
                        YouTube.subscriptionsFeed(token)
                    } catch (e: GoogleDrive.Unauthorised) {
                        access = null
                        YouTube.subscriptionsFeed(accessToken() ?: throw GoogleDrive.SignedOut())
                    }
                }
            }
            loadingFeed = false
            // Someone else picked their profile meanwhile: keep it for the profile it was for.
            if (forProfile != pid) {
                r.onSuccess { (c, v) ->
                    store.saveYtFeed(forProfile, YouTube.toJson(v.take(300)))
                    store.saveYtData("subs", forProfile, YouTube.channelsToJson(c))
                }
                return@launch
            }
            r.onSuccess { (c, v) ->
                feed = v.filter { it.id !in hidden }
                store.saveYtFeed(pid, YouTube.toJson(v.take(300)))
                if (c.isNotEmpty()) {
                    subs = c
                    store.saveYtData("subs", pid, YouTube.channelsToJson(c))
                }
                // The first time: what's already there doesn't count as new.
                if (store.ytData("seen_base", pid) == null) store.saveYtData("seen_base", pid, System.currentTimeMillis().toString())
                loadLive(force = true)
            }.onFailure {
                if (it is GoogleDrive.SignedOut) {
                    signOut()
                    status = "Google signed this device out of YouTube – sign in again"
                } else {
                    if (it.message == YouTube.NO_YOUTUBE) signOut()
                    status = it.message ?: "Couldn't load your subscriptions"
                }
                AppLog.warn("YouTube subscriptions failed", it)
            }
        }
    }
}
