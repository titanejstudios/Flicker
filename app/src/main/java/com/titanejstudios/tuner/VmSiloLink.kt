package com.titanejstudios.tuner

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.integrations.SiloApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// Part of TunerViewModel, split out by subject. A Silo film plays from a link that belongs to a
// session there, and Silo closes a session it hears nothing from. So it's told while you're paused,
// and if the link has gone anyway (a very long pause, or Flicker was in the background), a new one's
// asked for from the same place – what going back and pressing Resume did.

/** How long Silo's told you're still there: after that the session's let go (play gets a new one). */
private const val KEEP_PAUSED_MS = 60 * 60_000L

/** When the pause on screen began (0: not paused). */
private var pausedSince = 0L

/** Every half a minute. */
internal fun TunerViewModel.keepSiloWhilePaused() {
    if ((mode as? PlayMode.Vod)?.contentId?.startsWith("ms:") != true || !playback.isPaused) {
        pausedSince = 0L
        return
    }
    val now = SystemClock.elapsedRealtime()
    if (pausedSince == 0L) pausedSince = now
    if (now - pausedSince < KEEP_PAUSED_MS) media.stillPaused(playback.positionMs)
}

/** If [play]'s link stops answering: a new one for [item], from where it had got to. */
internal fun TunerViewModel.renewWhenLost(s: MediaServer.Server, item: MediaServer.Item, play: SiloApi.Play) {
    var now = play
    // (Kept here: an ended session's is forgotten.)
    var offset = media.client.silo.offsetMs(play.session)
    val id = "ms:${s.id}:${item.id}"
    playback.onLinkLost = { at ->
        val asked = playback.currentUrl
        viewModelScope.launch {
            val r = media.renewSilo(s, item, now.session, at + offset)
            val fresh = r.getOrNull()
            // Something else is playing by now: that session isn't wanted.
            if ((mode as? PlayMode.Vod)?.contentId != id || playback.currentUrl != asked) {
                fresh?.let { f -> launch(Dispatchers.IO) { media.client.stopped(s, item.id, f.startMs, f.session) } }
                return@launch
            }
            if (fresh == null) {
                AppLog.warn("Silo: no new link for ${item.title}", r.exceptionOrNull())
                playback.notRenewed()
                return@launch
            }
            AppLog.info("Silo: carrying on with a new link (${fresh.note})")
            now = fresh
            offset = media.client.silo.offsetMs(fresh.session)
            media.startedPlaying(s, item, fresh.session, fresh.startMs)
            playback.renewed(fresh.url, fresh.startMs)
        }
    }
}
