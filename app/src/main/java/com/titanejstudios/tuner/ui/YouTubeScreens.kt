package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.openYouTubeMenu
import com.titanejstudios.tuner.closeYouTubeMenu
import com.titanejstudios.tuner.sendYouTubeToTv
import com.titanejstudios.tuner.toggleYouTubeLater
import com.titanejstudios.tuner.openYouTubeChannel
import com.titanejstudios.tuner.openYouTubePlaylist
import com.titanejstudios.tuner.openYouTubeVideo
import com.titanejstudios.tuner.likeYouTube
import com.titanejstudios.tuner.subscribeYouTube
import com.titanejstudios.tuner.cycleYouTubeSleep
import com.titanejstudios.tuner.youTubeSleepNow
import com.titanejstudios.tuner.ytSleepLabel
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.integrations.PhoneSetupServer
import com.titanejstudios.tuner.integrations.YouTube
import kotlinx.coroutines.delay
import android.view.KeyEvent as AndroidKey

// ---------------- The player ----------------

/**
 * A YouTube video full screen, in YouTube's own embedded player. Remote: OK play/pause,
 * ◀ ▶ 10 seconds, BACK closes. Phone: tap to pause or play, double-tap a side to skip.
 */
@Composable
fun YouTubePlayerScreen(vm: TunerViewModel) {
    val video = vm.ytVideo
    if (video == null) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val context = LocalContext.current
    // Fresh for each video (⏭ Next changes the video without leaving this screen).
    var player by remember(video.id) { mutableStateOf<YouTubePlayer?>(null) }
    var playing by remember(video.id) { mutableStateOf(false) }
    var position by remember(video.id) { mutableFloatStateOf(0f) }
    var length by remember(video.id) { mutableFloatStateOf(0f) }
    // ◀ ▶ pressed: where it will jump to (presses add up; it jumps once you stop), with a preview.
    var pendingSeek by remember(video.id) { mutableStateOf<Float?>(null) }
    var seekToken by remember { mutableIntStateOf(0) }
    var showBar by remember { mutableStateOf(true) }
    var barToken by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    fun poke() {
        showBar = true
        barToken++
    }
    // Plan B: YouTube's own embed page, loaded directly with Flicker named as the referrer.
    // Also plan A on sticks that need smoother playback but whose web viewer is too old to add it
    // to the usual player (the plain page gets it added as it loads).
    var plainPage by remember(video.id) {
        mutableStateOf(com.titanejstudios.tuner.integrations.YouTubeSmooth.needed && !com.titanejstudios.tuner.integrations.YouTubeSmooth.canAddToFrames)
    }
    // Neither way worked: say why, and offer the YouTube app (only if you ask – it has its own sign-in).
    var failed by remember(video.id) { mutableStateOf<String?>(null) }
    val web = remember(video.id) { mutableStateOf<WebView?>(null) }
    fun js(code: String) {
        web.value?.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v)return '';$code})()", null)
    }
    fun toggle() {
        if (plainPage) {
            js("if(v.paused)v.play();else v.pause();return '';")
            poke()
            return
        }
        val p = player ?: return
        if (playing) p.pause() else p.play()
        poke()
    }
    // Chapters (from the description) and sponsor parts to skip (SponsorBlock).
    var chapters by remember(video.id) { mutableStateOf<List<YouTube.Chapter>>(emptyList()) }
    var segments by remember(video.id) { mutableStateOf<List<YouTube.Segment>>(emptyList()) }
    val skipped = remember(video.id) { HashSet<Float>() }
    LaunchedEffect(video.id) {
        val (c, sg) = vm.youtube.extras(video.id)
        chapters = c
        segments = sg
    }
    fun chapterAt(t: Float): Int = chapters.indexOfLast { it.start <= t + 0.5f }
    // ▼ (or the ⋯ button on a phone): the options row along the bottom.
    var optionsOpen by remember { mutableStateOf(false) }
    val optionsFocus = remember { FocusRequester() }
    // ▼ again: into the rows of videos under the buttons.
    var browsing by remember(video.id) { mutableStateOf(false) }
    var inRows by remember { mutableStateOf(false) }
    val rowsRestorer = rememberFocusRestorer()
    // The hold-OK menu closed: back on the video it was for (or the buttons, if that's gone).
    var menuWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(vm.ytMenu != null) {
        if (menuWasOpen && vm.ytMenu == null && optionsOpen) {
            delay(40)
            rowsRestorer.restore()
            delay(150)
            if (!inRows) {
                browsing = false
                runCatching { optionsFocus.requestFocus() }
            }
        }
        menuWasOpen = vm.ytMenu != null
    }
    // Another video picked from the rows: back to just the picture, with the remote on the player.
    LaunchedEffect(video.id) {
        optionsOpen = false
        delay(80)
        runCatching { focus.requestFocus() }
        if (!vm.youTubeApprovedOnly) vm.youtube.loadRating(video, vm.activeProfile.kids)
    }
    var speed by remember(video.id) { mutableFloatStateOf(1f) }
    fun changeSpeed(x: Float) {
        speed = x
        if (plainPage) js("v.playbackRate=$x;return '';")
        else player?.setPlaybackRate(
            when (x) {
                0.5f -> PlayerConstants.PlaybackRate.RATE_0_5
                1.5f -> PlayerConstants.PlaybackRate.RATE_1_5
                2f -> PlayerConstants.PlaybackRate.RATE_2
                else -> PlayerConstants.PlaybackRate.RATE_1
            }
        )
    }
    fun seekTo(to0: Float) {
        val to = to0.coerceIn(0f, if (length > 0f) length - 1f else Float.MAX_VALUE)
        if (plainPage) js("v.currentTime=$to;return '';")
        else (player ?: return).seekTo(to)
        position = to
        poke()
    }
    fun skip(seconds: Float) = seekTo(position + seconds)
    /** ◀ ▶ on the remote: add up the presses, show where it'll land, jump once they stop. */
    fun nudge(seconds: Float) {
        val base = pendingSeek ?: position
        pendingSeek = (base + seconds).coerceIn(0f, if (length > 0f) length - 1f else Float.MAX_VALUE)
        seekToken++
        poke()
    }
    /** Next or previous chapter (back to this chapter's start if it's more than 3 seconds in). */
    fun chapterJump(dir: Int) {
        if (chapters.isEmpty()) return
        val i = chapterAt(position)
        val target = when {
            dir > 0 -> chapters.getOrNull(i + 1)
            i >= 0 && position - chapters[i].start > 3f -> chapters[i]
            else -> chapters.getOrNull(i - 1) ?: chapters.first()
        } ?: return
        seekTo(target.start)
    }
    // Sponsor parts: jump past each one once (going back into it again is allowed).
    LaunchedEffect(position, segments) {
        if (!vm.youtube.skipSponsors) return@LaunchedEffect
        val seg = segments.firstOrNull { position >= it.start && position < it.end - 0.5f && it.start !in skipped } ?: return@LaunchedEffect
        skipped += seg.start
        seekTo(seg.end)
        vm.showNotice(
            when (seg.category) {
                "selfpromo" -> "⏭ Skipped self-promotion"
                "interaction" -> "⏭ Skipped a subscribe reminder"
                else -> "⏭ Skipped the sponsor"
            }
        )
    }

    // Part-watched before: carry on from there.
    var startAt by remember(video.id) { mutableFloatStateOf(vm.youtube.resumeAt(video.id)) }
    val captions = vm.ytCaptions
    val quality = vm.youtube.quality
    // The player on screen (set just below), for switching subtitles while it plays.
    var currentView: android.view.View? = null
    // Subtitles change straight away, without reloading the video (see YouTubeCaptions).
    fun toggleCaptions() {
        vm.toggleYouTubeCaptions()
        val on = vm.ytCaptions
        if (plainPage) web.value?.let { com.titanejstudios.tuner.integrations.YouTubeCaptions.switchInPage(it, on) }
        else currentView?.let { com.titanejstudios.tuner.integrations.YouTubeCaptions.switchInPlayer(it, on) }
        vm.showNotice(if (on) "CC Subtitles on" else "CC Subtitles off")
    }
    // Quality is set as the page loads, so changing it restarts the player where it was.
    fun changeQuality() {
        startAt = position
        player = null
        speed = 1f
        vm.youtube.cycleQuality()
        vm.showNotice("Quality: " + qualityLabel(vm.youtube.quality))
    }
    // The end of the video: "Up next" (the list's next video, or more from the channel) with a countdown.
    var ended by remember(video.id) { mutableStateOf(false) }
    // What the player tells us goes to whichever video is on now (the player outlasts each video).
    val events = androidx.compose.runtime.rememberUpdatedState(
        PlayerEvents(
            ready = { p ->
                player = p
                p.loadVideo(video.id, startAt)
            },
            state = { state ->
                playing = state == PlayerConstants.PlayerState.PLAYING
                vm.youTubePlaying(playing)
                // The end: "Up next" (like YouTube's autoplay).
                if (state == PlayerConstants.PlayerState.ENDED) ended = true
            },
            second = { position = it },
            duration = { if (it > 0f) length = it },
            error = { error ->
                vm.youTubeFailed(video.id, error.name)
                when {
                    plainPage || failed != null -> Unit
                    // The owner doesn't allow other apps, or it's gone: no point trying again.
                    error == PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER ->
                        failed = vm.youTubeRefusedReason()
                    error == PlayerConstants.PlayerError.VIDEO_NOT_FOUND ->
                        failed = "This video has been removed or made private."
                    else -> {
                        player = null
                        playing = false
                        plainPage = true
                    }
                }
            },
        )
    )
    // One player for every video played here (a new one only for a quality change): the next video
    // loads into it, rather than YouTube's whole page being built again for each one – quicker on a
    // stick, and less memory taken and given back over and over.
    val core = remember(quality) { mutableStateOf<YouTubePlayer?>(null) }
    val view = remember(quality) {
        YouTubePlayerView(context).apply {
            enableAutomaticInitialization = false
            keepScreenOn = true
            // Keys go to Flicker, not the web page inside.
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            // YouTube now refuses embedded players that don't say where they are (error 152/153):
            // name the app as the origin, as version 13 of the player library does.
            val options = IFramePlayerOptions.Builder().controls(0).rel(0).ivLoadPolicy(3).ccLoadPolicy(if (captions) 1 else 0)
                .origin("https://" + context.packageName).build()
            // Lite mode (older sticks): H.264 instead of VP9/AV1, so it plays smoothly; and the quality cap.
            com.titanejstudios.tuner.integrations.YouTubeSmooth.forPlayer(this, quality)
            // Subtitles really off (YouTube otherwise remembers them being on), or on.
            com.titanejstudios.tuner.integrations.YouTubeCaptions.apply(this, captions)
            initialize(object : AbstractYouTubePlayerListener() {
                override fun onReady(youTubePlayer: YouTubePlayer) {
                    core.value = youTubePlayer
                    events.value.ready(youTubePlayer)
                }

                override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) = events.value.state(state)

                override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) = events.value.second(second)

                override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) = events.value.duration(duration)

                override fun onError(youTubePlayer: YouTubePlayer, error: PlayerConstants.PlayerError) = events.value.error(error)
            }, true, options)
        }
    }
    // The next video (⏭, Up next, or one picked from the ▼ rows): into the same player, once it's ready
    // (until then, its onReady loads whichever video is on by then).
    LaunchedEffect(video.id, view) {
        val p = core.value ?: return@LaunchedEffect
        if (player == null && !plainPage && failed == null) {
            player = p
            p.loadVideo(video.id, startAt)
        }
    }
    currentView = view
    LaunchedEffect(seekToken) {
        if (pendingSeek == null) return@LaunchedEffect
        delay(650)
        pendingSeek?.let { seekTo(it) }
        pendingSeek = null
    }
    // Keep its place every half minute while it plays.
    LaunchedEffect(video.id) {
        while (true) {
            delay(30_000)
            if (playing && position >= 15f) vm.youTubeProgress(video, position, length)
        }
    }
    DisposableEffect(video.id) {
        onDispose {
            vm.youTubePlaying(false)
            vm.youTubeStopped(video, position, length)
        }
    }
    DisposableEffect(view) {
        onDispose {
            runCatching { view.release() }
        }
    }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { focus.requestFocus() }
    }
    // The sleep timer's last minute fades the sound (the player's own volume; back up if it's cancelled).
    var faded by remember { mutableStateOf(false) }
    LaunchedEffect(vm.sleepDim) {
        val dim = vm.sleepDim
        if (dim <= 0f && !faded) return@LaunchedEffect
        faded = dim > 0f
        val volume = ((1f - dim / 0.85f) * 100f).toInt().coerceIn(0, 100)
        if (plainPage) js("v.volume=${volume / 100f};return '';") else player?.setVolume(volume)
    }
    // Leaving YouTube: "stop at the end of this video" was only for here.
    DisposableEffect(Unit) { onDispose { vm.ytSleepAfterVideo = false } }
    LaunchedEffect(barToken, playing, optionsOpen) {
        if (!playing || optionsOpen) return@LaunchedEffect
        delay(4_000)
        showBar = false
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                if (failed != null || optionsOpen || ended) return@onPreviewKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                val down = e.type == KeyEventType.KeyDown
                val up = e.type == KeyEventType.KeyUp
                when (code) {
                    AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER,
                    AndroidKey.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKey.KEYCODE_MEDIA_PLAY, AndroidKey.KEYCODE_MEDIA_PAUSE -> {
                        if (up) toggle()
                        true
                    }
                    // Held down: faster the longer it's held.
                    AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_MEDIA_REWIND -> {
                        if (down) nudge(-stepFor(e.nativeKeyEvent.repeatCount, code == AndroidKey.KEYCODE_MEDIA_REWIND))
                        true
                    }
                    AndroidKey.KEYCODE_DPAD_RIGHT, AndroidKey.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (down) nudge(stepFor(e.nativeKeyEvent.repeatCount, code == AndroidKey.KEYCODE_MEDIA_FAST_FORWARD))
                        true
                    }
                    AndroidKey.KEYCODE_DPAD_DOWN, AndroidKey.KEYCODE_MENU -> {
                        if (down) {
                            poke()
                            optionsOpen = true
                        }
                        true
                    }
                    AndroidKey.KEYCODE_DPAD_UP, AndroidKey.KEYCODE_INFO -> {
                        if (down) poke()
                        true
                    }
                    AndroidKey.KEYCODE_MEDIA_NEXT -> {
                        if (down) vm.playNextYouTube()
                        true
                    }
                    // CH+ / CH−: next / previous chapter.
                    AndroidKey.KEYCODE_CHANNEL_UP, AndroidKey.KEYCODE_PAGE_UP -> {
                        if (down) chapterJump(1)
                        true
                    }
                    AndroidKey.KEYCODE_CHANNEL_DOWN, AndroidKey.KEYCODE_PAGE_DOWN -> {
                        if (down) chapterJump(-1)
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        // key(view): a new player (subtitles switched, or the next video) must replace the old one
        // on screen – AndroidView otherwise keeps showing the first, released one (a blank screen).
        // Refused: YouTube's own page goes, so the remote reaches Flicker's buttons (it took the
        // focus for its "Sign in" button, and nothing here could be pressed).
        if (failed != null) Unit
        else if (!plainPage) androidx.compose.runtime.key(view) { AndroidView(factory = { view }, modifier = Modifier.fillMaxSize()) }
        else PlainYouTubePage(
            video.id,
            startAt,
            captions,
            quality,
            onCreated = { web.value = it },
            onStatus = { cur, dur, paused ->
                position = cur
                if (dur > 0f) length = dur
                playing = !paused
                vm.youTubePlaying(!paused)
                if (dur > 0f && cur >= dur - 0.5f && paused) ended = true
            },
            onGiveUp = {
                vm.youTubeFailed(video.id, "embed page didn't load")
                if (failed == null) failed = if (vm.anyVpnOn()) vm.youTubeRefusedReason() else "YouTube wouldn't play it inside Flicker."
            },
        )
        failed?.let { why ->
            val openFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { player?.pause() }
                // Settings: straight to the YouTube app instead (not for a removed video – nothing to open).
                if (vm.youTubeBlockedToApp && !why.startsWith("This video has been removed")) {
                    vm.watchInYouTubeApp(video.id)
                    return@LaunchedEffect
                }
                // Twice: the first can land while YouTube's page is still letting go of the focus.
                delay(100)
                runCatching { openFocus.requestFocus() }
                delay(400)
                runCatching { openFocus.requestFocus() }
            }
            Column(
                Modifier.align(Alignment.Center).background(Color(0xF0101418), RoundedCornerShape(18.dp)).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(video.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(why, color = Color(0xFFCCCCCC), fontSize = 15.sp)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("Open in the YouTube app", { vm.watchInYouTubeApp(video.id) }, Modifier.focusRequester(openFocus))
                    PillButton("Back", { vm.back() })
                }
            }
        }
        // Phones: tap to pause or play, double-tap a side to skip 10 seconds.
        if (vm.isPhone) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { toggle() },
                        onDoubleTap = { o -> skip(if (o.x < size.width / 2f) -10f else 10f) },
                    )
                }
            )
        }
        if (optionsOpen) {
            androidx.activity.compose.BackHandler {
                optionsOpen = false
                runCatching { focus.requestFocus() }
            }
            LaunchedEffect(Unit) {
                delay(60)
                runCatching { optionsFocus.requestFocus() }
            }
            androidx.compose.runtime.DisposableEffect(Unit) { onDispose { browsing = false } }
        }
        // The sleep timer's last minute: the picture dims and the sound fades (as on live TV).
        if (vm.sleepDim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = vm.sleepDim)))
        // Sleep timer "at the end of this video": stop here instead of going on to the next one.
        if (ended && failed == null && vm.ytSleepAfterVideo) LaunchedEffect(Unit) { vm.youTubeSleepNow() }
        else if (ended && failed == null) UpNext(vm, video)
        if (failed == null && !ended && (showBar || !playing || optionsOpen || pendingSeek != null)) {
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    // Solid at the bottom, or YouTube's subtitles show through the words there.
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color(0xB3000000), (if (browsing) 0.7f else 0.8f) to Color.Black))
                    .padding(horizontal = if (vm.isPhone) 20.dp else 48.dp, vertical = if (vm.isPhone) 16.dp else 28.dp),
            ) {
                Text(video.title, color = Color.White, fontSize = if (vm.isPhone) 17.sp else 22.sp, fontWeight = FontWeight.Bold, maxLines = if (browsing) 1 else 2, overflow = TextOverflow.Ellipsis)
                if (video.channel.isNotBlank() && !browsing) Text(video.channel, color = Color(0xFFCCCCCC), fontSize = 14.sp)
                chapterAt(position).takeIf { it >= 0 && !browsing }?.let { i ->
                    Text("Chapter ${i + 1} of ${chapters.size}: ${chapters[i].title}", color = Color(0xFFFFD54F), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(8.dp))
                pendingSeek?.let { target -> SeekPreview(video, target, position, length, chapters) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (player == null) "Loading…" else if (playing) "⏸" else "▶", color = Color.White, fontSize = 18.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(clock((position * 1000).toLong()), color = Color.White, fontSize = 13.sp)
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                        ProgressBar(if (length > 0f) (position / length).coerceIn(0f, 1f) else 0f, Modifier.fillMaxWidth(), color = Color(0xFFFF3B30))
                        // Chapter marks along the bar.
                        if (length > 0f) chapters.drop(1).forEach { c ->
                            Box(
                                Modifier.offset(x = maxWidth * (c.start / length).coerceIn(0f, 1f)).width(2.dp).height(10.dp).background(Color(0xFFFFD54F))
                            )
                        }
                    }
                    Text(clock((length * 1000).toLong()), color = Color.White, fontSize = 13.sp)
                }
                if (optionsOpen || vm.isPhone) {
                    Spacer(Modifier.height(10.dp))
                    val next = vm.ytNext
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { PillButton(if (playing) "⏸ Pause" else "▶ Play", { toggle() }, Modifier.focusRequester(optionsFocus), compact = true) }
                        item { PillButton("⏪ 10 s", { skip(-10f) }, compact = true) }
                        item { PillButton("⏩ 10 s", { skip(10f) }, compact = true) }
                        item { PillButton("↺ Start again", { seekTo(0f) }, compact = true) }
                        if (chapters.isNotEmpty()) {
                            item { PillButton("⏮ Chapter", { chapterJump(-1) }, compact = true) }
                            item { PillButton("⏭ Chapter", { chapterJump(1) }, compact = true) }
                        }
                        if (vm.isPhone) item { PillButton(if (optionsOpen) "▲ Hide videos" else "▼ More videos", { optionsOpen = !optionsOpen; poke() }, selected = optionsOpen, compact = true) }
                        if (vm.youtube.signedIn && !vm.activeProfile.kids) {
                            val rated = vm.youtube.ratedVideo?.takeIf { it.video == video.id }
                            item { PillButton(if (rated?.liked == true) "👍 Liked" else "👍 Like", { vm.likeYouTube(video) }, selected = rated?.liked == true, compact = true) }
                            if (video.channelId != null) item { PillButton(if (rated?.subscribed == true) "✓ Subscribed" else "➕ Subscribe", { vm.subscribeYouTube(video) }, selected = rated?.subscribed == true, compact = true) }
                        }
                        item { PillButton(if (vm.youtube.autoplay) "Autoplay: on" else "Autoplay: off", { vm.youtube.toggleAutoplay() }, selected = vm.youtube.autoplay, compact = true) }
                        item { PillButton(if (vm.youtube.isLater(video.id)) "🕘 In Watch later" else "🕘 Watch later", { vm.toggleYouTubeLater(video) }, selected = vm.youtube.isLater(video.id), compact = true) }
                        item { PillButton(if (vm.youtube.skipSponsors) "Skip sponsors: on" else "Skip sponsors: off", { vm.youtube.toggleSkipSponsors() }, selected = vm.youtube.skipSponsors, compact = true) }
                        item { PillButton(if (captions) "CC Subtitles: on" else "CC Subtitles: off", { toggleCaptions() }, selected = captions, compact = true) }
                        item { PillButton("Quality: " + qualityLabel(quality), { changeQuality() }, compact = true) }
                        item { PillButton("😴 Sleep: " + vm.ytSleepLabel, { vm.cycleYouTubeSleep() }, selected = vm.ytSleepAfterVideo || vm.sleepAt != 0L, compact = true) }
                        if (!vm.youTubeApprovedOnly) item { PillButton("ℹ About this video", { vm.openYouTubeVideo(video) }, compact = true) }
                        item {
                            PillButton("Speed ${if (speed == 1f) "1" else speed.toString().removeSuffix(".0")}×", {
                                val choices = listOf(1f, 1.5f, 2f, 0.5f)
                                changeSpeed(choices[(choices.indexOf(speed) + 1).mod(choices.size)])
                                poke()
                            }, compact = true)
                        }
                        if (next != null) item { PillButton("⏭ Next: " + next.title.take(28), { vm.playNextYouTube() }, compact = true) }
                        if (!vm.youTubeApprovedOnly && video.channel.isNotBlank()) item {
                            PillButton("More from ${video.channel.take(24)}", { vm.openYouTubeChannel(video) }, compact = true)
                        }
                        if (vm.isPhone && vm.link.linked) item { PillButton("📺 Watch on TV", { vm.sendYouTubeToTv(video) }, compact = true) }
                        if (!vm.activeProfile.kids) item { PillButton("Open in YouTube app", { vm.watchInYouTubeApp(video.id) }, compact = true) }
                    }
                }
                if (optionsOpen) PlayerMoreVideos(vm, video, browsing, rowsRestorer, onBrowsing = {
                    inRows = it
                    // (Stays open behind the hold-OK menu.)
                    if (vm.ytMenu == null) browsing = it
                }) { v, row ->
                    if (!vm.playYouTubeUpNext(v, row)) vm.back()
                }
                Text(
                    if (vm.isPhone) "Tap to pause · double-tap a side to skip 10 s"
                    else if (browsing) "OK plays it  ·  hold OK for Play next, Watch later…  ·  BACK hides this"
                    else if (optionsOpen) "▼ more videos  ·  BACK hides the options"
                    else "OK play/pause  ·  ◀ ▶ 10 s" + (if (chapters.isNotEmpty()) "  ·  CH+/− chapters" else "") + "  ·  ▼ options and more videos  ·  BACK close",
                    color = Color(0xFF9A9A9A), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        // Hold OK on one of the rows' videos.
        YouTubeVideoMenu(vm)
    }
}

