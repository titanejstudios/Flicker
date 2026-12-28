package com.titanejstudios.tuner.integrations

import com.titanejstudios.tuner.data.OwnPlaces
import com.titanejstudios.tuner.data.ResumeEntry
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.SyncMerge
import com.titanejstudios.tuner.data.Watchlist
import org.json.JSONArray
import org.json.JSONObject

/**
 * Carry on where you left off between linked devices (TV ↔ phone) over the Wi-Fi.
 * The same lists as the network-drive sync: favourites, My list, followed series and resume
 * points, plus where each series' intro ends. My list, profiles, resume points
 * and intros: merged item by item. The other lists: the newest change wins. Each device pulls from the others, so nothing is ever pushed.
 */
object LinkSync {
    const val INTROS = "intros"
    const val TEAMS = "teams"
    const val STARTED = "started"
    const val PROFILES = "profiles"
    const val YOUTUBE = "youtube"
    /** Family picks (shared by every profile). */
    const val PICKS = "picks"
    /** Your own named collections. */
    const val COLLECTIONS = "lists"
    const val TASTE = "taste"
    /** Which channels are offline (shared only within one house: same playlist, same provider). */
    const val OFFLINE = "offline"
    /**
     * How your channel list is arranged: category order, hidden and locked categories, renamed
     * ones, your own categories, hidden languages and channels, and "Hide offline channels".
     * Shared within one house (same playlist), newest change wins; off per device in Settings.
     */
    const val LAYOUT = "layout"
    /**
     * Films & Series categories you've hidden. Shared with every device (genres, Christmas and
     * so on are the same everywhere); your provider's own categories ("p:…") only within one
     * house. Newest change wins; off with "Same channel layout on all my devices".
     */
    const val VOD_CATS = "vodcats"
    /** Each profile's own Plex progress (profiles that don't report to the Plex account). */
    const val PLEX_PRIVATE = "plexpriv"
    /** What each channel really sent (Real 4K check): merged, newest per channel. */
    const val QUALITY = "chanq"
    /** Settings (reminders, Watch for, languages, Home rows…): see Store.SYNCED_PREFS. Newest per setting wins. */
    const val PREFS = "prefs"
    /** Film and series ratings looked up (IMDb / TMDB): merged, newest per title. */
    const val RATINGS = "ratings"
    /** Film details for Flicker's categories (TitleFactsFeature): titles one device knows are added on the others. */
    const val FACTS = "facts"
    private const val DONE = "done"

    /** The film details to share ((when they last changed, the file's lines)), set by the app. */
    @Volatile var factsOut: (() -> Pair<Long, String>?)? = null
    /** Takes another device's film details (lines, when they changed); true if any were new here. */
    @Volatile var factsIn: ((String, Long) -> Boolean)? = null

    /** This device's shared settings, by name (secrets encrypted with your Google account). */
    fun prefsJson(store: Store): JSONObject {
        val out = JSONObject()
        val account = store.gdriveEmail ?: ""
        for ((key, p) in store.syncedPrefs()) {
            val name = store.profilePrefOut(key) ?: continue
            var v: Any? = p.second
            if (v is Set<*>) v = JSONArray(v.map { it.toString() })
            if (key in Store.SECRET_PREFS && v is String) v = "enc:" + com.titanejstudios.tuner.data.SyncCrypto.encrypt(v, account)
            out.put(name, JSONObject().put("at", p.first).put("v", v ?: JSONObject.NULL))
        }
        return out
    }

    /** Another device's shared settings: each one newer than here is taken. True if any changed. */
    fun applyPrefs(store: Store, o: JSONObject): Boolean {
        var any = false
        for (name in o.keys()) {
            val e = o.optJSONObject(name) ?: continue
            val key = store.profilePrefIn(name) ?: continue
            var v: Any? = e.opt("v")
            if (v == JSONObject.NULL) v = null
            if (key in Store.SECRET_PREFS && v is String) {
                if (!v.startsWith("enc:")) continue
                val enc = v.removePrefix("enc:")
                v = com.titanejstudios.tuner.data.SyncCrypto.decrypt(enc, store.gdriveEmail)
                    ?: com.titanejstudios.tuner.data.SyncCrypto.decrypt(enc, "") ?: continue
            }
            if (store.applySyncedPref(key, e.optLong("at"), v)) any = true
        }
        return any
    }

    /**
     * How many ratings go to the cloud copy: the newest looked up. All of them (thousands, from every
     * device, read and written every 3 minutes) made the file so big that a Fire TV Stick ran out of
     * memory on it (Sentry FLICKER-Q). Devices on the same Wi-Fi still share the lot.
     */
    const val CLOUD_RATINGS = 1_000
    /** Shorter than this isn't worth looking through. */
    private const val SMALL_RATINGS = 60_000

