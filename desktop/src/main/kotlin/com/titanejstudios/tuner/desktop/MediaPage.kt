package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.integrations.MediaServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Emby & Jellyfin on the PC: sign in, Carry on watching, your libraries, a series' episodes. */
@Composable
fun MediaPage(app: AppState) {
    val scope = rememberCoroutineScope()
    var serverId by remember { mutableStateOf(app.mediaServers.firstOrNull()?.id) }
    val server = serverId?.let { app.mediaServer(it) }
    var libraries by remember { mutableStateOf<List<MediaServer.Library>>(emptyList()) }
    var library by remember { mutableStateOf<MediaServer.Library?>(null) }
    var items by remember { mutableStateOf<List<MediaServer.Item>?>(null) }
    var show by remember { mutableStateOf<MediaServer.Item?>(null) }
    var episodes by remember { mutableStateOf<List<MediaServer.Item>?>(null) }
    var filter by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(app.mediaServers.isEmpty()) }

    // (Another profile, or another person on the server: from the top.)
    LaunchedEffect(server?.id, server?.userName, server?.own, app.profileId, app.siloLibraries) {
        library = null
        items = null
        if (app.openMediaShow == null) show = null
        val s = server ?: return@LaunchedEffect
        libraries = withContext(Dispatchers.IO) { runCatching { app.media.libraries(s) }.getOrDefault(emptyList()) }
            // Kids only see the ones ticked for them.
            .let { all -> if (app.kids) com.titanejstudios.tuner.integrations.KidsSilo.on(s, app.siloLibraries).let { theirs -> all.filter { it.id in theirs } } else all }
    }
    fun openLibrary(l: MediaServer.Library) {
        val s = server ?: return
        library = l
        show = null
        items = null
        filter = ""
        scope.launch {
            items = withContext(Dispatchers.IO) {
                val all = ArrayList<MediaServer.Item>()
                var start = 0
                while (true) {
                    val (page, total) = runCatching { app.media.libraryItems(s, l.id, start, 500) }.getOrNull() ?: break
                    all += page.map { app.mineOnServer(it) }
                    start += page.size
                    if (page.isEmpty() || start >= total || start >= 5_000) break
                }
                all
            }
        }
    }
    fun openShow(i: MediaServer.Item) {
        val s = app.mediaServer(i.serverId) ?: return
        val id = if (i.isSeries) i.id else i.seriesId ?: return
        show = if (i.isSeries) i else i.copy(id = id, type = "Series", name = i.seriesName ?: i.name)
        episodes = null
        show?.let { app.shows.load(it.name, it.year?.takeIf { _ -> i.isSeries }?.toString(), server = it) }
        scope.launch { episodes = withContext(Dispatchers.IO) { runCatching { app.media.episodes(s, id) }.getOrDefault(emptyList()) }.map { app.mineOnServer(it) } }
    }
    // Picked from Films, Series or an actor's page.
    LaunchedEffect(app.openMediaShow) {
        app.openMediaShow?.let {
            openShow(it)
            app.openMediaShow = null
        }
    }
    fun menuFor(i: MediaServer.Item, refresh: () -> Unit = {}): List<Pair<String, () -> Unit>> = buildList {
        if (i.isSeries) return@buildList
        add("⏮ From the start" to { app.playMedia(i, fromStart = true) })
        add((if (i.played) "↺ Mark as unwatched" else "✓ Mark as watched") to { app.setMediaWatched(i, !i.played, refresh) })
        if (i.type == "Episode" && i.seriesId != null) add("All episodes" to { openShow(i) })
    }

    var requestsOf by remember { mutableStateOf<MediaServer.Server?>(null) }
    requestsOf?.let { s -> MyRequests(app, s) { requestsOf = null } }

    var picking by remember { mutableStateOf(false) }
    if (picking && server != null) PickSiloProfile(app, server) { picking = false }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Emby, Jellyfin & Silo", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(10.dp))
        if (app.kids && server == null) {
            app.mediaServers.firstOrNull()?.let { s -> LaunchedEffect(s.id) { serverId = s.id; adding = false } }
            Text("Nothing's been picked for ${app.profile?.name ?: "this profile"} yet – a grown-up can tick Silo libraries for them on the TV, in Settings › their profile.", color = Soft, fontSize = 15.sp)
            return@Column
        }
        if (!app.kids && (adding || app.mediaServers.isEmpty())) {
            SignInForm(app, canCancel = app.mediaServers.isNotEmpty(), onDone = {
                adding = false
                serverId = app.mediaServers.lastOrNull()?.id
                // Which of its profiles are you?
                if (app.mediaServers.lastOrNull()?.let { it.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND && !it.own } == true && !app.kids) picking = true
            }, onCancel = { adding = false })
            return@Column
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (app.mediaServers.size > 1) items(app.mediaServers, key = { "srv" + it.id }) { s ->
                Pill("${s.label}: ${s.name}", selected = server?.id == s.id) { serverId = s.id; show = null }
            }
            item { Pill("Carry on watching", selected = library == null && show == null) { library = null; show = null } }
            items(libraries, key = { it.id }) { l -> Pill(l.name, selected = library?.id == l.id && show == null) { openLibrary(l) } }
            item {
                Pill(if (app.config.mediaQuality == "auto") "Quality away from home: Auto" else "Quality away from home: Original") {
                    app.config.mediaQuality = if (app.config.mediaQuality == "auto") "original" else "auto"
                    app.saveSoon()
                }
            }
            server?.takeIf { it.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND && it.own }?.let { s ->
                item { Pill("＋ My requests") { requestsOf = s } }
            }
            if (!app.kids) server?.let { s ->
                val person = com.titanejstudios.tuner.integrations.MediaWho.personOf(s.userName)
                item {
                    if (s.kind == com.titanejstudios.tuner.integrations.SiloApi.KIND) Pill(if (s.own) "👤 Watching as $person" else "👤 Choose your Silo profile", selected = !s.own) { picking = true }
                    else if (s.own) Pill("👤 Watching as $person – stop") { app.watchAs(s.id, null) }
                    else Pill("👤 Watch as $person") { app.useMediaSignIn(s.id) }
                }
            }
            if (!app.kids) item { Pill("＋ Add a server") { adding = true } }
            if (!app.kids) server?.let { s -> item { Pill("Sign out of ${s.name}") { app.signOutMedia(s); serverId = app.mediaServers.firstOrNull()?.id } } }
        }
        Spacer(Modifier.height(14.dp))
        val sh = show
        val lib = library
        when {
            sh != null -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill("‹ Back") { show = null }
                    Spacer(Modifier.width(12.dp))
                    Text(sh.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                val eps = episodes
                if (eps == null) Text("Loading episodes…", color = Soft, fontSize = 15.sp)
                else {
                val page = app.shows.page(remember(eps) { ShowCopies(sh.name, sh.year?.toString(), null, null, listOf(sh), serverEps = mapOf(sh.serverId to eps)) }) { c -> c.servers.any { it.serverId == sh.serverId && it.id == sh.id } }
                ShowMainButton(app, page)
                Spacer(Modifier.height(10.dp))
                val keys = page.copies?.keys.orEmpty()
                val list = androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(page.next?.key) { page.next?.key?.let { k -> if (k in keys) list.scrollToItem(keys.indexOf(k)) } }
                LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(keys.size, key = { keys[it] }) { n ->
                        val key = keys[n]
                        val e = page.copies?.onServer(sh.serverId, key)
                        if (e == null) {
                            OtherEpisodeRow(app, page, key)
                            return@items
                        }
                        val mark = page.marks[key]
                        val ticked = mark?.done == true
                        WithMenu(listOf(
                            "⏮ From the start" to { app.shows.play(key, fromStart = true) },
                            (if (ticked) "↺ Mark as unwatched" else "✓ Mark as watched") to { app.setMediaWatched(e, !ticked); page.copies?.let { app.shows.changed(it, listOf(key), !ticked) } },
                        )) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Panel)
                                    .clickable { app.shows.play(key, fromStart = ticked) }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    (if (ticked) "✓ " else if ((mark?.positionMs ?: 0L) > 0) "▶ " else "") + "S${e.season ?: "?"} E${e.episode ?: "?"}  ${e.title}",
                                    color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                )
                                if (e.durationMs > 0) Text("${e.durationMs / 60_000} min", color = Soft, fontSize = 13.sp)
                            }
                        }
                    }
                }
                }
            }
            lib == null -> {
                val mine = app.mediaResume.filter { it.serverId == server?.id }
                if (mine.isEmpty()) Text("Nothing to carry on with on ${server?.name ?: "this server"}.", color = Soft, fontSize = 15.sp)
                LazyVerticalGrid(GridCells.Adaptive(240.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(mine, key = { it.id }) { i ->
                        WithMenu(menuFor(i)) {
                            WideTile(
                                if (i.type == "Episode") i.seriesName ?: i.title else i.title, i.backdrop ?: i.image,
                                if (i.type == "Episode") listOfNotNull(i.subtitle?.substringAfter(" · ", "")?.ifEmpty { null }, i.title).joinToString(" · ") else i.year?.toString(),
                                progress = if (i.durationMs > 0 && i.positionMs > 0) i.positionMs.toFloat() / i.durationMs else null,
                            ) { app.playMedia(i) }
                        }
                    }
                }
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(filter, { filter = it }, singleLine = true, placeholder = { Text("Find in ${lib.name}") }, modifier = Modifier.width(280.dp))
                }
                Spacer(Modifier.height(10.dp))
                val list = items
                if (list == null) Text("Loading ${lib.name}…", color = Soft, fontSize = 15.sp)
                else {
                    val q = filter.trim().lowercase()
                    LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(if (q.isEmpty()) list else list.filter { it.name.lowercase().contains(q) }, key = { it.id }) { i ->
                            WithMenu(menuFor(i) { openLibrary(lib) }) {
                                PosterTile(i.name + if (i.played && !i.isSeries) " ✓" else "", i.image, i.year?.toString(),
                                    progress = if (i.durationMs > 0 && i.positionMs > 0 && !i.played) i.positionMs.toFloat() / i.durationMs else null) {
                                    if (i.isSeries) openShow(i) else app.playMedia(i)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignInForm(app: AppState, canCancel: Boolean, onDone: () -> Unit, onCancel: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<MediaServer.Found>>(emptyList()) }
    LaunchedEffect(Unit) { found = withContext(Dispatchers.IO) { app.media.discover() } }
    Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Sign in to your Emby, Jellyfin or Silo server to watch your own films and TV here. Where you got to is saved on the server, so it matches your TV and its own apps.",
            color = Soft, fontSize = 15.sp,
        )
        if (found.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Found:", color = Soft, fontSize = 14.sp, modifier = Modifier.align(Alignment.CenterVertically))
            found.forEach { f -> Pill(f.name, selected = address == f.url) { address = f.url } }
        }
        OutlinedTextField(address, { address = it }, singleLine = true, placeholder = { Text("Server address, e.g. 192.168.1.20:8096") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(user, { user = it }, singleLine = true, placeholder = { Text("Username") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, singleLine = true, placeholder = { Text("Password (blank if there isn't one)") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        problem?.let { Text("⚠ $it", color = Color(0xFFFF8A8A), fontSize = 15.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (busy) "Signing in…" else "Sign in", selected = true) {
                if (busy || address.isBlank() || user.isBlank()) return@Pill
                busy = true
                problem = null
                scope.launch {
                    problem = app.signInMedia(address, user.trim(), password)
                    busy = false
                    if (problem == null) onDone()
                }
            }
            if (canCancel) Pill("Cancel") { onCancel() }
        }
    }
}

/** Home's "Carry on watching on Jellyfin" tile. */
@Composable
fun MediaResumeTile(app: AppState, i: MediaServer.Item) {
    WideTile(
        if (i.type == "Episode") i.seriesName ?: i.title else i.title, i.backdrop ?: i.image,
        if (i.type == "Episode") listOfNotNull(i.subtitle?.substringAfter(" · ", "")?.ifEmpty { null }, i.title).joinToString(" · ") else i.year?.toString(),
        progress = if (i.durationMs > 0 && i.positionMs > 0) i.positionMs.toFloat() / i.durationMs else null, width = 260.dp,
    ) { app.playMedia(i) }
}

/** Home's "New on Jellyfin" tile (a series opens the Emby & Jellyfin page). */
@Composable
fun MediaNewTile(app: AppState, i: MediaServer.Item) {
    PosterTile(i.name, i.image, i.year?.toString() ?: if (i.isSeries) "TV" else null, width = 140.dp) {
        if (i.isSeries) app.page = Page.Media else app.playMedia(i)
    }
}

/** Which of the account's Silo profiles is the person watching (or none: their place is kept in Flicker)? */
@Composable
private fun PickSiloProfile(app: AppState, s: MediaServer.Server, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var profiles by remember(s.id) { mutableStateOf<List<com.titanejstudios.tuner.integrations.SiloApi.Profile>?>(null) }
    var problem by remember(s.id) { mutableStateOf<String?>(null) }
    var pinFor by remember(s.id) { mutableStateOf<com.titanejstudios.tuner.integrations.SiloApi.Profile?>(null) }
    var pin by remember(s.id) { mutableStateOf("") }
    LaunchedEffect(s.id) {
        val r = withContext(Dispatchers.IO) { runCatching { app.siloProfiles(s.id) } }
        problem = r.exceptionOrNull()?.let { "Couldn't read the profiles: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}" }
        profiles = r.getOrDefault(emptyList())
    }
    fun pick(p: com.titanejstudios.tuner.integrations.SiloApi.Profile, code: String?) {
        problem = null
        scope.launch {
            runCatching { app.pickSiloProfile(s.id, p, code) }
                .onSuccess { if (it) onClose() else problem = "That PIN isn't right – try again" }
                .onFailure { problem = "Couldn't open ${p.name}: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}" }
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Panel).padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Who's ${app.profile?.name ?: "watching"} on ${s.name}?", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            val asking = pinFor
            if (profiles == null) Text("Loading…", color = Soft, fontSize = 15.sp)
            if (asking == null) profiles?.forEach { p -> Pill(p.name + if (p.hasPin) "  🔒" else "") { if (p.hasPin) pinFor = p else pick(p, null) } }
            else {
                OutlinedTextField(pin, { pin = it }, singleLine = true, placeholder = { Text("PIN for ${asking.name}") }, visualTransformation = PasswordVisualTransformation())
                Pill("OK", selected = true) { pick(asking, pin.trim()); pin = "" }
            }
            problem?.let { Text("⚠ $it", color = Color(0xFFFF8A8A), fontSize = 15.sp) }
            Pill("None of these – keep my place in Flicker") { app.watchAs(s.id, null); onClose() }
            Pill("Close") { onClose() }
        }
    }
}

/** What you've asked this Silo server for, and how far each has got. */
@Composable
private fun MyRequests(app: AppState, s: MediaServer.Server, onClose: () -> Unit) {
    var asked by remember(s.id) { mutableStateOf<List<com.titanejstudios.tuner.integrations.SiloApi.Asked>?>(null) }
    var problem by remember(s.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(s.id) {
        val r = withContext(Dispatchers.IO) { runCatching { app.media.silo.myRequests(s) } }
        problem = r.exceptionOrNull()?.let { "Couldn't load your requests: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}" }
        asked = r.getOrDefault(emptyList())
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Panel).padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("My requests", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            val list = asked
            when {
                problem != null -> Text(problem.orEmpty(), color = Soft, fontSize = 15.sp)
                list == null -> Text("Loading…", color = Soft, fontSize = 15.sp)
                list.isEmpty() -> Text("Nothing asked for yet.", color = Soft, fontSize = 15.sp)
                else -> LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list.size) { i ->
                        Column {
                            Text(list[i].title + (list[i].year?.let { " ($it)" } ?: ""), color = Color.White, fontSize = 16.sp)
                            Text(list[i].label, color = Soft, fontSize = 14.sp)
                        }
                    }
                }
            }
            Pill("Close") { onClose() }
        }
    }
}