/** What the YouTube player says, passed on to the video on screen now (see YouTubePlayerScreen). */
private class PlayerEvents(
    val ready: (YouTubePlayer) -> Unit,
    val state: (PlayerConstants.PlayerState) -> Unit,
    val second: (Float) -> Unit,
    val duration: (Float) -> Unit,
    val error: (PlayerConstants.PlayerError) -> Unit,
)

/** How far one ◀ ▶ press jumps: 10 s, then faster the longer it's held (⏩ ⏪ buttons: 30 s). */
internal fun stepFor(repeatCount: Int, fastButton: Boolean): Float = when {
    fastButton -> 30f
    repeatCount >= 20 -> 60f
    repeatCount >= 8 -> 30f
    else -> 10f
}

/**
 * Where ◀ ▶ will land: the time, how far that is, the chapter there, and a still from the video
 * near that point (YouTube keeps three: about a quarter, half and three quarters of the way in).
 */
@Composable
private fun SeekPreview(video: YouTube.Video, target: Float, position: Float, length: Float, chapters: List<YouTube.Chapter>) {
    val frac = if (length > 0f) (target / length).coerceIn(0f, 1f) else 0f
    val still = when {
        frac < 0.375f -> 1
        frac < 0.625f -> 2
        else -> 3
    }
    val delta = (target - position).toInt()
    val chapter = chapters.lastOrNull { it.start <= target + 0.5f }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        val w = 220.dp
        val x = ((maxWidth - w) * frac).coerceAtLeast(0.dp)
        Column(Modifier.offset(x = x).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0E12))) {
                AsyncImage(model = "https://i.ytimg.com/vi/${video.id}/hq$still.jpg", contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Text(
                clock((target * 1000).toLong()) + "   " + (if (delta >= 0) "+" else "−") + clock(kotlin.math.abs(delta) * 1000L),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp),
            )
            chapter?.let { Text(it.title, color = Color(0xFFFFD54F), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * The end of a video: what's next (the rest of the list it came from, else newer videos from its
 * channel and your recommendations), playing by itself after a countdown. Kids on "only channels I
 * pick" only get their list.
 */
@Composable
private fun UpNext(vm: TunerViewModel, video: YouTube.Video) {
    val queued = vm.ytNext
    var options by remember(video.id) { mutableStateOf<List<YouTube.Video>?>(if (queued != null) listOf(queued) else null) }
    LaunchedEffect(video.id) {
        if (options == null) {
            options = if (vm.youTubeApprovedOnly) emptyList() else vm.youtube.upNextFor(video, vm.activeProfile.kids)
            if (options.isNullOrEmpty()) vm.back()
        }
    }
    val list = options ?: run {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Text("Finding something to watch next…", color = Color.White, fontSize = 16.sp)
        }
        return
    }
    val next = list.firstOrNull() ?: return
    var counting by remember(next.id) { mutableStateOf(vm.youtube.autoplay) }
    var left by remember(next.id) { androidx.compose.runtime.mutableIntStateOf(10) }
    val playFocus = remember { FocusRequester() }
    fun play(v: YouTube.Video) {
        val ok = if (queued != null && v.id == queued.id) vm.playNextYouTube() else vm.playYouTubeUpNext(v, list)
        if (!ok) vm.back()
    }
    LaunchedEffect(next.id) {
        delay(80)
        runCatching { playFocus.requestFocus() }
    }
    LaunchedEffect(next.id, counting) {
        while (counting && left > 0) {
            delay(1_000)
            if (counting) left--
        }
        if (counting && left == 0) play(next)
    }
    androidx.activity.compose.BackHandler { vm.back() }
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(0.86f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Up next", color = TunerColors.TextSecondary, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(300.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF0B0E12))) {
                    if (next.thumb != null) AsyncImage(model = next.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(next.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(listOf(next.channel, YouTube.age(next.publishedAt)).filter { it.isNotBlank() }.joinToString("  ·  "), color = TunerColors.TextSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton(if (counting) "▶ Play now ($left)" else "▶ Play", { play(next) }, Modifier.focusRequester(playFocus))
                        if (counting) PillButton("Cancel", {
                            counting = false
                        })
                        PillButton(if (vm.youtube.autoplay) "Autoplay: on" else "Autoplay: off", {
                            vm.youtube.toggleAutoplay()
                            if (!vm.youtube.autoplay) counting = false
                        })
                        PillButton("Back", { vm.back() })
                    }
                }
            }
            if (list.size > 1) {
                Spacer(Modifier.height(20.dp))
                Text("Or watch", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    val rest = list.drop(1)
                    items(rest.size, key = { "un" + rest[it].id }) { i ->
                        val v = rest[i]
                        FocusSurface(onClick = { play(v) }, onFocused = { counting = false }, baseColor = TunerColors.Panel, modifier = Modifier.width(220.dp)) { focused ->
                            Column(Modifier.fillMaxWidth().padding(if (focused) 4.dp else 0.dp)) {
                                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0E12))) {
                                    if (v.thumb != null) AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                }
                                Text(v.title, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(6.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * YouTube's embed page loaded straight into a WebView, sending Flicker's app ID as the referrer
 * (what YouTube asks of apps). Flicker drives the page's video with a little JavaScript.
 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlainYouTubePage(
    id: String,
    startAt: Float,
    captions: Boolean,
    quality: String,
    onCreated: (WebView) -> Unit,
    onStatus: (Float, Float, Boolean) -> Unit,
    onGiveUp: () -> Unit,
) {
    val context = LocalContext.current
    val referrer = "https://" + context.packageName
    val page = remember(id, quality) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            setBackgroundColor(android.graphics.Color.BLACK)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            keepScreenOn = true
            val smoothNeeded = com.titanejstudios.tuner.integrations.YouTubeSmooth.scriptFor(quality)
            val smoothLate = smoothNeeded != null && !com.titanejstudios.tuner.integrations.YouTubeSmooth.forPlayer(this, quality)
            val captionsLate = !com.titanejstudios.tuner.integrations.YouTubeCaptions.apply(this, captions)
            // Older web viewers: the scripts go into YouTube's page as Flicker fetches it.
            val smooth = listOfNotNull(
                if (smoothLate) smoothNeeded else null,
                if (captionsLate) com.titanejstudios.tuner.integrations.YouTubeCaptions.pageScript(captions) else null,
            ).joinToString("\n").ifBlank { null }
            val addOnLoad = smooth != null
            webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                    if (addOnLoad && request != null && request.isForMainFrame) {
                        com.titanejstudios.tuner.integrations.YouTubeSmooth.intercept(request, smooth!!)?.let { return it }
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }
            webChromeClient = android.webkit.WebChromeClient()
            loadUrl(
                "https://www.youtube.com/embed/$id?autoplay=1&start=${startAt.toInt()}&controls=0&rel=0&iv_load_policy=3&cc_load_policy=${if (captions) 1 else 0}&playsinline=1&origin=$referrer",
                mapOf("Referer" to "$referrer/"),
            )
            onCreated(this)
        }
    }
    DisposableEffect(page) { onDispose { runCatching { page.destroy() } } }
    LaunchedEffect(page) {
        var seen = false
        var waited = 0
        while (true) {
            delay(1_000)
            waited++
            val result = kotlinx.coroutines.CompletableDeferred<String>()
            page.evaluateJavascript(
                "(function(){var v=document.querySelector('video');if(!v)return '';if(!v.dataset.f){v.dataset.f=1;v.play();}return v.currentTime+','+(v.duration||0)+','+v.paused;})()"
            ) { result.complete(it ?: "") }
            val parts = result.await().trim('"').split(',')
            if (parts.size == 3) {
                seen = true
                onStatus(parts[0].toFloatOrNull() ?: 0f, parts[1].toFloatOrNull() ?: 0f, parts[2] == "true")
            } else if (!seen && waited >= 15) {
                onGiveUp()
                return@LaunchedEffect
            }
        }
    }
    androidx.compose.runtime.key(page) { AndroidView(factory = { page }, modifier = Modifier.fillMaxSize()) }
}

/**
 * A kids' profile that only gets the channels a grown-up picked: their newest videos,
 * a button per channel, and no searching.
 */
@Composable
internal fun KidsApprovedYouTube(vm: TunerViewModel, first: FocusRequester, narrow: Boolean) {
    val yt = vm.youtube
    val channels = vm.activeProfile.ytChannels.map { it.substringBefore('\t') to it.substringAfter('\t', "") }
    var only by remember { mutableStateOf<String?>(null) }
    val videos = yt.approvedFeed.filter { v -> only == null || v.channel == only }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (narrow) 160.dp else 250.dp),
        modifier = Modifier.fillMaxSize().skyBackground(),
        contentPadding = PaddingValues(start = if (narrow) 10.dp else 56.dp, end = if (narrow) 10.dp else 56.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = if (narrow) 12.dp else 28.dp)) {
                Text("▶ YouTube", fontSize = if (narrow) 26.sp else 32.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "all") { PillButton("All", { only = null }, Modifier.focusRequester(first), selected = only == null, compact = true) }
                    items(channels.size, key = { "c" + channels[it].first }) { i ->
                        val name = channels[i].second.ifBlank { "Channel ${i + 1}" }
                        PillButton(name, { only = name }, selected = only == name, compact = true)
                    }
                    if (vm.youTubeKidsPackage != null) item(key = "ytkids") { PillButton("YouTube Kids app", { vm.openYouTubeKids() }, compact = true) }
                }
            }
        }
        when {
            channels.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No channels yet – ask a grown-up to pick some in Settings › Profiles.", color = TunerColors.TextSecondary, fontSize = 16.sp)
            }
            videos.isEmpty() && yt.loadingApproved -> item(span = { GridItemSpan(maxLineSpan) }) { Header("Loading…", narrow) }
            videos.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No videos yet.", color = TunerColors.TextSecondary, fontSize = 16.sp)
            }
            else -> items(videos.size, key = { "v" + videos[it].id }) { i -> VideoCard(vm, videos[i], narrow, videos) }
        }
    }
    YouTubeVideoMenu(vm)
}

