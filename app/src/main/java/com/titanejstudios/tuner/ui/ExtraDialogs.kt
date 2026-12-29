package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.keepWatching
import com.titanejstudios.tuner.stopWatchingNow
import com.titanejstudios.tuner.whereToWatch
import com.titanejstudios.tuner.chooseLikePick
import com.titanejstudios.tuner.openActor
import com.titanejstudios.tuner.backFromFilmInfo
import com.titanejstudios.tuner.addWatchFor
import com.titanejstudios.tuner.recordProgramme
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.inMyList
import com.titanejstudios.tuner.toggleMyList
import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.cardPlay
import com.titanejstudios.tuner.showPlay
import com.titanejstudios.tuner.playPlaces
import com.titanejstudios.tuner.playThrough
import com.titanejstudios.tuner.sendSiloRequest
import com.titanejstudios.tuner.siloRequestPressed
import kotlinx.coroutines.delay

/** "Are you still watching?" – after a few hours with no button pressed. Stops by itself after 90 s. */
@Composable
fun StillWatchingDialog(vm: TunerViewModel) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss = { vm.keepWatching() }) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 620.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("📺", fontSize = 44.sp)
            Text("Are you still watching?", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Flicker will stop in a minute or so if nobody answers – it saves your connection overnight.",
                color = TunerColors.TextSecondary, fontSize = 16.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("Keep watching", { vm.keepWatching() }, Modifier.focusRequester(first))
                PillButton("Stop", { vm.stopWatchingNow() })
            }
        }
    }
}