    /** [data] (as in [RATINGS]) with only its newest [keep]. */
    fun newestRatings(data: String, keep: Int = CLOUD_RATINGS): String {
        if (data.length < SMALL_RATINGS && keep == CLOUD_RATINGS) return data
        val all = runCatching { JSONObject(data) }.getOrNull() ?: return "{}"
        if (all.length() <= keep) return data
        val out = JSONObject()
        all.keys().asSequence().toList()
            .sortedByDescending { all.optJSONArray(it)?.optLong(2) ?: 0L }
            .take(keep).forEach { out.put(it, all.get(it)) }
        return out.toString()
    }

    /** This device's last cut-down ratings, and what they were cut from (the same text = nothing new). */
    @Volatile private var lastCut: Pair<String, String>? = null

    /** Cuts a snapshot's ratings down for the cloud copy. */
    fun slimForCloud(snapshot: JSONObject) {
        val r = snapshot.optJSONObject("sections")?.optJSONObject(RATINGS) ?: return
        val data = r.optString("data", "{}")
        val known = lastCut?.takeIf { it.first === data }?.second
        val cut = known ?: newestRatings(data)
        if (known == null) lastCut = data to cut
        if (cut !== data) r.put("data", cut)
    }

    /** The parts of another device's snapshot used after a sync: its profiles and favourites (to copy them) and kids' weeks. */
    fun partsToKeep(snapshot: JSONObject): JSONObject {
        val from = snapshot.optJSONObject("sections")
        val sections = JSONObject()
        for (k in listOf(PROFILES, TvSync.FAVOURITES)) from?.optJSONObject(k)?.let { sections.put(k, it) }
        // A copy of its own: the rest can then be let go of.
        return JSONObject(JSONObject().put("sections", sections).put("kidsweek", snapshot.optJSONObject("kidsweek") ?: JSONObject()).toString())
    }

    /** Ratings already taken in, so thousands aren't gone through again at every sync when none are new. */
    private val takenRatings = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /** Ratings: [value, source, when looked up, certificate, look up again after] per "f:<name>" / "s:<name>"; the newest look-up wins. */
    fun mergeRatings(mine: JSONObject, theirs: JSONObject): Boolean {
        var any = false
        for (k in theirs.keys()) {
            val t = theirs.optJSONArray(k) ?: continue
            if (com.titanejstudios.tuner.data.RatingRules.better(mine.optJSONArray(k), t)) {
                mine.put(k, t)
                any = true
            }
        }
        return any
    }

    /** Remembers that [contentId] was finished (keeps the newest 200). */
    /** How many finished films and episodes each profile keeps (one long show can be 200 by itself). */
    const val KEEP_DONE = 2_000

    fun markDone(store: Store, contentId: String, at: Long = System.currentTimeMillis()) {
        val all = store.resumeDone + (contentId to at.toString())
        store.resumeDone = all.entries.sortedByDescending { it.value.toLongOrNull() ?: 0L }.take(KEEP_DONE).associate { it.key to it.value }
    }

    /** Each profile's own places and finished list, by name (ids differ between devices). */
    fun ownPlaces(store: Store): JSONObject = JSONObject().also { all ->
        for (p in store.profiles) {
            val places = JSONArray()
            store.resumeOf(p.id).values.sortedWith(compareByDescending<ResumeEntry> { it.updatedAt }.thenBy { it.contentId }).forEach { places.put(TvSync.resumeToJson(it)) }
            val done = store.resumeDoneOf(p.id)
            if (places.length() == 0 && done.isEmpty()) continue
            all.put(OwnPlaces.nameKey(p.name), JSONObject().put("r", places).put("d", JSONObject().also { o -> done.toSortedMap().forEach { (k, v) -> o.put(k, v) } }))
        }
    }

