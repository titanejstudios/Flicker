package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.integrations.MediaServer
import com.titanejstudios.tuner.loadShow
import com.titanejstudios.tuner.showWatched
import kotlinx.coroutines.delay

/** Settings › Emby & Jellyfin: your servers, and signing in to one. */
@Composable
fun MediaServersScreen(vm: TunerViewModel) {
    val media = vm.media
    var address by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { first.requestFocus() }
        // Servers on the home network fill themselves in.
        if (!media.linked) media.discover()
    }
    Column(
        Modifier.fillMaxSize().skyBackground().verticalScroll(rememberScrollState()).padding(screenPadding(64.dp, 40.dp)),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Emby, Jellyfin & Silo", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
        Text(
            "Your own films and TV from an Emby, Jellyfin or Silo server: Carry on watching and what's new on Home, " +
                "your libraries in Films & TV, and in search. Each profile watches as itself: where you got to is saved on the server, so it matches its own apps.",
            fontSize = 17.sp, color = TunerColors.TextSecondary,
        )

        if (media.servers.isNotEmpty()) {
            Text("Signed in", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = TunerColors.TextPrimary)
            media.servers.forEach { s ->
                val name = vm.activeProfile.name
                val person = com.titanejstudios.tuner.integrations.MediaWho.personOf(s.userName)
                Text("${s.label} · ${s.name} · " + if (s.own) "$name watches as $person" else "$name's place is kept in Flicker", fontSize = 17.sp, color = Color.White)
                WrapRow(10.dp) {
                    PillButton("Open", { vm.openMediaLibrary(s) }, compact = true)
                    if (!vm.activeProfile.kids) {
                        if (s.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND) PillButton(if (s.own) "Change profile" else "Choose $name's profile", { media.pickProfile(s) }, compact = true)
                        else if (s.own) PillButton("Keep $name's place in Flicker", { media.beNobody(s.id) }, compact = true)
                        else PillButton("Watch as $person", { media.useSignIn(s) }, compact = true)
                    }
                    PillButton("Sign out", { media.remove(s) }, compact = true)
                }
            }
            if (media.servers.any { !it.own && it.kind != com.titanejstudios.tuner.integrations.SiloApi.KIND }) {
                Text("Somebody else with their own Jellyfin or Emby user: switch to their profile, then sign in below.", fontSize = 16.sp, color = TunerColors.TextSecondary)
            }
            media.titlesStatus?.let { Text(it, fontSize = 16.sp, color = TunerColors.TextSecondary) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(
                    "Quality away from home: " + if (media.quality == "auto") "Auto (fits your connection)" else "Original",
                    { media.toggleQuality() }, compact = true,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text("Add another server", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = TunerColors.TextPrimary)
        }

        if (media.found.isNotEmpty()) {
            Text("Found on this network – pick one:", fontSize = 16.sp, color = TunerColors.TextSecondary)
            WrapRow(10.dp) {
                media.found.forEach { f -> PillButton("${f.name}", { address = f.url }, selected = address == f.url, compact = true) }
            }
        } else if (media.looking) {
            Text("Looking for servers on this network…", fontSize = 16.sp, color = TunerColors.TextSecondary)
        }

        Column(Modifier.widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ServerField("Server address (e.g. 192.168.1.20:8096, https://jellyfin.example.com, or your Silo's web address)", address, KeyboardType.Uri, Modifier.focusRequester(first)) { address = it }
            ServerField("Username", username, KeyboardType.Text) { username = it }
            ServerField("Password (leave blank if there isn't one)", password, KeyboardType.Password, isPassword = true) { password = it }
        }
        media.status?.let { Text(if (media.signingIn || media.looking) it else "⚠ $it", color = if (media.signingIn) TunerColors.TextSecondary else TunerColors.Error, fontSize = 17.sp) }
        WrapRow(12.dp) {
            PillButton(if (media.signingIn) "Signing in…" else "Sign in", {
                if (address.isBlank() || username.isBlank()) return@PillButton
                media.signIn(address, username.trim(), password) {
                    address = ""
                    username = ""
                    password = ""
                }
            })
            if (!media.looking) PillButton("🔎 Find on my network", { media.discover() })
        }
        Text("Tip: the Google TV app on your phone lets you type or paste into these boxes.", fontSize = 14.sp, color = TunerColors.TextSecondary)
    }
    SiloProfileBox(media)
}

/** Silo: which of the account's profiles to use (and its PIN, if it has one). Only Back gives up signing in. */
@Composable
internal fun SiloProfileBox(media: com.titanejstudios.tuner.features.MediaServerFeature) {
    var pinFor by remember { mutableStateOf<com.titanejstudios.tuner.integrations.SiloApi.Profile?>(null) }
    val choice = media.profileChoice
    if (choice == null) {
        // (Signed in, or given up: no PIN box left behind.)
        if (pinFor != null) LaunchedEffect(Unit) { pinFor = null }
        return
    }
    if (pinFor == null) {
        MenuDialog(
            title = "Who's watching on ${choice.server.name}?",
            subtitle = media.status,
            items = choice.profiles.map { p ->
                MenuItem(p.name, listOfNotNull(if (p.primary) "main" else null, if (p.child) "child" else null, if (p.hasPin) "🔒 PIN" else null).joinToString(" · ").ifEmpty { null }) {
                    if (p.hasPin) pinFor = p else media.chooseProfile(p, null)
                }
            } + if (media.changing) listOf(MenuItem("None of these", "Your place is kept in Flicker instead") { media.beNobody(choice.server.id) }) else emptyList(),
            onDismiss = { media.cancelProfileChoice() },
            closeOnPick = false,
        )
    }
    pinFor?.let { p ->
        TextInputDialog(
            title = "PIN for ${p.name}", label = "PIN", password = true, keyboard = KeyboardType.NumberPassword,
            onDismiss = { pinFor = null },
        ) { pin ->
            pinFor = null
            media.chooseProfile(p, pin.trim())
        }
    }
}

@Composable
private fun ServerField(label: String, value: String, type: KeyboardType, modifier: Modifier = Modifier, isPassword: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next),
        modifier = modifier.fillMaxWidth(),
    )
}