/**
 * For a grown-up editing a kids' profile: find YouTube channels and tick the ones allowed.
 * [chosen] are "UC…id\tName" entries.
 */
@Composable
fun ApprovedChannelsPicker(vm: TunerViewModel, chosen: List<String>, onChange: (List<String>) -> Unit, onDone: () -> Unit) {
    val yt = vm.youtube
    var typing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        yt.clearChannelSearch()
        delay(80)
        runCatching { first.requestFocus() }
    }
    androidx.activity.compose.BackHandler { onDone() }
    val ids = chosen.map { it.substringBefore('\t') }.toSet()
    val narrow = narrowScreen()
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize().skyBackground().padding(horizontal = if (narrow) 12.dp else 56.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 20.dp),
    ) {
        item {
            Text("YouTube channels they can watch", fontSize = if (narrow) 24.sp else 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(if (query.isBlank()) "🔍 Find a channel" else "🔍 $query", { typing = true }, Modifier.focusRequester(first), compact = true)
                PillButton("✓ Done", { onDone() }, compact = true)
            }
            yt.channelStatus?.let { Text(it, color = TunerColors.Gold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
            if (yt.searchingChannels) Text("Searching…", color = TunerColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (chosen.isNotEmpty()) {
            item { Header("Allowed (${chosen.size}) – OK removes", narrow) }
            items(chosen.size, key = { "a" + chosen[it] }) { i ->
                val entry = chosen[i]
                SettingRow(entry.substringAfter('\t', entry), detail = "✓ Allowed", onClick = { onChange(chosen - entry) })
            }
        }
        if (yt.channelResults.isNotEmpty()) {
            item { Header("Found – OK allows", narrow) }
            items(yt.channelResults.size, key = { "r" + yt.channelResults[it].id }) { i ->
                val c = yt.channelResults[i]
                val on = c.id in ids
                SettingRow(
                    c.title,
                    detail = if (on) "✓ Allowed" else "Allow",
                    onClick = {
                        onChange(if (on) chosen.filterNot { it.startsWith(c.id + "\t") || it == c.id } else chosen + (c.id + "\t" + c.title.replace('\t', ' ')))
                    },
                )
            }
        }
    }
    if (typing) {
        TextInputDialog(
            title = "Find a YouTube channel",
            initial = query,
            label = "Channel name",
            onDone = {
                typing = false
                query = it
                yt.searchChannels(it)
            },
            onDismiss = { typing = false },
        )
    }
}

@Composable
internal fun Header(text: String, narrow: Boolean) {
    Text(text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
}

@Composable
internal fun VideoCard(
    vm: TunerViewModel,
    v: YouTube.Video,
    narrow: Boolean,
    queue: List<YouTube.Video> = emptyList(),
    recommended: Boolean = false,
    /** OK opens the video's page (what it's about, more like it) rather than playing straight away. */
    details: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val watched = vm.youtube.history.firstOrNull { it.video.id == v.id }
    FocusSurface(
        memoryKey = "yt|${v.id}",
        onClick = { if (details && v.live != "live") vm.openYouTubeVideo(v) else vm.playYouTube(v, queue) },
        onLongClick = { vm.openYouTubeMenu(v, recommended) },
        baseColor = TunerColors.Panel,
        modifier = modifier.padding(horizontal = if (narrow) 4.dp else 0.dp),
    ) { focused ->
        Column(Modifier.fillMaxWidth().padding(if (focused) 4.dp else 0.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0E12))) {
                if (v.thumb != null) AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                // LIVE / PREMIERE, or the length, bottom right (like YouTube).
                val corner = when (v.live) {
                    "live" -> "● LIVE"
                    "upcoming" -> "PREMIERE"
                    else -> if (v.seconds > 0) clock(v.seconds * 1000L) else null
                }
                corner?.let {
                    Text(
                        it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp))
                            .background(if (v.live == "live") Color(0xFFE5243B) else Color(0xCC000000)).padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (vm.youtube.isLater(v.id)) Text("🕘", fontSize = 14.sp, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
                // Watched part way: a red bar along the bottom.
                if (watched != null && watched.length > 0f) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x66FFFFFF))) {
                        Box(Modifier.fillMaxWidth((watched.position / watched.length).coerceIn(0.03f, 1f)).fillMaxHeight().background(Color(0xFFFF0033)))
                    }
                }
            }
            Text(v.title, color = if (focused) TunerColors.wordsOn(TunerColors.Accent) else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            Text(
                listOf(v.channel, YouTube.viewsLabel(v.views), YouTube.age(v.publishedAt)).filter { it.isNotBlank() }.joinToString("  ·  "),
                color = if (focused) TunerColors.wordsOn(TunerColors.Accent) else TunerColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
internal fun PlaylistCard(vm: TunerViewModel, p: YouTube.Playlist, narrow: Boolean) {
    FocusSurface(
        memoryKey = "ytpl|${p.id}",
        onClick = { vm.openYouTubePlaylist(p) },
        baseColor = TunerColors.Panel,
        modifier = Modifier.padding(horizontal = if (narrow) 4.dp else 0.dp),
    ) { focused ->
        Column(Modifier.fillMaxWidth().padding(if (focused) 4.dp else 0.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0E12))) {
                if (p.thumb != null) AsyncImage(model = p.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Text(
                    "☰ ${p.count}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            Text(p.title, color = if (focused) TunerColors.wordsOn(TunerColors.Accent) else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
        }
    }
}

/** 🎤: say what to search for. */
@Composable
internal fun VoiceButton(vm: TunerViewModel, onHeard: (String) -> Unit) {
    val voice = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val heard = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!heard.isNullOrBlank()) onHeard(heard)
    }
    PillButton("🎤", {
        val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "What would you like to watch on YouTube?")
        try {
            voice.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            vm.showNotice("This device has no voice typing – press the microphone button on the remote instead")
        }
    }, compact = true)
}

/** Hold OK on a video: Watch later, its channel, and (for recommendations) not interested / fewer like this. */
@Composable
fun YouTubeVideoMenu(vm: TunerViewModel) {
    val v = vm.ytMenu ?: return
    val yt = vm.youtube
    val items = buildList {
        add(MenuItem("▶ Play") { vm.playYouTube(v) })
        if (!vm.youTubeApprovedOnly) add(MenuItem("ℹ About this video") { vm.openYouTubeVideo(v) })
        add(MenuItem(if (yt.isLater(v.id)) "Remove from Watch later" else "🕘 Watch later") { vm.toggleYouTubeLater(v) })
        if (!vm.youTubeApprovedOnly && v.channel.isNotBlank()) add(MenuItem("Go to ${v.channel}") { vm.openYouTubeChannel(v) })
        if (v.live != "live") add(MenuItem(if (yt.inQueue(v.id)) "Take off my queue" else "➕ Play next (add to my queue)") { yt.toggleQueue(v) })
        if (!yt.isWatched(v.id)) add(MenuItem("✓ Mark as watched") { yt.markWatched(v) })
        if (yt.history.any { it.video.id == v.id }) add(MenuItem("Remove from what I've watched") { yt.forget(v.id) })
        if (!vm.youTubeApprovedOnly) {
            add(MenuItem("Not interested") { yt.notInterested(v) })
            if (v.channelId != null) add(MenuItem("Fewer from ${v.channel}") { yt.lessFromChannel(v) })
        }
        if (vm.isPhone && vm.link.linked) add(MenuItem("📺 Watch on TV") { vm.sendYouTubeToTv(v) })
    }
    MenuDialog(v.title, items, onDismiss = { vm.closeYouTubeMenu() }, subtitle = v.channel)
}

/** A channel's videos (Newest / Most popular), one of your playlists, or Watch later. */
@Composable
fun YouTubeListScreen(vm: TunerViewModel) {
    val yt = vm.youtube
    val first = remember { FocusRequester() }
    val narrow = narrowScreen()
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { first.requestFocus() }
    }
    val videos = yt.listVideos
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (narrow) 160.dp else 250.dp),
        modifier = Modifier.fillMaxSize().skyBackground(),
        contentPadding = PaddingValues(start = if (narrow) 10.dp else 56.dp, end = if (narrow) 10.dp else 56.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = if (narrow) 12.dp else 28.dp)) {
                Text(yt.listTitle, fontSize = if (narrow) 24.sp else 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("▶ Play all", { if (videos.isNotEmpty()) vm.playYouTube(videos.first(), videos) }, Modifier.focusRequester(first), compact = true)
                }
                val cid = yt.listChannelId
                if (cid != null) {
                    Spacer(Modifier.height(8.dp))
                    // A channel's tabs, like YouTube's own.
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tabs = listOf("new" to "Newest", "popular" to "Most popular", "live" to "● Live", "playlists" to "Playlists")
                        tabs.forEach { (k, label) ->
                            item(key = "ct$k") { PillButton(label, { yt.openChannelTab(cid, yt.listTitle, vm.activeProfile.kids, k) }, selected = yt.listTab == k, compact = true) }
                        }
                    }
                }
                yt.listStatus?.let { Text(it, color = TunerColors.Gold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        }
        if (yt.listLoading) item(span = { GridItemSpan(maxLineSpan) }) { Header("Loading…", narrow) }
        val pls = yt.listPlaylists
        items(pls.size, key = { "p" + pls[it].id }) { i -> PlaylistCard(vm, pls[i], narrow) }
        items(videos.size, key = { "v" + videos[it].id }) { i ->
            VideoCard(vm, videos[i], narrow, videos, details = true)
            // Near the end of a channel's videos: fetch the next 50, so you can keep scrolling back.
            if (i >= videos.size - 12 && yt.listHasMore) LaunchedEffect(videos.size) { yt.loadMoreList() }
        }
        if (yt.listMoreLoading) item(span = { GridItemSpan(maxLineSpan) }) { Header("Loading more…", narrow) }
    }
    YouTubeVideoMenu(vm)
}

