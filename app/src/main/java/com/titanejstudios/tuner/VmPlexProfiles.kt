package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.integrations.Plex
import org.json.JSONObject

// ---------------- One Plex account, many profiles ----------------

/**
 * Whether [p]'s Plex watching goes to the Plex account. A profile with its own Plex Home user
 * always does; otherwise the profile set to, or else the first grown-up profile. Everyone else
 * keeps their place in Flicker, so the account only has its owner's history.
 */
fun TunerViewModel.reportsToPlex(p: Profile = activeProfile): Boolean {
    if (store.plexUserOf(p.id) != null) return true
    return when (p.plexReports) {
        1 -> true
        0 -> false
        else -> profiles.none { it.plexReports == 1 } && p.id == profiles.firstOrNull { !it.kids }?.id
    }
}

/** "Your Plex account" (1), "Just in Flicker" (0) or automatic (-1) for a profile. */
fun TunerViewModel.setPlexReports(profileId: String, value: Int) {
    profiles = profiles.map { if (it.id == profileId) it.copy(plexReports = value) else it }
    store.profiles = profiles
    profiles.firstOrNull { it.id == activeProfile.id }?.let { activeProfile = it }
    profilesChanged()
}

/** [e] as this profile has it: its own place and watched tick when it keeps them in Flicker. */
fun TunerViewModel.mine(e: Plex.Entry): Plex.Entry {
    if (reportsToPlex()) return e
    if (e.isShow) return e.withProgress(0L, false, viewedLeaves = 0)
    val m = plexPrivate[e.ratingKey]
    return e.withProgress(m?.takeIf { !it.watched }?.positionMs ?: 0L, m?.watched == true)
}

internal fun TunerViewModel.savePlexPrivate(item: Plex.Item, positionMs: Long, durationMs: Long, tellOthers: Boolean) {
    val m = com.titanejstudios.tuner.data.PlexPrivate.mark(
        item.ratingKey, positionMs, durationMs, item.title, item.subtitle, item.image, item.server.machineId,
    ) ?: return
    plexPrivate = plexPrivate + (item.ratingKey to m)
    store.setPlexPrivate(activeProfile.id, com.titanejstudios.tuner.data.PlexPrivate.toJson(plexPrivate).toString())
    if (tellOthers) {
        link.tellOthers()
        cloud.syncSoon()
    }
}

internal fun TunerViewModel.setPlexPrivateWatched(e: Plex.Entry, watched: Boolean) {
    val m = com.titanejstudios.tuner.data.PlexPrivate.Mark(
        e.ratingKey, 0L, e.durationMs, System.currentTimeMillis(), watched,
        if (e.type == "episode") (e.showName ?: e.title) else e.title,
        if (e.type == "episode") "S${e.season} E${e.episode} · ${e.title}" else e.year, e.image, e.server.machineId,
    )
    plexPrivate = plexPrivate + (e.ratingKey to m)
    store.setPlexPrivate(activeProfile.id, com.titanejstudios.tuner.data.PlexPrivate.toJson(plexPrivate).toString())
    showNotice((if (watched) "✓ Marked watched" else "Marked unwatched") + " for ${activeProfile.name}")
    link.tellOthers()
    cloud.syncSoon()
}
