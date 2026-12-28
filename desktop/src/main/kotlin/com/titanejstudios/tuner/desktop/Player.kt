package com.titanejstudios.tuner.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.sun.jna.NativeLibrary
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.component.EmbeddedMediaPlayerComponent
import java.io.File

/**
 * Video, using VLC's engine. The Windows installer carries its own copy (libvlc and its plugins);
 * the Steam Deck (Linux) version does too;
 * without it (Mac, or a build made without it) an installed VLC is used.
 */
class Player {
    /** False when no VLC engine could be found. Loaded in the background at start (see [warmUp]). */
    val available: Boolean by lazy {
        val t = System.currentTimeMillis()
        findVlc().also { com.titanejstudios.tuner.data.AppLog.info("VLC engine found: $it (${System.currentTimeMillis() - t} ms)") }
    }

    /**
     * True once the video player is made. Until then screens show "Starting the video player…"
     * rather than waiting – making it (loading VLC and its plugins) can take several seconds.
     */
    var ready by androidx.compose.runtime.mutableStateOf(false)
        private set

    /** VLC's engine (the slow part: it loads every plugin), made in the background at start. */
    @Volatile
    var factory: uk.co.caprica.vlcj.factory.MediaPlayerFactory? = null
        private set

    /** Loads VLC's engine off the main thread, so the window opens straight away and Live TV is quick. */
    fun warmUp() {
        Thread({
            runCatching {
                if (!available) return@runCatching
                val t = System.currentTimeMillis()
                factory = uk.co.caprica.vlcj.factory.MediaPlayerFactory("--quiet", "--intf=dummy", "--no-snapshot-preview", "--no-video-title-show")
                com.titanejstudios.tuner.data.AppLog.info("VLC ready (${System.currentTimeMillis() - t} ms)")
                // The video window itself is a Swing component: made on Swing's thread, which is quick now.
                javax.swing.SwingUtilities.invokeLater {
                    runCatching { component }
                    ready = true
                    pending?.let { (u, s) -> pending = null; play(u, s) }
                }
            }.onFailure {
                com.titanejstudios.tuner.data.AppLog.warn("VLC warm-up failed", it)
                javax.swing.SwingUtilities.invokeLater { ready = true }
            }
        }, "vlc-warm-up").apply { isDaemon = true }.start()
    }

    val component: EmbeddedMediaPlayerComponent? get() = componentLazy.value

    private val componentLazy = lazy {
        if (!available) null else runCatching {
            val f = factory
            (if (f != null) EmbeddedMediaPlayerComponent(f, null, null, null, null) else EmbeddedMediaPlayerComponent()).apply {
                // Keys stay with Flicker (Space, arrows, F11), not the video.
                isFocusable = false
                videoSurfaceComponent().isFocusable = false
                attach(this)
            }
        }.onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't start VLC", it) }.getOrNull()
    }

    // What to do at the end of a film and on a double-click, hooked up once the video exists
    // (it's made the first time something plays, so starting Flicker stays quick).
    private var finishedCb: (() -> Unit)? = null
    private var failedCb: (() -> Unit)? = null

    /** What was asked for last has moved at all. */
    @Volatile var hasPlayed = false; private set
    /** Where the picture last was (VLC forgets once it stops). */
    @Volatile var lastTimeMs = 0L; private set
    private var doubleClickCb: (() -> Unit)? = null

