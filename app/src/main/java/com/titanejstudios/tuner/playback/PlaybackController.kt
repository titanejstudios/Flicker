package com.titanejstudios.tuner.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Store
import java.io.File
import java.util.Locale

/**
 * The main player, shared by the full-screen view and the small previews. Handles HLS fallback,
 * silent reconnects, timeshift to storage, a standby player for instant channel changes,
 * audio/subtitle tracks, stream stats and the system media session.
 */
@OptIn(UnstableApi::class)
class PlaybackController(private val context: Context) {

    class TrackOption(
        val label: String,
        val group: Tracks.Group?,
        val index: Int,
        val selected: Boolean,
        /** False when this TV can't decode it (e.g. DTS or TrueHD with Audio passthrough off). */
        val supported: Boolean = true,
    )

    private val primary: ExoPlayer = PlayerFactory.build(
        context,
        // Sized to the memory Android gives Flicker: a Fire Stick 4K's 384 MB couldn't also hold a
        // 128 MB buffer (it ran out during a Plex episode). About a sixth of it, 24–128 MB; Lite mode 48 MB at most.
        bufferBytes = bufferFor(Runtime.getRuntime().maxMemory(), com.titanejstudios.tuner.data.Lite.on),
        longPause = true,
    )

    /** The player currently on screen (changes when a standby channel is swapped in). */
    var player: ExoPlayer by mutableStateOf(primary)
        private set

    var isPlaying by mutableStateOf(false); private set
    var isPaused by mutableStateOf(false); private set
    var isBuffering by mutableStateOf(false); private set
    var reconnecting by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var timeshiftActive by mutableStateOf(false); private set
    /** Frames per second of the current video (0 until known) – used to match the TV's refresh rate. */
    var videoFrameRate by mutableStateOf(0f); private set

    private val nightMode = NightMode()
    /** Evens out loud adverts and quiet speech. */
    var nightModeOn = false
        set(value) {
            field = value
            nightMode.apply(player.audioSessionId, value, speechOn)
        }
    /** Clearer speech: voices lifted over music and effects. */
    var speechOn = false
        set(value) {
            field = value
            nightMode.apply(player.audioSessionId, nightModeOn, value)
        }
    val nightModeSupported: Boolean get() = nightMode.supported

    private val boost = LoudnessBoost()
    /** Volume level for what's on screen, in dB (see VolumeLevels). */
    var volumeDb = 0
        set(value) {
            field = value
            applyVolume()
        }

    /** Sleep timer: 1 = normal, down to 0 as it fades out in the last minute. */
    var fade = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    private fun applyVolume() {
        val p = player
        p.volume = VolumeLevels.linear(volumeDb) * fade
        boost.apply(p.audioSessionId, VolumeLevels.boostMb(volumeDb))
    }

    /** Picture quality on streams with several: "auto", "best" or "sd" (576p or less, saves data). */
    var quality = "auto"
        set(value) {
            field = value
            listOfNotNull(primary, standby).forEach { applyQuality(it) }
        }

    private fun applyQuality(p: ExoPlayer) {
        val b = p.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .setForceHighestSupportedBitrate(false)
        when (quality) {
            "best" -> b.setForceHighestSupportedBitrate(true)
            "sd" -> b.setMaxVideoSize(1024, 576)
        }
        p.trackSelectionParameters = b.build()
    }

    /** Subtitles downloaded for the film/episode on screen (OpenSubtitles). */
    private var extraSubtitle: MediaItem.SubtitleConfiguration? = null

    /** Called when a film/episode/catch-up/recording finishes. */
    var onEnded: (() -> Unit)? = null
    /** Told when Tuner quietly fixes a stream (reconnect, backup link) – shown as a short notice. */
    var onRecovery: ((String) -> Unit)? = null
    /** Told the address of the backup link being switched to (Flicker names it and watches for the main one to come back). */
    var onAlternate: ((String) -> Unit)? = null
    /** Told (once per channel visit) when a stream stalls, reconnects or needs a backup link. */
    var onStreamTrouble: ((String) -> Unit)? = null
    /** Extra milliseconds to buffer before a channel starts (bigger for channels that keep stalling). */
    var cushionFor: (String) -> Long = { 0L }
    /** True once this channel has had a problem since it was tuned. */
    var hadTrouble = false
        private set

    /** Where timeshift files go (null = timeshift off, plain pause). */
    var timeshiftDir: () -> File? = { null }
    /** Keep the next channel ready in a muted standby player (uses a 2nd provider connection). */
    var fastSwitch = false
        set(value) {
            field = value
            if (!value) releaseStandby()
        }

