package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.SyncMerge
import com.titanejstudios.tuner.integrations.GoogleDrive
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress

/**
 * Sync with Flicker on your TV and phone through the small file in your own Google Drive (the
 * same one the TV uses). The PC is one more device in that file: it takes the TV's playlists,
 * profiles, favourites, My list and Continue watching, and adds its own changes back.
 */
class Sync(private val config: Config) {
    val drive = GoogleDrive(Keys.GOOGLE_CLIENT_ID, Keys.GOOGLE_CLIENT_SECRET)
    val configured: Boolean get() = drive.configured
    val signedIn: Boolean get() = config.googleRefresh != null

    private var access: String? = null
    private var accessUntil = 0L

    /** Blocking: a fresh access token. */
    fun accessToken(): String {
        val a = access
        if (a != null && System.currentTimeMillis() < accessUntil - 60_000L) return a
        val refresh = config.googleRefresh ?: throw IllegalStateException("Not signed in")
        val t = drive.refresh(refresh)
        access = t.access
        accessUntil = t.expiresAt
        t.refresh?.let { config.googleRefresh = it }
        return t.access
    }

    /** What changed, so the screens can reload. */
    class Result(
        val playlistsChanged: Boolean, val listsChanged: Boolean, val devices: List<String>, val linkKeyChanged: Boolean = false,
        val guideChanged: Boolean = false, val layoutChanged: Boolean = false, val prefsChanged: Boolean = false, val ratingsChanged: Boolean = false,
    )

    private fun deviceName(): String =
        (if (PcSystem.isSteamDeck) "Steam Deck – " else "PC – ") + (runCatching { InetAddress.getLocalHost().hostName }.getOrNull() ?: System.getenv("COMPUTERNAME") ?: PcSystem.name)

    /** Ours, for the TV and phone to pull (no playlists or profiles: those come from the TV). */
    fun snapshot(): JSONObject {
        val favs = JSONObject()
        for ((k, v) in config.favourites) favs.put(k, JSONArray(v))
        val sections = JSONObject()
            .put("favourites", JSONObject().put("at", config.favouritesAt).put("data", favs))
            .put("watchlist", JSONObject().put("at", config.watchlistAt).put("data", config.watchlistJson).put("gone", JSONObject(config.watchlistGone)))
            .put("followed", JSONObject().put("at", config.followedAt).put("data", config.followedJson))
            .put("picks", JSONObject().put("at", config.familyPicksAt).put("data", config.familyPicksJson))
            .put("lists", JSONObject().put("at", config.collectionsAt).put("data", config.collectionsJson))
            .put("resume", JSONObject().put("data", JSONArray().apply { config.resumeOfHouse().values.forEach { put(it.toJson()) } }))
            // (Not what somebody else is still part-way through.)
            .put("done", JSONObject().apply {
                val going = config.resumeOfHouse()
                (config.doneBy.values + listOf(config.doneOld)).fold(emptyMap<String, Long>()) { a, b -> com.titanejstudios.tuner.data.OwnPlaces.finished(a, b) }
                    .entries.filter { it.key !in going }.sortedByDescending { it.value }.take(200).forEach { (k, v) -> put(k, v.toString()) }
            })
            .put(com.titanejstudios.tuner.data.OwnPlaces.SECTION, config.ownPlaces())
            // Which channels are offline: the newest check in the house wins (same as the TV's).
            .put("offline", JSONObject().put("at", config.offlineChangedAt).put("checked", config.offlineCheckedAt).put("ids", JSONArray(config.offline.toList())))
            // Each profile's own Plex progress (profiles that don't report to the Plex account).
            .put("plexpriv", config.plexPrivateAll)
        // Hidden Flicker categories in Films and Series (the TV's "vodcats").
        if (config.vodHiddenAt > 0) sections.put("vodcats", JSONObject().put("at", config.vodHiddenAt).put("ids", JSONArray(config.vodHidden.toList())))
        // This PC's own 4K checks too.
        if (config.channelQualityJson.length > 2) sections.put("chanq", JSONObject().put("data", config.channelQualityJson))
        // What's been watched on YouTube here (the sign-in and the rest stay the TV's to share).
        config.youtubeHere.takeIf { it.length() > 0 }?.let { h ->
            sections.put("youtube", JSONObject().apply { for (k in h.keys()) put(k, JSONObject().put("h", h.optJSONArray(k))) })
        }
        // Shared settings (reminders, subtitle size…): see PcPrefs.
        PcPrefs.json(config).takeIf { it.length() > 0 }?.let { sections.put("prefs", it) }
        // How the channel list is arranged (category order, hidden, renamed…), shared in the house.
        if (config.syncLayout && config.layoutAt > 0) sections.put("layout", config.layoutJson())
        // Profiles changed on this PC go back to the TV (the newest change wins there).
        if (config.profilesAt > 0) {
            val list = runCatching { JSONArray(config.profilesRaw) }.getOrDefault(JSONArray())
            if (list.length() > 0) sections.put("profiles", JSONObject().put("at", config.profilesAt).put("list", list).put("ats", JSONObject(config.profileAts)).put("gone", JSONObject(config.profilesGone)))
        }
        return JSONObject().put("app", "Flicker").put("v", 1).put("sections", sections)
    }