    private fun attach(c: EmbeddedMediaPlayerComponent) {
        c.mediaPlayer().events().addMediaPlayerEventListener(object : uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter() {
            override fun finished(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                javax.swing.SwingUtilities.invokeLater { finishedCb?.invoke() }
            }

            override fun error(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                javax.swing.SwingUtilities.invokeLater { failedCb?.invoke() }
            }

            // The first picture of a channel (for "Changing channel" in Speed on this PC).
            override fun videoOutput(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?, newCount: Int) {
                if (newCount > 0) {
                    PcSpeed.end(PcSpeed.ZAP)
                    lastPictureAt = System.currentTimeMillis()
                    javax.swing.SwingUtilities.invokeLater { pictureArrived() }
                }
            }

            // The video's moving (after pressing play): the paused picture can go.
            override fun timeChanged(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?, newTime: Long) {
                lastPictureAt = System.currentTimeMillis()
                if (newTime > 0) {
                    hasPlayed = true
                    lastTimeMs = newTime
                }
                if (resuming) javax.swing.SwingUtilities.invokeLater { pictureArrived() }
            }
        })
        c.videoSurfaceComponent().addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 2) javax.swing.SwingUtilities.invokeLater { doubleClickCb?.invoke() }
            }
        })
    }

    /** Double-click on the video (full screen). */
    fun onDoubleClick(block: () -> Unit) {
        doubleClickCb = block
    }

    private fun findVlc(): Boolean {
        // compose.application.resources.dir is where the installer puts resources/windows.
        val res = System.getProperty("compose.application.resources.dir")?.let { File(it, "vlc") }
        if (res != null && File(res, "libvlc.dll").exists()) {
            com.titanejstudios.tuner.data.AppLog.info("Using the VLC engine in ${res.absolutePath}")
            runCatching {
                NativeLibrary.addSearchPath("libvlc", res.absolutePath)
                NativeLibrary.addSearchPath("libvlccore", res.absolutePath)
                // libvlc.dll needs libvlccore.dll loaded first (Windows won't look next to it).
                NativeLibrary.getInstance("libvlccore")
                NativeLibrary.getInstance("libvlc")
                return true
            }.onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't load the built-in VLC engine", it) }
        }
        if (res != null && PcSystem.isLinux && PcSystem.loadBundledVlc(res)) return true
        return runCatching { NativeDiscovery().discover() }.getOrDefault(false)
    }

    private fun player() = if (ready) component?.mediaPlayer() else null

    /** Plays [url]; [startMs] jumps there once it's going (films you're part way through). */
    fun play(url: String, startMs: Long = 0L, keepFrame: Boolean = false) {
        if (keepFrame && frozenFrame != null) holdFrameUntilPlaying() else unfreeze()
        lastUrl = url
        hasPlayed = false
        lastTimeMs = 0L
        // Still warming up: start it as soon as the player's ready (rather than freezing the window).
        // …or the picture isn't on screen yet (you clicked a channel on another page and Live TV is
        // still opening): VLC can't draw into a window that isn't there, so wait for it.
        if (!ready || component?.isDisplayable != true) {
            pending = url to startMs
            pendingKeepFrame = keepFrame
            if (ready) waitForScreen()
            return
        }
        val opts = mutableListOf(":network-caching=1500", ":http-reconnect")
        if (deinterlace) opts += listOf(":deinterlace=1", ":deinterlace-mode=yadif")
        // Sound filters: even out loud and quiet channels, and night mode (quiet bangs, louder voices).
        val filters = listOfNotNull(if (normalise) "normvol" else null, if (nightMode) "compressor" else null)
        if (filters.isNotEmpty()) opts += ":audio-filter=" + filters.joinToString(":")
        if (normalise) opts += ":norm-max-level=1.5"
        if (nightMode) opts += listOf(":compressor-ratio=8", ":compressor-threshold=-24", ":compressor-makeup-gain=10")
        if (subtitleScale != 100) opts += ":sub-text-scale=$subtitleScale"
        opts += subtitleLookOptions()
        if (startMs > 0) opts += ":start-time=${startMs / 1000}"
        // A file on this PC (live TV paused and recorded): a short wait is plenty, so it starts quickly.
        if (url.startsWith("file:")) opts += ":file-caching=300"
        // Listen only: the picture isn't decoded at all (much less work for a laptop).
        if (audioOnly) opts += ":no-video"
        runCatching { player()?.media()?.play(PcSystem.mediaAddress(url), *opts.toTypedArray()) }
            .onFailure { com.titanejstudios.tuner.data.AppLog.warn("Couldn't start playing", it) }
        applySoundTweaks()
    }

    private var screenTimer: javax.swing.Timer? = null

    /** Checks every tenth of a second until the picture's on screen, then starts what was asked for. */
    private fun waitForScreen() {
        if (screenTimer != null) return
        screenTimer = javax.swing.Timer(100) {
            val p = pending
            if (p == null) {
                screenTimer?.stop()
                screenTimer = null
            } else if (component?.isDisplayable == true) {
                screenTimer?.stop()
                screenTimer = null
                pending = null
                play(p.first, p.second, pendingKeepFrame)
            }
        }.apply { start() }
    }

    /** Night mode: quiet explosions and louder voices (a compressor). Takes effect on the next start. */
    var nightMode = false
    /** Clearer speech: lifts the voice frequencies and turns the rumble down (an equaliser). */
    var clearSpeech = false
    /** Subtitle size, percent of normal. */
    var subtitleScale = 100
    /** Subtitle looks, as on the TV (take effect on the next start). */
    var subBox = false
    var subLight = false
    var subYellow = false
    var subBold = false
    var subRaised = false

    /** VLC's text options for the looks above. */
    private fun subtitleLookOptions(): List<String> = buildList {
        val pale = subBox && subLight
        val colour = when {
            pale -> 0x111111
            subYellow -> 0xFFE14D
            else -> 0xFFFFFF
        }
        add(":freetype-color=$colour")
        if (subBold) add(":freetype-bold")
        if (subBox) {
            add(":freetype-background-opacity=210")
            add(":freetype-background-color=" + (if (pale) 0xF0F0F0 else 0x000000))
            add(":freetype-outline-thickness=0")
        }
        if (subRaised) add(":sub-margin=140")
    }

    /** Subtitle timing (+ later, − earlier), for what's playing now. */
    fun setSubtitleDelay(ms: Long) {
        runCatching { player()?.subpictures()?.setDelay(ms * 1000L) }
    }
    /** Sound timing (lip sync): + plays the sound later, − earlier. */
    var audioDelayMs = 0L

    /** Clearer speech and lip sync, applied to whatever's playing now. */
    fun applySoundTweaks() {
        val p = player() ?: return
        runCatching { p.audio().setDelay(audioDelayMs * 1000L) }
        runCatching {
            val f = factory
            if (!clearSpeech || f == null) p.audio().setEqualizer(null)
            else {
                val eq = f.equalizer().newEqualizer()
                val bands = f.equalizer().bands()
                bands.forEachIndexed { i, hz ->
                    val gain = when {
                        hz < 150f -> -6f
                        hz < 400f -> -2f
                        hz in 900f..4500f -> 6f
                        hz > 9000f -> -1f
                        else -> 1f
                    }
                    eq.setAmp(i, gain)
                }
                p.audio().setEqualizer(eq)
            }
        }
    }

    /** Adds a downloaded subtitle file to what's playing and shows it. */
    fun addSubtitleFile(file: java.io.File): Boolean = runCatching { player()?.subpictures()?.setSubTitleFile(file) == true }.getOrDefault(false)

    /** Paused by you (not just buffering). */
    val isPaused: Boolean get() = player()?.status()?.state() == uk.co.caprica.vlcj.player.base.State.PAUSED

    /**
     * The picture when you paused: shown (with the pause screen over it) instead of the video,
     * because VLC's own window can't have Flicker's controls drawn on top of it – and on live TV the
     * stream stops while it's recorded, which used to leave a black screen.
     */
    var frozenFrame by androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
        private set

    /** Takes the picture now on screen for [frozenFrame]. */
    fun freezeFrame() {
        frozenFrame = runCatching {
            player()?.snapshots()?.get()?.toComposeImageBitmap()
        }.getOrNull() ?: frozenFrame ?: blankFrame
    }

    /** Back to the moving picture. */
    fun unfreeze() {
        frozenFrame = null
    }

    /** No picture to keep (nothing had played yet): a plain dark one, so the pause screen still shows. */
    private val blankFrame: androidx.compose.ui.graphics.ImageBitmap by lazy {
        java.awt.image.BufferedImage(16, 9, java.awt.image.BufferedImage.TYPE_INT_RGB).toComposeImageBitmap()
    }

    fun pause() {
        player()?.controls()?.setPause(true)
        freezeFrame()
    }

    fun resume() {
        if (frozenFrame != null && isPaused) holdFrameUntilPlaying() else unfreeze()
        player()?.controls()?.setPause(false)
    }

    /**
     * True between pressing play and the video moving again: the paused picture stays (with
     * "Resuming…") rather than a black screen while VLC gets going.
     */
    var resuming by androidx.compose.runtime.mutableStateOf(false)
        private set

    @Volatile
    private var lastPictureAt = 0L
    private var resumeTimer: javax.swing.Timer? = null

    private fun holdFrameUntilPlaying() {
        resuming = true
        lastPictureAt = 0L
        resumeTimer?.stop()
        // Never stuck on the still picture: after 10 seconds show whatever VLC has.
        resumeTimer = javax.swing.Timer(10_000) { pictureArrived() }.apply { isRepeats = false; start() }
    }

    private fun pictureArrived() {
        if (!resuming) return
        resuming = false
        resumeTimer?.stop()
        resumeTimer = null
        frozenFrame = null
    }

    /** True when a picture has come through since [sinceMs]. */
    fun pictureSince(sinceMs: Long): Boolean = lastPictureAt >= sinceMs

    /**
     * After the video moves (full screen, back again, the other screen): waits until the new place
     * is really on screen and has settled, then starts it again there. If there's still no picture
     * 3 seconds later, it tries once more.
     */
    fun restartWhenShown() {
        moveTimer?.stop()
        var lastSize: java.awt.Dimension? = null
        var steady = 0
        var waited = 0
        moveTimer = javax.swing.Timer(100) {
            waited += 100
            val c = component
            val size = c?.takeIf { it.isShowing }?.size
            if (size != null && size.width > 8 && size.height > 8 && size == lastSize) steady++ else steady = 0
            lastSize = size
            if (steady >= 2 || waited >= 3_000) {
                moveTimer?.stop()
                moveTimer = null
                val started = System.currentTimeMillis()
                restart()
                javax.swing.Timer(3_000) {
                    if (lastUrl != null && !pictureSince(started) && frozenFrame == null) {
                        com.titanejstudios.tuner.data.AppLog.info("No picture after moving the video: starting it again")
                        restart()
                    }
                }.apply { isRepeats = false; start() }
            }
        }.apply { start() }
    }

    private var moveTimer: javax.swing.Timer? = null

    /** "Stream info": picture size, codecs and sound. */
    fun streamInfo(): List<String> = runCatching {
        val p = player() ?: return@runCatching emptyList<String>()
        val out = ArrayList<String>()
        p.video().videoDimension()?.let { out += "Picture: ${it.width} × ${it.height}" }
        val info = p.media().info()
        info?.videoTracks()?.firstOrNull()?.let { t -> out += "Video: ${t.codecName() ?: t.codecDescription() ?: "?"}" }
        info?.audioTracks()?.firstOrNull()?.let { t -> out += "Sound: ${t.codecName() ?: t.codecDescription() ?: "?"}, ${t.channels()} channels, ${t.rate()} Hz" }
        lastUrl?.let { out += "From: " + it.substringBefore('?').let { u -> if (u.length > 70) "…" + u.takeLast(68) else u } }
        out
    }.getOrDefault(emptyList())

    /** [keepFrame]: pausing live TV stops the stream, but the paused picture stays on screen. */
    fun stop(keepFrame: Boolean = false) {
        lastUrl = null
        pending = null
        if (!keepFrame) unfreeze()
        if (resuming) {
            resuming = false
            resumeTimer?.stop()
        }
        player()?.controls()?.stop()
    }

    /** Something asked to play before the player was ready. */
    private var pending: Pair<String, Long>? = null
    private var pendingKeepFrame = false

    /** What's playing (null when stopped). */
    var lastUrl: String? = null
        private set

    /**
     * Starts the same thing again from where it was – after the video moves window (the mini
     * player), VLC needs to be given the new place to draw.
     */
    fun restart() {
        val url = lastUrl ?: return
        val pos = if (durationMs > 0) positionMs else 0L
        player()?.controls()?.stop()
        play(url, pos)
    }

    val isMuted: Boolean get() = player()?.audio()?.isMute == true

    /** Listen only: sound without the picture (see the 🎧 button). */
    var audioOnly = false

    /** Tidy up interlaced pictures (old SD channels). */
    var deinterlace = true

    /** Evens out loud and quiet channels. */
    var normalise = false

    // ---- Picture and sound (Settings on the player) ----

    /** (id, name) of each sound track and the one playing. */
    fun audioTracks(): List<Pair<Int, String>> =
        runCatching { player()?.audio()?.trackDescriptions()?.map { it.id() to (it.description() ?: "Track ${it.id()}") } }.getOrNull().orEmpty()

    val audioTrack: Int get() = runCatching { player()?.audio()?.track() }.getOrNull() ?: -1

    fun setAudioTrack(id: Int) {
        player()?.audio()?.setTrack(id)
    }

    /** Subtitles (-1 is "off"). */
    fun subtitleTracks(): List<Pair<Int, String>> =
        runCatching { player()?.subpictures()?.trackDescriptions()?.map { it.id() to (it.description() ?: "Subtitles ${it.id()}") } }.getOrNull().orEmpty()

    val subtitleTrack: Int get() = runCatching { player()?.subpictures()?.track() }.getOrNull() ?: -1

    fun setSubtitleTrack(id: Int) {
        player()?.subpictures()?.setTrack(id)
    }

    /** "Fit" (null), "Fill" (crop to the window's shape) or a fixed shape like "16:9" / "4:3". */
    fun setShape(shape: String?) {
        val v = player()?.video() ?: return
        when (shape) {
            null -> {
                v.setAspectRatio(null)
                v.setCropGeometry(null)
            }
            "Fill" -> {
                val c = component
                val ratio = if (c != null && c.height > 0) "${c.width}:${c.height}" else "16:9"
                v.setAspectRatio(null)
                v.setCropGeometry(ratio)
            }
            else -> {
                v.setCropGeometry(null)
                v.setAspectRatio(shape)
            }
        }
    }

    fun setSpeed(rate: Float) {
        player()?.controls()?.setRate(rate)
    }

    fun togglePause() {
        if (isPaused || frozenFrame != null) resume() else pause()
    }

    val isPlaying: Boolean get() = player()?.status()?.isPlaying == true

    /** Where it's got to, and how long it is (0 for live TV). */
    val positionMs: Long get() = player()?.status()?.time() ?: 0L
    val durationMs: Long get() = player()?.status()?.length() ?: 0L

    fun seekTo(ms: Long) {
        player()?.controls()?.setTime(ms.coerceAtLeast(0L))
    }

    fun skip(ms: Long) {
        player()?.controls()?.skipTime(ms)
    }

    fun setVolume(v: Int) {
        player()?.audio()?.setVolume(v.coerceIn(0, 150))
    }

    fun toggleMute() {
        player()?.audio()?.mute()
    }

    /** Called when a film or episode reaches the end. */
    fun onFinished(block: () -> Unit) {
        finishedCb = block
    }

    /** Called when VLC can't open or read what it was given. */
    fun onFailed(block: () -> Unit) {
        failedCb = block
    }

    fun release() {
        if (componentLazy.isInitialized()) runCatching { component?.release() }
    }
}
