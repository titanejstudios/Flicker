package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.CastMedia
import com.titanejstudios.tuner.features.CastFeature

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).

/**
 * 📡 Cast what's playing on the phone to the TV (once one's picked). Its own stream, from where the
 * phone had got to; the phone pauses and becomes the remote. False (and says why) if it can't go.
 */
fun TunerViewModel.castPlaying(): Boolean {
    val m = mode ?: run {
        showNotice("Nothing's playing to cast")
        return false
    }
    val live = m is PlayMode.Live
    val plan = CastMedia.plan(playback.currentUrl, live)
    if (plan is CastMedia.Plan.No) {
        showNotice(plan.why)
        return false
    }
    val ready = (plan as CastMedia.Plan.Send).ready
    val (title, subtitle, image) = when (m) {
        is PlayMode.Live -> Triple(m.channel.name, nowNext(m.channel.id, now).first?.title, nowNext(m.channel.id, now).first?.image ?: m.channel.logo)
        is PlayMode.CatchupPlay -> Triple(m.programme.title, m.channel.name, m.programme.image ?: m.channel.logo)
        is PlayMode.Vod -> Triple(m.title, m.subtitle, m.poster)
        is PlayMode.RecordingPlay -> Triple(m.recording.title, m.recording.channelName, null)
    }
    cast.cast(CastFeature.Media(ready, title, subtitle, image, if (live) 0L else playback.positionMs))
    playback.pause()
    return true
}

/** ◼ Stop casting: the phone carries on from where the TV had got to (paused, so nothing's missed). */
fun TunerViewModel.stopCasting() {
    val at = cast.stop()
    if (mode != null && mode !is PlayMode.Live && at > 0) playback.seekTo(at)
    showNotice("Stopped casting – ▶ to carry on here")
}