/** The "type this code on google.com/device" panel, with the bold reminder to tick YouTube. */
@Composable
internal fun YouTubeSignInCode(url: String, userCode: String, narrow: Boolean, onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val qr = remember(url) { PhoneSetupServer.qrCode(url, 300).asImageBitmap() }
        androidx.compose.foundation.Image(qr, contentDescription = "QR code for $url", modifier = Modifier.width(if (narrow) 110.dp else 150.dp).aspectRatio(1f).clip(RoundedCornerShape(10.dp)))
        Spacer(Modifier.width(18.dp))
        Column {
            Text("On your phone, go to", color = TunerColors.TextSecondary, fontSize = 14.sp)
            Text(url.removePrefix("https://").removePrefix("www."), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("and enter:", color = TunerColors.TextSecondary, fontSize = 14.sp)
            Text(
                userCode, color = Color.White, fontSize = if (narrow) 28.sp else 36.sp, fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(TunerColors.Panel).padding(horizontal = 12.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = Color(0xFFFFD66B), fontWeight = FontWeight.ExtraBold)) { append("⚠ IMPORTANT: ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold)) { append("tick the YouTube box (or press Select all) on Google's page.") }
                },
                color = Color.White, fontSize = 15.sp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x33FFD66B)).padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Spacer(Modifier.height(6.dp))
            PillButton("Cancel", onCancel, compact = true)
        }
    }
}


/** A trailer playing silently behind a film's info (YouTube's embed, muted, on a loop). Not focusable. */
@Composable
fun MutedTrailer(id: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val referrer = "https://" + context.packageName
    val page = remember(id) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            webViewClient = android.webkit.WebViewClient()
            webChromeClient = android.webkit.WebChromeClient()
            loadUrl(
                "https://www.youtube.com/embed/$id?autoplay=1&mute=1&controls=0&loop=1&playlist=$id&rel=0&iv_load_policy=3&modestbranding=1&playsinline=1&origin=$referrer",
                mapOf("Referer" to "$referrer/"),
            )
        }
    }
    DisposableEffect(page) { onDispose { runCatching { page.destroy() } } }
    androidx.compose.runtime.key(page) { androidx.compose.ui.viewinterop.AndroidView(factory = { page }, modifier = modifier) }
}