/** An Emby/Jellyfin server's libraries: Carry on watching first, then each library A–Z. */
@Composable
fun MediaLibraryScreen(vm: TunerViewModel) {
    val media = vm.media
    val s = media.browsing ?: return CenterMessage("No server open")
    val compact = compactLayout(vm)
    var showingResume by remember { mutableStateOf(media.resume.any { it.serverId == s.id }) }
    var focused by remember { mutableStateOf<MediaServer.Item?>(null) }
    var menuFor by remember { mutableStateOf<MediaServer.Item?>(null) }
    var showingRequests by remember { mutableStateOf(false) }
    val resume = media.resume.filter { it.serverId == s.id }
    Column(Modifier.fillMaxSize().skyBackground().padding(horizontal = if (compact) 12.dp else 40.dp, vertical = if (compact) 10.dp else 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.width(14.dp))
            Text(if (showingResume) "Carry on watching" else media.library?.name ?: "", fontSize = 18.sp, color = TunerColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            if (s.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND && s.own) {
                PillButton("＋ My requests", { media.loadRequests(s); showingRequests = true }, compact = true)
                Spacer(Modifier.width(8.dp))
            }
            PillButton("Reload", {
                media.refresh(force = true)
                media.library?.let { media.openLibrary(it) } ?: media.openServer(s)
            }, compact = true)
        }
        Spacer(Modifier.height(10.dp))
        val chips = buildList {
            if (resume.isNotEmpty()) add("▶ Carry on watching")
            media.libraries.forEach { add(it.id) }
        }
        val label = { c: String -> if (c.startsWith("▶")) c else media.libraries.firstOrNull { it.id == c }?.let { (if (it.kind == "tvshows") "📺 " else "🎬 ") + it.name } ?: c }
        val selected = if (showingResume) "▶ Carry on watching" else media.library?.id
        if (compact && chips.isNotEmpty()) {
            CategoryChips(chips, selected, label = label) { c ->
                if (c.startsWith("▶")) showingResume = true
                else {
                    showingResume = false
                    media.libraries.firstOrNull { it.id == c }?.let { media.openLibrary(it) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (!compact) focused?.let { f ->
            FocusStrip(f.title, listOfNotNull(f.subtitle, f.rating, if (f.isSeries) "TV" else null).joinToString("  ·  "), f.image,
                if (f.isSeries) "OK opens the series  ·  hold OK for more" else "OK to watch  ·  hold OK for more")
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.weight(1f)) {
            if (!compact) LazyColumn(Modifier.width(230.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(chips.size, key = { chips[it] }) { i ->
                    val c = chips[i]
                    val isSel = c == selected
                    FocusSurface(
                        memoryKey = "mscat|$c",
                        onClick = {
                            if (c.startsWith("▶")) showingResume = true
                            else {
                                showingResume = false
                                media.libraries.firstOrNull { it.id == c }?.let { if (media.library?.id != it.id) media.openLibrary(it) }
                            }
                        },
                        selected = isSel,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                    ) { f ->
                        Text(label(c), modifier = Modifier.padding(horizontal = 14.dp), color = if (f || isSel) Color.White else TunerColors.TextSecondary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (!compact) Spacer(Modifier.width(20.dp))
            val list = if (showingResume) resume else media.libraryItems
            if (list.isEmpty()) {
                CenterMessage(if (showingResume) "Nothing part-watched" else media.libraryStatus ?: "Loading…")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (compact) 104.dp else 116.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(list.size, key = { list[it].id }) { i ->
                        val e = list[i]
                        PosterCard(
                            title = if (e.type == "Episode") e.seriesName ?: e.title else e.title,
                            image = e.image,
                            caption = if (e.type == "Episode") e.subtitle?.let { st -> st.substringAfter(" · ", st) } else e.year?.toString(),
                            progress = if (!e.isSeries && e.durationMs > 0 && e.positionMs > 0) e.positionMs.toFloat() / e.durationMs else null,
                            onClick = { vm.playMediaItem(e) },
                            onLongClick = { menuFor = e },
                            modifier = Modifier.onFocusChanged { if (it.hasFocus) focused = e },
                        )
                    }
                }
            }
        }
    }
    menuFor?.let { MediaItemMenu(vm, it) { menuFor = null } }
    // What you've asked this Silo for; OK opens its info card (which plays it once it's there).
    if (showingRequests) MenuDialog(
        title = "My requests",
        subtitle = media.requestsStatus,
        items = media.requests.orEmpty().map { r ->
            val which = if (r.seasons.isEmpty()) "" else if (r.seasons.size == 1) " · season ${r.seasons[0]}" else " · ${r.seasons.size} seasons"
            MenuItem(r.title + (r.year?.let { " ($it)" } ?: "") + which, r.label) { vm.openFilmInfo(r.title + (r.year?.let { " ($it)" } ?: ""), r.series) }
        } + MenuItem("Close") {},
        onDismiss = { showingRequests = false },
    )
}

/** A series on Emby/Jellyfin: its episodes, season by season. */
@Composable
fun MediaShowScreen(vm: TunerViewModel) {
    val media = vm.media
    val show = media.show ?: return CenterMessage("No series open")
    val eps = media.episodes
    var menuFor by remember { mutableStateOf<MediaServer.Item?>(null) }
    // The show wherever you have it, with your place in it.
    val page = rememberShowPage(vm, remember(eps) { eps.takeIf { it.isNotEmpty() }?.let { l -> ShowCopies(show.name, show.year?.toString(), null, null, listOf(show), serverEps = mapOf(show.serverId to l)) } },
        { c -> c.servers.any { it.serverId == show.serverId && it.id == show.id } }) {
        vm.loadShow(show.name, show.year?.toString(), server = show, keepFirst = true)
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val keys = page.copies?.keys.orEmpty()
    val first = remember { FocusRequester() }
    LaunchedEffect(eps.isNotEmpty()) {
        if (eps.isEmpty()) return@LaunchedEffect
        // The list at the episode you're up to (its season's heading above it), the highlight on ▶ Resume or ▶ Play next.
        page.next?.key?.let { k -> runCatching { list.scrollToItem((keys.indexOf(k) + keys.take(keys.indexOf(k) + 1).map { ShowCopies.seasonOf(it) }.distinct().size - 1).coerceAtLeast(0)) } }
        delay(80)
        runCatching { first.requestFocus() }
    }
    Column(Modifier.fillMaxSize().skyBackground().padding(screenPadding(48.dp, 28.dp))) {
        Text(show.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
        show.overview?.let { Text(it, fontSize = 15.sp, color = TunerColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp)) }
        Spacer(Modifier.height(12.dp))
        if (eps.isEmpty()) {
            CenterMessage("Loading episodes…")
            return@Column
        }
        ShowProgressBar(vm, page, first)
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var lastSeason: Int? = -1
            for (key in keys) {
                val inSeason = ShowCopies.seasonOf(key)
                if (inSeason != lastSeason) {
                    lastSeason = inSeason
                    item(key = "s$inSeason") {
                        Text(if (inSeason == 0) "Specials" else "Season $inSeason", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    }
                }
                // (Not on this server: a row for the one that has it.)
                val e = page.copies?.onServer(show.serverId, key)
                item(key = "k$key") { ShowEpisodeRow(vm, page, key, here = e != null, memoryKey = "msep|${e?.id ?: key}", onLongClick = e?.let { { menuFor = it } }) }
            }
        }
    }
    menuFor?.let { MediaItemMenu(vm, it) { menuFor = null } }
}

/** Hold OK on a film or episode: carry on, from the start, watched or not. */
@Composable
internal fun MediaItemMenu(vm: TunerViewModel, e: MediaServer.Item, onDismiss: () -> Unit) {
    MenuDialog(
        title = e.title + (e.year?.let { " ($it)" } ?: ""),
        subtitle = e.overview?.take(220),
        items = buildList {
            if (e.isSeries) add(MenuItem("Open") { vm.openMediaShow(e) })
            else {
                if (e.positionMs > 0 && !e.played) add(MenuItem("Carry on from ${clock(e.positionMs)}") { vm.playMediaItem(e) })
                add(MenuItem("Play from the beginning") { vm.playMediaItem(e, fromStart = true) })
                add(MenuItem(if (e.played) "Mark as unwatched" else "✓ Mark as watched") { vm.media.markWatched(e, !e.played); vm.showWatched(listOf(e.season to e.episode), !e.played) })
            }
            if (e.type == "Episode" && e.seriesId != null) add(MenuItem("All episodes") { vm.openMediaShow(e) })
            add(MenuItem("ℹ Info & trailer") { vm.openFilmInfo(e.title + (e.year?.let { " ($it)" } ?: ""), isSeries = e.isSeries) })
        },
        onDismiss = onDismiss,
    )
}
