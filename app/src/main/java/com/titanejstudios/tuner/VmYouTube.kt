package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.integrations.Plex
import org.json.JSONObject

// YouTube: menus, pages and Watch later (moved out of TunerViewModel to keep it manageable).

fun TunerViewModel.openYouTubeMenu(v: com.titanejstudios.tuner.integrations.YouTube.Video, recommended: Boolean) {
    ytMenuRecommended = recommended
    ytMenu = v
}

fun TunerViewModel.closeYouTubeMenu() {
    ytMenu = null
}

/** From the phone: play this YouTube video on the TV. */
fun TunerViewModel.sendYouTubeToTv(v: com.titanejstudios.tuner.integrations.YouTube.Video) {
    watchOnTv(
        JSONObject().put("kind", "youtube").put("id", v.id).put("title", v.title).put("channel", v.channel)
            .put("thumb", v.thumb).put("cid", v.channelId).put("pos", youtube.resumeAt(v.id).toDouble())
    )
}

fun TunerViewModel.toggleYouTubeLater(v: com.titanejstudios.tuner.integrations.YouTube.Video) {
    val adding = !youtube.isLater(v.id)
    youtube.toggleLater(v)
    youtube.refreshLaterPage()
    showNotice(if (adding) "Added to Watch later" else "Removed from Watch later")
    link.tellOthers()
    cloud.syncSoon()
}

/** A channel's page (newest videos, or most popular). Kids on "only channels I pick" stay on theirs. */
fun TunerViewModel.openYouTubeChannel(v: com.titanejstudios.tuner.integrations.YouTube.Video) {
    val cid = v.channelId
    if (youTubeApprovedOnly || cid == null) {
        if (cid == null && !youTubeApprovedOnly) moreFromYouTubeChannel(v)
        return
    }
    youtube.openChannel(cid, v.channel, activeProfile.kids)
    if (screen == Screen.YouTubePlayer) back()
    navigate(Screen.YouTubeList)
}

fun TunerViewModel.openYouTubePlaylist(p: com.titanejstudios.tuner.integrations.YouTube.Playlist) {
    // From a channel's Playlists tab: Back comes back to that tab.
    val cid = youtube.listChannelId
    youtube.backToChannel = if (screen == Screen.YouTubeList && cid != null) Triple(cid, youtube.listTitle, youtube.listTab) else null
    youtube.openPlaylist(p)
    navigate(Screen.YouTubeList)
}

fun TunerViewModel.openYouTubeLater() {
    youtube.openLater()
    navigate(Screen.YouTubeList)
}

/** A video's own page: what it's about, more from its channel and videos like it. */
fun TunerViewModel.openYouTubeVideo(v: com.titanejstudios.tuner.integrations.YouTube.Video) {
    if (!youTubeAllowed) return
    youtube.openDetails(v, activeProfile.kids)
    if (screen == Screen.YouTubePlayer) back()
    navigate(Screen.YouTubeVideo)
}

/** A subscribed channel's picture picked: its videos, and its "new" dot goes. */
fun TunerViewModel.openYouTubeSubscription(c: com.titanejstudios.tuner.integrations.YouTube.Channel) {
    youtube.markSeen(c.id)
    youtube.openChannel(c.id, c.title, activeProfile.kids)
    navigate(Screen.YouTubeList)
}

/** 👍 this video, or take the like off (your own YouTube account). */
fun TunerViewModel.likeYouTube(v: com.titanejstudios.tuner.integrations.YouTube.Video) =
    youtube.toggleLike(v, { showNotice(it) }) { askForYouTubeChanges() }

/** Subscribe to this video's channel, or stop. */
fun TunerViewModel.subscribeYouTube(v: com.titanejstudios.tuner.integrations.YouTube.Video) =
    youtube.toggleSubscribe(v, { showNotice(it) }) { askForYouTubeChanges() }

/**
 * Liking and subscribing need a sign-in that allows them. While a video plays it's only said; from
 * a video's page, YouTube's sign-in opens.
 */
private fun TunerViewModel.askForYouTubeChanges() {
    if (screen == Screen.YouTubePlayer) {
        showNotice("To like and subscribe, sign in once more: YouTube › " + if (youtube.signedIn) "Allow likes" else "Sign in to YouTube")
        return
    }
    navigate(Screen.YouTube)
    showNotice("Sign in to YouTube and allow Flicker to manage your account – that's what liking and subscribing need")
    youtube.signIn()
}
