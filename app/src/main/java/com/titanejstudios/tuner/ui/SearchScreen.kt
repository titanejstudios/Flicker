package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.openPlexEntryInfo
import com.titanejstudios.tuner.openMovieInfo
import com.titanejstudios.tuner.clearRecentSearches
import com.titanejstudios.tuner.forgetSearch
import com.titanejstudios.tuner.loadRecentSearches
import com.titanejstudios.tuner.rememberSearch
import com.titanejstudios.tuner.recordProgramme
import com.titanejstudios.tuner.recordingFor
import com.titanejstudios.tuner.updateSearch
import com.titanejstudios.tuner.searchYouTubeNow
import com.titanejstudios.tuner.voiceHeard
import com.titanejstudios.tuner.whereToWatch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.ALL
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.openSeriesBest
import com.titanejstudios.tuner.openSiloInfo
import com.titanejstudios.tuner.serversShown
import com.titanejstudios.tuner.serverLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(vm: TunerViewModel) {
    val fieldFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val restorer = rememberFocusRestorer()
    var menuFor by remember { mutableStateOf<Pair<Channel, Programme>?>(null) }
    RestoreFocusWhenClosed(menuFor != null, restorer)
    // "▶ Search YouTube for …" was pressed: its results take the highlight when they come.
    var ytAsked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.loadRecentSearches()
        delay(60)
        runCatching { fieldFocus.requestFocus() }
    }
    val results = vm.searchResults
    val now = vm.now
    val all = remember(vm.channels, vm.unlocked) { vm.channelsFor(ALL) }
    // Films and shows first, unless it's a channel you're after (they come under the posters then, with
    // a button at the top that goes to them: on the TV it once looked as if they weren't searched).
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val firstChannel = remember { FocusRequester() }
    var inList by remember { mutableStateOf(false) }
    var scrolled by remember(vm.searchQuery) { mutableStateOf(false) }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) scrolled = true } }
    val wanted = remember(results, vm.searchPlex, vm.searchMedia, all) {
        results.actor == null && com.titanejstudios.tuner.data.ChannelSearch.channelsFirst(
            vm.searchQuery, results.channels.map { c -> c.name to vm.displayNumber(c, all.indexOfFirst { it.id == c.id }) },
            results.films.map { it.name } + results.seriesFound.map { it.name } + vm.searchPlex.map { it.title } + vm.searchMedia.map { it.seriesName ?: it.name },
        )
    }
    // Plex and Silo answer a moment later: the order stays put once you're among the results.
    var channelsFirst by remember { mutableStateOf(true) }
    LaunchedEffect(wanted, results.channels.size, vm.searchPlex.size, vm.searchMedia.size, results.films.size, results.seriesFound.size) {
        if (inList || scrolled) return@LaunchedEffect
        channelsFirst = wanted
        // (What arrives above would otherwise be out of sight, off the top.)
        androidx.compose.runtime.withFrameNanos { }
        list.scrollToItem(0)
    }
    // Films and shows under where they are; your provider's are only what none of the others has.
    val places = remember(results, vm.searchPlex, vm.searchMedia, vm.media.titles, vm.activeProfile.kids) {
        val listed = com.titanejstudios.tuner.data.SearchPlaces.Listed()
        vm.searchPlex.forEach { listed.add(it.title, it.year, it.isShow) }
        val titles = if (vm.activeProfile.kids) com.titanejstudios.tuner.integrations.SiloTitles.NONE else vm.media.titles
        val servers = com.titanejstudios.tuner.data.SearchPlaces.servers(
            vm.searchMedia + com.titanejstudios.tuner.data.SearchPlaces.copies(titles, results.films.map { it.name }, false) +
                com.titanejstudios.tuner.data.SearchPlaces.copies(titles, results.seriesFound.map { it.name }, true),
            listed, vm::serverLabel,
        )
        Triple(servers, results.films.filter { !listed.has(it.name, null, false) }, results.seriesFound.filter { !listed.has(it.name, null, true) })
    }
    val (onServers, providerFilms, providerSeries) = places
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val channelsLabel = "📺 ${results.channels.size} " + if (results.channels.size == 1) "channel" else "channels"
    fun jumpToChannels() {
        // Each row of posters is a heading and the posters.
        val above = (listOf(vm.searchPlex, providerFilms, providerSeries).count { it.isNotEmpty() } + onServers.size) * 2 + if (vm.isPhone) 1 else 0
        scope.launch {
            scrolled = true
            list.scrollToItem(above)
            delay(60)
            if (!vm.isPhone) runCatching { firstChannel.requestFocus() }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .skyBackground()
            .padding(horizontal = if (narrowScreen()) 12.dp else 48.dp, vertical = if (narrowScreen()) 10.dp else 28.dp)
    ) {
        // The remote's microphone: say what you're looking for.
        val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { vm.voiceHeard(it) }
        }
        fun startVoice() {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a channel, or what you'd like to watch")
            try {
                voice.launch(intent)
            } catch (e: ActivityNotFoundException) {
                vm.showNotice("This TV has no voice typing – press the microphone button on the remote instead")
            }
        }
        // Home's 🎤 button asked for voice straight away.
        LaunchedEffect(Unit) {
            if (vm.voiceSearchPending) {
                vm.voiceSearchPending = false
                startVoice()
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Search", fontSize = if (vm.isPhone) 26.sp else 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary, maxLines = 1)
            Spacer(Modifier.weight(1f).widthIn(min = 8.dp))
            if (!channelsFirst && !vm.isPhone && results.channels.isNotEmpty()) {
                PillButton(channelsLabel, { jumpToChannels() }, compact = true)
                Spacer(Modifier.width(10.dp))
            }
            if (vm.searchQuery.trim().length >= 2) {
                // Shorter on phones, so the 🎤 button keeps its label.
                PillButton(if (vm.isPhone) "📍 Where to watch" else "📍 Where can I watch it?", { vm.whereToWatch(vm.searchQuery) }, compact = true)
                Spacer(Modifier.width(10.dp))
            }
            PillButton(if (vm.isPhone && vm.searchQuery.trim().length >= 2) "🎤" else "🎤 Say it", { startVoice() }, compact = true)
        }
        Text(
            "Try saying: \"record EastEnders\", \"next episode\", \"what's on BBC One later\", \"where can I watch Dune\", \"something funny\"",
            color = TunerColors.TextSecondary, fontSize = 13.sp,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = vm.searchQuery,
            onValueChange = { vm.updateSearch(it) },
            label = { Text("Channel, programme, film, series, Plex or YouTube") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                focusManager.moveFocus(FocusDirection.Down)
            }),
            modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
        )
        Spacer(Modifier.height(16.dp))

        // Nothing typed: what you searched for lately (press to search again, hold to remove).
        if (vm.searchQuery.isBlank() && vm.recentSearches.isNotEmpty()) {
            Text("Recent searches", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.recentSearches.size, key = { "rs" + vm.recentSearches[it] }) { i ->
                    val q = vm.recentSearches[i]
                    FocusSurface(
                        onClick = { vm.updateSearch(q) },
                        onLongClick = { vm.forgetSearch(q) },
                        baseColor = TunerColors.Panel,
                        shape = RoundedCornerShape(21.dp),
                        modifier = Modifier.height(42.dp),
                    ) { focused ->
                        GlyphLabel("🕘 $q", color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 15.dp))
                    }
                }
                item(key = "rs-clear") { PillButton("Clear", { vm.clearRecentSearches() }, compact = true) }
            }
        }

        val plexFound = vm.searchPlex
        if (vm.searchQuery.trim().length >= 2 && results.channels.isEmpty() && results.programmes.isEmpty() &&
            results.films.isEmpty() && results.seriesFound.isEmpty() && plexFound.isEmpty() && vm.searchMedia.isEmpty()
        ) {
            Text(
                com.titanejstudios.tuner.data.SearchPlaces.nothing(
                    child = vm.activeProfile.name.takeIf { vm.activeProfile.kids },
                    libraries = vm.kidsHavePlex || vm.serversShown.isNotEmpty(),
                    waiting = vm.searchWaiting.isNotEmpty() || vm.activeProfile.kids && vm.media.kidsBusy,
                    missed = vm.searchMissed, youTube = vm.searchYouTube.isNotEmpty(),
                ),
                color = TunerColors.TextSecondary, fontSize = 18.sp,
            )
        } else if (vm.searchQuery.trim().length >= 2 && vm.searchMissed.isNotEmpty() && (plexFound.isEmpty() && vm.searchMedia.isEmpty() || vm.activeProfile.kids)) {
            // (Something was found, but not everywhere with films could be asked. On a child's profile it's
            // said even when their libraries found some: part of them couldn't be read, so more may be missing.)
            val partly = vm.activeProfile.kids && (plexFound.isNotEmpty() || vm.searchMedia.isNotEmpty())
            Text(
                if (partly) com.titanejstudios.tuner.data.SearchPlaces.partly(vm.searchMissed) else com.titanejstudios.tuner.data.SearchPlaces.missing(vm.searchMissed),
                color = TunerColors.TextSecondary, fontSize = 15.sp,
            )
        }

        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.onFocusChanged { inList = it.hasFocus }) {
            // Programmes grouped by when: on now, coming up (the week ahead), then earlier.
            val progGroups = listOf(
                "On now" to results.programmes.filter { (_, p) -> p.start <= now && p.stop > now },
                "Coming up" to results.programmes.filter { (_, p) -> p.start > now }.sortedBy { it.second.start },
                "Earlier – catch-up" to results.programmes.filter { (_, p) -> p.stop <= now }.sortedByDescending { it.second.start },
            ).filter { it.second.isNotEmpty() }
            fun progSection(groupTitle: String, group: List<Pair<Channel, Programme>>) {
                item(key = "pt$groupTitle") { SectionTitle(groupTitle) }
                items(group, key = { (c, p) -> "p" + c.id + "@" + p.start }) { (ch, p) ->
                    val key = ch.id + "@" + p.start
                    val live = p.start <= now && p.stop > now
                    val catchup = p.stop <= now && vm.canCatchup(ch, p)
                    val reminder = p.start > now && vm.hasReminder(ch, p)
                    // Finished with no catch-up from your provider: the broadcaster's own app may have it.
                    val onApp = if (!live && !catchup && p.stop <= now) vm.catchupAppFor(ch)?.first else null
                    val tag = when {
                        live -> "On now"
                        catchup -> "↺ Catch-up"
                        reminder -> "⏰ Reminder set"
                        p.start > now -> "Upcoming"
                        onApp != null -> "▶ On ${onApp.name}"
                        else -> "Earlier"
                    }
                    FocusSurface(
                        memoryKey = "sr|$key",
                        onClick = {
                            when {
                                live -> vm.play(ch, all)
                                catchup -> vm.playCatchup(ch, p, all)
                                p.start > now -> vm.toggleReminder(ch, p)
                                onApp != null -> vm.openInCatchupApp(ch, p.title)
                                else -> vm.showNotice("This has finished and has no catch-up")
                            }
                        },
                        onLongClick = {
                            restorer.key = key
                            menuFor = ch to p
                        },
                        baseColor = TunerColors.Panel,
                        modifier = Modifier.fillMaxWidth().height(70.dp).then(restorer.mod(key)),
                    ) { focused ->
                        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.width(if (narrowScreen()) 78.dp else 150.dp)) {
                                Text(dayLabel(p.start), color = if (focused) Color.White else TunerColors.TextSecondary, fontSize = 14.sp)
                                Text("${hhmm(p.start)} – ${hhmm(p.stop)}", color = Color.White, fontSize = 16.sp)
                            }
                            ChannelLogo(ch.logo, ch.name, Modifier.size(width = 60.dp, height = 40.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ch.name, color = if (focused) Color(0xDDFFFFFF) else TunerColors.TextSecondary, fontSize = 14.sp, maxLines = 1)
                            }
                            Text(
                                tag,
                                color = when {
                                    focused -> Color.White
                                    catchup -> TunerColors.Catchup
                                    reminder -> TunerColors.Gold
                                    live -> TunerColors.Accent
                                    else -> TunerColors.TextSecondary
                                },
                                fontSize = 15.sp,
                            )
                        }
                    }
                }
            }
            fun channelRows() {
                if (results.channels.isNotEmpty()) {
                    val fourK = com.titanejstudios.tuner.data.ChannelQuality.isFourKQuery(vm.searchQuery)
                    item(key = "ct") { SectionTitle(if (fourK) "4K channels" else "Channels") }
                    if (fourK) item(key = "4k-check") { FourKCheckBar(vm) }
                    items(results.channels, key = { "c" + it.id }) { ch ->
                        ChannelRow(
                            vm = vm,
                            channel = ch,
                            number = vm.displayNumber(ch, all.indexOfFirst { it.id == ch.id }),
                            modifier = if (ch.id == results.channels.first().id) Modifier.focusRequester(firstChannel) else Modifier,
                            onClick = { vm.rememberSearch(vm.searchQuery); vm.play(ch, all) },
                        )
                    }
                }
                progGroups.firstOrNull { it.first == "On now" }?.let { (t, g) -> progSection(t, g) }
            }
            if (channelsFirst) channelRows()
            else if (vm.isPhone && results.channels.isNotEmpty()) item(key = "jump") { PillButton(channelsLabel, { jumpToChannels() }, compact = true) }
            if (plexFound.isNotEmpty()) {
                item(key = "plext") { SectionTitle("On Plex") }
                item(key = "plexrow") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                        items(plexFound.size, key = { "px" + plexFound[it].server.machineId + plexFound[it].ratingKey }) { i ->
                            val e = plexFound[i]
                            PosterCard(
                                title = e.title,
                                image = e.image,
                                caption = listOfNotNull(e.year, e.library).joinToString("  ·  ").ifEmpty { null },
                                progress = null,
                                onClick = { vm.rememberSearch(vm.searchQuery); vm.openPlexEntryInfo(e) },
                                modifier = Modifier.width(118.dp),
                            )
                        }
                    }
                }
            }
            for ((place, serverFound) in onServers) {
                item(key = "mst$place") { SectionTitle("On $place") }
                item(key = "msrow$place") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                        items(serverFound.size, key = { "ms" + serverFound[it].serverId + serverFound[it].id }) { i ->
                            val e = serverFound[i]
                            PosterCard(
                                title = if (e.type == "Episode") e.seriesName ?: e.title else e.title,
                                image = e.image,
                                caption = if (e.type == "Episode") listOfNotNull(e.subtitle?.substringAfter(" · ", "")?.ifEmpty { null }, e.title).joinToString(" · ") else listOfNotNull(e.year?.toString(), if (e.isSeries) "TV" else "Film").joinToString("  ·  "),
                                progress = if (!e.isSeries && e.durationMs > 0 && e.positionMs > 0 && !e.played) e.positionMs.toFloat() / e.durationMs else null,
                                onClick = { vm.rememberSearch(vm.searchQuery); if (e.type == "Movie" || e.isSeries) vm.openSiloInfo(e) else vm.playMediaItem(e) },
                                modifier = Modifier.width(118.dp),
                            )
                        }
                    }
                }
            }
            if (providerFilms.isNotEmpty()) {
                item(key = "filmt") { SectionTitle("Your provider – films" + (results.actor?.let { " with $it" } ?: "")) }
                item(key = "filmrow") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                        items(providerFilms.size, key = { "f" + providerFilms[it].id }) { i ->
                            val m = providerFilms[i]
                            PosterCard(
                                title = m.name, image = m.poster, caption = m.category, progress = null,
                                onClick = { vm.rememberSearch(vm.searchQuery); vm.openMovieInfo(m) },
                                modifier = Modifier.width(118.dp),
                            )
                        }
                    }
                }
            }
            if (providerSeries.isNotEmpty()) {
                item(key = "seriest") { SectionTitle("Your provider – series") }
                item(key = "seriesrow") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                        items(providerSeries.size, key = { "s" + providerSeries[it].id }) { i ->
                            val s = providerSeries[i]
                            PosterCard(
                                title = s.name, image = s.cover, caption = s.category, progress = null,
                                onClick = { vm.rememberSearch(vm.searchQuery); vm.openSeriesBest(s) },
                                modifier = Modifier.width(118.dp),
                            )
                        }
                    }
                }
            }
            if (!channelsFirst) channelRows()
            val yt = vm.searchYouTube
            val typed = vm.searchQuery.trim()
            if (yt.isNotEmpty()) {
                item(key = "ytt") { SectionTitle("YouTube") }
                item(key = "ytrow") {
                    // Asked for with the button: the highlight goes to the first video (the button's gone).
                    val firstVideo = remember { FocusRequester() }
                    LaunchedEffect(yt) {
                        if (ytAsked) {
                            ytAsked = false
                            kotlinx.coroutines.delay(120)
                            runCatching { firstVideo.requestFocus() }
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
                        items(yt.size, key = { "yt$it" }) { i ->
                            Box(Modifier.width(240.dp)) {
                                VideoCard(vm, yt[i], narrowScreen(), queue = yt, modifier = if (i == 0) Modifier.focusRequester(firstVideo) else Modifier)
                            }
                        }
                    }
                }
            } else if (typed.length >= 2 && vm.youTubeAllowed && !vm.youTubeApprovedOnly && vm.youtube.canSearch && vm.searchYouTubeDone != typed) {
                // Not searched as you type (each YouTube search is 1% of the day's allowance): only when asked.
                item(key = "ytask") {
                    Row(Modifier.padding(vertical = 6.dp)) {
                        PillButton(
                            if (vm.searchYouTubeBusy) "Searching YouTube…" else "▶ Search YouTube for \"${typed.take(32)}\"",
                            {
                                ytAsked = true
                                vm.searchYouTubeNow()
                            },
                            compact = true,
                        )
                    }
                }
            }
            for ((groupTitle, group) in progGroups) if (groupTitle != "On now") progSection(groupTitle, group)
        }
    }

    menuFor?.let { (ch, p) ->
        val t = System.currentTimeMillis()
        val items = buildList {
            add(MenuItem("Watch ${ch.name} live") { vm.play(ch, all) })
            if (p.start <= t && vm.canCatchup(ch, p)) add(MenuItem("Watch this programme (catch-up)") { vm.playCatchup(ch, p, all) })
            add(MenuItem("👍 More like this") { vm.rateProgramme(ch, p, like = true) })
            add(MenuItem("👎 Not for me") { vm.rateProgramme(ch, p, like = false) })
            if (p.start <= t) vm.catchupAppFor(ch)?.let { (provider, _) -> add(MenuItem("▶ Watch on ${provider.name}") { vm.openInCatchupApp(ch, p.title) }) }
            if (p.start > t) add(MenuItem(if (vm.hasReminder(ch, p)) "Cancel reminder" else "Remind me") { vm.toggleReminder(ch, p) })
            if (p.stop > t && !vm.activeProfile.kids) {
                val rec = vm.recordingFor(ch, p)
                if (rec == null) add(MenuItem("● Record") { vm.recordProgramme(ch, p) })
                add(MenuItem(if (vm.seriesLinkFor(ch, p) != null) "Cancel series link" else "🔁 Series link (record every episode)") { vm.toggleSeriesLink(ch, p) })
            }
        }
        MenuDialog(p.title, items, onDismiss = { menuFor = null }, subtitle = "${dayLabel(p.start)} ${hhmm(p.start)} · ${ch.name}")
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        color = TunerColors.TextSecondary,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}