/** Film / series details from TMDB: picture, plot, cast, rating and a trailer button. */
@Composable
fun FilmInfoDialog(vm: TunerViewModel) {
    // An actor's page takes the card's place (not a second pop-up on top of it: the card underneath
    // kept the remote's highlight, so nothing on the actor page could be picked).
    vm.actorPage?.let {
        ActorDialog(vm, it)
        return
    }
    // Choosing seasons to request takes the card's place too.
    val silo = vm.siloRequest
    if (vm.siloSeasons && silo != null) {
        SeasonPicker(silo.second.title, silo.second.choices, onCancel = { vm.siloSeasons = false }) { vm.sendSiloRequest(it) }
        return
    }
    val info = vm.filmInfo
    val series = vm.filmInfoSeries
    // One ▶ Play, from the best place that has it; hold OK on it to pick another.
    val places = vm.filmPlaces
    // A show: ▶ Resume or ▶ Play next, once its episodes are in from everywhere.
    val show = vm.showCopies
    val next = if (!series || info == null || show == null) null
    else remember(show, vm.filmInfoPlay, vm.resume, vm.showSeen, vm.media.resume, vm.plexPrivate) { if (show.ready && places.isNotEmpty()) vm.showPlay(vm.filmInfoPlay) else null }
    val play = cardPlay(vm.filmInfoPlay, places, series, next) { order, startAt -> vm.playPlaces(order, startAt, info, series) }
    var choosing by remember(info) { mutableStateOf(false) }
    if (choosing) {
        MenuDialog(
            title = if (series) "Open it where?" else "Which copy?",
            subtitle = info?.title,
            items = places.map { p ->
                MenuItem(p.name.replaceFirstChar { it.uppercase() }, listOfNotNull(p.detail, if (p.going?.let { !it.done && it.positionMs > 0 } == true) "you've started this one" else null).joinToString(" · ").ifEmpty { null }) {
                    vm.closeFilmInfo()
                    // (That one, as you've picked it: no jumping to another.)
                    if (series) vm.pinNextShow = p.name
                    playThrough(listOf(p), places.mapNotNull { it.going }.filter { !it.done && it.positionMs > 0 }.maxByOrNull { it.at }?.positionMs) { vm.showNotice(it) }
                }
            },
            onDismiss = { choosing = false },
        )
        return
    }
    val thumb = remember(vm.tasteVersion, info?.title) { info?.let { vm.thumbOf(it.title) } ?: 0 }
    FilmInfoCard(
        info = info,
        status = vm.filmInfoStatus,
        imdb = vm.filmInfoImdb,
        collection = vm.filmCollection,
        trailerAutoplay = vm.trailerAutoplay,
        thumb = thumb,
        // Back goes to the actor page you came from, if any.
        onClose = { vm.backFromFilmInfo() },
        onTrailer = { key, title -> vm.playTrailer(key, title) },
        onThumb = { up -> info?.let { vm.thumb(it.title, it.genres.firstOrNull(), up) } },
        onWhereToWatch = { info?.let { vm.whereToWatch(it.title) } },
        onPart = { vm.playSeriesPart(it) },
        like = vm.filmLike,
        likeChecking = vm.filmLikeChecking,
        isSeries = vm.filmInfoSeries,
        onLike = { vm.chooseLikePick(it) },
        // Something you have doesn't need "Watch for".
        onWatchFor = if (play == null) ({ info?.let { vm.addWatchFor(it.title) } ?: Unit }) else null,
        play = play,
        onChoose = if (places.size > 1) ({ choosing = true }) else null,
        onEpisodes = if (series && places.isNotEmpty()) ({ vm.playPlaces(places, null, info, true) }) else null,
        onPlay = { go -> vm.closeFilmInfo(); go() },
        // Not for kids' profiles (My list is the grown-ups' Home Assistant list).
        request = silo?.second,
        onRequest = { vm.siloRequestPressed() },
        inMyList = if (info == null || vm.activeProfile.kids) null else remember(vm.haPicks, vm.watchlist, info.title) { vm.inMyList(info.title) },
        onMyList = { info?.let { vm.toggleMyList(it.title, it.year, vm.filmInfoSeries) } },
        extras = if (vm.activeProfile.kids) null else vm.filmInfoExtras,
        // Not for kids' profiles: what else an actor's been in isn't all for children.
        onActor = if (vm.activeProfile.kids) null else ({ id, name -> vm.openActor(id, name, info?.castPhotos?.get(id)) }),
    )
    vm.likeTvMenu?.let { p ->
        val (ch, prog) = p.onTv ?: return@let
        val on = prog.start <= System.currentTimeMillis()
        MenuDialog(
            title = p.part.title,
            subtitle = ch.name + " · " + dayLabel(prog.start) + " " + hhmm(prog.start),
            items = buildList {
                if (on) add(MenuItem("▶ Watch now") { vm.closeFilmInfo(); vm.play(ch, listOf(ch)) })
                else add(MenuItem(if (vm.hasReminder(ch, prog)) "⏰ Reminder set" else "⏰ Remind me") { vm.toggleReminder(ch, prog) })
                add(MenuItem("● Record it") { vm.recordProgramme(ch, prog) })
                add(MenuItem("ℹ About it") { vm.openFilmInfo(p.part.fullName, p.series) })
            },
            onDismiss = { vm.likeTvMenu = null },
        )
    }
}