    /**
     * Films and episodes from another device: each profile's own go to the profile of the same name.
     * An older version sends one list for the house: shared out by who started what. True if anything changed.
     */
    fun applyPlaces(store: Store, sections: JSONObject): Boolean {
        fun entries(a: JSONArray?): Map<String, ResumeEntry> =
            if (a == null) emptyMap() else (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { TvSync.resumeFromJson(it) } }.associateBy { it.contentId }
        fun times(o: JSONObject?): Map<String, Long> =
            if (o == null) emptyMap() else o.keys().asSequence().mapNotNull { k -> o.optString(k).toLongOrNull()?.let { k to it } }.toMap()
        val everybody = store.profiles
        val own = sections.optJSONObject(OwnPlaces.SECTION)
        val places: Map<String, Map<String, ResumeEntry>>
        val done: Map<String, Map<String, Long>>
        if (own != null) {
            fun of(p: com.titanejstudios.tuner.data.Profile) = own.optJSONObject(OwnPlaces.nameKey(p.name))
            places = everybody.associate { it.id to entries(of(it)?.optJSONArray("r")) }
            done = everybody.associate { it.id to times(of(it)?.optJSONObject("d")) }
        } else {
            val theirStarted = sections.optJSONObject(STARTED)
            val startedBy = everybody.associate { p ->
                val a = theirStarted?.optJSONArray(OwnPlaces.nameKey(p.name))
                p.id to store.started(p.id) + (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
            }
            val fallback = (everybody.firstOrNull { it.id == Store.MAIN_PROFILE } ?: everybody.firstOrNull { !it.kids } ?: everybody.first()).id
            val house = entries(sections.optJSONObject(TvSync.RESUME)?.optJSONArray("data"))
            places = OwnPlaces.share(house, { it.seriesId }, startedBy, fallback)
            done = OwnPlaces.share(times(sections.optJSONObject(DONE)), { null }, startedBy, fallback)
        }
        var changed = false
        for (p in everybody) {
            val before = store.resumeDoneOf(p.id).mapNotNull { (k, v) -> v.toLongOrNull()?.let { k to it } }.toMap()
            val finished = OwnPlaces.finished(before, done[p.id].orEmpty())
            if (finished != before) {
                store.setResumeDoneOf(p.id, finished.mapValues { it.value.toString() })
                changed = true
            }
            // The newest place in each (unless this profile's finished it since).
            fun going(m: Map<String, ResumeEntry>) = m.filter { (id, e) -> (finished[id] ?: 0L) < e.updatedAt }
            val had = store.resumeOf(p.id)
            val merged = TvSync.mergeResume(going(had), going(places[p.id].orEmpty()))
            if (merged != had) {
                store.setResumeOf(p.id, merged)
                changed = true
            }
        }
        return changed
    }

    /** When the Plex libraries kids may see were last chosen (they travel with the profiles). */
    const val PLEX_KIDS = "plex_kids"

    /** This device's lists, for another device to pull. */
    fun snapshot(store: Store): JSONObject {
        val sections = JSONObject()
        sections.put(
            PROFILES,
            JSONObject().put("at", store.syncStamp(PROFILES)).put("list", Store.profilesToJson(store.profiles))
                .put("ats", JSONObject(store.profileAts))
                .put("gone", JSONObject(store.profilesGone))
                // Plex libraries kids may see (the same server gives the same ids on every device).
                .put("plex_kids", JSONArray(store.plexKidsSections.toList()))
                .put("plex_kids_at", store.syncStamp(PLEX_KIDS)),
        )
        val favs = JSONObject()
        for (p in store.profiles) favs.put(p.id, JSONArray(store.favourites(p.id)))
        sections.put(TvSync.FAVOURITES, JSONObject().put("at", store.syncStamp(TvSync.FAVOURITES)).put("data", favs))
        sections.put(TvSync.WATCHLIST, JSONObject().put("at", store.syncStamp(TvSync.WATCHLIST)).put("data", store.watchlistJson).put("gone", JSONObject(store.myList.gone)))
        sections.put(TvSync.FOLLOWED, JSONObject().put("at", store.syncStamp(TvSync.FOLLOWED)).put("data", store.followedSeriesJson))
        sections.put(PICKS, JSONObject().put("at", store.syncStamp(PICKS)).put("data", store.familyPicksJson))
        sections.put(COLLECTIONS, JSONObject().put("at", store.syncStamp(COLLECTIONS)).put("data", store.collectionsJson))
        // What each profile likes, by name (so a new PC's recommendations are good straight away).
        val taste = JSONObject()
        for (p in store.profiles) store.taste(p.id)?.let { taste.put(p.name.lowercase().trim(), it) }
        sections.put(TASTE, taste)
        val resume = JSONArray()
        // (The house's together, for devices on an older version: the rest go by each profile's own.)
        val house = store.resumeOfHouse()
        house.values.sortedByDescending { it.updatedAt }.take(50).forEach { resume.put(TvSync.resumeToJson(it)) }
        sections.put(OwnPlaces.SECTION, ownPlaces(store))
        sections.put(TvSync.RESUME, JSONObject().put("data", resume))
        sections.put(INTROS, JSONObject(store.introEnds))
        // Each profile's own Continue watching, by profile name (ids differ between devices).
        val started = JSONObject()
        for (p in store.profiles) {
            val keys = store.started(p.id)
            if (keys.isNotEmpty()) started.put(p.name.lowercase().trim(), JSONArray(keys.toList()))
        }
        sections.put(STARTED, started)
        val plexPriv = JSONObject()
        for (p in store.profiles) {
            val o = runCatching { JSONObject(store.plexPrivate(p.id) ?: "{}") }.getOrDefault(JSONObject())
            if (o.length() > 0) plexPriv.put(p.name.lowercase().trim(), o)
        }
        sections.put(PLEX_PRIVATE, plexPriv)
        // Each profile's YouTube in Flicker: what it watched (newest 60) and its Watch later list.
        val yt = JSONObject()
        for (p in store.profiles) {
            val h = runCatching { JSONArray(store.ytHistoryOf(p.id) ?: "[]") }.getOrDefault(JSONArray())
            val newest = JSONArray()
            for (i in 0 until minOf(60, h.length())) newest.put(h.get(i))
            val l = runCatching { JSONArray(store.ytData("later", p.id) ?: "[]") }.getOrDefault(JSONArray())
            val tokAt = store.ytData("tok_at", p.id)?.toLongOrNull() ?: 0L
            if (newest.length() == 0 && l.length() == 0 && tokAt == 0L) continue
            yt.put(
                p.name.lowercase().trim(),
                JSONObject().put("h", newest).put("l", l).put("lat", store.ytData("later_at", p.id)?.toLongOrNull() ?: 0L)
                    // The profile's YouTube sign-in (read-only), so every device has it without signing in again.
                    .put("tok", store.ytRefreshOf(p.id)).put("em", store.ytEmailOf(p.id)).put("tat", tokAt)
                    // Its recommendations, so a device that's just started has them straight away.
                    .put("rec", store.ytRecsOf(p.id)).put("rat", store.ytRecsAtOf(p.id)),
            )
        }
        sections.put(YOUTUBE, yt)
        sections.put(
            TEAMS,
            JSONObject().put("at", store.syncStamp(TEAMS)).put("names", JSONArray(store.footballTeams.toList()))
                .put("espn", runCatching { JSONObject(store.espnTeams ?: "{}") }.getOrDefault(JSONObject())),
        )
        // (Not what somebody else is still part-way through.)
        val finished = store.profiles.map { p -> store.resumeDoneOf(p.id).mapNotNull { (k, v) -> v.toLongOrNull()?.let { k to it } }.toMap() }
            .fold(emptyMap<String, Long>()) { a, b -> OwnPlaces.finished(a, b) }.filterKeys { it !in house }
        sections.put(DONE, JSONObject(finished.mapValues { it.value.toString() }))
        // The offline list, so one device's channel check saves the others running it.
        sections.put(
            OFFLINE,
            JSONObject().put("at", store.syncStamp(OFFLINE)).put("checked", store.healthCheckedAt)
                .put("ids", JSONArray(store.deadChannels.toList())),
        )
        sections.put(QUALITY, JSONObject().put("data", store.channelQualityJson ?: "{}"))
        sections.put(PREFS, prefsJson(store))
        sections.put(RATINGS, JSONObject().put("data", store.vodRatings ?: "{}"))
        factsOut?.invoke()?.let { (at, text) -> sections.put(FACTS, JSONObject().put("at", at).put("data", text)) }
        if (store.syncLayout) sections.put(LAYOUT, layoutJson(store))
        // Categories hidden before this synced: shared from now on (an empty list stays unstamped, so it can't wipe another device's).
        if (store.syncStamp(VOD_CATS) == 0L && store.vodHiddenCats.isNotEmpty()) store.setSyncStamp(VOD_CATS, System.currentTimeMillis())
        if (store.syncLayout) sections.put(VOD_CATS, JSONObject().put("at", store.syncStamp(VOD_CATS)).put("ids", JSONArray(store.vodHiddenCats.toList())))
        // Kids' weeks (watch time and anything blocked), read by a grown-up's phone for the report.
        val kids = JSONObject()
        for (p in store.profiles) if (p.kids) {
            kids.put(p.id, JSONObject().put("stats", store.stats(p.id)).put("blocked", JSONArray(store.blockedLog(p.id))))
        }
        return JSONObject().put("app", "Flicker").put("v", 1).put("sections", sections).put("kidsweek", kids)
    }

    /**
     * "Copy profiles from this device": this device's profiles (and their favourites) become an
     * exact copy of [remote]'s, and count as the newest, so every other device follows.
     */
    fun copyProfiles(store: Store, remote: JSONObject): Boolean {
        val sections = remote.optJSONObject("sections") ?: return false
        val theirs = sections.optJSONObject(PROFILES)?.optJSONArray("list")?.let { Store.profilesFromJson(it) }.orEmpty()
        if (theirs.isEmpty() || theirs.none { !it.kids }) return false
        val mine = store.profiles
        val out = ArrayList<com.titanejstudios.tuner.data.Profile>()
        val used = HashSet<String>()
        for (t in theirs) {
            val local = mine.firstOrNull { it.id == t.id } ?: mine.firstOrNull { it.name.trim().equals(t.name.trim(), ignoreCase = true) }
            val id = local?.id ?: t.id
            if (used.add(id)) out += t.copy(id = id)
        }
        val now = System.currentTimeMillis()
        val gone = HashMap(store.profilesGone)
        for (p in mine) if (p.id !in used) gone[p.name.trim().lowercase()] = now
        store.takeProfiles(out, out.associate { it.id to maxOf(now, (gone[it.name.trim().lowercase()] ?: 0L) + 1) })
        store.profilesGone = gone
        store.setSyncStamp(PROFILES, store.nextStamp(PROFILES))
        sections.optJSONObject(PROFILES)?.let { p ->
            val a = p.optJSONArray("plex_kids") ?: return@let
            // None ticked only counts if someone chose that (not a device that's never had any).
            if (a.length() > 0 || p.optLong("plex_kids_at") > 0L) {
                store.plexKidsSections = (0 until a.length()).map { a.getString(it) }.toSet()
                store.setSyncStamp(PLEX_KIDS, now)
            }
        }
        val favs = sections.optJSONObject(TvSync.FAVOURITES)?.optJSONObject("data")
        if (favs != null) {
            for (theirPid in favs.keys()) {
                val name = theirs.firstOrNull { it.id == theirPid }?.name?.trim() ?: continue
                val pid = out.firstOrNull { it.name.trim().equals(name, ignoreCase = true) }?.id ?: continue
                val arr = favs.optJSONArray(theirPid) ?: continue
                store.setFavourites(pid, (0 until arr.length()).map { arr.getString(it) })
            }
            store.setSyncStamp(TvSync.FAVOURITES, now)
        }
        return true
    }

    /** This device's channel layout (see [LAYOUT]). */
    fun layoutJson(store: Store): JSONObject = JSONObject()
        .put("at", store.syncStamp(LAYOUT))
        .put("order", JSONArray(store.groupOrder))
        .put("hidden_groups", JSONArray(store.hiddenGroups.toList()))
        .put("locked_groups", JSONArray(store.lockedGroups.toList()))
        .put("hidden_channels", JSONArray(store.hiddenChannels.toList()))
        .put("hidden_languages", JSONArray(store.hiddenLanguages.toList()))
        .put("renames", JSONObject(store.groupRenames as Map<*, *>))
        .put("custom", JSONObject().also { o -> store.customGroups.forEach { (k, v) -> o.put(k, JSONArray(v)) } })
        .put("hide_offline", store.hideDead)
        .put("mv_presets", JSONArray(store.multiPresetsJson))
        .put("channel_looks", JSONObject(store.channelLooksJson))

    /** Takes [o] (another device's layout) if it's newer than this one's. True when it changed anything. */
    fun applyLayout(store: Store, o: JSONObject): Boolean {
        if (!store.syncLayout) return false
        val at = o.optLong("at")
        if (at <= store.syncStamp(LAYOUT)) return false
        fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }
        store.applyingLayout = true
        try {
            list("order")?.let { store.groupOrder = it }
            list("hidden_groups")?.let { store.hiddenGroups = it.toSet() }
            list("locked_groups")?.let { store.lockedGroups = it.toSet() }
            list("hidden_channels")?.let { store.hiddenChannels = it.toSet() }
            list("hidden_languages")?.let { store.hiddenLanguages = it.toSet() }
            o.optJSONObject("renames")?.let { r -> store.groupRenames = r.keys().asSequence().associateWith { r.optString(it) } }
            o.optJSONObject("custom")?.let { c ->
                store.customGroups = c.keys().asSequence().associateWith { k ->
                    c.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                }
            }
            if (o.has("hide_offline")) store.hideDead = o.optBoolean("hide_offline")
            o.optJSONArray("mv_presets")?.let { store.multiPresetsJson = it.toString() }
            o.optJSONObject("channel_looks")?.let { store.channelLooksJson = it.toString() }
        } finally {
            store.applyingLayout = false
        }
        store.setSyncStamp(LAYOUT, at)
        return true
    }