    private var url: String? = null
    private var live = true
    private var useHls = false
    private var triedHls = false
    private var retries = 0
    private var metadata: MediaMetadata? = null
    private var chase: (() -> Boolean)? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Backup links for the same channel, tried in turn when the main one keeps failing. */
    private var alternates: List<String> = emptyList()
    private var altIndex = 0
    private val stallHandler = Handler(Looper.getMainLooper())
    private val stallCheck = Runnable { onStalled() }
    /** Freezes on this channel visit (not reset by a few seconds of picture, unlike [retries]). */
    private var stalls = 0
    private var stuckSince = 0L
    private var lastPosition = -1L
    /**
     * Live TV watchdog, every 2 seconds: "buffering" (or holding for the start-up cushion), or a
     * picture whose position hasn't moved, for 8 seconds counts as frozen.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            val p = player
            val userPaused = !p.playWhenReady && !priming
            // Films with lower-quality versions to fall back on (Plex away from home) are watched too.
            val filmSteps = !live && altIndex < alternates.size
            if (url == null || (!live && !filmSteps) || ts != null || userPaused || p.playbackState == Player.STATE_IDLE) {
                stuckSince = 0L
                lastPosition = -1L
            } else {
                val now = SystemClock.uptimeMillis()
                val pos = p.currentPosition
                val stuck = p.playbackState == Player.STATE_BUFFERING || (live && priming) ||
                    (live && p.playbackState == Player.STATE_READY && pos == lastPosition)
                lastPosition = pos
                if (!stuck) {
                    stuckSince = 0L
                } else if (stuckSince == 0L) {
                    stuckSince = now
                } else if (now - stuckSince >= (if (live) STALL_MS else FILM_STALL_MS)) {
                    stuckSince = 0L
                    lastPosition = -1L
                    if (live) onStalled() else {
                        AppLog.info("Film stuck loading for ${FILM_STALL_MS / 1000} s – trying a lower quality")
                        tryAlternate()
                    }
                }
            }
            stallHandler.postDelayed(this, 2_000)
        }
    }

    // Start-up cushion: hold a flaky channel paused until a few seconds are buffered.
    private var streamKey: String? = null
    private var priming = false
    private var primeTargetMs = 0L
    private var primeStarted = 0L
    private val primeHandler = Handler(Looper.getMainLooper())
    private val primeCheck = object : Runnable {
        override fun run() {
            if (!priming) return
            val p = player
            val enough = p.totalBufferedDuration >= primeTargetMs
            val waitedTooLong = SystemClock.uptimeMillis() - primeStarted > primeTargetMs + 8_000
            if (enough || waitedTooLong || p.playbackState == Player.STATE_ENDED || p.playerError != null) {
                endPriming()
                p.play()
            } else {
                primeHandler.postDelayed(this, 200)
            }
        }
    }

    private var standby: ExoPlayer? = null
    private var standbyUrl: String? = null

    private var ts: TimeshiftSession? = null
    private var tsSegmentStartWall = 0L
    private var pausedAtWall = 0L

    private val session: MediaSession?
    private val compatTs = Store(context).streamCompatibility && !com.titanejstudios.tuner.data.SafeMode.active
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null

    val isActive: Boolean get() = url != null

    /** The media session (lock screen and notification controls), for listen-only mode. */
    val mediaSession: MediaSession? get() = session

    /** Listen only: no picture is decoded (saves battery), and leaving Flicker doesn't stop the sound. */
    var audioOnly = false
        set(value) {
            field = value
            applyAudioOnly(player)
        }