/** Which seasons to ask Silo for: the ones that have been shown are ticked to start with. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SeasonPicker(title: String, seasons: List<com.titanejstudios.tuner.integrations.SiloApi.Season>, onCancel: () -> Unit, onRequest: (List<Int>) -> Unit) {
    var chosen by remember(seasons) { mutableStateOf(seasons.filter { it.aired }.ifEmpty { seasons }.map { it.number }.toSet()) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss = onCancel) {
        Column(
            Modifier.fillMaxWidth(0.9f).widthIn(max = 760.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(28.dp),
        ) {
            Text("Which seasons of $title?", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(
                    when (chosen.size) { 0 -> "Choose a season"; 1 -> "＋ Request 1 season"; else -> "＋ Request ${chosen.size} seasons" },
                    { if (chosen.isNotEmpty()) onRequest(chosen.sorted()) }, Modifier.focusRequester(first),
                )
                PillButton(if (chosen.size == seasons.size) "None" else "All", { chosen = if (chosen.size == seasons.size) emptySet() else seasons.map { it.number }.toSet() })
                PillButton("Cancel", onCancel)
            }
            Spacer(Modifier.height(16.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                seasons.forEach { s ->
                    val on = s.number in chosen
                    PillButton((if (on) "✓ " else "") + s.name + if (s.aired) "" else " (not shown yet)", { chosen = if (on) chosen - s.number else chosen + s.number }, selected = on, compact = true)
                }
            }
        }
    }
}

/** The film info card itself (no view model, so the layout can be tested at TV size). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun FilmInfoCard(
    info: Tmdb.Info?,
    status: String?,
    imdb: Double?,
    collection: Pair<String, List<TunerViewModel.SeriesPart>>?,
    trailerAutoplay: Boolean,
    thumb: Int,
    onClose: () -> Unit,
    onTrailer: (String, String) -> Unit,
    onThumb: (Boolean) -> Unit,
    onWhereToWatch: () -> Unit,
    onPart: (TunerViewModel.SeriesPart) -> Unit,
    like: List<com.titanejstudios.tuner.LikePick>? = null,
    /** Your Plex copies are still being looked for (the row's listed already). */
    likeChecking: Boolean = false,
    onLike: (com.titanejstudios.tuner.LikePick) -> Unit = {},
    onWatchFor: (() -> Unit)? = null,
    /** Something you have: ▶ Play / Resume (and from the start) first, highlighted. */
    play: com.titanejstudios.tuner.InfoPlay? = null,
    onPlay: (() -> Unit) -> Unit = { it() },
    /** ＋ My list / ✓ In My list (null: not offered). */
    inMyList: Boolean? = null,
    onMyList: () -> Unit = {},
    /** A series: Episodes, Mark as watched, Follow and how far through you are. */
    extras: com.titanejstudios.tuner.SeriesExtras? = null,
    /** The cast row under More like this: OK on someone for what else they've been in (null: no row). */
    onActor: ((Long, String) -> Unit)? = null,
    /** Opened as a series (its label says "Series info" before its extras are in). */
    isSeries: Boolean = false,
    /** Where it stands on your Silo server (null: no Silo, or it doesn't take requests). */
    request: com.titanejstudios.tuner.integrations.SiloApi.RequestInfo? = null,
    onRequest: () -> Unit = {},
    /** It's in more than one place: pick which (holding OK on ▶ Play). */
    onChoose: (() -> Unit)? = null,
    /** Where 📺 Episodes goes, when it isn't what ▶ Play does ([extras]' own if null). */
    onEpisodes: (() -> Unit)? = null,
) {
    var watchedMenu by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(info != null) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    val cardScroll = androidx.compose.foundation.rememberScrollState()
    val cardScope = androidx.compose.runtime.rememberCoroutineScope()
    ModalLayer(onDismiss = onClose) {
        Column(
            // Never taller than the screen: it scrolls instead of squashing the bottom rows.
            Modifier.fillMaxWidth(0.94f).widthIn(max = 900.dp).fillMaxHeight(0.94f).wrapContentHeight(Alignment.CenterVertically)
                .clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel)
                .verticalScroll(cardScroll)
        ) {
            if (info == null) {
                Column(Modifier.fillMaxWidth().padding(32.dp)) {
                    Text(status ?: "Looking it up…", color = Color.White, fontSize = 20.sp)
                    Spacer(Modifier.height(18.dp))
                    WrapRow(12.dp) {
                        // Playable even when TMDB has nothing on it.
                        if (play != null) PillButton(play.label, { onPlay(play.play) }, Modifier.focusRequester(first), selected = true)
                        play?.fromStart?.let { f -> PillButton("Play from the start", { onPlay(f) }) }
                        PillButton("Close", onClose, if (play == null) Modifier.focusRequester(first) else Modifier)
                    }
                }
                return@Column
            }
            Box(Modifier.fillMaxWidth().height(200.dp)) {
                val pic = info.backdrop ?: info.poster
                if (pic != null) AsyncImage(model = pic, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                // The trailer quietly takes over the picture after a moment (muted).
                val trailerKey = info.trailerKey
                if (trailerKey != null && trailerAutoplay) {
                    var showTrailer by remember(trailerKey) { mutableStateOf(false) }
                    LaunchedEffect(trailerKey) {
                        delay(2_500)
                        showTrailer = true
                    }
                    if (showTrailer) com.titanejstudios.tuner.ui.MutedTrailer(trailerKey, Modifier.fillMaxSize())
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, TunerColors.Panel))))
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 28.dp, vertical = 12.dp)) {
                    Text(
                        info.title.trim() + (info.year?.let { " ($it)" } ?: ""),
                        color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                            imdb?.let { String.format(java.util.Locale.UK, "IMDb %.1f", it) } ?: Tmdb.ratingText(info.rating),
                            // A series: "3 seasons · 18 episodes · 60 min each" (not "1h 0m").
                            info.seasons?.let { n -> if (n == 1) "1 season" else "$n seasons" },
                            info.episodes?.let { n -> if (n == 1) "1 episode" else "$n episodes" },
                            info.runtimeMinutes?.let { m ->
                                if (info.seasons != null || info.episodes != null) "$m min each" else "${m / 60}h ${m % 60}m".removePrefix("0h ")
                            },
                            info.genres.take(3).joinToString(", ").ifEmpty { null },
                        ).joinToString("   ·   "),
                        color = TunerColors.Gold, fontSize = 16.sp,
                    )
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 16.dp)) {
                extras?.progress?.let {
                    Text(it, color = TunerColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                }
                // Up from the buttons: the description, all of it, with the card back at the top (with
                // More like this and the cast below, the card scrolls, and nothing above the buttons
                // could be reached to bring the top back).
                info.overview?.let { plot ->
                    var reading by remember(plot) { mutableStateOf(false) }
                    Text(
                        plot, color = Color(0xFFD5DCF2), fontSize = 16.sp,
                        maxLines = if (reading) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .background(if (reading) Color(0x26FFFFFF) else Color.Transparent)
                            .onFocusChanged { f ->
                                reading = f.isFocused
                                if (f.isFocused) cardScope.launch { cardScroll.animateScrollTo(0) }
                            }
                            .focusable()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
                if (info.cast.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("With " + info.cast.joinToString(", "), color = TunerColors.TextSecondary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(if (play?.from == null) 18.dp else 12.dp))
                play?.from?.let { from ->
                    val does = when {
                        play.label == "▶ Episodes" -> "Opens on"
                        else -> "Plays from"
                    }
                    Text("$does $from" + if (onChoose != null) "  ·  hold OK on ▶ to pick another" else "", color = TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                }
                // Wraps onto a second line when there isn't room (phones), rather than running off the edge.
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val trailer = info.trailerKey
                    if (play != null) PillButton(play.label, { onPlay(play.play) }, Modifier.focusRequester(first), selected = true, onLongClick = onChoose)
                    play?.fromStart?.let { f -> PillButton("Play from the start", { onPlay(f) }) }
                    // A series: its episodes, watched marks and following (when Flicker knows where it is).
                    (onEpisodes ?: extras?.onEpisodes)?.takeIf { play?.label != "▶ Episodes" }?.let { go -> PillButton("📺 Episodes", { onPlay(go) }) }
                    extras?.takeIf { it.watchedChoices.isNotEmpty() }?.let { PillButton("✓ Watched…", { watchedMenu = true }) }
                    extras?.following?.let { f -> val on = f(); PillButton(if (on) "⭐ Following" else "⭐ Follow", extras.onFollow, selected = on) }
                    if (trailer != null) PillButton(if (play != null) "Trailer" else "▶ Trailer", { onTrailer(trailer, info.title) }, if (play == null) Modifier.focusRequester(first) else Modifier)
                    PillButton("Close", onClose, if (trailer == null && play == null) Modifier.focusRequester(first) else Modifier)
                    if (request?.shown == true) PillButton((if (request.requestable) "＋ " else "✓ ") + request.label, onRequest, selected = !request.requestable)
                    // 👍 / 👎: more or fewer like it in recommendations and Surprise me.
                    inMyList?.let { inList -> PillButton(if (inList) "✓ My list" else "＋ My list", onMyList, selected = inList) }
                    PillButton("👍", { onThumb(true) }, selected = thumb == 1)
                    PillButton("👎", { onThumb(false) }, selected = thumb == -1)
                    PillButton("📍 Where to watch", onWhereToWatch)
                    onWatchFor?.let { PillButton("🔎 Watch for", it) }
                }
                // Part of a series: the films in order, yours to play.
                collection?.let { (name, parts) ->
                    Spacer(Modifier.height(12.dp))
                    Text(name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(parts.size) { i ->
                            val p = parts[i]
                            val here = p.part.title.equals(info.title, ignoreCase = true)
                            FocusSurface(
                                onClick = { onPart(p) },
                                baseColor = if (here) TunerColors.Accent.copy(alpha = 0.35f) else TunerColors.PanelLight,
                                modifier = Modifier.width(84.dp),
                            ) { _ ->
                                Column {
                                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                                        AsyncImage(model = p.part.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                        if (p.film == null) Box(Modifier.fillMaxSize().background(Color(0x99000000)))
                                    }
                                    Text("${i + 1}. " + p.part.title, color = if (p.film != null) Color.White else TunerColors.TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(4.dp))
                                }
                            }
                        }
                    }
                }
                // More like this: TMDB's suggestions, the ones you can watch first.
                // (Your Plex copies come to the front as they're found – until you're in the row.)
                if (!like.isNullOrEmpty()) CreditRow("More like this", like, likeChecking, onLike)
                // The cast: OK on someone for their films and series.
                if (onActor != null && info.castIds.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("Cast", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(info.castIds.size) { i ->
                            val (id, name) = info.castIds[i]
                            ActorFace(name, info.castPhotos[id]) { onActor(id, name) }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(if (extras != null || isSeries) "Series info from TMDB" else "Film info from TMDB", color = TunerColors.TextSecondary, fontSize = 12.sp)
            }
        }
    }
    if (watchedMenu && extras != null) {
        MenuDialog(
            title = info?.title ?: "Mark as watched",
            items = extras.watchedChoices.map { (label, go) -> MenuItem(label) { go() } },
            onDismiss = { watchedMenu = false },
        )
    }
}

/** "What's new in 6.6.8" – once, the first time Flicker opens after an update. */
@Composable
fun WhatsNewDialog(vm: TunerViewModel, version: String, notes: String) = WhatsNewCard(version, notes) { vm.updates.closeWhatsNew() }

@Composable
fun WhatsNewCard(version: String, notes: String, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss = onClose) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 760.dp).fillMaxHeight(0.9f).wrapContentHeight(Alignment.CenterVertically)
                .clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(32.dp),
        ) {
            Text("✨ What's new in Flicker ${version.trimStart('v', 'V')}", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(notes, color = Color(0xFFD5DCF2), fontSize = 16.sp, lineHeight = 24.sp)
            }
            Spacer(Modifier.height(20.dp))
            PillButton("Got it", { onClose() }, Modifier.focusRequester(first))
        }
    }
}

