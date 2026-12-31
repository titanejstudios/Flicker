package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.BuildConfig
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.GoogleDrive
import com.titanejstudios.tuner.integrations.LinkSync
import com.titanejstudios.tuner.integrations.TvSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Sync between houses: every device signed in to the same Google account shares one small file
 * in a "Flicker" folder in that account's own Google Drive (Flicker can only see files it made). Each device writes
 * its lists there and takes what's newer from the others – where you got to in films and
 * episodes, My list, followed series, your teams, learned intros, and (if you like) favourites.
 */
class CloudSyncFeature(
    private val store: Store,
    private val scope: CoroutineScope,
    private val deviceId: () -> String,
    private val deviceName: () -> String,
    private val isPhone: () -> Boolean,
    private val isForeground: () -> Boolean,
    private val onSynced: (Set<String>) -> Unit,
    /** Backup guide (remove with the module): its settings, to share with your other devices. */
    private val backupGuideExport: () -> JSONObject? = { null },
    private val backupGuideImport: (JSONObject) -> Boolean = { false },
    /** Something's playing (not paused): syncing waits, so it never competes with the picture. */
    private val isBusy: () -> Boolean = { false },
    /** Extra minutes another device in this house left for its TVs: (its name, its list). */
    private val onGifts: (String, org.json.JSONArray) -> Unit = { _, _ -> },
) {
    /** Another device in the sync file. */
    class Device(val id: String, val name: String, val house: String, val phone: Boolean, val seenAt: Long, val profiles: List<String> = emptyList(), val pc: Boolean = false)

    /** From the other devices' latest lists: profiles and favourites (for "Copy profiles from this device") and kids' weeks. */
    private val snapshots = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    /** Other devices' names and when they last uploaded, by id. */
    private val uploaded = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** A kids' profile's week as each other device last uploaded it: (device id, name, uploaded at, its entry). */
    fun kidsWeeks(profileId: String): List<KidsWeek> = snapshots.mapNotNull { (id, snap) ->
        val o = snap.optJSONObject("kidsweek")?.optJSONObject(profileId) ?: return@mapNotNull null
        val (name, at) = uploaded[id] ?: ("Another device" to 0L)
        KidsWeek(id, name, at, o)
    }

    class KidsWeek(val deviceId: String, val name: String, val at: Long, val entry: JSONObject)

    /** The TVs in this house that sync with this Google account (seen in the last two weeks). */
    fun tvsHere(): List<Device> = devices.filter { !it.phone && !it.pc && it.house.equals(house, true) && System.currentTimeMillis() - it.seenAt < 14 * 86_400_000L }

    /** Syncs now, waiting for one that's already going first. True if this device's lists got there. */
    suspend fun sendNow(): Boolean {
        if (!signedIn || !available) return false
        kotlinx.coroutines.withTimeoutOrNull(60_000L) { while (syncing) delay(200) }
        val before = lastSync
        syncOnce()
        return lastSync > before
    }

    /** Sync now and wait for it (Watch time wants the TVs' newest copies). */
    suspend fun refreshNow() {
        if (signedIn && available) syncOnce()
    }

    /** Makes this device's profiles a copy of [d]'s (and tells the rest to follow). */
    fun copyProfilesFrom(d: Device) {
        val snap = snapshots[d.id]
        if (snap == null || !LinkSync.copyProfiles(store, snap)) {
            status = "${d.name} hasn't shared its profiles yet – update Flicker there and press Sync now on it"
            return
        }
        status = "✓ Profiles copied from ${d.name}"
        onSynced(setOf(LinkSync.PROFILES, TvSync.FAVOURITES))
        syncSoon(1_000L)
    }

    private val drive = GoogleDrive(BuildConfig.GOOGLE_CLIENT_ID, BuildConfig.GOOGLE_CLIENT_SECRET)

    /** This copy of Flicker was built with Google sign-in set up. */
    val available: Boolean get() = drive.configured

    var signedIn by mutableStateOf(store.gdriveRefresh != null); private set
    var email by mutableStateOf(store.gdriveEmail); private set
    /** While signing in: the code to type on google.com/device. */
    var code by mutableStateOf<GoogleDrive.DeviceCode?>(null); private set
    var status by mutableStateOf<String?>(null); private set
    var devices by mutableStateOf<List<Device>>(emptyList()); private set
    var lastSync by mutableStateOf(store.cloudSyncedAt); private set
    var syncing by mutableStateOf(false); private set

    /**
     * A device with no playlists found some in your Google account: offered ("Playlist found –
     * import it?") rather than taken without asking. The playlists, and when they were last changed.
     */
    var foundPlaylists by mutableStateOf<Pair<List<com.titanejstudios.tuner.data.Source>, Long>?>(null); private set

    /** "Import": the found playlists become this device's, and their channels load. */
    fun importFound() {
        val (list, at) = foundPlaylists ?: return
        foundPlaylists = null
        store.setSourcesFromSync(list, at)
        AppLog.info("Playlists imported from your Google account: " + list.joinToString { it.name })
        onSynced(setOf(Store.PLAYLISTS))
    }

    /** A VPN set-up on another device in this house: (that device's name, the set-up, when it changed). */
    class VpnOffer(val from: String, val json: String, val at: Long) {
        /** While it's still encrypted (as read from the file), [json] holds the encrypted text. */
        fun data(): String = json
    }
    var vpnFound by mutableStateOf<VpnOffer?>(null); private set

    /** "No thanks": not asked again until it changes on the other device. */
    fun declineVpn() {
        val o = vpnFound ?: return
        vpnFound = null
        lookingForVpn = false
        store.vpnDeclinedAt = o.at
    }

    fun clearVpnFound() {
        vpnFound = null
        lookingForVpn = false
    }

    /** "Get the VPN from another device": looks now, whatever was decided before. */
    var lookingForVpn by mutableStateOf(false); private set
    private var vpnAsked = false

    fun findVpn() {
        vpnAsked = true
        lookingForVpn = true
        syncNow()
    }

    /** "Not now": not asked again until they change on another device. */
    fun declineFound() {
        val (_, at) = foundPlaylists ?: return
        foundPlaylists = null
        store.setSyncStamp(Store.PLAYLISTS, at)
    }
    var house by mutableStateOf(store.cloudHouse); private set
    var shareFavourites by mutableStateOf(store.cloudShareFavourites); private set

    private var access: GoogleDrive.Tokens? = null
    private var signInJob: Job? = null
    private var syncJob: Job? = null
    private var loopJob: Job? = null

    // ---------------- Signing in ----------------

    fun signIn() {
        if (!available) {
            status = "This copy of Flicker hasn't been set up for Google sign-in yet"
            return
        }
        signInJob?.cancel()
        status = "Getting a code…"
        signInJob = scope.launch {
            val d = withContext(Dispatchers.IO) { runCatching { drive.startSignIn() } }.getOrElse {
                status = "Couldn't reach Google – ${com.titanejstudios.tuner.data.NetError.brief(it)}"
                return@launch
            }
            code = d
            status = null
            var interval = d.intervalSec.coerceAtLeast(3) * 1000L
            while (System.currentTimeMillis() < d.expiresAt) {
                delay(interval)
                when (val r = withContext(Dispatchers.IO) { runCatching { drive.poll(d) }.getOrElse { GoogleDrive.Poll.Waiting } }) {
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
                        store.gdriveRefresh = r.tokens.refresh
                        store.gdriveEmail = r.tokens.email
                        email = r.tokens.email
                        signedIn = r.tokens.refresh != null
                        status = "✓ Signed in" + (r.tokens.email?.let { " as $it" } ?: "")
                        AppLog.info("Signed in to Google Drive sync")
                        syncNow()
                        start()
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
        val r = store.gdriveRefresh
        loopJob?.cancel()
        syncJob?.cancel()
        store.gdriveRefresh = null
        store.gdriveEmail = null
        store.gdriveFileId = null
        access = null
        signedIn = false
        email = null
        devices = emptyList()
        status = "Signed out – this device no longer syncs"
        if (r != null) scope.launch(Dispatchers.IO) { drive.revoke(r) }
    }

    fun changeHouse(name: String) {
        val n = name.trim().take(30).ifBlank { "Home" }
        house = n
        store.cloudHouse = n
        syncSoon(1_000L)
    }

    fun toggleShareFavourites() {
        shareFavourites = !shareFavourites
        store.cloudShareFavourites = shareFavourites
        syncSoon(1_000L)
    }

    // ---------------- Syncing ----------------

    /** Every 3 minutes while Flicker is open (and once now). */
    fun start() {
        if (!signedIn || !available) return
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            delay(3_000)
            while (true) {
                waitForQuiet()
                if (isForeground()) syncOnce()
                delay(3 * 60_000L)
            }
        }
    }

    /** Waits while something's playing (three hours at most, so a TV left on still syncs now and then). */
    private suspend fun waitForQuiet() {
        val until = android.os.SystemClock.elapsedRealtime() + 3 * 3600_000L
        while (isBusy() && android.os.SystemClock.elapsedRealtime() < until) delay(5_000)
    }

    /** Something changed here (stopped a film, changed My list…): sync in a moment. */
    fun syncSoon(delayMs: Long = 8_000L) {
        if (!signedIn || !available) return
        // Never stop a sync half way (that showed "Couldn't sync: … was cancelled"): go again after it.
        if (syncing) {
            syncAgain = true
            return
        }
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(delayMs)
            waitForQuiet()
            syncOnce()
        }
    }

    fun syncNow() = syncSoon(0L)

    private var syncAgain = false
    /** The sync file's size is written to the problem log once each time Flicker starts. */
    private var sizeNoted = false

    private suspend fun syncOnce() {
        if (syncing) {
            syncAgain = true
            return
        }
        syncing = true
        try {
            val (changed, others) = withContext(Dispatchers.IO) {
                try {
                    roundTrip()
                } catch (e: OutOfMemoryError) {
                    // Not worth closing Flicker for: it's tried again in a few minutes.
                    snapshots.clear()
                    throw java.io.IOException("not enough memory just now")
                }
            }
            devices = others
            lastSync = System.currentTimeMillis()
            store.cloudSyncedAt = lastSync
            if (status?.startsWith("✓") != true) status = null
            if (changed.isNotEmpty()) {
                AppLog.info("Synced from other houses: " + changed.joinToString())
                onSynced(changed)
            }
        } catch (e: GoogleDrive.SignedOut) {
            signOut()
            status = "Google signed this device out – sign in again"
        } catch (e: GoogleDrive.NoDrivePermission) {
            // Signed in without the Drive box ticked: start again so it can be ticked.
            signOut()
            status = GoogleDrive.NO_DRIVE
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Signed out or closed while syncing – not a problem worth showing.
            throw e
        } catch (e: Exception) {
            status = "Couldn't sync: ${e.message ?: e.javaClass.simpleName}"
            AppLog.warn("Google Drive sync failed", e)
        } finally {
            syncing = false
            if (syncAgain) {
                syncAgain = false
                syncSoon(3_000L)
            }
        }
    }

    /** Read the file, take what's newer from the other devices, write ours back. Blocking. */
    private fun roundTrip(): Pair<Set<String>, List<Device>> {
        val token = accessToken()
        var found: Pair<String, String>? = try {
            drive.read(token)
        } catch (e: GoogleDrive.Unauthorised) {
            access = null
            drive.read(accessToken())
        }
        val fileId: String? = found?.first
        val size = found?.second?.length ?: 0
        val root = runCatching { JSONObject(found?.second ?: "{}") }.getOrDefault(JSONObject())
        found = null // the text can be several MB: not kept while the rest is worked through
        val all = root.optJSONObject("devices") ?: JSONObject()
        val me = deviceId()
        val now = System.currentTimeMillis()
        val changed = HashSet<String>()
        val seen = ArrayList<Device>()
        // The newest playlists and guide settings from your other devices (see after the loop).
        var bestSources: org.json.JSONArray? = null
        var bestSourcesAt = 0L
        var bestVpn: VpnOffer? = null
        var bestGuide: JSONObject? = null
        for (id in all.keys().asSequence().toList()) {
            val d = all.optJSONObject(id) ?: continue
            val at = d.optLong("at")
            // Devices not heard from in 60 days are dropped from the file.
            if (now - at > 60L * 86_400_000L) {
                all.remove(id)
                continue
            }
            if (id == me) continue
            d.optJSONArray("sources")?.let { arr ->
                // Older versions sent no date: they only fill a device with no playlists yet.
                val sAt = d.optLong("sources_at", 1L)
                if (arr.length() > 0 && sAt > bestSourcesAt) {
                    bestSources = arr
                    bestSourcesAt = sAt
                }
            }
            d.optJSONObject("guide")?.let { g -> if (g.optLong("at") > (bestGuide?.optLong("at") ?: 0L)) bestGuide = g }
            // Backup guide (remove with the module): the newest settings win.
            d.optJSONObject("guide")?.optJSONObject("backup")?.let { b -> if (backupGuideImport(b)) changed += Store.GUIDE_SETTINGS }
            val theirHouse = d.optString("house", "Home")
            // The VPN: only from devices in this house (encrypted with your Google account).
            d.optJSONObject("vpn")?.let { v ->
                val vAt = v.optLong("at")
                if (theirHouse.equals(house, true) && vAt > (bestVpn?.at ?: 0L)) {
                    v.optString("data").takeIf { it.isNotBlank() }?.let { bestVpn = VpnOffer(d.optString("name"), it, vAt) }
                }
            }
            val snap0 = d.optJSONObject("snapshot")
            val names = snap0?.optJSONObject("sections")?.optJSONObject(LinkSync.PROFILES)?.optJSONArray("list")
                ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty()
            seen += Device(id, d.optString("name"), theirHouse, d.optBoolean("phone"), at, names, d.optBoolean("pc"))
            if (theirHouse.equals(house, true)) d.optJSONArray("gifts")?.takeIf { it.length() > 0 }?.let { g -> scope.launch { onGifts(d.optString("name"), g) } }
            val snap = snap0 ?: continue
            snapshots[id] = LinkSync.partsToKeep(snap)
            uploaded[id] = d.optString("name") to at
            // Each house keeps its own favourites unless you've chosen to share them.
            if (!theirHouse.equals(house, true) && !shareFavourites) snap.optJSONObject("sections")?.remove(TvSync.FAVOURITES)
            // Offline channels only within the same house (another house may have a different provider).
            if (!theirHouse.equals(house, true)) {
                snap.optJSONObject("sections")?.remove(LinkSync.OFFLINE)
                // A different house may have a different playlist: keep this one's channel layout.
                snap.optJSONObject("sections")?.remove(LinkSync.LAYOUT)
                // Reminders, guide time fixes and channel versions use this house's channels.
                snap.optJSONObject("sections")?.optJSONObject(LinkSync.PREFS)?.let { p -> Store.HOUSE_PREFS.forEach { p.remove(it) } }
                // Hidden Films & Series categories still come across, but not that house's provider ones.
                snap.optJSONObject("sections")?.optJSONObject(LinkSync.VOD_CATS)?.put("other_house", true)
            }
            changed += LinkSync.apply(store, snap)
            // Taken in: a device on an older version still sends all of its ratings, so the file is
            // cut down here for everyone.
            snap.optJSONObject("sections")?.optJSONObject(LinkSync.RATINGS)?.let { r ->
                val data = r.optString("data", "{}")
                val cut = LinkSync.newestRatings(data)
                if (cut !== data) r.put("data", cut)
            }
            // The Home Assistant watchlist set up (or turned off) on another device more recently than here.
            d.optJSONObject("ha")?.let { h ->
                val hAt = h.optLong("at")
                if (hAt > store.haAt) {
                    val plain = h.optString("data").takeIf { it.isNotBlank() }?.let { com.titanejstudios.tuner.data.SyncCrypto.decrypt(it, store.gdriveEmail) }
                    val o = plain?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (h.optString("data").isBlank() || o != null) {
                        store.haUrl = o?.optString("url")?.ifBlank { null }
                        store.haToken = o?.optString("token")?.ifBlank { null }
                        store.haList = o?.optString("list")?.ifBlank { null }
                        store.haAt = hAt
                        changed += "ha"
                    }
                }
            }
            // A PIN set or removed on another device (a PC) more recently than here.
            val theirPinAt = d.optLong("pin_at")
            if (theirPinAt > store.pinAt) {
                store.pin = d.optString("pin").takeIf { it.isNotBlank() && it != "null" }
                store.pinAt = theirPinAt
                changed += "pin"
            }
        }
        // The VPN from another device in the house: offered (never switched on by itself) when it's
        // newer than this device's and different, and hasn't been turned down.
        // A device with no VPN of its own is always offered one; asking from Settings › VPN also
        // offers it whatever was decided before.
        val asked = vpnAsked
        vpnAsked = false
        val b = bestVpn
        if (b == null) {
            if (asked) AppLog.info("VPN: no other device in the house \"$house\" has shared one yet (it needs this update, and to have synced)")
        } else if (vpnFound == null) {
            val mineNone = store.vpnJson() == null
            val newer = b.at > store.vpnChangedAt && b.at > store.vpnDeclinedAt
            if (asked || mineNone && b.at > store.vpnDeclinedAt || newer) {
                val plain = com.titanejstudios.tuner.data.SyncCrypto.decrypt(b.data(), store.gdriveEmail)
                    ?: com.titanejstudios.tuner.data.SyncCrypto.decrypt(b.data(), "")
                when {
                    plain == null -> AppLog.warn("VPN from ${b.from}: couldn't unlock it (a different Google account?)")
                    plain == store.vpnJson() -> if (asked) AppLog.info("VPN from ${b.from}: the same as this device's already")
                    else -> {
                        vpnFound = VpnOffer(b.from, plain, b.at)
                        AppLog.info("Found the VPN set-up from ${b.from} – asking whether to use it")
                    }
                }
            } else if (asked) AppLog.info("VPN from ${b.from}: this device's is newer")
        }
        if (asked && vpnFound == null) scope.launch { lookingForVpn = false }
        // Playlists: a device with none is offered them ("Playlist found – import it?"); otherwise a
        // newer change from another device is added in (playlists are never removed this way).
        bestSources?.let { arr ->
            val theirs = store.sourcesFromCloud(arr, store.gdriveEmail)
            val mine = store.sources
            val mineAt = store.syncStamp(Store.PLAYLISTS)
            if (theirs.isNotEmpty() && mine.isEmpty()) {
                // Asked once per change: "Not now" isn't asked again until they change somewhere else.
                if (bestSourcesAt > mineAt && foundPlaylists == null) {
                    foundPlaylists = theirs to bestSourcesAt
                    AppLog.info("Found ${theirs.size} playlist(s) in your Google account – asking whether to import")
                }
            } else if (theirs.isNotEmpty() && bestSourcesAt > mineAt) {
                val merged = mine.map { m -> theirs.firstOrNull { it.id == m.id } ?: m } + theirs.filter { t -> mine.none { it.id == t.id } }
                if (merged != mine) {
                    store.setSourcesFromSync(merged, maxOf(bestSourcesAt, mineAt))
                    changed += Store.PLAYLISTS
                    AppLog.info("Playlists from your Google account: " + merged.joinToString { it.name })
                } else store.setSyncStamp(Store.PLAYLISTS, maxOf(bestSourcesAt, mineAt))
            }
        }
        // TV guide settings (matches you fixed by hand, extra guides): the newest change wins.
        bestGuide?.let { g ->
            val at = g.optLong("at")
            if (at > store.syncStamp(Store.GUIDE_SETTINGS)) {
                g.optJSONObject("epg_overrides")?.let { o -> store.setEpgOverridesFromSync(o.keys().asSequence().associateWith { o.optString(it) }, at) }
                store.setSyncStamp(Store.GUIDE_SETTINGS, at)
                changed += Store.GUIDE_SETTINGS
            }
        }
        val email = store.gdriveEmail ?: ""
        all.put(
            me,
            JSONObject().put("name", deviceName()).put("house", house).put("phone", isPhone()).put("at", now)
                // Film details stay off the cloud copy (they're big): linked devices share them over the Wi-Fi.
                .put("snapshot", LinkSync.snapshot(store).also {
                    it.optJSONObject("sections")?.remove(LinkSync.FACTS)
                    LinkSync.slimForCloud(it)
                })
                // Your playlists (passwords encrypted with your Google account), so a new device or
                // Flicker on a PC signs in once and has the same channels (same ids).
                .put("sources", runCatching { store.cloudSourcesJson(email) }.getOrDefault(org.json.JSONArray()))
                .put("sources_at", store.syncStamp(Store.PLAYLISTS))
                // The VPN set-up (with its key), encrypted with your Google account, for devices in this house.
                .apply {
                    val vpn = store.vpnJson()
                    if (vpn != null) {
                        // Set up before this was shared: dated now, so other devices can be offered it.
                        if (store.vpnChangedAt == 0L) store.vpnChangedAt = now
                        put("vpn", JSONObject().put("at", store.vpnChangedAt).put("data", com.titanejstudios.tuner.data.SyncCrypto.encrypt(vpn, email)))
                    }
                }
                .put(
                    "guide",
                    JSONObject().put("at", store.syncStamp(Store.GUIDE_SETTINGS))
                        .put("epg_overrides", JSONObject(store.epgOverrides as Map<*, *>))
                        .put("backup", runCatching { backupGuideExport() }.getOrNull() ?: JSONObject()),
                )
                // The linked-devices key, so Flicker on a PC joins the house (phone remote, Watch on…).
                .put("link_key", store.linkKey ?: "")
                // Extra minutes for the kids that a TV here couldn't be told about over the Wi-Fi.
                .put("gifts", runCatching { org.json.JSONArray(store.giftsWaiting ?: "[]") }.getOrDefault(org.json.JSONArray()))
                // The parental PIN, so kids' limits work the same on a PC.
                .put("pin", store.pin ?: "").put("pin_at", store.pinAt)
                // The Home Assistant watchlist set-up (token encrypted with your Google account), so it's set up once.
                .apply {
                    if (store.haAt > 0L) {
                        val url = store.haUrl
                        val token = store.haToken
                        val data = if (url != null && token != null) com.titanejstudios.tuner.data.SyncCrypto.encrypt(
                            JSONObject().put("url", url).put("token", token).put("list", store.haList ?: "").toString(), email,
                        ) else ""
                        put("ha", JSONObject().put("at", store.haAt).put("data", data))
                    }
                },
        )
        root.put("app", "Flicker").put("v", 1).put("devices", all)
        val out = root.toString()
        if (!sizeNoted) {
            sizeNoted = true
            AppLog.info(String.format(java.util.Locale.UK, "Google sync file: %.1f MB read, %.1f MB written, %d devices", size / 1_000_000.0, out.length / 1_000_000.0, all.length()))
        }
        val id = drive.write(accessToken(), fileId ?: store.gdriveFileId, out)
        store.gdriveFileId = id
        return changed to seen.sortedWith(compareBy<Device>({ !it.house.equals(house, true) }, { it.house.lowercase() }, { it.name.lowercase() }))
    }

    private fun accessToken(): String {
        access?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.access }
        val refresh = store.gdriveRefresh ?: throw GoogleDrive.SignedOut()
        val t = drive.refresh(refresh)
        access = t
        return t.access
    }

    /** Settings restored from a backup: nothing to do (sign-in is per device), but keep going. */
    fun reload() {
        signedIn = store.gdriveRefresh != null
        email = store.gdriveEmail
        house = store.cloudHouse
        shareFavourites = store.cloudShareFavourites
    }
}