    /**
     * Another device's hidden Films & Series categories, if newer than this one's. From another
     * house ([otherHouse] set by the cloud sync) this device keeps its own provider categories.
     */
    fun applyVodCats(store: Store, o: JSONObject): Boolean {
        if (!store.syncLayout) return false
        val at = o.optLong("at")
        if (at <= store.syncStamp(VOD_CATS)) return false
        val a = o.optJSONArray("ids") ?: return false
        var ids = (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet()
        if (o.optBoolean("other_house")) ids = ids.filterNot { it.startsWith("p:") }.toSet() + store.vodHiddenCats.filter { it.startsWith("p:") }
        store.applyingLayout = true
        try {
            store.vodHiddenCats = ids
        } finally {
            store.applyingLayout = false
        }
        store.setSyncStamp(VOD_CATS, at)
        return true
    }

    /** Another device's My list ([r]) put together with this one's. True if it changed anything here. */
    fun applyMyList(store: Store, r: JSONObject): Boolean {
        val mine = store.myList
        val theirs = Watchlist.decode(r.optString("data", "[]"))
        val theirStamp = r.optLong("at")
        val stamp = store.syncStamp(TvSync.WATCHLIST)
        val gone = r.optJSONObject("gone")
        val now = when {
            gone != null -> SyncMerge.myList(mine, SyncMerge.MyList(theirs, SyncMerge.times(gone)))
            // An older version, which doesn't say what it took off: the newest list, as it always was.
            theirs.isNotEmpty() && (theirStamp > stamp || (stamp == 0L && mine.items.isEmpty())) ->
                SyncMerge.MyList(theirs, mine.gone - theirs.map { it.id }.toSet())
            else -> return false
        }
        if (theirStamp > stamp) store.setSyncStamp(TvSync.WATCHLIST, theirStamp)
        if (now.items == mine.items && now.gone == mine.gone) return false
        store.myList = now
        return now.items != mine.items
    }

    /** Takes whatever is newer from another device's [remote] snapshot. Returns the sections that changed here. */
    fun apply(store: Store, remote: JSONObject): Set<String> {
        val sections = remote.optJSONObject("sections") ?: return emptySet()
        val changed = HashSet<String>()

        // Profiles (first, so favourites below can find them). Matched by id, else by name.
        val theirProfiles = sections.optJSONObject(PROFILES)?.optJSONArray("list")?.let { Store.profilesFromJson(it) }.orEmpty()
        sections.optJSONObject(PROFILES)?.let { r ->
            val theirStamp = r.optLong("at")
            val mineStamp = store.syncStamp(PROFILES)
            // Kids' Plex libraries: the latest choice, even if that's none at all (they used to come
            // back from another device). Chosen before that was dated: the device with the newer
            // profiles, or theirs if none are chosen here.
            r.optJSONArray("plex_kids")?.let { a ->
                val theirKids = (0 until a.length()).map { a.getString(it) }.toSet()
                val mineKids = store.plexKidsSections
                val theirAt = r.optLong("plex_kids_at")
                val mineAt = store.syncStamp(PLEX_KIDS)
                val take = if (theirAt > 0L || mineAt > 0L) theirAt > mineAt
                else theirKids.isNotEmpty() && (theirStamp > mineStamp || mineKids.isEmpty())
                if (take) {
                    if (theirAt > 0L) store.setSyncStamp(PLEX_KIDS, theirAt)
                    if (theirKids != mineKids) {
                        store.plexKidsSections = theirKids
                        changed += PROFILES
                    }
                }
            }
            val mine = store.profiles
            // A device that's never changed its profiles (just the starting "Everyone") takes the other's.
            val untouched = mineStamp == 0L && mine.size <= 1
            if (theirProfiles.isNotEmpty()) {
                fun times(k: String) = SyncMerge.times(r.optJSONObject(k))
                val together = SyncMerge.profiles(
                    SyncMerge.Profiles(Store.profilesToJson(mine), store.profileAts, store.profilesGone, mineStamp),
                    SyncMerge.Profiles(r.getJSONArray("list"), if (r.optJSONObject("ats") != null) times("ats") else null, times("gone"), theirStamp),
                    untouched,
                )
                val out = together?.list?.let { Store.profilesFromJson(it) }.orEmpty()
                // Always at least one grown-up profile.
                if (together != null && out.any { !it.kids }) {
                    store.takeProfiles(out, together.ats.orEmpty())
                    store.profilesGone = together.gone
                    store.setSyncStamp(PROFILES, together.at)
                    if (out != mine) changed += PROFILES
                }
            }
        }

        // Favourites: only for profiles this device has (profile ids match after "Copy to another TV").
        sections.optJSONObject(TvSync.FAVOURITES)?.let { r ->
            val data = r.optJSONObject("data") ?: JSONObject()
            val theirStamp = r.optLong("at")
            val mine = store.syncStamp(TvSync.FAVOURITES)
            val hereEmpty = store.profiles.all { store.favourites(it.id).isEmpty() }
            val newer = theirStamp > mine || (mine == 0L && hereEmpty && data.length() > 0)
            run {
                val here = store.profiles
                val ids = here.map { it.id }.toSet()
                var any = false
                for (theirPid in data.keys()) {
                    // Profile ids differ between devices that made their profiles separately: match by name.
                    val pid = if (theirPid in ids) theirPid else {
                        val name = theirProfiles.firstOrNull { it.id == theirPid }?.name?.trim() ?: continue
                        here.firstOrNull { it.name.trim().equals(name, ignoreCase = true) }?.id ?: continue
                    }
                    // Older lists only fill a profile that has none here yet (one just imported).
                    if (!newer && store.favourites(pid).isNotEmpty()) continue
                    val arr = data.optJSONArray(theirPid) ?: continue
                    if (!newer && arr.length() == 0) continue
                    store.setFavourites(pid, (0 until arr.length()).map { arr.getString(it) })
                    any = true
                }
                if (any) {
                    if (newer) store.setSyncStamp(TvSync.FAVOURITES, theirStamp)
                    changed += TvSync.FAVOURITES
                }
            }
        }

        // My list: film by film, so what each device added is kept and what it took off stays off.
        sections.optJSONObject(TvSync.WATCHLIST)?.let { if (applyMyList(store, it)) changed += TvSync.WATCHLIST }

        // Followed series and the rest (JSON text).
        for ((section, read, write) in listOf(
            Triple(TvSync.FOLLOWED, { store.followedSeriesJson }, { v: String -> store.followedSeriesJson = v }),
            Triple(PICKS, { store.familyPicksJson }, { v: String -> store.familyPicksJson = v }),
            Triple(COLLECTIONS, { store.collectionsJson }, { v: String -> store.collectionsJson = v }),
        )) {
            val r = sections.optJSONObject(section) ?: continue
            val theirs = r.optString("data", "[]")
            val theirStamp = r.optLong("at")
            val mine = store.syncStamp(section)
            val hereEmpty = read().let { it.isBlank() || it == "[]" }
            if ((theirStamp > mine || (mine == 0L && hereEmpty)) && theirs != read() && theirs != "[]") {
                write(theirs)
                store.setSyncStamp(section, theirStamp)
                changed += section
            }
        }

        // Where each profile's got to, and what it's finished.
        if (applyPlaces(store, sections)) changed += TvSync.RESUME

        // Your teams (My teams): the newest choice wins.
        sections.optJSONObject(TEAMS)?.let { r ->
            val theirStamp = r.optLong("at")
            val mine = store.syncStamp(TEAMS)
            val names = r.optJSONArray("names")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
            if ((theirStamp > mine || (mine == 0L && store.footballTeams.isEmpty())) && names.isNotEmpty() && names != store.footballTeams) {
                store.footballTeams = names
                // Their fixtures' ESPN teams come along too.
                r.optJSONObject("espn")?.let { theirs ->
                    val mine = runCatching { JSONObject(store.espnTeams ?: "{}") }.getOrDefault(JSONObject())
                    val out = JSONObject()
                    for (k in mine.keys()) if (k in names) out.put(k, mine.get(k))
                    for (k in theirs.keys()) if (k in names) out.put(k, theirs.get(k))
                    store.espnTeams = out.toString()
                }
                store.setSyncStamp(TEAMS, theirStamp)
                changed += TEAMS
            }
        }

        // What each profile has started: added to the profile of the same name here.
        sections.optJSONObject(STARTED)?.let { o ->
            for (p in store.profiles) {
                val arr = o.optJSONArray(p.name.lowercase().trim()) ?: continue
                val theirs = (0 until arr.length()).map { arr.getString(it) }.toSet()
                val mine = store.started(p.id)
                if (!mine.containsAll(theirs)) {
                    store.setStarted(p.id, (mine + theirs).toList().takeLast(300).toSet())
                    changed += STARTED
                }
            }
        }

        // Plex progress kept in Flicker: merged item by item (the newer wins).
        sections.optJSONObject(PLEX_PRIVATE)?.let { o ->
            for (p in store.profiles) {
                val theirs = o.optJSONObject(p.name.lowercase().trim()) ?: continue
                val mine = com.titanejstudios.tuner.data.PlexPrivate.parse(store.plexPrivate(p.id))
                val merged = com.titanejstudios.tuner.data.PlexPrivate.merge(mine, com.titanejstudios.tuner.data.PlexPrivate.parse(theirs.toString()))
                if (merged.size != mine.size || merged.any { (k, v) -> mine[k]?.at != v.at }) {
                    store.setPlexPrivate(p.id, com.titanejstudios.tuner.data.PlexPrivate.toJson(merged).toString())
                    changed += PLEX_PRIVATE
                }
            }
        }

        // YouTube: history merged video by video (the newer viewing wins); Watch later: the newer list.
        sections.optJSONObject(YOUTUBE)?.let { o ->
            for (p in store.profiles) {
                val theirs = o.optJSONObject(p.name.lowercase().trim()) ?: continue
                val mineH = runCatching { JSONArray(store.ytHistoryOf(p.id) ?: "[]") }.getOrDefault(JSONArray())
                val byId = LinkedHashMap<String, JSONObject>()
                fun add(a: JSONArray?) {
                    a ?: return
                    for (i in 0 until a.length()) {
                        val e = a.optJSONObject(i) ?: continue
                        val id = e.optJSONObject("v")?.optString("id") ?: continue
                        val have = byId[id]
                        if (have == null || e.optLong("at") > have.optLong("at")) byId[id] = e
                    }
                }
                add(mineH)
                val before = byId.mapValues { it.value.optLong("at") }
                add(theirs.optJSONArray("h"))
                if (byId.mapValues { it.value.optLong("at") } != before) {
                    val merged = JSONArray()
                    byId.values.sortedByDescending { it.optLong("at") }.take(300).forEach { merged.put(it) }
                    store.saveYtHistory(p.id, merged.toString())
                    changed += YOUTUBE
                }
                // Sign-in: the newer change wins (signing out on one device signs out everywhere).
                val theirTokAt = theirs.optLong("tat")
                val mineTokAt = store.ytData("tok_at", p.id)?.toLongOrNull() ?: 0L
                val theirTok = theirs.optString("tok").takeIf { it.isNotBlank() && it != "null" }
                if (theirTokAt > mineTokAt || (mineTokAt == 0L && store.ytRefreshOf(p.id) == null && theirTok != null)) {
                    if (theirTok != store.ytRefreshOf(p.id)) {
                        store.saveYtRefresh(p.id, theirTok)
                        store.saveYtEmail(p.id, theirs.optString("em").takeIf { it.isNotBlank() && it != "null" })
                        changed += YOUTUBE
                    }
                    store.saveYtData("tok_at", p.id, theirTokAt.toString())
                }
                // Recommendations: the newer list.
                val theirRecs = theirs.optString("rec").takeIf { it.isNotBlank() && it != "null" }
                if (theirRecs != null && theirs.optLong("rat") > store.ytRecsAtOf(p.id)) {
                    store.saveYtRecs(p.id, theirRecs, theirs.optLong("rat"))
                    changed += YOUTUBE
                }
                val theirLaterAt = theirs.optLong("lat")
                val mineLaterAt = store.ytData("later_at", p.id)?.toLongOrNull() ?: 0L
                val theirLater = theirs.optJSONArray("l")
                if (theirLater != null && theirLaterAt > mineLaterAt) {
                    store.saveYtData("later", p.id, theirLater.toString())
                    store.saveYtData("later_at", p.id, theirLaterAt.toString())
                    changed += YOUTUBE
                }
            }
        }

        // Intros: fill in series this device hasn't learned yet.
        sections.optJSONObject(INTROS)?.let { o ->
            val mine = store.introEnds
            val add = HashMap<String, String>()
            for (k in o.keys()) if (k !in mine) add[k] = o.optString(k)
            if (add.isNotEmpty()) {
                store.introEnds = mine + add
                changed += INTROS
            }
        }
        sections.optJSONObject(QUALITY)?.let { o ->
            val mine = com.titanejstudios.tuner.data.ChannelQuality.decode(store.channelQualityJson)
            val merged = com.titanejstudios.tuner.data.ChannelQuality.merge(mine, com.titanejstudios.tuner.data.ChannelQuality.decode(o.optString("data")))
            if (merged.size != mine.size || merged.any { (k, q) -> mine[k]?.at != q.at }) {
                store.channelQualityJson = com.titanejstudios.tuner.data.ChannelQuality.encode(merged)
                changed += QUALITY
            }
        }
        sections.optJSONObject(PREFS)?.let { if (applyPrefs(store, it)) changed += PREFS }
        sections.optJSONObject(RATINGS)?.let { o ->
            val text = o.optString("data", "{}")
            val mark = "${System.identityHashCode(store)}|${text.length}|${text.hashCode()}"
            val theirs = if (mark in takenRatings) null else runCatching { JSONObject(text) }.getOrNull()
            if (takenRatings.size > 50) takenRatings.clear()
            takenRatings += mark
            if (theirs != null && theirs.length() > 0) {
                val mine = runCatching { JSONObject(store.vodRatings ?: "{}") }.getOrDefault(JSONObject())
                if (mergeRatings(mine, theirs)) {
                    store.vodRatings = mine.toString()
                    changed += RATINGS
                }
            }
        }
        sections.optJSONObject(FACTS)?.let { o ->
            val text = o.optString("data")
            if (text.isNotEmpty() && factsIn?.invoke(text, o.optLong("at")) == true) changed += FACTS
        }
        sections.optJSONObject(LAYOUT)?.let { if (applyLayout(store, it)) changed += LAYOUT }
        sections.optJSONObject(VOD_CATS)?.let { if (applyVodCats(store, it)) changed += VOD_CATS }
        // Offline channels: the newest list wins (the result of a check, a recheck, or clearing by hand).
        sections.optJSONObject(OFFLINE)?.let { o ->
            val at = o.optLong("at")
            val ids = o.optJSONArray("ids")
            if (ids != null && at > store.syncStamp(OFFLINE)) {
                store.deadChannels = (0 until ids.length()).map { ids.getString(it) }.toSet()
                store.setSyncStamp(OFFLINE, at)
                val checked = o.optLong("checked")
                if (checked > store.healthCheckedAt) store.healthCheckedAt = checked
                changed += OFFLINE
            }
        }
        return changed
    }
}