/** "A new version of Tuner is available" – from the daily check of your GitHub releases. */
@Composable
fun UpdateDialog(vm: TunerViewModel, release: com.titanejstudios.tuner.apps.Updater.Release) {
    val first = remember { FocusRequester() }
    val installing = vm.updates.installing
    LaunchedEffect(installing) {
        delay(40)
        runCatching { first.requestFocus() }
    }
    ModalLayer(onDismiss = { if (installing) vm.hideUpdate() else vm.updateLater() }) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 680.dp).clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("⬆", fontSize = 40.sp, color = Color.White)
            Text("Flicker ${release.version.trimStart('v', 'V')} is available", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("You have ${vm.installedVersion}", color = TunerColors.TextSecondary, fontSize = 16.sp)
            release.notes?.let {
                Spacer(Modifier.height(10.dp))
                Text(it.take(400), color = Color(0xFFD5DCF2), fontSize = 14.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(22.dp))
            if (installing) {
                // Downloading (if it wasn't already, in the background), then Android takes over.
                val p = vm.updates.progress
                Text(
                    when {
                        p == null -> "Getting ready to install…"
                        p < 0f -> "Downloading the update…"
                        else -> "Downloading the update… ${(p * 100).toInt()}%"
                    },
                    color = Color.White, fontSize = 16.sp,
                )
                vm.updates.progressText?.let { Text(it, color = Color(0xFFD5DCF2), fontSize = 13.sp) }
                Spacer(Modifier.height(8.dp))
                if (p != null && p >= 0f) {
                    androidx.compose.material3.LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(0.8f), color = TunerColors.Accent)
                } else {
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth(0.8f), color = TunerColors.Accent)
                }
                Spacer(Modifier.height(16.dp))
                PillButton("Hide", { vm.hideUpdate() }, Modifier.focusRequester(first))
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // "Later" is picked first, so a stray OK press doesn't install (and close Flicker).
                PillButton("Later", { vm.updateLater() }, Modifier.focusRequester(first))
                PillButton("Install now", { vm.installUpdateNow() })
            }
            Spacer(Modifier.height(8.dp))
            Text("The TV will ask you to confirm. Your settings and recordings are kept.", color = TunerColors.TextSecondary, fontSize = 13.sp)
        }
    }
}