    fun deviceLabel(): String = deviceName()

    /** Read the file, take what's newer from the TV and phone, write ours back. Blocking. */
    fun syncNow(): Result {
        val token = accessToken()
        val found = drive.read(token)
        val root = runCatching { JSONObject(found?.second ?: "{}") }.getOrDefault(JSONObject())
        val all = root.optJSONObject("devices") ?: JSONObject()
        val me = "pc-" + config.deviceId
        var playlistsChanged = false
        var guideChanged = false
        var listsChanged = false
        var linkKeyChanged = false
        var layoutChanged = false
        var prefsChanged = false
        var ratingsChanged = false
        var teamsAt = -1L
        // What's changed here since last time (so the newest change wins between devices).
        PcPrefs.noteLocalChanges(config)
        val names = ArrayList<String>()

        // The TV whose playlists we use: the most recently seen one that has some.
        var bestSources: JSONArray? = null
        var bestSourcesAt = 0L
        var bestHouse: String? = null
        var profilesTaken = false

        for (id in all.keys().asSequence().toList()) {
            if (id == me) continue
            val d = all.optJSONObject(id) ?: continue
            val at = d.optLong("at")
            names += d.optString("name")
            // The parental PIN: the most recently set or removed one wins (set here, on the TV…).
            val theirPinAt = d.optLong("pin_at")
            if (theirPinAt > config.pinAt) {
                config.pin = d.optString("pin").takeIf { it.isNotBlank() && it != "null" }
                config.pinAt = theirPinAt
            } else if (config.pinAt == 0L && config.pin == null) d.optString("pin").takeIf { it.isNotBlank() && it != "null" }?.let { config.pin = it }
            // The house's linked-devices key (phone remote and "Watch on…").
            d.optString("link_key").takeIf { it.isNotBlank() && it != "null" }?.let { k ->
                if (k != config.linkKey) {
                    config.linkKey = k
                    linkKeyChanged = true
                }
            }
            // Backup guide (remove with the module): the TV's settings, newest wins.
            d.optJSONObject("guide")?.optJSONObject("backup")?.let { b ->
                val mine = runCatching { JSONObject(config.backupGuide).optLong("at") }.getOrDefault(0L)
                if (b.length() > 0 && b.optLong("at") > mine) {
                    config.backupGuide = b.toString()
                    guideChanged = true
                }
            }
            d.optJSONArray("sources")?.let { s ->
                if (s.length() > 0 && !d.optBoolean("phone") && at > bestSourcesAt) {
                    bestSources = s
                    bestSourcesAt = at
                    bestHouse = d.optString("house").takeIf { it.isNotBlank() && it != "null" }
                }
            }
            val sections = d.optJSONObject("snapshot")?.optJSONObject("sections") ?: continue

            // Settings and IMDb ratings from your TVs and phone.
            sections.optJSONObject("prefs")?.let { if (PcPrefs.apply(config, it)) prefsChanged = true }
            // What the TVs found each "4K" channel really sends.
            sections.optJSONObject("chanq")?.optString("data")?.takeIf { it.length > 2 }?.let { data ->
                val mine = com.titanejstudios.tuner.data.ChannelQuality.decode(config.channelQualityJson)
                val merged = com.titanejstudios.tuner.data.ChannelQuality.merge(mine, com.titanejstudios.tuner.data.ChannelQuality.decode(data))
                val enc = com.titanejstudios.tuner.data.ChannelQuality.encode(merged)
                if (enc != config.channelQualityJson) {
                    config.channelQualityJson = enc
                    prefsChanged = true
                }
            }
            sections.optJSONObject("vodcats")?.let { o ->
                val at = o.optLong("at")
                val a = o.optJSONArray("ids")
                if (at > config.vodHiddenAt && a != null) {
                    // Your provider's own lists ("p:…") only from a TV using the same playlists.
                    val theirHouse = d.optString("house")
                    var ids = (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet()
                    if (theirHouse != (bestHouse ?: config.house)) ids = ids.filterNot { it.startsWith("p:") }.toSet() + config.vodHidden.filter { it.startsWith("p:") }
                    config.vodHidden = ids
                    config.vodHiddenAt = at
                    prefsChanged = true
                }
            }
            sections.optJSONObject("ratings")?.optString("data")?.takeIf { it.length > 2 }?.let { if (PcRatings.merge(it)) ratingsChanged = true }
            sections.optJSONObject("intros")?.let { o ->
                val merged = HashMap(config.intros)
                for (k in o.keys()) o.optString(k).toLongOrNull()?.let { merged[k] = it }
                config.intros = merged
            }
            sections.optJSONObject("profiles")?.let { p ->
                // The latest choice, even if that's none (a device on an older version doesn't say when it was made).
                p.optJSONArray("plex_kids")?.let { a ->
                    val chosenAt = p.optLong("plex_kids_at")
                    if (chosenAt > config.plexKidsAt || (config.plexKidsAt == 0L && a.length() > 0)) {
                        config.plexKidsSections = (0 until a.length()).map { a.getString(it) }.toSet()
                        config.plexKidsAt = chosenAt
                    }
                }
                val stamp = p.optLong("at")
                // Profile by profile, so changes made to different ones on two devices are both kept.
                p.optJSONArray("list")?.takeIf { it.length() > 0 }?.let { theirs ->
                    val mine = runCatching { JSONArray(config.profilesRaw) }.getOrDefault(JSONArray())
                    SyncMerge.profiles(
                        SyncMerge.Profiles(mine, config.profileAts, config.profilesGone, config.profilesAt),
                        SyncMerge.Profiles(theirs, p.optJSONObject("ats")?.let { SyncMerge.times(it) }, SyncMerge.times(p.optJSONObject("gone")), stamp),
                        untouched = config.profilesAt == 0L,
                    )?.let { both ->
                        config.profilesRaw = both.list.toString()
                        config.profileAts = both.ats.orEmpty()
                        config.profilesGone = both.gone
                        config.profilesAt = both.at
                        profilesTaken = true
                    }
                }
            }
            // Favourites, My list and followed series: the newest change wins.
            sections.optJSONObject("favourites")?.let { r ->
                val stamp = r.optLong("at")
                val data = r.optJSONObject("data") ?: JSONObject()
                if (stamp > config.favouritesAt || (config.favouritesAt == 0L && config.favourites.values.all { it.isEmpty() } && data.length() > 0)) {
                    config.favourites = data.keys().asSequence().associateWith { k ->
                        data.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                    }
                    config.favouritesAt = stamp
                    listsChanged = true
                }
            }
            sections.optJSONObject("watchlist")?.let { r ->
                val stamp = r.optLong("at")
                val mine = config.myList
                val theirs = com.titanejstudios.tuner.data.Watchlist.decode(r.optString("data", "[]"))
                val gone = r.optJSONObject("gone")
                val now = when {
                    // Film by film: what each device added is kept, and what it took off stays off.
                    gone != null -> SyncMerge.myList(mine, SyncMerge.MyList(theirs, SyncMerge.times(gone)))
                    // An older version doesn't say what it took off: the newest list, as it always was.
                    theirs.isNotEmpty() && (stamp > config.watchlistAt || (config.watchlistAt == 0L && mine.items.isEmpty())) ->
                        SyncMerge.MyList(theirs, mine.gone - theirs.map { it.id }.toSet())
                    else -> mine
                }
                if (now.items != mine.items || now.gone != mine.gone) {
                    config.myList = now
                    listsChanged = true
                }
                if (stamp > config.watchlistAt) config.watchlistAt = stamp
            }
            sections.optJSONObject("lists")?.let { r ->
                val stamp = r.optLong("at")
                val data = r.optString("data", "{}")
                if (stamp > config.collectionsAt && data != config.collectionsJson) {
                    config.collectionsJson = data
                    config.collectionsAt = stamp
                    listsChanged = true
                }
            }
            // What each profile likes on the TV: a head start for the PC's Top picks.
            sections.optJSONObject("taste")?.let { t ->
                for (p in config.profiles) {
                    val theirs = t.optString(p.name.lowercase().trim()).takeIf { it.isNotBlank() } ?: continue
                    if (config.tasteOf(p.id) == null) config.saveTaste(p.id, theirs)
                }
            }
            sections.optJSONObject("picks")?.let { r ->
                val stamp = r.optLong("at")
                val data = r.optString("data", "[]")
                if (stamp > config.familyPicksAt && data != config.familyPicksJson) {
                    config.familyPicksJson = data
                    config.familyPicksAt = stamp
                    listsChanged = true
                }
            }
            sections.optJSONObject("followed")?.let { r ->
                val stamp = r.optLong("at")
                val data = r.optString("data", "[]")
                if ((stamp > config.followedAt || (config.followedAt == 0L && config.followedJson == "[]")) && data != config.followedJson && data != "[]") {
                    config.followedJson = data
                    config.followedAt = stamp
                    listsChanged = true
                }
            }
            // Where each profile's got to, and what it's finished.
            if (config.applyPlaces(sections)) listsChanged = true
            // The channel layout: only from devices in this house (the same playlist), newest wins.
            sections.optJSONObject("layout")?.let { o ->
                if (d.optString("house").equals(config.house, true) && config.applyLayout(o)) layoutChanged = true
            }
            // Offline channels: the newest list wins.
            sections.optJSONObject("offline")?.let { o ->
                val stamp = o.optLong("at")
                val ids = o.optJSONArray("ids")
                if (ids != null && stamp > config.offlineChangedAt) {
                    config.offline = (0 until ids.length()).map { ids.getString(it) }.toSet()
                    config.offlineChangedAt = stamp
                    config.offlineCheckedAt = maxOf(config.offlineCheckedAt, o.optLong("checked"))
                    listsChanged = true
                }
            }
            // Plex progress kept in Flicker: item by item, the newer wins.
            sections.optJSONObject("plexpriv")?.let { o ->
                for (name in o.keys().asSequence().toList()) {
                    val theirs = com.titanejstudios.tuner.data.PlexPrivate.parse(o.optJSONObject(name)?.toString())
                    val mine = config.plexPrivate(name)
                    val merged = com.titanejstudios.tuner.data.PlexPrivate.merge(mine, theirs)
                    if (merged.size != mine.size || merged.any { (k, v) -> mine[k]?.at != v.at }) {
                        config.setPlexPrivate(name, merged)
                        listsChanged = true
                    }
                }
            }
            // Your football teams: the newest choice wins.
            sections.optJSONObject("teams")?.let { r ->
                val stamp = r.optLong("at")
                if (stamp >= teamsAt) {
                    teamsAt = stamp
                    val names = r.optJSONArray("names")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                    if (names.isNotEmpty()) {
                        config.teams = names
                        r.optJSONObject("espn")?.let { config.espnTeams = it.toString() }
                    }
                }
            }
            // Each profile's YouTube sign-in, by profile name.
            sections.optJSONObject("youtube")?.let { y ->
                val tokens = HashMap(config.youtubeTokens)
                for (k in y.keys()) y.optJSONObject(k)?.optString("tok")?.takeIf { it.isNotBlank() && it != "null" }?.let { tokens[k] = it }
                config.youtubeTokens = tokens
                // What each profile's watched, Watch later and picks (for Carry on watching and the rest).
                val shared = config.youtubeShared
                val sharedBefore = shared.toString()
                for (k in y.keys().asSequence().toList()) {
                    val theirs = y.optJSONObject(k) ?: continue
                    val mine = shared.optJSONObject(k) ?: JSONObject()
                    // Watched: video by video, the newest wins.
                    val byId = LinkedHashMap<String, JSONObject>()
                    fun add(a: JSONArray?) {
                        a ?: return
                        for (i in 0 until a.length()) {
                            val e = a.optJSONObject(i) ?: continue
                            val id = e.optJSONObject("v")?.optString("id") ?: continue
                            if ((byId[id]?.optLong("at") ?: -1L) < e.optLong("at")) byId[id] = e
                        }
                    }
                    add(mine.optJSONArray("h"))
                    add(theirs.optJSONArray("h"))
                    mine.put("h", JSONArray(byId.values.sortedByDescending { it.optLong("at") }.take(100)))
                    if (theirs.optLong("lat") >= mine.optLong("lat")) theirs.optJSONArray("l")?.let { mine.put("l", it).put("lat", theirs.optLong("lat")) }
                    if (theirs.optLong("rat") >= mine.optLong("rat")) theirs.optString("rec").takeIf { it.isNotBlank() && it != "null" }?.let { mine.put("rec", it).put("rat", theirs.optLong("rat")) }
                    shared.put(k, mine)
                }
                if (shared.toString() != sharedBefore) {
                    config.youtubeShared = shared
                    listsChanged = true
                }
            }
        }
        if (profilesTaken) {
            val list = config.profilesFromJson(JSONArray(config.profilesRaw))
            if (list.isNotEmpty()) {
                config.profiles = list
                if (config.activeProfile != null && list.none { it.id == config.activeProfile }) config.activeProfile = null
                config.tidyPlaces()
            }
        }
        bestSources?.let { arr ->
            if (config.useTvPlaylists) {
                // Passwords come encrypted with your Google account (the TV's side of this): readable copies here.
                val readable = org.json.JSONArray()
                for (i in 0 until arr.length()) {
                    val o = JSONObject(arr.getJSONObject(i).toString())
                    val pass = o.optString("pass")
                    if (pass.isNotEmpty()) {
                        val plain = com.titanejstudios.tuner.data.SyncCrypto.decrypt(pass, config.googleEmail)
                            ?: com.titanejstudios.tuner.data.SyncCrypto.decrypt(pass, "") ?: continue
                        o.put("pass", plain)
                    }
                    readable.put(o)
                }
                val theirs = config.sourcesFromJson(readable)
                if (theirs.isNotEmpty() && theirs.map { it.toString() } != config.sources.map { it.toString() }) {
                    config.sources = theirs
                    playlistsChanged = true
                }
            }
        }

        all.put(
            me,
            // In the same house as the TV whose playlists it uses (so the TV shares house-only things).
            JSONObject().put("name", deviceName()).put("house", bestHouse ?: config.house).put("phone", false).put("pc", true)
                .put("pin", config.pin ?: "").put("pin_at", config.pinAt)
                .put("at", System.currentTimeMillis()).put("snapshot", snapshot()),
        )
        root.put("app", "Flicker").put("v", 1).put("devices", all)
        bestHouse?.let { config.house = it }
        config.driveFileId = drive.write(token, found?.first ?: config.driveFileId, root.toString())
        config.lastSync = System.currentTimeMillis()
        config.save()
        return Result(playlistsChanged, listsChanged, names, linkKeyChanged, guideChanged, layoutChanged, prefsChanged, ratingsChanged)
    }
}
