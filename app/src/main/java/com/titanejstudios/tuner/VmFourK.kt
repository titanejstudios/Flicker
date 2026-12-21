package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.ChannelQuality
import com.titanejstudios.tuner.integrations.LinkSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What [channel] really sent, if it's been watched or checked. */
fun TunerViewModel.qualityOf(channel: Channel): ChannelQuality.Q? = channelQuality[ChannelQuality.key(channel.name)]

/** The badge for a channel row: for anything claiming 4K, or proved 4K. Null for the rest. */
fun TunerViewModel.qualityBadge(channel: Channel): String? {
    val q = qualityOf(channel)
    val claims = ChannelQuality.claims4k(channel.name, channel.group)
    return when {
        claims -> ChannelQuality.label(q, fourKMisses[ChannelQuality.key(channel.name)])
        ChannelQuality.verdict(q) == ChannelQuality.Verdict.REAL -> "✓ 4K"
        else -> null
    }
}

/** Every channel whose name or category says 4K/UHD: real 4K first, then not checked, low quality, not 4K. */
internal fun TunerViewModel.fourKChannels(): List<Channel> =
    channels.filter { isAllowed(it) && it.group !in hiddenGroups && ChannelQuality.claims4k(it.name, it.group) }
        .sortedBy {
            when (ChannelQuality.verdict(qualityOf(it))) {
                ChannelQuality.Verdict.REAL -> 0
                ChannelQuality.Verdict.UNKNOWN -> 1
                ChannelQuality.Verdict.LOW_QUALITY -> 2
                ChannelQuality.Verdict.NOT_4K -> 3
            }
        }

internal fun TunerViewModel.recordQuality(channel: Channel, w: Int, h: Int, mbps: Double) {
    val q = ChannelQuality.Q(w, h, mbps, System.currentTimeMillis())
    channelQuality = channelQuality + (ChannelQuality.key(channel.name) to q)
    store.channelQualityJson = ChannelQuality.encode(channelQuality)
    fourKMisses = fourKMisses - ChannelQuality.key(channel.name)
    markChanged(LinkSync.QUALITY)
}

/**
 * While you watch a live channel: after half a minute, notes its picture size and data rate (once
 * per channel per sitting), so the 4K list knows what's real. Started once, from Flicker opening.
 */
internal fun TunerViewModel.startQualityWatch() {
    viewModelScope.launch {
        var watching: String? = null
        var fromBytes = 0L
        var fromTime = 0L
        var done = false
        while (isActive) {
            delay(15_000)
            val live = (mode as? PlayMode.Live)?.channel
            if (live == null || !playback.isPlaying) {
                watching = null
                continue
            }
            if (live.id != watching) {
                watching = live.id
                fromBytes = playback.bytesLoaded
                fromTime = System.currentTimeMillis()
                done = false
                continue
            }
            if (done) continue
            val now = System.currentTimeMillis()
            if (now - fromTime < 30_000) continue
            val (w, h) = playback.videoSize() ?: continue
            val measured = (playback.bytesLoaded - fromBytes) * 8.0 / ((now - fromTime) / 1000.0) / 1e6
            val mbps = playback.bitrateMbps() ?: measured.takeIf { it > 0.2 } ?: 0.0
            recordQuality(live, w, h, mbps)
            done = true
        }
    }
}

/** How many 4K channels have no answer yet (never checked, off air, or the check didn't work). */
internal fun TunerViewModel.fourKLeft(): Int = fourKChannels().count { ChannelQuality.verdict(qualityOf(it)) == ChannelQuality.Verdict.UNKNOWN }

/** Something's using this device's stream, and the account has none to spare (so a check can't start). */
internal fun TunerViewModel.streamBusy(): Boolean =
    (mode != null || recordings.any { it.status == com.titanejstudios.tuner.data.RecStatus.RECORDING }) && !spareStream()

/**
 * Check the 4K channels ([onlyLeft]: just those without an answer yet): opens each one in turn for a
 * few seconds – without playing it – to read its real picture size and data rate. Ones that didn't
 * answer get a second try at the end, with longer between them. Only while nothing's playing or
 * recording on this device (most accounts allow one or two streams at once), and it stops if you
 * start watching something.
 */
fun TunerViewModel.checkFourKChannels(onlyLeft: Boolean = false) {
    if (fourKScanJob?.isActive == true) return
    if (streamBusy()) {
        showNotice("Stop what's playing or recording first – checking uses one of your account's streams")
        return
    }
    val list = fourKChannels().filter { !onlyLeft || ChannelQuality.verdict(qualityOf(it)) == ChannelQuality.Verdict.UNKNOWN }
    if (list.isEmpty()) {
        showNotice("No 4K channels to check")
        return
    }
    fourKScanJob = viewModelScope.launch {
        var real = 0
        var notReal = 0
        var missed = emptyList<Channel>()
        var stopped = false
        try {
            for (again in listOf(false, true)) {
                val now = if (again) missed else list
                missed = emptyList()
                for ((i, ch) in now.withIndex()) {
                    // A moment between channels, so the provider sees one stream closed before the next.
                    if (again) delay(6_000) else if (i > 0) delay(2_000)
                    // Something started playing (or recording): stop, so it doesn't take their stream.
                    if (streamBusy()) {
                        stopped = true
                        break
                    }
                    fourKScan = (if (again) "Trying again… " else "Checking 4K channels… ") + "${i + 1} of ${now.size}: ${ch.name}"
                    val r = withContext(Dispatchers.IO) {
                        runCatching { com.titanejstudios.tuner.data.StreamProbe.probe(ch.url, com.titanejstudios.tuner.data.Http.USER_AGENT) }
                    }
                    val q = r.getOrNull()
                    if (q != null) {
                        recordQuality(ch, q.w, q.h, q.mbps)
                        if (ChannelQuality.verdict(qualityOf(ch)) == ChannelQuality.Verdict.REAL) real++ else notReal++
                    } else {
                        missed = missed + ch
                        val e = r.exceptionOrNull() as? com.titanejstudios.tuner.data.StreamProbe.Failed
                        fourKMisses = fourKMisses + (ChannelQuality.key(ch.name) to if (e?.offAir == true) ChannelQuality.Miss.OFF_AIR else ChannelQuality.Miss.FAILED)
                        // Only our own words go in the log: other errors can have the channel's link in them.
                        if (again) AppLog.info("4K check: ${ch.name} – ${e?.message ?: r.exceptionOrNull()?.javaClass?.simpleName}")
                    }
                }
                if (stopped) break
            }
        } finally {
            fourKScan = null
        }
        val offAir = missed.count { fourKMisses[ChannelQuality.key(it.name)] == ChannelQuality.Miss.OFF_AIR }
        val failed = missed.size - offAir
        val msg = (if (stopped) "Stopped checking – something started playing. So far: " else "4K check: ") +
            "$real real 4K, $notReal not really 4K" +
            (if (offAir > 0) ", $offAir off air" else "") + (if (failed > 0) ", $failed couldn't be checked" else "")
        AppLog.info(msg)
        showNotice(msg)
    }
}

fun TunerViewModel.stopFourKCheck() {
    fourKScanJob?.cancel()
    fourKScan = null
}