/** A "More like this" poster: where it is (yours, on TV) or dimmed when it's nowhere yet. */
@Composable
fun LikeTile(
    p: com.titanejstudios.tuner.LikePick,
    width: androidx.compose.ui.unit.Dp = 96.dp,
    onLongClick: (() -> Unit)? = null,
    /** Not known yet whether you can watch it: not dimmed as if you can't. */
    checking: Boolean = false,
    onClick: () -> Unit,
) {
    // Films & TV on the TV: highlighting this shows it in the big panel at the top.
    val report = rememberHeroReporter {
        HeroTarget(p.part.title + (p.part.year?.let { " ($it)" } ?: ""), p.part.poster, isSeries = p.series, yours = p.yours)
    }
    FocusSurface(onClick = onClick, onLongClick = onLongClick, onFocused = report, baseColor = TunerColors.PanelLight, modifier = Modifier.width(width)) { _ ->
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                AsyncImage(model = p.part.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (!p.available && !checking) Box(Modifier.fillMaxSize().background(Color(0x88000000)))
                val tag = when {
                    p.yours -> "IN LIBRARY"
                    p.onTv != null -> "📺 " + hhmm(p.onTv.second.start).let { t -> dayLabel(p.onTv.second.start).take(3).uppercase() + " " + t }
                    else -> null
                }
                tag?.let {
                    Text(
                        it, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(4.dp))
                            .background(if (p.onTv != null && !p.yours) Color(0xCC6B3FA0) else TunerColors.Accent).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            if (report != null) PosterWords(p.part.title, p.part.year.orEmpty(), bright = false, dim = !p.available && !checking)
            else Text(
                p.part.title + (p.part.year?.let { " ($it)" } ?: ""),
                color = if (p.available || checking) Color.White else TunerColors.TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
}
