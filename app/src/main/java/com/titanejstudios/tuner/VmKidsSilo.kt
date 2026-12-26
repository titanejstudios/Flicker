package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.integrations.KidsSilo
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.launch

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).

/** The servers the profile watching sees: a child's only Silo, and only once a library's ticked for them. */
internal val TunerViewModel.serversShown: List<MediaServer.Server>
    get() = if (activeProfile.kids) KidsSilo.shown(media.servers, activeProfile.siloLibraries) else media.servers

/**
 * A child opening or playing [item]: [then] runs if it's in a library ticked for them and within their
 * age limit (or a grown-up gives the PIN).
 */
internal fun TunerViewModel.checkForKids(item: MediaServer.Item, then: () -> Unit) {
    val child = activeProfile
    val title = if (item.type == "Episode") item.seriesName ?: item.name else item.name
    viewModelScope.launch {
        if (!media.kidsMay(item)) media.readKidsTitles()
        if (activeProfile.id != child.id) return@launch
        if (!media.kidsMay(item)) {
            showNotice("Couldn't find $title in the Silo libraries picked for ${child.name}")
            return@launch
        }
        // On to the next episode of the show that's playing: it's been agreed already.
        val show = item.serverId + "|" + (item.seriesId ?: item.id)
        val playing = (mode as? PlayMode.Vod)?.contentId
        if (playing != null && kidsAgreed == show to playing) {
            kidsAgreed = show to "ms:${item.serverId}:${item.id}"
            then()
            return@launch
        }
        val go = {
            kidsAgreed = show to "ms:${item.serverId}:${item.id}"
            then()
        }
        val series = item.isSeries || item.type == "Episode"
        val certificate = Tmdb.ukCertificate(media.kidsRating(item))
        if (certificate != null) checkAgeRatingKnown(title, certificate, go)
        else checkAgeRating(title + (item.year?.takeIf { item.type != "Episode" }?.let { " ($it)" } ?: ""), series, go)
    }
}