    private fun applyAudioOnly(p: ExoPlayer) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .build()
    }
    val currentUrl: String? get() = url

    /** Kept, so it can be taken off again in [release]: left on, it held a closed Flicker in memory. */
    private val letGoOfStandby: () -> Unit = { handler.post { releaseStandby() } }

    init {
        attach(primary)
        // Room running short (32-bit boxes): the muted standby channel lets go of its stream.
        com.titanejstudios.tuner.data.MemoryWatch.onShortOfRoom += letGoOfStandby
        // A media session lets "Hey Google, pause" and the remote's media keys control Tuner.
        session = try {
            MediaSession.Builder(context, primary).setId("tuner-main").build()
        } catch (e: Exception) {
            null
        }
    }

    /** Listens to a player; events from the standby player are ignored until it's swapped in. */
    private fun attach(p: ExoPlayer) {
        // Each frame about to be shown: a long wait between two is a stick (see Stutter).
        p.setVideoFrameMetadataListener { presentationTimeUs, releaseTimeNs, _, _ ->
            if (p === player) com.titanejstudios.tuner.data.Stutter.onFrame(presentationTimeUs, releaseTimeNs)
        }
        // Remember which decoders are in use – shown in Stream info to help diagnose playback problems.
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                if (p === player) videoDecoder = decoderName
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                if (p === player) {
                    audioDecoder = decoderName
                    if (decoderName.contains("ffmpeg", ignoreCase = true)) AppLog.info("Sound decoded by FFmpeg (the TV can't decode this audio itself)")
                }
            }

            // Everything downloaded, to work out a live channel's real data rate (Real 4K check).
            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long,
            ) {
                if (p === player) bytesLoaded += totalBytesLoaded
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                if (p === player && format.frameRate > 0f) videoFrameRate = format.frameRate
            }
        })
        p.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                // No sound: there's audio in the stream but nothing here can play any of it.
                if (p !== player) return
                val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (audio.isNotEmpty() && audio.none { g -> (0 until g.length).any { g.isTrackSupported(it) } }) {
                    val formats = audio.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).sampleMimeType ?: "?" } }.distinct()
                    AppLog.warn("No playable sound in this stream – audio is " + formats.joinToString(", "))
                }
            }

            override fun onRenderedFirstFrame() {
                if (p === player) com.titanejstudios.tuner.data.Timings.end(com.titanejstudios.tuner.data.Timings.ZAP)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (p === player) {
                    nightMode.apply(audioSessionId, nightModeOn, speechOn)
                    boost.apply(audioSessionId, VolumeLevels.boostMb(volumeDb))
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                if (p !== player) return
                isPlaying = playing
                com.titanejstudios.tuner.data.Stutter.reset()
                com.titanejstudios.tuner.data.Stutter.playing = if (!playing) "" else when {
                    ts != null -> "live TV, timeshifted"
                    live -> "live TV"
                    else -> "a film or programme"
                }
                if (playing) {
                    started = true
                    error = null
                    reconnecting = false
                    retries = 0
                    unreadableLink = false
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (p !== player) return
                isPaused = !playWhenReady && !priming
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (p === player) com.titanejstudios.tuner.data.Stutter.reset()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (p !== player) {
                    if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) standbyUrl = null
                    return
                }
                isBuffering = state == Player.STATE_BUFFERING || priming
                stallHandler.removeCallbacks(stallCheck)
                // Frozen streams are caught by the watchdog (it also covers the start-up cushion).
                if (state == Player.STATE_ENDED && url != null) {
                    val session = ts
                    when {
                        session != null -> if (session.recording) playTimeshiftFrom(playedWall) else goLive()
                        live -> scheduleReconnect()
                        chase?.invoke() == true -> handler.postDelayed({ if (url != null) load(player.currentPosition) }, 1_500)
                        else -> onEnded?.invoke()
                    }
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                if (p !== player) {
                    standbyUrl = null
                    return
                }
                handleError(e)
            }
        })
    }

    // ---------------- Starting & stopping ----------------

    fun play(
        url: String,
        live: Boolean,
        startPositionMs: Long = 0L,
        metadata: MediaMetadata? = null,
        chase: (() -> Boolean)? = null,
        alternates: List<String> = emptyList(),
        /** Channel id, so flaky channels get a bigger start-up cushion. */
        key: String? = null,
    ) {
        handler.removeCallbacksAndMessages(null)
        endPriming()
        // Channel changes: timed to the first frame of video.
        if (live) com.titanejstudios.tuner.data.Timings.begin(com.titanejstudios.tuner.data.Timings.ZAP)
        streamKey = key
        hadTrouble = false
        extraSubtitle = null
        stallHandler.removeCallbacks(stallCheck)
        this.alternates = alternates.filter { it != url }.distinct()
        altIndex = 0
        stalls = 0
        stuckSince = 0L
        started = false
        lastPosition = -1L
        stallHandler.removeCallbacks(watchdog)
        if (live || this.alternates.isNotEmpty()) stallHandler.postDelayed(watchdog, 2_000)
        stopTimeshift()
        this.url = url
        this.live = live
        this.metadata = metadata
        this.chase = chase
        onLinkLost = null
        lostWhilePaused = false
        unreadableLink = false
        useHls = false
        triedHls = false
        triedAgain = false
        retries = 0
        error = null
        reconnecting = false
        if (live && standbyUrl == url && standby != null) {
            swapToStandby()
            return
        }
        load(startPositionMs)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        endPriming()
        streamKey = null
        extraSubtitle = null
        stallHandler.removeCallbacks(stallCheck)
        stopTimeshift()
        releaseStandby()
        url = null
        onLinkLost = null
        lostWhilePaused = false
        reconnecting = false
        error = null
        videoFrameRate = 0f
        player.stop()
        player.clearMediaItems()
    }

    private fun load(startPositionMs: Long, start: Boolean = true) {
        val u = url ?: return
        val b = MediaItem.Builder().setUri(u)
        if (useHls || u.contains(".m3u8", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        metadata?.let { b.setMediaMetadata(it) }
        extraSubtitle?.let { b.setSubtitleConfigurations(listOf(it)) }
        if (startPositionMs > 0) player.setMediaItem(b.build(), startPositionMs) else player.setMediaItem(b.build())
        val cushion = if (live && ts == null) streamKey?.let { cushionFor(it) } ?: 0L else 0L
        if (cushion > 0L) {
            // Load paused, then start once [cushion] ms of video are in hand (see primeCheck).
            priming = true
            primeTargetMs = cushion
            primeStarted = SystemClock.uptimeMillis()
            isBuffering = true
            player.playWhenReady = false
            player.prepare()
            primeHandler.removeCallbacks(primeCheck)
            primeHandler.postDelayed(primeCheck, 200)
        } else {
            endPriming()
            player.prepare()
            if (start) player.play()
        }
    }

    private fun endPriming() {
        if (!priming) return
        priming = false
        primeHandler.removeCallbacks(primeCheck)
        isBuffering = player.playbackState == Player.STATE_BUFFERING
    }

    /** Remember (once per channel visit) that this stream misbehaved. */
    private fun reportTrouble() {
        if (hadTrouble) return
        hadTrouble = true
        streamKey?.let { k -> onStreamTrouble?.invoke(k) }
    }

    /** The start-up cushion used for the channel on screen (0 = starts straight away). */
    val cushionMs: Long get() = if (live) streamKey?.let { cushionFor(it) } ?: 0L else 0L

    /** App went to the background: drop live streams and timeshift, pause on-demand ones. */
    fun suspend() {
        // Listening only: the sound carries on in the background.
        if (audioOnly && url != null) return
        handler.removeCallbacksAndMessages(null)
        endPriming()
        stallHandler.removeCallbacks(stallCheck)
        releaseStandby()
        if (url == null) return
        if (live) {
            stopTimeshift()
            player.stop()
        } else player.pause()
    }

    /** App came back: reconnect a live stream at the live edge. */
    fun resumeAfterSuspend() {
        if (url != null && live && player.playbackState == Player.STATE_IDLE) {
            retries = 0
            player.playWhenReady = true
            load(0L)
        }
    }

    // ---------------- Fast channel switching ----------------

    /** Starts the likely next channel muted and without video, so switching to it is instant. */
    fun prepareStandby(nextUrl: String?) {
        if (!fastSwitch || nextUrl == null || ts != null || !live) {
            releaseStandby()
            return
        }
        if (standbyUrl == nextUrl) return
        val sb = standby ?: PlayerFactory.build(context, bufferBytes = standbyBufferFor(Runtime.getRuntime().maxMemory(), com.titanejstudios.tuner.data.Lite.on), longPause = false).also {
            standby = it
            attach(it)
            if (seamlessFps) it.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            if (audioLang != null || subtitleLang != null) applyLanguages(it)
            applyQuality(it)
        }
        standbyUrl = nextUrl
        sb.volume = 0f
        sb.trackSelectionParameters = sb.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        sb.setMediaItem(PlayerFactory.item(nextUrl, false))
        sb.prepare()
        sb.play()
    }

    private fun swapToStandby() {
        val sb = standby ?: return load(0L)
        endPriming()
        val old = player
        sb.trackSelectionParameters = sb.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .build()
        player = sb
        com.titanejstudios.tuner.data.Stutter.reset()
        sb.volume = VolumeLevels.linear(volumeDb)
        session?.player = sb
        nightMode.apply(sb.audioSessionId, nightModeOn, speechOn)
        boost.apply(sb.audioSessionId, VolumeLevels.boostMb(volumeDb))
        videoFrameRate = sb.videoFormat?.frameRate?.takeIf { it > 0f } ?: videoFrameRate
        standby = old
        standbyUrl = null
        old.volume = 0f
        old.stop()
        old.clearMediaItems()
        isPlaying = sb.isPlaying
        isPaused = !sb.playWhenReady
        sb.play()
        if (sb.playbackState == Player.STATE_IDLE || sb.playbackState == Player.STATE_ENDED) load(0L)
    }

    private fun releaseStandby() {
        standbyUrl = null
        standby?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    // ---------------- Errors & reconnecting ----------------

    private fun handleError(e: PlaybackException) {
        val u = url ?: return
        val code = e.errorCode
        if (ts != null) {
            goLive()
            return
        }
        // Paused, and its server closed the link: leave it paused, and get a new one on play.
        if (!live && onLinkLost != null && started && !player.playWhenReady) {
            AppLog.info("The link stopped answering while paused (${e.errorCodeName})")
            lostWhilePaused = true
            return
        }
        when {
            code == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
            }
            // It was playing, and now its link sends something else: a new link first.
            !live && onLinkLost != null && started && !unreadableLink && code in 3000..3999 -> {
                unreadableLink = true
                scheduleReconnect(refused = true)
            }
            // A film or episode that can't be read: ask what was really sent (a message, nothing at all, a playlist…).
            !live && u.startsWith("http") && code >= 3000 -> wontPlay(e, u)
            code in 3000..3999 && !triedHls && !u.contains(".m3u8", true) -> {
                triedHls = true
                useHls = true
                load(0L)
            }
            // The provider says this stream isn't there (404, 403, 5xx…): on live TV go straight to a backup.
            live && (code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS || code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) -> {
                AppLog.warn("Stream refused (${e.errorCodeName}): ${short(u)}")
                if (!tryAlternate()) scheduleReconnect()
            }
            code in 1000..2999 -> {
                // Films: say why in the problem log (live TV logs its own way).
                if (!live) AppLog.info("Film connection problem (${e.errorCodeName}${e.cause?.message?.let { ": " + it.take(80) } ?: ""}) – try ${retries + 1}")
                scheduleReconnect(refused = code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS || code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
            }
            else -> {
                AppLog.warn("Can't play ${short(u)}: ${e.errorCodeName}")
                if (!tryAlternate() && !neverStarts()) error = "Can't play this (${e.errorCodeName})"
            }
        }
    }

    /** Tried again already, after making room for it. */
    private var triedAgain = false

    /** A film or episode the player can't read: finds out why, then somewhere else, then once more, then says so. */
    private fun wontPlay(e: PlaybackException, u: String) {
        reconnecting = true
        val asked = u
        Thread({
            val why = com.titanejstudios.tuner.data.StreamReason.look(asked)
            handler.post {
                if (url != asked || error != null) return@post
                val reason = if (why.video) com.titanejstudios.tuner.data.StreamReason.ofCode(e.errorCodeName) else why.text
                AppLog.warn("Can't play ${short(asked)}: $reason (${e.errorCodeName}${e.cause?.message?.let { ": " + it.take(80) } ?: ""})")
                when {
                    why.hls && !triedHls -> {
                        triedHls = true
                        useHls = true
                        load(player.currentPosition)
                    }
                    tryAlternate() -> Unit
                    neverStarts() -> Unit
                    !triedAgain -> {
                        triedAgain = true
                        com.titanejstudios.tuner.data.MemoryWatch.freeRoom(context)
                        val from = player.currentPosition
                        handler.postDelayed({ if (url == asked) load(from) }, 1_500)
                    }
                    else -> {
                        reconnecting = false
                        error = "Can't play this: $reason"
                    }
                }
            }
        }, "why-not").start()
    }

    /** Live picture frozen on "buffering": reconnect, and after a few goes try a backup link. */
    private fun onStalled() {
        val u = url ?: return
        if (!live || ts != null) return
        endPriming()
        stalls++
        AppLog.info("Stream frozen ($stalls), reconnecting: ${short(u)}")
        reportTrouble()
        // Frozen twice on this channel: try a backup rather than keep waiting.
        if (stalls >= 2 && tryAlternate()) return
        scheduleReconnect()
    }

    /** Switches to the next backup link for this channel. Returns false when there are none left. */
    private fun tryAlternate(): Boolean {
        if (altIndex >= alternates.size) return false
        val next = alternates[altIndex++]
        // The backup gets its own chances before the next one is tried.
        stalls = 0
        AppLog.info((if (live) "Switching to backup link" else "Lower quality") + " ${altIndex}/${alternates.size}: ${short(next)}")
        if (live) reportTrouble()
        // Films carry on from where they were (each version is the whole film).
        val from = if (live) 0L else player.currentPosition
        url = next
        useHls = false
        triedHls = false
        retries = 0
        error = null
        reconnecting = true
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ if (url != null) load(from) }, 300)
        val named = onAlternate
        if (!live) onRecovery?.invoke("Lowering the picture quality to keep it playing")
        else if (named != null) named(next) else onRecovery?.invoke("Trying a backup link for this channel")
        return true
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('?').let {
        // Hide Xtream username/password in the log.
        val parts = it.split('/')
        if (parts.size >= 4) parts.first() + "/…/" + parts.last() else it
    }

    /** Shows the "can't play" message (for a film whose server couldn't be found again). */
    fun fail(message: String) {
        reconnecting = false
        error = message
    }

    /**
     * A film is about to give up: return true to take over (Plex finds the server again and carries
     * on from [positionMs]) instead of showing "Lost connection".
     */
    var onGivingUp: ((positionMs: Long) -> Boolean)? = null

    /**
     * A film whose link belongs to a session on its server (Silo), which can close it – while it's
     * paused, say: asked for a new link when this one stops answering. It answers with [renewed] or
     * [notRenewed]. Set after [play], for that film only.
     */
    var onLinkLost: ((positionMs: Long) -> Unit)? = null
    /** The link stopped answering while the film was paused: a new one's asked for on play. */
    private var lostWhilePaused = false
    /** A new link's been asked for since it last played, because this one sent something unreadable. */
    private var unreadableLink = false

    /** The film carries on from [positionMs] at its new address (still paused, if it is by now). */
    fun renewed(newUrl: String, positionMs: Long) {
        if (url == null) return
        handler.removeCallbacksAndMessages(null)
        url = newUrl
        useHls = false
        triedHls = false
        lostWhilePaused = false
        error = null
        load(positionMs, start = player.playWhenReady)
        if (!player.playWhenReady) reconnecting = false
    }

    /** No new link to be had just now: tries again in a while, like any lost connection. */
    fun notRenewed() {
        if (url == null) return
        if (!player.playWhenReady) {
            reconnecting = false
            lostWhilePaused = true
        } else scheduleReconnect()
    }

    private fun askForNewLink(): Boolean {
        val ask = onLinkLost ?: return false
        if (live) return false
        lostWhilePaused = false
        reconnecting = true
        AppLog.info("Asking the server for a new link")
        ask(player.currentPosition)
        return true
    }

    /** The film asked for last has played at all. */
    var started = false; private set
    fun expectStart() { started = false }

    /** A film that hasn't played at all won't: return true to play it from somewhere else. */
    var onNeverStarted: (() -> Boolean)? = null
    private fun neverStarts(): Boolean = !live && !started && altIndex >= alternates.size && onNeverStarted?.invoke() == true

    /** [refused]: the server answered, but wouldn't give the stream (so the same link won't work again). */
    private fun scheduleReconnect(refused: Boolean = false) {
        // Live: about a minute. Films keep trying for about 3 minutes.
        val delays = if (live) longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
        else longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000, 30_000, 30_000, 30_000, 30_000)
        // Live TV moves to a backup after one failed reconnect; films and catch-up keep trying a while.
        if (retries == (if (live) 1 else 3) && tryAlternate()) return
        // Not a moment of it yet, and it's somewhere else too: no point waiting minutes for it.
        if (retries >= 2 && neverStarts()) return
        if (retries >= delays.size) {
            reconnecting = false
            if (tryAlternate()) return
            AppLog.warn("Gave up reconnecting: ${url?.let { short(it) }}")
            if (!live && onGivingUp?.invoke(player.currentPosition) == true) return
            error = "Lost connection to this stream"
            return
        }
        if (retries == 0) url?.let { AppLog.info("Reconnecting: ${short(it)}") }
        if (live) reportTrouble()
        reconnecting = true
        val delay = delays[retries]
        // The same link once (it may only be the Wi-Fi), then a new one if its server gives them.
        val newLink = !live && onLinkLost != null && (refused || retries > 0)
        val wait = if (refused && newLink && retries == 0) 0L else delay
        retries++
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (url != null && !(newLink && askForNewLink())) load(if (live) 0L else player.currentPosition)
        }, wait)
    }

    companion object {
        private const val STALL_MS = 8_000L
        /** A film "loading" this long, with a lower quality to try, steps down. */
        private const val FILM_STALL_MS = 20_000L
        private const val MB = 1024 * 1024

        /** The main player's buffer for a [heapBytes] Java heap: a sixth of it, 24–128 MB (Lite: 48 MB at most). */
        fun bufferFor(heapBytes: Long, lite: Boolean): Int =
            (heapBytes / 6).coerceIn(24L * MB, (if (lite) 48L else 128L) * MB).toInt()

        /** The standby player's (the next channel, ready to swap in): a sixteenth, 8–32 MB (Lite: 16 MB at most). */
        fun standbyBufferFor(heapBytes: Long, lite: Boolean): Int =
            (heapBytes / 16).coerceIn(8L * MB, (if (lite) 16L else 32L) * MB).toInt()
    }

    // ---------------- Timeshift ----------------

    /** Where in real time the picture is when watching timeshifted TV. */
    val playedWall: Long
        get() = if (ts != null && player.playbackState != Player.STATE_IDLE) tsSegmentStartWall + player.currentPosition
        else pausedAtWall

    /** How far behind live you are (0 when watching live). */
    fun behindLiveMs(): Long = if (ts == null) 0L else (System.currentTimeMillis() - playedWall).coerceAtLeast(0L)

    /** Pause live TV: the stream switches to recording into a file so nothing is missed. */
    private fun pauseLive() {
        endPriming()
        val u = url
        val dir = timeshiftDir()
        if (u == null || dir == null) {
            player.pause()
            return
        }
        val session = TimeshiftSession(u, File(dir, "timeshift.ts"))
        handler.removeCallbacksAndMessages(null)
        releaseStandby()
        player.playWhenReady = false
        // One provider connection: the player lets go of it and the recorder takes over.
        player.stop()
        if (!session.start()) {
            // No room on storage – fall back to a plain pause (reconnects on resume).
            return
        }
        ts = session
        timeshiftActive = true
        pausedAtWall = System.currentTimeMillis()
    }

    private fun playTimeshiftFrom(wall: Long) {
        val session = ts ?: return
        val offset = session.offsetFor(wall)
        tsSegmentStartWall = session.wallFor(offset)
        val factory = DataSource.Factory { GrowingFileDataSource(session.file, offset, { session.recording }) }
        val source = ProgressiveMediaSource.Factory(factory, PlayerFactory.extractors(compatTs))
            .createMediaSource(MediaItem.fromUri(Uri.fromFile(session.file)))
        player.setMediaSource(source)
        player.prepare()
        player.play()
    }

    private fun stopTimeshift() {
        ts?.stop()
        ts = null
        timeshiftActive = false
    }

    // ---------------- Pause & seek ----------------

    val canSeek: Boolean get() = ts != null || player.isCurrentMediaItemSeekable
    val positionMs: Long get() = player.currentPosition
    val durationMs: Long get() = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L

    fun togglePause() {
        if (priming) {
            resume()
            return
        }
        if (live && url != null) {
            val session = ts
            when {
                session == null && player.playWhenReady -> pauseLive()
                session == null -> resume()
                player.playbackState == Player.STATE_IDLE -> playTimeshiftFrom(pausedAtWall)
                player.playWhenReady -> {
                    pausedAtWall = playedWall
                    player.pause()
                }
                else -> player.play()
            }
            return
        }
        if (player.playWhenReady) player.pause() else resume()
    }

    fun pause() {
        if (priming) {
            endPriming()
            player.play()
        }
        if (!isPaused) togglePause()
    }

    fun resume() {
        if (priming) {
            endPriming()
            player.play()
            return
        }
        if (ts != null) {
            if (player.playbackState == Player.STATE_IDLE) playTimeshiftFrom(pausedAtWall) else player.play()
            return
        }
        if (player.playbackState == Player.STATE_IDLE && url != null) {
            if (live) {
                // Reconnecting after a plain pause: a fresh start, not one already "frozen".
                retries = 0
                stalls = 0
                stuckSince = 0L
                lastPosition = -1L
            }
            player.playWhenReady = true
            if (lostWhilePaused) {
                retries = 0
                error = null
                if (askForNewLink()) return
            }
            load(if (live) 0L else player.currentPosition)
        } else {
            player.play()
        }
    }

    /** Seeks: within timeshift, on-demand, catch-up and HLS live with a DVR window. */
    fun seekBy(deltaMs: Long): Boolean {
        val session = ts
        if (session != null) {
            val from = if (player.playbackState == Player.STATE_IDLE) pausedAtWall else playedWall
            val target = (from + deltaMs).coerceAtLeast(session.startWall)
            if (target >= session.newestWall - 3_000) {
                goLive()
            } else {
                val wasPlaying = player.playbackState == Player.STATE_IDLE || player.playWhenReady
                playTimeshiftFrom(target)
                if (!wasPlaying) {
                    player.pause()
                    pausedAtWall = target
                }
            }
            return true
        }
        if (!player.isCurrentMediaItemSeekable) return false
        var target = (player.currentPosition + deltaMs).coerceAtLeast(0L)
        val d = durationMs
        if (d > 0) target = target.coerceAtMost(d - 1_000)
        player.seekTo(target)
        return true
    }

    fun seekTo(positionMs: Long) = player.seekTo(positionMs.coerceAtLeast(0L))

    fun goLive() {
        val session = ts
        if (session != null) {
            // Back to live: start the channel afresh, as if it had just been picked (a leftover
            // "frozen" count or backup link used to leave it buffering for ever).
            stopTimeshift()
            handler.removeCallbacksAndMessages(null)
            stallHandler.removeCallbacks(stallCheck)
            endPriming()
            retries = 0
            stalls = 0
            stuckSince = 0L
            lastPosition = -1L
            useHls = false
            triedHls = false
            player.stop()
            isBuffering = true
            // One-connection accounts: wait (up to 3 s) for the recorder to let go of the stream
            // first, or the provider turns the new connection away.
            val started = SystemClock.uptimeMillis()
            val reconnect = object : Runnable {
                override fun run() {
                    if (url == null || ts != null) return
                    if (!session.finished && SystemClock.uptimeMillis() - started < 3_000) {
                        handler.postDelayed(this, 150)
                        return
                    }
                    player.playWhenReady = true
                    load(0L)
                }
            }
            handler.postDelayed(reconnect, 250)
            return
        }
        player.seekToDefaultPosition()
        player.play()
    }

    // ---------------- Tracks ----------------

    /**
     * The audio or subtitle tracks in what's playing. With [includeUnsupported], tracks this TV
     * can't decode are listed too (so you can see they exist), marked as not supported.
     */
    fun tracks(type: Int, includeUnsupported: Boolean = false): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        for (g in player.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                val ok = g.isTrackSupported(i)
                if (!ok && !includeUnsupported) continue
                out += TrackOption(describe(g.getTrackFormat(i), out.size + 1, type), g, i, g.isTrackSelected(i), ok)
            }
        }
        return out
    }

    fun selectTrack(option: TrackOption, type: Int) {
        val g = option.group ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, option.index))
            .build()
    }

    /** Subtitles on, in [language] if there's a choice (for a series you always watch with them). */
    fun subtitlesOn(language: String?) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(language)
            .build()
    }

    /** A subtitle file has been added to what's playing (it goes when something else starts). */
    val hasSubtitleFile: Boolean get() = extraSubtitle != null

    fun subtitlesOff() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    val subtitlesDisabled: Boolean
        get() = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes

    private fun describe(f: Format, n: Int, type: Int): String {
        val language = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
            Locale(code).displayLanguage.ifBlank { code }
        }
        val name = f.label ?: language ?: "Track $n"
        val extra = if (type == C.TRACK_TYPE_AUDIO) {
            listOfNotNull(codecName(f.sampleMimeType), channelLayout(f.channelCount)).joinToString(" ")
        } else ""
        return if (extra.isEmpty()) name else "$name  ($extra)"
    }

    // ---------------- Stream info ----------------

    /** Bytes downloaded so far by the player on screen (for a channel's real data rate). */
    @Volatile var bytesLoaded = 0L
        private set

    /** The picture size of what's on screen (width, height), once it's known. */
    fun videoSize(): Pair<Int, Int>? = player.videoFormat?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width to it.height }

    /** What the stream on screen uses (video + sound), in Mbps, when the stream says. */
    fun bitrateMbps(): Double? {
        fun rate(f: Format?): Int = f?.let { listOf(it.bitrate, it.averageBitrate, it.peakBitrate).firstOrNull { b -> b > 0 } } ?: 0
        val v = rate(player.videoFormat)
        if (v <= 0) return null
        return (v + rate(player.audioFormat)) / 1e6
    }

    fun streamInfo(): List<String> {
        val lines = ArrayList<String>()
        player.videoFormat?.let { f ->
            val parts = listOfNotNull(
                if (f.width > 0 && f.height > 0) "${f.width}×${f.height}" else null,
                if (f.frameRate > 0f) String.format(Locale.US, "%.0f fps", f.frameRate) else null,
                codecName(f.sampleMimeType),
                bitrate(f),
            )
            if (parts.isNotEmpty()) lines += "Video  " + parts.joinToString("  ·  ")
        }
        player.audioFormat?.let { f ->
            val parts = listOfNotNull(
                codecName(f.sampleMimeType),
                channelLayout(f.channelCount),
                if (f.sampleRate > 0) "${f.sampleRate / 1000} kHz" else null,
                bitrate(f),
            )
            if (parts.isNotEmpty()) lines += "Audio  " + parts.joinToString("  ·  ")
        }
        player.videoDecoderCounters?.let { c ->
            c.ensureUpdated()
            lines += "Frames  ${c.renderedOutputBufferCount} shown · ${c.droppedBufferCount} dropped · ${c.skippedOutputBufferCount} skipped"
        }
        videoDecoder?.let { lines += "Video decoder  $it" }
        audioDecoder?.let { lines += "Audio decoder  $it" }
        lines += "Buffered  ${player.totalBufferedDuration / 1000} s"
        if (useHls) lines += "Playing as HLS"
        if (ts != null) lines += "Timeshift  ${behindLiveMs() / 1000} s behind live"
        if (volumeDb != 0) lines += "Volume level  ${VolumeLevels.label(volumeDb)}"
        if (quality != "auto") lines += "Picture quality  " + (if (quality == "best") "Best" else "Data saver (SD)")
        if (cushionMs > 0) lines += "Start-up cushion  ${cushionMs / 1000} s (this channel has dropped out lately)"
        if (fastSwitch) lines += "Fast switching on" + (standbyUrl?.let { " (next channel ready)" } ?: "")
        return lines
    }

    private fun bitrate(f: Format): String? {
        val b = listOf(f.bitrate, f.averageBitrate, f.peakBitrate).firstOrNull { it > 0 } ?: return null
        return if (b >= 1_000_000) String.format(Locale.US, "%.1f Mbps", b / 1_000_000f) else "${b / 1000} kbps"
    }

    private fun codecName(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_H265 -> "HEVC"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        MimeTypes.AUDIO_E_AC3 -> "Dolby Digital+"
        MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2 -> "MPEG audio"
        MimeTypes.AUDIO_OPUS -> "Opus"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    private fun channelLayout(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "mono"
        count == 2 -> "stereo"
        count == 6 -> "5.1"
        count == 8 -> "7.1"
        else -> "$count ch"
    }

    /** Lets the TV switch frame rate when it can do so without a blank screen (see also display-mode matching). */
    private var seamlessFps = false
    private var audioLang: String? = null
    private var subtitleLang: String? = null
    private var describe = false

    /** Preferred sound and subtitle languages ("en", …; null = the stream's default). */
    fun setLanguages(audio: String?, subtitles: String?, audioDescription: Boolean = describe) {
        audioLang = audio
        subtitleLang = subtitles
        describe = audioDescription
        listOfNotNull(primary, standby).forEach { applyLanguages(it) }
    }

    private fun applyLanguages(p: ExoPlayer) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(audioLang)
            .setPreferredTextLanguage(subtitleLang)
            .setPreferredAudioRoleFlags(if (describe) C.ROLE_FLAG_DESCRIBES_VIDEO else 0)
            .build()
    }

    fun setSeamlessFrameRate(on: Boolean) {
        seamlessFps = on
        val strategy = if (on) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        listOfNotNull(primary, standby).forEach { it.videoChangeFrameRateStrategy = strategy }
    }

    /** Adds a subtitle file (.srt, .vtt or .ass) to the film/episode on screen and switches it on. */
    fun addSubtitleFile(file: File, language: String) {
        if (url == null || live) return
        val mime = when (file.extension.lowercase()) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        extraSubtitle = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(mime)
            .setLanguage(language)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(language)
            .build()
        val pos = player.currentPosition
        load(pos)
    }

    fun release() {
        com.titanejstudios.tuner.data.MemoryWatch.onShortOfRoom -= letGoOfStandby
        endPriming()
        boost.release()
        nightMode.release()
        handler.removeCallbacksAndMessages(null)
        stallHandler.removeCallbacks(watchdog)
        stallHandler.removeCallbacks(stallCheck)
        stopTimeshift()
        session?.release()
        listOfNotNull(primary, standby, player).distinct().forEach { it.release() }
    }
}
