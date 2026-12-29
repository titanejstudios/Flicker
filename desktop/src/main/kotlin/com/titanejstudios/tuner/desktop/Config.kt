package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.OwnPlaces
import com.titanejstudios.tuner.data.Source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A profile from the TV (who's watching). Kids' profiles see only their channel groups. */
class PcProfile(
    val id: String, val name: String, val kids: Boolean, val groups: Set<String>,
    /** Kids: minutes a day (0 = no limit), and no TV after this (minutes after midnight, -1 = none) until 6am. */
    val limitMinutes: Int = 0, val bedtime: Int = -1,
    /** The TV's avatar colour (-1 = automatic) and picture (an emoji, or empty for the first letter). */
    val colour: Int = -1, val icon: String = "",
    /** Plex history: 1 your Plex account, 0 kept in Flicker, -1 automatic (set on the TV). */
    val plexReports: Int = -1,
    /** Kids: the Silo libraries this child may see (ticked on the TV; see KidsSilo). */
    val siloLibraries: Set<String> = emptySet(),
)

/** A film or episode saved to the PC to watch without the internet. */
class PcDownload(val id: String, val title: String, val sub: String?, val poster: String?, val url: String, var file: String, var state: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("t", title).put("sub", sub).put("p", poster).put("u", url).put("f", file).put("st", state)

    companion object {
        fun fromJson(o: JSONObject) = PcDownload(
            o.optString("id"), o.optString("t"), o.optString("sub").ifBlank { null }?.takeIf { it != "null" },
            o.optString("p").ifBlank { null }?.takeIf { it != "null" }, o.optString("u"), o.optString("f"), o.optString("st", "done"),
        )
    }
}

/** A film or episode part watched (the TV's format, so Continue watching carries across). */
class Resume(
    val id: String, val title: String, val sub: String?, val poster: String?, val url: String,
    val pos: Long, val dur: Long, val at: Long, val series: String?,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("sub", sub).put("poster", poster)
        .put("url", url).put("pos", pos).put("dur", dur).put("at", at).put("series", series)

    companion object {
        fun fromJson(o: JSONObject): Resume? {
            val id = o.optString("id").ifBlank { return null }
            fun str(k: String) = o.optString(k).takeIf { it.isNotEmpty() && it != "null" }
            return Resume(id, o.optString("title"), str("sub"), str("poster"), o.optString("url"), o.optLong("pos"), o.optLong("dur"), o.optLong("at"), str("series"))
        }
    }
}

/** A "remind me" for a programme (while Flicker's open). */
class Reminder(val channelId: String, val channelName: String, val title: String, val start: Long)

/** Settings for the PC version, kept in Flicker's folder in your user profile. */
class Config {
    private val dir = File(System.getProperty("user.home"), ".tuner").apply { mkdirs() }
    val file = File(dir, "settings.json")

    var deviceId: String = UUID.randomUUID().toString()
    var sources: List<Source> = emptyList()
    var englishOnly = false
    /** Backup guide (remove with the module): the TV's settings (synced) – at, enabled, custom, overrides. */
    var backupGuide = "{}"
    /** Backup guide: what worked for each channel on this PC. */
    var backupGuideRemembered = "{}"
    var mergeVersions = true
    /** Profile id → channels watched lately, newest first. */
    private var recentsBy: Map<String, List<String>> = emptyMap()
    var recents: List<String>
        get() = recentsBy[profileKey].orEmpty()
        set(v) { recentsBy = recentsBy + (profileKey to v) }
    val lastChannel: String? get() = recents.firstOrNull()
    var volume = 80

    // From your TV through Google Drive (see Sync).
    var googleRefresh: String? = null
    var googleEmail: String? = null
    var driveFileId: String? = null
    /** Use the TV's playlists (they come with the sync). */
    var useTvPlaylists = true
    var profiles: List<PcProfile> = emptyList()
    var activeProfile: String? = null
    /** Profile id → favourite channel ids (the TV's format). */
    var favourites: Map<String, List<String>> = emptyMap()
    var favouritesAt = 0L
    var watchlistJson = "[]"
    var watchlistAt = 0L
    var followedJson = "[]"
    var followedAt = 0L
    /** Profile id → where it's got to, and what it's finished (id → when). */
    var resumeBy: Map<String, Map<String, Resume>> = emptyMap()
    var doneBy: Map<String, Map<String, Long>> = emptyMap()
    /**
     * From when there was one place for everybody: the first profile's, until a TV says who started
     * what (this PC doesn't know). What was finished stays ticked for everybody.
     */
    var resumeOld: Map<String, Resume> = emptyMap()
    var doneOld: Map<String, Long> = emptyMap()

    /** The first profile there was (the TVs' "main"). */
    val originalKey: String get() = (profiles.firstOrNull { it.id == "main" } ?: profiles.firstOrNull { !it.kids })?.id ?: "default"
    /** The whole house's profile ("Everyone", until it's renamed) sees everybody's. */
    private val seesEverybodys: Boolean
        get() = profileKey == originalKey && OwnPlaces.isEveryone(profiles.firstOrNull { it.id == originalKey }?.name)

    /** Where the profile watching has got to. */
    var resume: Map<String, Resume>
        get() {
            if (profileKey != originalKey) return resumeBy[profileKey].orEmpty()
            val all = listOf(resumeOld) + if (seesEverybodys) resumeBy.values else listOf(resumeBy[profileKey].orEmpty())
            val finished = done
            return OwnPlaces.together(all) { it.at }.filter { (id, e) -> (finished[id] ?: 0L) < e.at }
        }
        set(v) {
            // (Other people's in Everyone's list stay theirs, and the old ones wait to be shared out.)
            val others = if (profileKey != originalKey) emptyList() else listOf(resumeOld) + if (seesEverybodys) (resumeBy - profileKey).values else emptyList()
            resumeBy = resumeBy + (profileKey to v.filter { (id, e) -> others.none { it[id]?.at == e.at } })
            if (profileKey == originalKey) resumeOld = resumeOld.filterKeys { it in v }
        }

    /** Takes a place off the list; Everyone's list shows everybody's, so it goes for them too. */
    fun forgetPlace(id: String) {
        resumeBy = if (seesEverybodys) resumeBy.mapValues { it.value - id } else resumeBy + (profileKey to resumeBy[profileKey].orEmpty() - id)
        if (profileKey == originalKey) resumeOld = resumeOld - id
    }

    /** Finished films and episodes: id → when. */
    var done: Map<String, Long>
        get() = OwnPlaces.finished(doneOld, doneBy[profileKey].orEmpty())
        set(v) { doneBy = doneBy + (profileKey to v.filter { (id, t) -> doneOld[id] != t }) }

    /** What was kept before the profiles came from a TV is the first profile's. */
    fun tidyPlaces() {
        val to = originalKey
        if (to == "default") return
        resumeBy["default"]?.let { resumeBy = (resumeBy - "default") + (to to OwnPlaces.together(listOf(it, resumeBy[to].orEmpty())) { r -> r.at }) }
        doneBy["default"]?.let { doneBy = (doneBy - "default") + (to to OwnPlaces.finished(it, doneBy[to].orEmpty())) }
        recentsBy["default"]?.let { recentsBy = (recentsBy - "default") + (to to (recentsBy[to].orEmpty() + it).distinct().take(20)) }
    }

    /** Each profile's own, by name, for your other devices (as the TV's LinkSync.ownPlaces). */
    fun ownPlaces(): JSONObject = JSONObject().also { all ->
        for (p in profiles) {
            val places = resumeBy[p.id].orEmpty().values.sortedByDescending { it.at }.take(50)
            val finished = doneBy[p.id].orEmpty().entries.sortedByDescending { it.value }.take(2_000)
            if (places.isEmpty() && finished.isEmpty()) continue
            all.put(
                OwnPlaces.nameKey(p.name),
                JSONObject().put("r", JSONArray().apply { places.forEach { put(it.toJson()) } }).put("d", JSONObject().apply { finished.forEach { (k, t) -> put(k, t.toString()) } }),
            )
        }
    }

    /** The same from another device (one on an older version sends one list for the house: shared out by who started what). */
    fun applyPlaces(sections: JSONObject): Boolean {
        if (profiles.isEmpty() && sections.optJSONObject(OwnPlaces.SECTION) != null) return false
        fun entries(a: JSONArray?): Map<String, Resume> =
            if (a == null) emptyMap() else (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Resume.fromJson(it) } }.associateBy { it.id }
        fun times(o: JSONObject?): Map<String, Long> =
            if (o == null) emptyMap() else o.keys().asSequence().mapNotNull { k -> o.optString(k).toLongOrNull()?.let { k to it } }.toMap()
        val ids = profiles.associate { it.id to OwnPlaces.nameKey(it.name) }.ifEmpty { mapOf("default" to "") }
        val started = sections.optJSONObject("started")
        val startedBy = ids.mapValues { (_, name) -> started?.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty() }
        // A TV that knows who started what: this PC's old ones can be shared out now.
        var changed = false
        if (started != null && started.length() > 0 && resumeOld.isNotEmpty()) {
            for ((id, l) in OwnPlaces.share(resumeOld, { it.series }, startedBy, originalKey)) resumeBy = resumeBy + (id to OwnPlaces.together(listOf(resumeBy[id].orEmpty(), l)) { it.at })
            resumeOld = emptyMap()
            changed = true
        }
        val own = sections.optJSONObject(OwnPlaces.SECTION)
        val places: Map<String, Map<String, Resume>>
        val finished: Map<String, Map<String, Long>>
        if (own != null) {
            places = ids.mapValues { (_, name) -> entries(own.optJSONObject(name)?.optJSONArray("r")) }
            finished = ids.mapValues { (_, name) -> times(own.optJSONObject(name)?.optJSONObject("d")) }
        } else {
            places = OwnPlaces.share(entries(sections.optJSONObject("resume")?.optJSONArray("data")), { it.series }, startedBy, originalKey)
            finished = OwnPlaces.share(times(sections.optJSONObject("done")), { null }, startedBy, originalKey)
        }
        for (id in ids.keys) {
            val doneBefore = doneBy[id].orEmpty()
            val doneNow = OwnPlaces.finished(doneBefore, finished[id].orEmpty())
            val had = resumeBy[id].orEmpty()
            val now = OwnPlaces.together(listOf(had, places[id].orEmpty())) { it.at }.filter { (k, e) -> (doneNow[k] ?: 0L) < e.at }
            if (doneNow != doneBefore) {
                doneBy = doneBy + (id to doneNow)
                changed = true
            }
            if (now.keys != had.keys || now.any { (k, e) -> had[k]?.at != e.at }) {
                resumeBy = resumeBy + (id to now)
                changed = true
            }
        }
        return changed
    }

    /** Everybody's together, for devices on an older version. */
    fun resumeOfHouse(): Map<String, Resume> = OwnPlaces.together(resumeBy.values + listOf(resumeOld)) { it.at }
    /** Profile name (lower case) → its YouTube sign-in from the TV. */
    var youtubeTokens: Map<String, String> = emptyMap()
    var lastSync = 0L

    var plexClientId: String = UUID.randomUUID().toString()
    var plexToken: String? = null
    var reminders: List<Reminder> = emptyList()
    /** The house's linked-devices key (from the TV, through the sync). */
    var linkKey: String? = null
    var recordings: List<PcRecording> = emptyList()
    var lastUpdateCheck = 0L
    /** The TV's parental PIN (through the sync), for kids' limits. */
    var pin: String? = null
    /** Kids' TV time today: profile id → "yyyy-MM-dd:seconds". */
    var usage: Map<String, String> = emptyMap()
    /** Your football teams (from the TV) and their ESPN teams (JSON, by name). */
    var teams: List<String> = emptyList()
    var espnTeams: String = "{}"
    var downloads: List<PcDownload> = emptyList()
    // The window, as you left it.
    var windowX = -1
    var windowY = -1
    var windowW = 1400
    var windowH = 860
    var windowMaximised = false
    /** Closing the window leaves Flicker in the system tray (recordings and reminders carry on). */
    var keepRunning = true
    var startWithWindows = false
    var showNumbers = true
    /** Picture: deinterlace old channels. */
    var deinterlace = true
    /** Evens out loud and quiet channels. */
    var normalise = false
    var theme = "Evening"
    var themeGlow: Boolean get() = more.optBoolean("themeGlow"); set(v) { more.put("themeGlow", v) }

    /** Recent searches (newest first), kept apart for the kids' profile. */
    fun recentSearches(kids: Boolean): List<String> =
        more.optJSONArray(if (kids) "searchRecentKids" else "searchRecent")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()

    fun setRecentSearches(kids: Boolean, list: List<String>) {
        more.put(if (kids) "searchRecentKids" else "searchRecent", org.json.JSONArray(list))
    }
    var textScale = 1f
    /** Windows notifications for reminders and finished recordings. */
    var notifications = true
    /** Where each series' intro ends (from the TV): series id → milliseconds. */
    var intros: Map<String, Long> = emptyMap()
    /** The TV's profiles exactly as it sent them (so edits here keep everything the TV knows). */
    var profilesRaw: String = "[]"
    /** When profiles were last changed on this PC (0 = never: the TV's are used). */
    var profilesAt = 0L
    /** When each profile was last changed (by id), and the deleted ones (name → when): see SyncMerge. */
    var profileAts: Map<String, Long> = emptyMap()
    var profilesGone: Map<String, Long> = emptyMap()
    /** Films and series taken off My list (id → when). */
    var watchlistGone: Map<String, Long> = emptyMap()
    var myList: com.titanejstudios.tuner.data.SyncMerge.MyList
        get() = com.titanejstudios.tuner.data.SyncMerge.MyList(com.titanejstudios.tuner.data.Watchlist.decode(watchlistJson), watchlistGone)
        set(v) {
            watchlistJson = com.titanejstudios.tuner.data.Watchlist.encode(v.items)
            watchlistGone = v.gone
        }

    /** The profiles, changed on this PC. */
    fun changeProfiles(arr: JSONArray) {
        val before = runCatching { JSONArray(profilesRaw) }.getOrDefault(JSONArray())
        val now = System.currentTimeMillis()
        val ats = com.titanejstudios.tuner.data.SyncMerge.stamped(before, arr, profileAts, profilesGone, profilesAt, now)
        for (i in 0 until before.length()) {
            val o = before.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id !in ats) profilesGone = profilesGone + (com.titanejstudios.tuner.data.SyncMerge.nameKey(o.optString("name")) to maxOf(now, (profileAts[id] ?: 0L) + 1))
        }
        profileAts = ats
        profilesRaw = arr.toString()
        profiles = profilesFromJson(arr)
        profilesAt = maxOf(now, profilesAt + 1)
    }

    /** Newer settings, kept together. */
    private var more = JSONObject()
    private fun moreStr(k: String, d: String) = more.optString(k, d)

    /** Adult films and series hidden (like the TV's Settings › Hide adult). */
    var hideAdult: Boolean get() = more.optBoolean("hideAdult", true); set(v) { more.put("hideAdult", v) }
    /** Flicker categories you've hidden in Films and Series (shared with the TVs), and when they last changed. */
    var vodHidden: Set<String> get() = moreList("vodHidden").toSet(); set(v) { more.put("vodHidden", JSONArray(v.toList())) }
    var vodHiddenAt: Long get() = more.optLong("vodHiddenAt"); set(v) { more.put("vodHiddenAt", v) }

    /** 🔎 Watch for: words to look out for in the guide ("words" or "words\t1" to record too), shared with the TVs. */
    var watchFor: List<String> get() = moreList("watchFor"); set(v) { more.put("watchFor", JSONArray(v)) }
    /** Spoiler shield: your teams' started matches lose their score until watched (shared with the TVs). */
    var spoilerShield: Boolean get() = more.optBoolean("spoilerShield", true); set(v) { more.put("spoilerShield", v) }
    var spoilerSeen: Set<String> get() = moreList("spoilerSeen").toSet(); set(v) { more.put("spoilerSeen", JSONArray(v.toList().takeLast(200))) }
    /** What each "4K" channel really sends (ChannelQuality), from the TVs and this PC's own checks. */
    var channelQualityJson: String get() = moreStr("chanq", "{}"); set(v) { more.put("chanq", v) }

    /** A setting shared with the TVs: when it last changed (0: never sent), and its value as last seen. */
    fun prefStamp(k: String): Long = more.optLong("ps_$k")
    fun setPrefStamp(k: String, at: Long) { more.put("ps_$k", at) }
    fun prefSeen(k: String): String? = if (more.has("pv_$k")) more.optString("pv_$k") else null
    fun setPrefSeen(k: String, v: String) { more.put("pv_$k", v) }
    var familyPicksJson: String get() = moreStr("picks", "[]"); set(v) { more.put("picks", v) }
    /** Plex films away from home: "auto" (big ones converted to fit, like Plex's own app) or "original". */
    var plexQuality: String get() = moreStr("plexQuality", "auto"); set(v) { more.put("plexQuality", v) }
    var familyPicksAt: Long get() = more.optLong("picksAt"); set(v) { more.put("picksAt", v) }
    var comingSoonJson: String get() = moreStr("coming", "[]"); set(v) { more.put("coming", v) }
    var comingSoonAt: Long get() = more.optLong("comingAt"); set(v) { more.put("comingAt", v) }
    var comingTold: String get() = moreStr("comingTold", ""); set(v) { more.put("comingTold", v) }
    var recaps: Boolean get() = more.optBoolean("recaps", true); set(v) { more.put("recaps", v) }
    var miniOnTop: Boolean get() = more.optBoolean("miniOnTop", true); set(v) { more.put("miniOnTop", v) }
    /** 👍 (1) and 👎 (-1), by title in lower case. */
    var thumbs: Map<String, Int>
        get() = more.optJSONObject("thumbs")?.let { o -> o.keys().asSequence().associateWith { o.optInt(it) } } ?: emptyMap()
        set(v) { more.put("thumbs", JSONObject(v)) }
    // Channels and categories (Settings › Manage channels).
    private fun moreSet(k: String): Set<String> = more.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
    private fun moreList(k: String): List<String> = more.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    private fun moreMap(k: String): Map<String, String> = more.optJSONObject(k)?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } } ?: emptyMap()
    var hiddenGroups: Set<String> get() = moreSet("hiddenGroups"); set(v) { more.put("hiddenGroups", JSONArray(v.toList())) }
    var hiddenChannels: Set<String> get() = moreSet("hiddenChannels"); set(v) { more.put("hiddenChannels", JSONArray(v.toList())) }
    var lockedGroups: Set<String> get() = moreSet("lockedGroups"); set(v) { more.put("lockedGroups", JSONArray(v.toList())) }
    /** Original group name → the name you gave it. */
    var groupNames: Map<String, String> get() = moreMap("groupNames"); set(v) { more.put("groupNames", JSONObject(v)) }
    /** Groups in the order you put them (the rest follow in the playlist's order). */
    var groupOrder: List<String> get() = moreList("groupOrder"); set(v) { more.put("groupOrder", JSONArray(v)) }
    /** Channel id → the channel whose guide it uses (for channels with none). */
    var epgMap: Map<String, String> get() = moreMap("epgMap"); set(v) { more.put("epgMap", JSONObject(v)) }
    /** Channels that didn't answer the last check. */
    var offline: Set<String> get() = moreSet("offline"); set(v) { more.put("offline", JSONArray(v.toList())) }
    var hideOffline: Boolean get() = more.optBoolean("hideOffline"); set(v) { more.put("hideOffline", v) }

    // The channel layout, shared with your TV and phone (the newest change in the house wins).
    /** Same channel layout as your other devices (on unless turned off). */
    var syncLayout: Boolean get() = more.optBoolean("syncLayout", true); set(v) { more.put("syncLayout", v) }

    // Emby and Jellyfin: the servers you've signed in to (this PC only, with their sign-in tokens).
    var mediaServersJson: String get() = more.optString("mediaServers", "[]"); set(v) { more.put("mediaServers", v) }
    /** Who each profile is on each server, and its own places on servers that aren't told (see MediaWho). */
    var mediaWho: String? get() = more.optString("mediaWho").ifEmpty { null }; set(v) { more.put("mediaWho", v) }
    fun mediaPlaces(profile: String): Map<String, com.titanejstudios.tuner.integrations.MediaServer.Item> =
        com.titanejstudios.tuner.integrations.MediaWho.placesFrom(more.optJSONObject("mediaPlaces")?.optString(profile))
    fun setMediaPlaces(profile: String, places: Map<String, com.titanejstudios.tuner.integrations.MediaServer.Item>) {
        val all = more.optJSONObject("mediaPlaces") ?: JSONObject()
        all.put(profile, com.titanejstudios.tuner.integrations.MediaWho.placesToJson(places))
        more.put("mediaPlaces", all)
    }
    var mediaQuality: String get() = more.optString("mediaQuality", "auto"); set(v) { more.put("mediaQuality", v) }
    val mediaDeviceId: String get() = more.optString("mediaDeviceId").ifEmpty { java.util.UUID.randomUUID().toString().also { more.put("mediaDeviceId", it) } }
    var layoutAt: Long get() = more.optLong("layoutAt"); set(v) { more.put("layoutAt", v) }
    /** The TV's own categories and hidden languages: kept here so the PC passes them back unchanged. */
    var layoutCustom: JSONObject get() = more.optJSONObject("layoutCustom") ?: JSONObject(); set(v) { more.put("layoutCustom", v) }
    var layoutLangs: List<String> get() = moreList("layoutLangs"); set(v) { more.put("layoutLangs", JSONArray(v)) }

    /** This PC's layout, in the same shape as the TV's. */
    fun layoutJson(): JSONObject = JSONObject()
        .put("at", layoutAt)
        .put("order", JSONArray(groupOrder))
        .put("hidden_groups", JSONArray(hiddenGroups.toList()))
        .put("locked_groups", JSONArray(lockedGroups.toList()))
        .put("hidden_channels", JSONArray(hiddenChannels.toList()))
        .put("hidden_languages", JSONArray(layoutLangs))
        .put("renames", JSONObject(groupNames))
        .put("custom", layoutCustom)
        .put("hide_offline", hideOffline)
        .put("mv_presets", more.optJSONArray("mvPresets") ?: JSONArray())
        .put("channel_looks", more.optJSONObject("channelLooks") ?: JSONObject())

    /** Takes another device's layout if it's newer. True when it did. */
    fun applyLayout(o: JSONObject): Boolean {
        val at = o.optLong("at")
        if (!syncLayout || at <= layoutAt) return false
        fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }
        list("order")?.let { groupOrder = it }
        list("hidden_groups")?.let { hiddenGroups = it.toSet() }
        list("locked_groups")?.let { lockedGroups = it.toSet() }
        list("hidden_channels")?.let { hiddenChannels = it.toSet() }
        list("hidden_languages")?.let { layoutLangs = it }
        o.optJSONObject("renames")?.let { r -> groupNames = r.keys().asSequence().associateWith { r.optString(it) } }
        o.optJSONObject("custom")?.let { layoutCustom = it }
        if (o.has("hide_offline")) hideOffline = o.optBoolean("hide_offline")
        // The TVs' multi-view sets: the PC has no multi-view, but passes them on unchanged.
        o.optJSONArray("mv_presets")?.let { more.put("mvPresets", it) }
        o.optJSONObject("channel_looks")?.let { more.put("channelLooks", it) }
        layoutAt = at
        return true
    }
    var offlineCheckedAt: Long get() = more.optLong("offlineAt"); set(v) { more.put("offlineAt", v) }
    /** When the offline list last changed (here or on another device in the house): the newest wins. */
    /** YouTube: when each profile last looked at each channel ("profile|channelId"), and when this started. */
    var youtubeSeen: Map<String, Long>
        get() = more.optJSONObject("ytSeen")?.let { o -> o.keys().asSequence().associateWith { o.optLong(it) } } ?: emptyMap()
        set(v) { more.put("ytSeen", JSONObject(v as Map<*, *>)) }
    var youtubeSeenBase: Long get() = more.optLong("ytSeenBase"); set(v) { more.put("ytSeenBase", v) }

    /**
     * Each profile's YouTube from the TV, by profile name: "h" what's been watched (and how far),
     * "l" Watch later, "rec" recommendations.
     */
    var youtubeShared: JSONObject get() = more.optJSONObject("ytShared") ?: JSONObject(); set(v) { more.put("ytShared", v) }

    /** Last time's YouTube lists (subscriptions, live, trending…), so the page fills at once. */
    /** YouTube: the next video starts by itself at the end. */
    var ytAutoplay: Boolean get() = more.optBoolean("ytAutoplay", true); set(v) { more.put("ytAutoplay", v) }

    /** What each profile's watched on YouTube on this PC, by profile name (the TVs and phones pick it up). */
    val youtubeHere: JSONObject get() = more.optJSONObject("ytHere") ?: JSONObject()

    /** [entry] (a video, when, how far and how many times) goes to the front of [profile]'s list, here and in what's shared. */
    fun noteYouTube(profile: String, id: String, entry: JSONObject) {
        fun front(old: org.json.JSONArray?, max: Int) = org.json.JSONArray().apply {
            put(entry)
            for (i in 0 until (old?.length() ?: 0)) old!!.optJSONObject(i)?.takeIf { it.optJSONObject("v")?.optString("id") != id && length() < max }?.let { put(it) }
        }
        val here = youtubeHere
        here.put(profile, front(here.optJSONArray(profile), 60))
        more.put("ytHere", here)
        val shared = youtubeShared
        val mine = shared.optJSONObject(profile) ?: JSONObject()
        mine.put("h", front(mine.optJSONArray("h"), 100))
        shared.put(profile, mine)
        youtubeShared = shared
    }

    fun ytCache(key: String): String? = more.optJSONObject("ytCache")?.optString(key)?.takeIf { it.isNotBlank() }
    fun setYtCache(key: String, value: String) {
        val o = more.optJSONObject("ytCache") ?: JSONObject()
        o.put(key, value)
        more.put("ytCache", o)
    }

    /** Subscriptions page: leave out what you've already watched. */
    var ytHideWatched: Boolean get() = more.optBoolean("ytHideWatched"); set(v) { more.put("ytHideWatched", v) }

    /** Lite mode: "auto", "on" or "off"; and whether it's been suggested. */
    var lite: String get() = more.optString("lite").ifBlank { "auto" }; set(v) { more.put("lite", v) }
    var liteAsked: Boolean get() = more.optBoolean("liteAsked"); set(v) { more.put("liteAsked", v) }

    /** The last few timings of [kind] (see PcSpeed). */
    fun speedOf(kind: String): List<Long> = more.optJSONObject("speed")?.optJSONArray(kind)?.let { a -> (0 until a.length()).map { a.optLong(it) } } ?: emptyList()
    fun setSpeedOf(kind: String, list: List<Long>) {
        val o = more.optJSONObject("speed") ?: JSONObject()
        o.put(kind, org.json.JSONArray(list))
        more.put("speed", o)
    }

    /** The house this PC belongs to (the TV's name for it). */
    var house: String get() = more.optString("house").ifBlank { "Home" }; set(v) { more.put("house", v) }
    var offlineChangedAt: Long get() = more.optLong("offlineChangedAt"); set(v) { more.put("offlineChangedAt", v) }

    /** Plex progress kept in Flicker for profiles that don't report to the Plex account, by profile name. */
    fun plexPrivate(profileName: String): Map<String, com.titanejstudios.tuner.data.PlexPrivate.Mark> =
        com.titanejstudios.tuner.data.PlexPrivate.parse(more.optJSONObject("plexPrivate")?.optJSONObject(profileName.lowercase().trim())?.toString())
    fun setPlexPrivate(profileName: String, marks: Map<String, com.titanejstudios.tuner.data.PlexPrivate.Mark>) {
        val all = more.optJSONObject("plexPrivate") ?: JSONObject()
        all.put(profileName.lowercase().trim(), com.titanejstudios.tuner.data.PlexPrivate.toJson(marks))
        more.put("plexPrivate", all)
    }
    val plexPrivateAll: JSONObject get() = more.optJSONObject("plexPrivate") ?: JSONObject()

    // Picture and sound.
    var nightMode: Boolean get() = more.optBoolean("nightMode"); set(v) { more.put("nightMode", v) }
    var clearSpeech: Boolean get() = more.optBoolean("clearSpeech"); set(v) { more.put("clearSpeech", v) }
    var subtitleScale: Int get() = more.optInt("subScale", 100); set(v) { more.put("subScale", v) }
    var lipSyncMs: Long get() = more.optLong("lipSync"); set(v) { more.put("lipSync", v) }
    // Subtitle looks (shared with the TVs) and timing.
    var subBox: Boolean get() = more.optBoolean("subBox"); set(v) { more.put("subBox", v) }
    var subLight: Boolean get() = more.optBoolean("subLight"); set(v) { more.put("subLight", v) }
    var subYellow: Boolean get() = more.optBoolean("subYellow"); set(v) { more.put("subYellow", v) }
    var subBold: Boolean get() = more.optBoolean("subBold"); set(v) { more.put("subBold", v) }
    var subRaised: Boolean get() = more.optBoolean("subRaised"); set(v) { more.put("subRaised", v) }
    var subTidy: Boolean get() = more.optBoolean("subTidy"); set(v) { more.put("subTidy", v) }
    /** Shows and films always watched with subtitles (tidied names, as on the TV). */
    var subShows: Set<String> get() = moreList("subShows").toSet(); set(v) { more.put("subShows", JSONArray(v.sorted())) }
    /** Subtitle timing by film or episode (ms, + = later). */
    fun subOffset(id: String): Long = more.optJSONObject("subOffsets")?.optLong(id, 0L) ?: 0L
    fun setSubOffset(id: String, ms: Long) {
        val o = more.optJSONObject("subOffsets") ?: JSONObject()
        if (ms == 0L) o.remove(id) else o.put(id, ms)
        while (o.length() > 300) o.remove(o.keys().next())
        more.put("subOffsets", o)
    }
    var openSubtitlesKey: String? get() = moreStr("osKey", "").ifBlank { null }; set(v) { more.put("osKey", v ?: "") }
    // Recordings.
    /** Series links: "channelId<TAB>title" – every showing records. */
    var seriesLinks: List<String> get() = moreList("seriesLinks"); set(v) { more.put("seriesLinks", JSONArray(v)) }
    /** Finished recordings older than this many days are deleted (0 = keep them). */
    var keepRecordingsDays: Int get() = more.optInt("keepDays"); set(v) { more.put("keepDays", v) }
    /** Where recordings go (a network drive is fine); blank = Videos\Flicker. */
    var recordFolder: String get() = moreStr("recFolder", ""); set(v) { more.put("recFolder", v) }

    /** When the PIN was set or removed (on this PC, or the device it came from): the newest wins. */
    var pinAt: Long get() = more.optLong("pinAt"); set(v) { more.put("pinAt", v) }
    var bookmarksJson: String get() = moreStr("bookmarks", "[]"); set(v) { more.put("bookmarks", v) }
    var collectionsJson: String get() = moreStr("collections", "{}"); set(v) { more.put("collections", v) }
    var collectionsAt: Long get() = more.optLong("collectionsAt"); set(v) { more.put("collectionsAt", v) }
    /** Trakt sign-in: "access TAB refresh TAB expiresAt TAB username". */
    var traktAuth: String? get() = moreStr("trakt", "").ifBlank { null }; set(v) { more.put("trakt", v ?: "") }

    /** Plex libraries kids may see ("machineId/key"), from the TV. */
    var plexKidsSections: Set<String> get() = moreSet("plexKids"); set(v) { more.put("plexKids", JSONArray(v.toList())) }
    /** When those were chosen, on whichever device that was. */
    var plexKidsAt: Long get() = more.optLong("plexKidsAt"); set(v) { more.put("plexKidsAt", v) }

    /** Artwork screensaver after this many idle minutes with nothing playing (0 = off). */
    var screensaverMin: Int get() = more.optInt("saver", 10); set(v) { more.put("saver", v) }

    // Home and recommendations.
    fun tasteOf(profile: String): String? = moreStr("taste_$profile", "").ifBlank { null }
    fun saveTaste(profile: String, json: String) { more.put("taste_$profile", json) }
    /** Home rows in your order; hidden ones start with "-". Empty = the standard order. */
    var homeRows: List<String> get() = moreList("homeRows"); set(v) { more.put("homeRows", JSONArray(v)) }
    var lastFilm: String get() = moreStr("lastFilm", ""); set(v) { more.put("lastFilm", v) }

    /** Each profile's sound language, subtitle language and audio description: "en|en|1". */
    fun languagesOf(profile: String): Triple<String?, String?, Boolean> {
        val p = moreStr("lang_$profile", "").split('|')
        return Triple(p.getOrNull(0)?.ifBlank { null }, p.getOrNull(1)?.ifBlank { null }, p.getOrNull(2) == "1")
    }
    fun saveLanguages(profile: String, audio: String?, subs: String?, describe: Boolean) {
        more.put("lang_$profile", "${audio ?: ""}|${subs ?: ""}|${if (describe) 1 else 0}")
    }

    init {
        load()
    }

    private fun sourceFromJson(s: JSONObject): Source? = when (s.optString("type")) {
        "m3u" -> Source.M3u(s.getString("id"), s.optString("name"), s.optString("url"), s.optString("epg").ifBlank { null })
        "xtream" -> Source.Xtream(
            s.getString("id"), s.optString("name"), s.optString("server"), s.optString("user"), s.optString("pass"),
            s.optBoolean("hls"), s.optString("epg").ifBlank { null },
        )
        else -> null
    }

    fun sourcesFromJson(arr: JSONArray): List<Source> = (0 until arr.length()).mapNotNull { i ->
        runCatching { sourceFromJson(arr.getJSONObject(i)) }.getOrNull()
    }

    fun load() {
        if (!file.exists()) {
            save()
            return
        }
        runCatching {
            val o = JSONObject(file.readText())
            deviceId = o.optString("device").ifBlank { deviceId }
            sources = sourcesFromJson(o.optJSONArray("sources") ?: JSONArray())
            englishOnly = o.optBoolean("englishOnly")
            backupGuide = o.optString("backupGuide", "{}")
            backupGuideRemembered = o.optString("backupGuideRemembered", "{}")
            mergeVersions = o.optBoolean("merge", true)
            volume = o.optInt("volume", 80)
            googleRefresh = o.optString("gRefresh").ifBlank { null }
            googleEmail = o.optString("gEmail").ifBlank { null }
            driveFileId = o.optString("gFile").ifBlank { null }
            useTvPlaylists = o.optBoolean("tvPlaylists", true)
            profiles = o.optJSONArray("profiles")?.let { profilesFromJson(it) } ?: emptyList()
            activeProfile = o.optString("profile").ifBlank { null }
            favourites = o.optJSONObject("favs")?.let { f ->
                f.keys().asSequence().associateWith { k -> f.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty() }
            } ?: run {
                // Version 1 kept one list.
                val old = o.optJSONArray("favourites")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                if (old.isEmpty()) emptyMap() else mapOf("default" to old)
            }
            favouritesAt = o.optLong("favsAt")
            watchlistJson = o.optString("watchlist", "[]")
            watchlistAt = o.optLong("watchlistAt")
            followedJson = o.optString("followed", "[]")
            followedAt = o.optLong("followedAt")
            fun places(a: JSONArray?): Map<String, Resume> = a?.let { l -> (0 until l.length()).mapNotNull { Resume.fromJson(l.getJSONObject(it)) }.associateBy { it.id } } ?: emptyMap()
            fun times(d: JSONObject?): Map<String, Long> = d?.let { x -> x.keys().asSequence().associateWith { x.optLong(it) } } ?: emptyMap()
            // (The names from before each profile had its own, which are now the ones waiting to be shared out.)
            resumeOld = places(o.optJSONArray("resume"))
            doneOld = times(o.optJSONObject("done"))
            resumeBy = o.optJSONObject("resumeBy")?.let { r -> r.keys().asSequence().associateWith { places(r.optJSONArray(it)) } } ?: emptyMap()
            doneBy = o.optJSONObject("doneBy")?.let { r -> r.keys().asSequence().associateWith { times(r.optJSONObject(it)) } } ?: emptyMap()
            fun ids(a: JSONArray?): List<String> = a?.let { l -> (0 until l.length()).map { l.getString(it) } }.orEmpty()
            recentsBy = o.optJSONObject("recentsBy")?.let { r -> r.keys().asSequence().associateWith { ids(r.optJSONArray(it)) } }
                // (The last channel came first in the old list too.)
                ?: ids(o.optJSONArray("recents")).let { if (it.isEmpty()) emptyMap() else mapOf(originalKey to it) }
            tidyPlaces()
            youtubeTokens = o.optJSONObject("ytTokens")?.let { d -> d.keys().asSequence().associateWith { d.optString(it) } } ?: emptyMap()
            lastSync = o.optLong("lastSync")
            plexClientId = o.optString("plexClient").ifBlank { plexClientId }
            plexToken = o.optString("plexToken").ifBlank { null }
            linkKey = o.optString("linkKey").ifBlank { null }
            pin = o.optString("pin").ifBlank { null }
            usage = o.optJSONObject("usage")?.let { d -> d.keys().asSequence().associateWith { d.optString(it) } } ?: emptyMap()
            teams = o.optJSONArray("teams")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            espnTeams = o.optString("espnTeams", "{}")
            downloads = o.optJSONArray("downloads")?.let { a -> (0 until a.length()).map { PcDownload.fromJson(a.getJSONObject(it)) } } ?: emptyList()
            o.optJSONObject("window")?.let { w ->
                windowX = w.optInt("x", -1)
                windowY = w.optInt("y", -1)
                windowW = w.optInt("w", 1400)
                windowH = w.optInt("h", 860)
                windowMaximised = w.optBoolean("max")
            }
            keepRunning = o.optBoolean("keepRunning", true)
            startWithWindows = o.optBoolean("startWithWindows")
            showNumbers = o.optBoolean("numbers", true)
            deinterlace = o.optBoolean("deinterlace", true)
            normalise = o.optBoolean("normalise")
            theme = o.optString("theme", "Evening")
            textScale = o.optDouble("textScale", 1.0).toFloat()
            notifications = o.optBoolean("notify", true)
            intros = o.optJSONObject("intros")?.let { d -> d.keys().asSequence().associateWith { d.optLong(it) } } ?: emptyMap()
            profilesRaw = o.optString("profilesRaw", "[]")
            profilesAt = o.optLong("profilesAt")
            profileAts = com.titanejstudios.tuner.data.SyncMerge.times(o.optJSONObject("profileAts"))
            profilesGone = com.titanejstudios.tuner.data.SyncMerge.times(o.optJSONObject("profilesGone"))
            watchlistGone = com.titanejstudios.tuner.data.SyncMerge.times(o.optJSONObject("watchlistGone"))
            more = o.optJSONObject("more") ?: JSONObject()
            recordings = o.optJSONArray("recordings")?.let { a -> (0 until a.length()).map { PcRecording.fromJson(a.getJSONObject(it)) } } ?: emptyList()
            lastUpdateCheck = o.optLong("updateCheck")
            reminders = o.optJSONArray("reminders")?.let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { r -> Reminder(r.optString("c"), r.optString("cn"), r.optString("t"), r.optLong("s")) }
            } ?: emptyList()
        }
    }

    fun profilesFromJson(arr: JSONArray): List<PcProfile> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("id").ifBlank { return@mapNotNull null }
        val groups = o.optJSONArray("groups")
        PcProfile(
            id, o.optString("name"), o.optBoolean("kids"), groups?.let { g -> (0 until g.length()).map { g.getString(it) }.toSet() } ?: emptySet(),
            o.optInt("limit"), o.optInt("bedtime", -1), o.optInt("colour", -1), o.optString("icon"),
            o.optInt("plex_rep", -1),
            o.optJSONArray("silo_libs")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet(),
        )
    }

    fun sourcesToJson(): JSONArray = JSONArray().apply {
        sources.forEach { s ->
            put(
                when (s) {
                    is Source.M3u -> JSONObject().put("type", "m3u").put("id", s.id).put("name", s.name).put("url", s.playlistUrl).put("epg", s.epgUrl ?: "")
                    is Source.Xtream -> JSONObject().put("type", "xtream").put("id", s.id).put("name", s.name).put("server", s.server)
                        .put("user", s.username).put("pass", s.password).put("hls", s.useHls).put("epg", s.epgUrl ?: "")
                }
            )
        }
    }

    /** The profile whose favourites and lists are shown. */
    val profileKey: String get() = activeProfile ?: profiles.firstOrNull { !it.kids }?.id ?: "default"

    @Synchronized
    fun save() {
        val favs = JSONObject()
        for ((k, v) in favourites) favs.put(k, JSONArray(v))
        val o = JSONObject().put("device", deviceId).put("sources", sourcesToJson()).put("englishOnly", englishOnly).put("merge", mergeVersions)
            .put("backupGuide", backupGuide).put("backupGuideRemembered", backupGuideRemembered)
            .put("recentsBy", JSONObject().apply { recentsBy.forEach { (k, v) -> put(k, JSONArray(v)) } }).put("volume", volume)
            .put("gRefresh", googleRefresh ?: "").put("gEmail", googleEmail ?: "").put("gFile", driveFileId ?: "")
            .put("tvPlaylists", useTvPlaylists)
            .put("profiles", JSONArray().apply {
                profiles.forEach { p ->
                    put(JSONObject().put("id", p.id).put("name", p.name).put("kids", p.kids).put("groups", JSONArray(p.groups.toList())).put("limit", p.limitMinutes).put("bedtime", p.bedtime).put("colour", p.colour).put("icon", p.icon))
                }
            })
            .put("profile", activeProfile ?: "")
            .put("favs", favs).put("favsAt", favouritesAt)
            .put("watchlist", watchlistJson).put("watchlistAt", watchlistAt)
            .put("followed", followedJson).put("followedAt", followedAt)
            .put("resume", JSONArray().apply { resumeOld.values.forEach { put(it.toJson()) } })
            .put("done", JSONObject(doneOld))
            .put("resumeBy", JSONObject().apply { resumeBy.forEach { (k, v) -> put(k, JSONArray().apply { v.values.forEach { put(it.toJson()) } }) } })
            .put("doneBy", JSONObject().apply { doneBy.forEach { (k, v) -> put(k, JSONObject(v)) } })
            .put("ytTokens", JSONObject(youtubeTokens))
            .put("lastSync", lastSync)
            .put("plexClient", plexClientId).put("plexToken", plexToken ?: "")
            .put("linkKey", linkKey ?: "")
            .put("pin", pin ?: "")
            .put("usage", JSONObject(usage))
            .put("teams", JSONArray(teams)).put("espnTeams", espnTeams)
            .put("downloads", JSONArray().apply { downloads.forEach { put(it.toJson()) } })
            .put("window", JSONObject().put("x", windowX).put("y", windowY).put("w", windowW).put("h", windowH).put("max", windowMaximised))
            .put("keepRunning", keepRunning).put("startWithWindows", startWithWindows).put("numbers", showNumbers).put("deinterlace", deinterlace)
            .put("normalise", normalise).put("theme", theme).put("textScale", textScale.toDouble()).put("notify", notifications)
            .put("intros", JSONObject(intros)).put("profilesRaw", profilesRaw).put("profilesAt", profilesAt)
            .put("profileAts", JSONObject(profileAts)).put("profilesGone", JSONObject(profilesGone)).put("watchlistGone", JSONObject(watchlistGone)).put("more", more)
            .put("recordings", JSONArray().apply { recordings.forEach { put(it.toJson()) } })
            .put("updateCheck", lastUpdateCheck)
            .put("reminders", JSONArray().apply { reminders.forEach { put(JSONObject().put("c", it.channelId).put("cn", it.channelName).put("t", it.title).put("s", it.start)) } })
        val tmp = File(dir, "settings.json.tmp")
        tmp.writeText(o.toString(2))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
