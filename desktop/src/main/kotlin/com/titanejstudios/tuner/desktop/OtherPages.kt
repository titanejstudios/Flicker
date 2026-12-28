package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.ShowCopies
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

// ---------------- Plex ----------------

@Composable
fun PlexPage(app: AppState) {
    val scope = rememberCoroutineScope()
    var section by remember { mutableStateOf<Plex.Section?>(null) }
    var items by remember { mutableStateOf<List<Plex.Entry>?>(null) }
    var show by remember { mutableStateOf<Plex.Entry?>(null) }
    var episodes by remember { mutableStateOf<List<Plex.Entry>?>(null) }
    var sort by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    var season by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(app.plexLinked) { if (app.plexLinked && app.plexServers.isEmpty()) app.loadPlex() }
    fun loadShow(e: Plex.Entry) {
        show = e
        episodes = null
        season = null
        app.shows.load(e.title, e.year, plex = e)
        scope.launch { episodes = withContext(Dispatchers.IO) { runCatching { app.plex.episodes(e) }.getOrDefault(emptyList()) } }
    }
    fun loadSection(s: Plex.Section) {
        items = null
        scope.launch { items = withContext(Dispatchers.IO) { runCatching { app.plex.sectionItems(s, sort) }.getOrDefault(emptyList()) } }
    }
    // "Go to show" from the player.
    LaunchedEffect(app.plexShowRequest) {
        app.plexShowRequest?.let { e ->
            app.plexShowRequest = null
            loadShow(e)
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Plex", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        if (!app.plexLinked) {
            Spacer(Modifier.height(12.dp))
            val code = app.plexCode
            if (code == null) {
                Text("Link your Plex account to watch your Plex films and shows here.", color = Soft, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                Pill("Link Plex", selected = true) { app.linkPlex() }
            } else {
                Text("Go to plex.tv/link and enter this code:", color = Soft, fontSize = 15.sp)
                Text(code, color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(vertical = 10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("Open plex.tv/link ↗", selected = true) { openInBrowser("https://plex.tv/link") }
                    Pill("Cancel") { app.cancelPlexLink() }
                }
            }
            return@Column
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Pill("Continue watching", selected = section == null) { section = null; show = null } }
            items(app.plexSectionsForMe, key = { it.id }) { s ->
                Pill(s.title, selected = section?.id == s.id) {
                    section = s
                    show = null
                    filter = ""
                    loadSection(s)
                }
            }
            // Away from home: Auto converts big films to fit the connection; Original always plays the file.
            item {
                var q by remember { mutableStateOf(app.config.plexQuality) }
                Pill(if (q == "auto") "Quality away from home: Auto" else "Quality away from home: Original") {
                    q = if (q == "auto") "original" else "auto"
                    app.config.plexQuality = q
                    runCatching { app.config.save() }
                }
            }
        }
        val secNow = section
        if (secNow != null && show == null) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(filter, { filter = it }, singleLine = true, placeholder = { Text("Find in ${secNow.title}") }, modifier = Modifier.width(260.dp))
            for ((key, label) in listOf(null to "A–Z", "addedAt:desc" to "Newest", "year:desc" to "Year", "rating:desc" to "Rating", "lastViewedAt:desc" to "Watched lately")) {
                Pill(label, selected = sort == key) { sort = key; loadSection(secNow) }
            }
        }
        Spacer(Modifier.height(14.dp))
        val sh = show
        val sec = section
        when {
            sh != null -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill("‹ Back") { show = null }
                    Spacer(Modifier.width(12.dp))
                    Text(sh.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                val eps = episodes
                val page = app.shows.page(remember(eps) { eps?.let { l -> ShowCopies(sh.title, sh.year, null, sh, emptyList(), plexEps = l) } }) { it.plex?.ratingKey == sh.ratingKey }
                if (!eps.isNullOrEmpty()) {
                    ShowMainButton(app, page)
                    Spacer(Modifier.height(10.dp))
                }
                val seasons = page.copies?.seasons.orEmpty()
                val upTo = page.next?.key?.let { ShowCopies.seasonOf(it) } ?: seasons.lastOrNull()
                val sn = season ?: upTo
                if (seasons.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    items(seasons, key = { it }) { n -> Pill(if (n == 0) "Specials" else "Season $n", selected = n == sn) { season = n } }
                }
                if (eps == null) Text("Loading episodes…", color = Soft, fontSize = 15.sp)
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val others = page.copies?.keys.orEmpty().filter { k -> (sn == null || ShowCopies.seasonOf(k) == sn) && page.copies?.onPlex(k) == null }
                    items(others, key = { "o$it" }) { k -> OtherEpisodeRow(app, page, k) }
                    items(eps.filter { sn == null || it.season == sn }, key = { it.ratingKey }) { e ->
                        val key = ShowCopies.key(e.season, e.episode)
                        val ticked = page.marks[key]?.done == true
                        WithMenu(listOf(
                            "▶ Play" to { app.shows.play(key, fromStart = ticked) },
                            "⏮ From the start" to { app.shows.play(key, fromStart = true) },
                            (if (ticked) "↺ Mark as unwatched" else "✓ Mark as watched") to { app.setPlexWatched(e, !ticked) { loadShow(sh) }; page.copies?.let { app.shows.changed(it, listOf(key), !ticked) } },
                        )) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Panel)
                                .clickable { app.shows.play(key, fromStart = ticked) }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(150.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(PanelLight)) {
                                NetImage(e.image, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("S${e.season} E${e.episode}  ${e.title}" + if (ticked) "  ✓" else "", color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                e.summary?.let { Text(it, color = Soft, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                        }
                    }
                }
            }
            sec == null -> {
                if (app.plexDeck.isEmpty()) Text(if (app.plexServers.isEmpty()) "Looking for your Plex servers…" else "Nothing to carry on with.", color = Soft, fontSize = 15.sp)
                LazyVerticalGrid(GridCells.Adaptive(240.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(app.plexDeck, key = { it.ratingKey }) { p ->
                        WideTile(p.title, p.image, p.subtitle, progress = if (p.durationMs > 0) p.viewOffsetMs.toFloat() / p.durationMs else null) {
                            app.playPlex(p.ratingKey, p.title, p.subtitle, p.image, p.playUrl, p.server, p.viewOffsetMs)
                        }
                    }
                }
            }
            else -> {
                val list = items
                if (list == null) Text("Loading ${sec.title}…", color = Soft, fontSize = 15.sp)
                else LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val q = filter.trim().lowercase()
                    items(if (q.isEmpty()) list else list.filter { it.title.lowercase().contains(q) }, key = { it.ratingKey }) { e ->
                        WithMenu(
                            if (e.isShow) emptyList()
                            else listOf((if (e.watched) "↺ Mark as unwatched" else "✓ Mark as watched") to { app.setPlexWatched(e, !e.watched) { loadSection(sec) } }),
                        ) {
                        PosterTile(e.title + if (e.watched && !e.isShow) " ✓" else "", e.image, e.year, progress = if (e.durationMs > 0 && e.viewOffsetMs > 0) e.viewOffsetMs.toFloat() / e.durationMs else null) {
                            if (e.isShow) loadShow(e)
                            else app.playPlex(e.ratingKey, e.title, e.year, e.image, e.playUrl, e.server, e.viewOffsetMs)
                        }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- YouTube ----------------

// ---------------- Settings ----------------

@Composable
fun SettingsPage(app: AppState) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PcProfile?>(null) }
    var managing by remember { mutableStateOf(false) }
    var addingProfile by remember { mutableStateOf(false) }
    var logVersion by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(24.dp))
                // Search: shows only the sections whose name or contents match.
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Search settings") }, modifier = Modifier.width(360.dp))
                if (query.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Pill("✕") { query = "" }
                }
            }
        }
        if (query.isBlank()) item { PcQuickSettings(app) }
        with(PcSettingsScope(this, query)) {

        section("Sync with your TV")
        item {
            Card {
                val code = app.signInCode
                when {
                    !app.sync.configured -> Text("This copy of Flicker was built without Google sign-in (the GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET secrets).", color = Soft, fontSize = 14.sp)
                    code != null -> {
                        Text("On your phone or computer, go to ${code.url} and enter:", color = Soft, fontSize = 15.sp)
                        Text(code.userCode, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(vertical = 8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill("Open ${code.url} ↗", selected = true) { openInBrowser(code.url) }
                            Pill("Cancel") { app.cancelSignIn() }
                        }
                    }
                    !app.signedIn -> {
                        Text(
                            "Sign in with the same Google account as Flicker on your TV (Settings › Sync between houses). Your channels, " +
                                "profiles, favourites, My list and Continue watching come across, and what you watch here goes back.",
                            color = Soft, fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Pill("Sign in with Google", selected = true) { app.startSignIn() }
                    }
                    else -> {
                        Text("Signed in" + (app.config.googleEmail?.let { " as $it" } ?: ""), color = Color.White, fontSize = 15.sp)
                        Text(
                            if (app.config.lastSync > 0) "Last synced at ${time(app.config.lastSync)} · every 3 minutes while Flicker's open" else "Not synced yet",
                            color = Soft, fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill("↻ Sync now", selected = true) { app.syncSoon(0) }
                            Pill(if (app.config.useTvPlaylists) "✓ Use the TV's playlists" else "Use the TV's playlists") {
                                app.config.useTvPlaylists = !app.config.useTvPlaylists
                                app.config.save()
                                app.listsVersion++
                                if (app.config.useTvPlaylists) app.syncSoon(0)
                            }
                            Pill("Sign out") { app.signOut() }
                        }
                    }
                }
                app.syncStatus?.let { Text(it, color = Gold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        }

        section("Playlists")
        item {
            Card {
                val version = app.listsVersion
                if (app.config.sources.isEmpty()) Text("No playlists yet.", color = Soft, fontSize = 14.sp)
                for (s in app.config.sources) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, color = Color.White, fontSize = 15.sp)
                            Text(if (s is Source.Xtream) "Xtream · ${s.server}" else "M3U", color = Soft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!app.config.useTvPlaylists || !app.signedIn) Pill("Remove") {
                            app.config.sources = app.config.sources - s
                            app.config.save()
                            app.listsVersion = version + 1
                            app.reload()
                        }
                    }
                }
                if (app.config.useTvPlaylists && app.signedIn) Text("These come from your TV. Turn off \"Use the TV's playlists\" to choose your own.", color = Soft, fontSize = 12.sp)
                else {
                    Spacer(Modifier.height(8.dp))
                    Pill("+ Add a playlist", selected = true) { adding = true }
                }
            }
        }

        section("Channels")
        item {
            Card {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (app.englishOnly) "✓ English channels only" else "English channels only") {
                        app.englishOnly = !app.englishOnly
                        app.config.englishOnly = app.englishOnly
                        app.config.save()
                        app.reload()
                    }
                    Pill(if (app.config.mergeVersions) "✓ Merge HD/SD copies" else "Merge HD/SD copies") {
                        app.config.mergeVersions = !app.config.mergeVersions
                        app.config.save()
                        app.listsVersion++
                        app.reload()
                    }
                    // Adult films and series (by title or category) – shared with your TVs; always hidden for kids.
                    Pill(if (app.config.hideAdult) "✓ Hide adult films and series" else "Hide adult films and series") {
                        app.config.hideAdult = !app.config.hideAdult
                        app.config.save()
                        app.listsVersion++
                        app.syncSoon()
                    }
                    Pill("↻ Reload channels and guide") { app.reload() }
                    // Which "4K" channels really are (shared with your TVs, which check them too).
                    Pill(app.sport.fourKProgress ?: "Check 4K channels") { app.checkFourK() }
                }
                WatchForSettings(app)
                // Backup guide (remove with the module) – personal use.
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(if (app.backupGuideOn) "✓ Use extra guide sources" else "Use extra guide sources") { app.setBackupGuide(!app.backupGuideOn) }
                    Text(
                        app.backupGuideStatus ?: "Fills channels with no listings from free guides (EPGTalk, Freeview-EPG, epg.pw). Matches you fix on the TV come across with the sync.",
                        color = Soft, fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("☰ Manage groups and channels", selected = true) { managing = true }
                    Pill(app.checking?.let { "■ Stop · $it" } ?: "🩺 Check my channels") { if (app.checking != null) app.stopChecking() else app.checkChannels() }
                    val mv = app.manageVersion
                    Pill(if (app.config.hideOffline) "✓ Hide channels that don't answer" else "Hide channels that don't answer") { app.setHideOffline(!app.config.hideOffline) }
                    if (app.config.offline.isNotEmpty()) Pill("Clear the list (${app.config.offline.size})") { app.clearOffline() }
                    Pill(if (app.config.syncLayout) "✓ Same layout as my TV and phone" else "Same layout as my TV and phone") { app.toggleSyncLayout() }
                }
                Text(
                    "Hide, rename, reorder or lock groups; hide channels; fix a channel's missing guide. " +
                        "The check tries your favourites and every channel (up to 600) to see which don't answer.",
                    color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
                if (app.problems.isNotEmpty()) Text(app.problems.joinToString("\n"), color = Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }

        section("This PC")
        item {
            Card {
                val v = app.listsVersion
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (app.config.keepRunning) "✓ Keep running in the tray" else "Keep running in the tray") {
                        app.config.keepRunning = !app.config.keepRunning
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                    Pill((if (app.config.startWithWindows) "✓ " else "") + (if (PcSystem.isLinux) "Start when I sign in" else "Start with Windows")) { app.setStartWithWindows(!app.config.startWithWindows) }
                }
                Text(
                    "In the tray, closing the window leaves Flicker running, so recordings and reminders carry on (right-click its icon › Quit to close it).",
                    color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (app.config.showNumbers) "✓ Channel numbers" else "Channel numbers") {
                        app.config.showNumbers = !app.config.showNumbers
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                    Pill(if (app.config.deinterlace) "✓ Smooth out old channels (deinterlace)" else "Smooth out old channels (deinterlace)") {
                        app.config.deinterlace = !app.config.deinterlace
                        app.player.deinterlace = app.config.deinterlace
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                }
                Text("Type a channel's number (on Live TV, Home or the guide) to go straight to it.", color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (app.config.normalise) "✓ Even out loud and quiet channels" else "Even out loud and quiet channels") {
                        app.config.normalise = !app.config.normalise
                        app.player.normalise = app.config.normalise
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                    Pill((if (app.config.notifications) "✓ " else "") + (if (PcSystem.isLinux) "Notifications" else "Windows notifications")) {
                        app.config.notifications = !app.config.notifications
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                }
                Text("Notifications: reminders and finished recordings pop up in the corner, even with Flicker in the tray.", color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (app.config.recaps) "✓ Previously on…" else "Previously on…") {
                        app.config.recaps = !app.config.recaps
                        app.config.save()
                        app.listsVersion = v + 1
                    }
                    Pill(if (app.miniOnTop) "✓ Mini player stays on top" else "Mini player stays on top") { app.toggleMiniOnTop() }
                }
                Text("Previously on…: starting an episode after a break shows what happened in the one before.", color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Text("Sound and subtitles (${app.profile?.name ?: "this profile"})", color = Color.White, fontSize = 14.sp)
                val (audio, subs, describe) = app.config.languagesOf(app.profileId)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Pill("Sound: " + app.languageLabel(audio)) {
                        val c = app.languageChoices
                        app.setLanguages(c[(c.indexOf(audio) + 1) % c.size], subs, describe)
                    }
                    Pill("Subtitles: " + if (subs == null) "Off" else app.languageLabel(subs)) {
                        val c = app.languageChoices
                        app.setLanguages(audio, c[(c.indexOf(subs) + 1) % c.size], describe)
                    }
                    Pill(if (describe) "✓ Audio description" else "Audio description") { app.setLanguages(audio, subs, !describe) }
                }
                Text("Picked a moment after something starts, when it has more than one.", color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Text("Text size", color = Color.White, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    for ((label, scale) in listOf("Normal" to 1f, "Large" to 1.15f, "Extra large" to 1.3f)) Pill(label, selected = uiScale == scale) {
                        uiScale = scale
                        app.config.textScale = scale
                        app.config.save()
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Artwork screensaver (nothing playing, no mouse or keys)", color = Color.White, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    for (m in listOf(0, 5, 10, 30)) Pill(if (m == 0) "Off" else "After $m min", selected = app.config.screensaverMin == m && v >= 0) { app.setScreensaver(m); app.listsVersion = v + 1 }
                }
                Spacer(Modifier.height(10.dp))
                Text("Colour theme (the same themes as the TV)", color = Color.White, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                    for (t in Themes) Pill(t.name, selected = currentTheme.name == t.name) {
                        currentTheme = t
                        app.config.theme = t.name
                        app.config.save()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Pill(if (themeGlow) "✨ Glow: on" else "✨ Glow: off", selected = themeGlow) {
                        themeGlow = !themeGlow
                        app.config.themeGlow = themeGlow
                        app.config.save()
                    }
                }
            }
        }

        section("Plex")
        item {
            Card {
                if (app.plexLinked) {
                    Text("Linked · ${app.plexServers.size} server(s)", color = Color.White, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    Pill("Unlink Plex") { app.unlinkPlex() }
                } else Pill("Link Plex", selected = true) { app.page = Page.Plex; app.linkPlex() }
            }
        }

        if (app.config.profiles.isNotEmpty()) {
            section("Profiles")
            item {
                Card {
                    Text("From your TV – changes here go back to it. Kids' profiles see only their channels.", color = Soft, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (p in app.config.profiles) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Avatar(p, 54, selected = p.id == app.profileId) { app.chooseProfile(p) }
                            Text(p.name, color = Color.White, fontSize = 12.sp)
                            if (!app.kids || app.grownUp) Text("Edit", color = Sky, fontSize = 11.sp, modifier = Modifier.clickable { editing = p }.padding(2.dp))
                            if (p.kids) Text("${app.minutesToday(p)} min today", color = Soft, fontSize = 10.sp)
                        }
                        if (!app.kids || app.grownUp) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.width(54.dp).height(54.dp).clip(androidx.compose.foundation.shape.CircleShape).background(PanelLight).clickable { addingProfile = true },
                                contentAlignment = Alignment.Center,
                            ) { Text("+", color = Color.White, fontSize = 26.sp) }
                            Text("Add", color = Color.White, fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                        if (!app.kids || app.grownUp) Pill(if (app.config.pin != null) "🔒 Change the PIN" else "🔒 Set a PIN") { app.changePin() }
                        Text("The PIN goes to the TV too. Kids' daily time is counted here as well.", color = Soft, fontSize = 12.sp)
                    }
                }
            }
        }

        if (!app.kids) {
            section("Home")
            item {
                Card {
                    val v = app.listsVersion
                    Text("Which rows Home shows, and in what order.", color = Soft, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    for ((k, on) in app.homeRows) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
                        Text((app.homeRowNames[k] ?: k) + if (v < 0) "" else "", color = if (on) Color.White else Soft, fontSize = 14.sp, modifier = Modifier.width(260.dp))
                        Pill(if (on) "👁 Shown" else "🚫 Hidden", selected = on) { app.toggleHomeRow(k) }
                        Pill("▲") { app.moveHomeRow(k, -1) }
                        Pill("▼") { app.moveHomeRow(k, 1) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pill("Standard order") { app.resetHomeRows() }
                        Pill("Forget what I like (recommendations)") { app.forgetTaste() }
                    }
                    Text("Top picks, Your shows and Missed it? learn from what each profile watches on this PC.", color = Soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }

        if (app.traktAvailable && !app.kids) {
            section("Trakt")
            item {
                Card {
                    val code = app.traktCode
                    when {
                        app.traktUser != null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Linked to ${app.traktUser} – films and episodes you finish are logged.", color = Color.White, fontSize = 14.sp)
                            Pill("Import what I've watched") { app.importTraktWatched() }
                            Pill("Unlink") { app.unlinkTrakt() }
                        }
                        code != null -> Column {
                            Text("Go to ${code.url} and enter:", color = Soft, fontSize = 14.sp)
                            Text(code.userCode, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(vertical = 6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Pill("Open ${code.url} ↗", selected = true) { openInBrowser(code.url) }
                                Pill("Cancel") { app.traktCode = null }
                            }
                        }
                        else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Log what you watch to trakt.tv, and skip films you've already seen.", color = Soft, fontSize = 13.sp)
                            Pill("Link Trakt", selected = true) { app.linkTrakt() }
                        }
                    }
                }
            }
        }

        section("Reminders")
        item {
            Card {
                val v = app.listsVersion
                val list = app.config.reminders.sortedBy { it.start }
                if (list.isEmpty() || v < 0) Text("No reminders set. Click a programme that's coming up (Guide or Home) to set one.", color = Soft, fontSize = 13.sp)
                val fmt = remember { java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.UK) }
                for (r in list) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Text("⏰ ${fmt.format(java.util.Date(r.start))}  ${r.title}  ·  ${r.channelName}", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Pill("Cancel") { app.cancelReminder(r) }
                }
            }
        }

        section("Backup")
        item {
            Card {
                Text("Save all of Flicker's settings to a file (playlists, profiles, lists, groups, recordings list), or put them back.", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Pill("💾 Save a backup…", selected = true) { app.backUp() }
                    Pill("Restore a backup…") { app.restore() }
                }
            }
        }

        section("Problem log")
        item {
            Card {
                val lines = remember(logVersion) {
                    runCatching { com.titanejstudios.tuner.data.AppLog.file.readLines().filter { it.isNotBlank() && !it.startsWith("\t") }.takeLast(12) }.getOrDefault(emptyList())
                }
                Text("What went wrong lately (the full log is ${com.titanejstudios.tuner.data.AppLog.file.absolutePath}).", color = Soft, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                if (lines.isEmpty()) Text("Nothing yet.", color = Soft, fontSize = 12.sp)
                for (l in lines) Text(l, color = if ("WARN" in l) Gold else Soft, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("📋 Copy the log", selected = true) {
                        val text = "Flicker for ${PcSystem.name} ${Keys.VERSION} · ${System.getProperty("os.name")}\n\n" +
                            runCatching { com.titanejstudios.tuner.data.AppLog.file.readText().takeLast(60_000) }.getOrDefault("")
                        runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
                        app.say("Problem log copied – paste it wherever you need")
                    }
                    Pill("Open the log") { PcSystem.open(com.titanejstudios.tuner.data.AppLog.file.absolutePath) }
                    Pill("↻") { logVersion++ }
                }
                if (PcCrashReports.available) {
                    Spacer(Modifier.height(10.dp))
                    var reports by remember { mutableStateOf(PcCrashReports.wanted) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pill(if (reports) "📨 Send crash reports: On" else "📨 Send crash reports: Off", selected = reports) {
                            reports = !reports
                            PcCrashReports.setWanted(reports)
                        }
                        Text("If Flicker crashes, the details are sent so it can be fixed – never your playlist links, passwords or channels.", color = Soft, fontSize = 12.sp)
                    }
                }
            }
        }

        section("Phone remote and Watch on…")
        item {
            Card {
                Text(
                    if (app.config.linkKey != null) "This PC is one of your linked devices: the phone's remote and \"Watch on…\" can use it, " +
                        "and 📺 Watch on… (on Live TV and the player) sends what's on here to the TV." +
                        (if (PcSystem.isLinux) "" else " Windows may ask once to let Flicker use the network – say yes (private networks).")
                    else "Comes with the sync: once you've signed in above (and the TV has updated), the phone's remote can find this PC.",
                    color = Soft, fontSize = 13.sp,
                )
                if (app.config.linkKey != null) {
                    Spacer(Modifier.height(8.dp))
                    Pill(if (app.findingPeers) "Looking…" else "Find my TVs") { app.findPeers() }
                    if (app.peers.isNotEmpty()) Text("Found: " + app.peers.joinToString(", ") { it.name }, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }

        section("Updates")
        item {
            Card {
                Text("Flicker for ${PcSystem.name} ${Keys.VERSION}", color = Color.White, fontSize = 15.sp)
                Text("Checks GitHub for a new version once a day and offers to install it.", color = Soft, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Pill("Check now") { app.checkForUpdate(manual = true) }
            }
        }

        section("Keys")
        item {
            Card {
                Text(
                    "F11 or double-click: full screen · Esc: leave full screen / close a film · Space: pause · ← →: skip back 10s / forward 30s · " +
                        "Page Up/Down: change channel · Ctrl+M: mute",
                    color = Soft, fontSize = 13.sp,
                )
            }
        }
        section("Subtitles online")
        item {
            Card {
                var key by remember { mutableStateOf(app.config.openSubtitlesKey ?: "") }
                Text("A free key from opensubtitles.com (your profile › API consumers) lets ⋯ More › Find subtitles online fetch them for films and episodes.", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedTextField(key, { key = it.trim() }, singleLine = true, placeholder = { Text("OpenSubtitles API key") }, modifier = Modifier.width(380.dp))
                    Pill("Save", selected = true) { app.setOpenSubtitlesKey(key) }
                    if (app.config.openSubtitlesKey != null) Pill("Remove") { key = ""; app.setOpenSubtitlesKey(null) }
                }
            }
        }
        } // settings search
    }
    editing?.let { p -> ProfileEditor(app, p) { editing = null } }
    if (managing) ManageChannels(app) { managing = false }
    if (addingProfile) AddProfileDialog(app) { addingProfile = false }
    if (adding) AddPlaylistDialog(onDismiss = { adding = false }) { src ->
        app.config.sources = app.config.sources + src
        app.config.save()
        adding = false
        app.reload()
    }
}

/**
 * The settings people change most, at the top of Settings on this PC.
 */
@Composable
private fun PcQuickSettings(app: AppState) {
    Card {
        Text("⭐ Quick settings", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
            Pill("⬆ Check for an update (${Keys.VERSION})") { app.checkForUpdate(manual = true) }
            Pill("↻ Reload channels and guide") { app.reload() }
            Pill(app.checking?.let { "■ Stop · $it" } ?: "🩺 Check which channels are offline") { if (app.checking != null) app.stopChecking() else app.checkChannels() }
            Pill("↻ Sync with the TV now") { app.syncSoon(0) }
            Pill("🪶 Lite mode: " + PcLite.label(app.config.lite)) { app.cycleLite() }
            Pill("⚡ Speed test") { app.speedTestOpen = true }
        }
        Text("Speed on this PC: " + PcSpeed.summary(), color = Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        app.profile?.let { p ->
            Text(
                "Plex history for ${p.name}: " + (if (app.reportsToPlex(p)) "goes to your Plex account" else "kept in Flicker, just for ${p.name}") + " (set on the TV in Settings › Profiles)",
                color = Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Settings search: only the sections whose name (or what's in them) matches what you type. */
class PcSettingsScope(private val inner: androidx.compose.foundation.lazy.LazyListScope, private val query: String) :
    androidx.compose.foundation.lazy.LazyListScope by inner {
    private var current = ""
    private val q = query.trim().lowercase()
    private val visible: Boolean get() = q.isEmpty() || (current + " " + (KEYWORDS[current] ?: "")).lowercase().contains(q)

    fun section(title: String) {
        current = title
        if (visible) inner.item(key = "section|$title") { SectionTitle(title) }
    }

    override fun item(key: Any?, contentType: Any?, content: @Composable androidx.compose.foundation.lazy.LazyItemScope.() -> Unit) {
        if (visible) inner.item(key, contentType, content)
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable androidx.compose.foundation.lazy.LazyItemScope.(index: Int) -> Unit,
    ) {
        if (visible) inner.items(count, key, contentType, itemContent)
    }

    companion object {
        /** What's in each section, for search. */
        val KEYWORDS = mapOf(
            "Sync with your TV" to "google sign in account sync playlists profiles favourites",
            "Playlists" to "m3u xtream add playlist provider reload guide epg",
            "Channels" to "offline check hide channels groups numbers health",
            "This PC" to "audio subtitles language text size theme tray start windows lite deinterlace night mode volume lip sync speed",
            "Plex" to "plex server sign in films",
            "Profiles" to "kids profile pin parental limit bedtime",
            "Home" to "home rows",
            "Trakt" to "trakt scrobble",
            "Reminders" to "reminders notifications",
            "Backup" to "backup restore export",
            "Problem log" to "log problems crash help",
            "Phone remote and Watch on…" to "phone remote watch on tv link",
            "Updates" to "update version install",
            "Keys" to "keys api youtube tmdb",
            "Subtitles online" to "subtitles opensubtitles",
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(18.dp)) { content() }
}

@Composable
private fun AddPlaylistDialog(onDismiss: () -> Unit, onAdd: (Source) -> Unit) {
    var xtream by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(520.dp).clip(RoundedCornerShape(16.dp)).background(Ink).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row {
                TextButton(onClick = { xtream = true }) { Text("Xtream login", color = if (xtream) Sky else Soft) }
                TextButton(onClick = { xtream = false }) { Text("M3U link", color = if (!xtream) Sky else Soft) }
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (xtream) {
                OutlinedTextField(server, { server = it }, label = { Text("Server (http://provider.com:8080)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                )
            } else {
                OutlinedTextField(url, { url = it }, label = { Text("Playlist URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(epg, { epg = it }, label = { Text("TV guide (XMLTV) URL – optional") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        val id = UUID.randomUUID().toString().take(8)
                        val e = epg.trim().ifEmpty { null }
                        if (xtream && server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()) {
                            onAdd(Source.Xtream(id, name.ifBlank { "Provider" }, server.trim(), user.trim(), pass, false, e))
                        } else if (!xtream && url.isNotBlank()) {
                            onAdd(Source.M3u(id, name.ifBlank { "Playlist" }, url.trim(), e))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Sky),
                ) { Text("Add") }
                TextButton(onClick = onDismiss) { Text("Cancel", color = Soft) }
            }
        }
    }
}


/** A profile's round picture: its colour, with its emoji or first letter (like the TV). */
@Composable
fun Avatar(p: PcProfile, size: Int, selected: Boolean = false, onClick: () -> Unit) {
    val colour = AvatarColours[(if (p.colour in AvatarColours.indices) p.colour else (p.name.hashCode() and 0x7fffffff) % AvatarColours.size)]
    Box(
        Modifier.width(size.dp).height(size.dp).clip(androidx.compose.foundation.shape.CircleShape).background(colour)
            .then(if (selected) Modifier.border(3.dp, Color.White, androidx.compose.foundation.shape.CircleShape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(p.icon.ifBlank { p.name.take(1).uppercase() }, color = Color.White, fontSize = (size * 0.45f).sp, fontWeight = FontWeight.Bold)
    }
}

/** Edit a profile (name, picture, kids, daily time and bedtime) – it goes back to the TV. */
@Composable
private fun ProfileEditor(app: AppState, p: PcProfile, onClose: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var kids by remember { mutableStateOf(p.kids) }
    var limit by remember { mutableStateOf(p.limitMinutes) }
    var bedtime by remember { mutableStateOf(p.bedtime) }
    var colour by remember { mutableStateOf(p.colour) }
    var icon by remember { mutableStateOf(p.icon) }
    var groups by remember { mutableStateOf(p.groups) }
    var cert by remember { mutableStateOf(app.certOf(p.id)) }
    var pickGroups by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(620.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(PcProfile(p.id, name, kids, p.groups, limit, bedtime, colour, icon), 60) {}
                Spacer(Modifier.width(14.dp))
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.weight(1f))
            }
            Text("Colour", color = Soft, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AvatarColours.forEachIndexed { i, c ->
                    Box(
                        Modifier.width(30.dp).height(30.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c)
                            .then(if (colour == i) Modifier.border(2.dp, Color.White, androidx.compose.foundation.shape.CircleShape) else Modifier)
                            .clickable { colour = i },
                    )
                }
            }
            Text("Picture", color = Soft, fontSize = 13.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(AvatarIcons.size) { i ->
                    val e = AvatarIcons[i]
                    Pill(e.ifBlank { "Aa" }, selected = icon == e) { icon = e }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (kids) "✓ Kids' profile" else "Kids' profile") { kids = !kids }
            }
            if (kids) {
                Text("TV a day", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in listOf(0, 30, 60, 90, 120, 180)) Pill(if (m == 0) "No limit" else "${m / 60}h${if (m % 60 > 0) " ${m % 60}m" else ""}".replace("0h ", ""), selected = limit == m) { limit = m }
                }
                Text("Bedtime", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (b in listOf(-1, 18 * 60 + 30, 19 * 60, 19 * 60 + 30, 20 * 60, 21 * 60)) {
                        Pill(if (b < 0) "None" else String.format(java.util.Locale.UK, "%d:%02d", b / 60, b % 60), selected = bedtime == b) { bedtime = b }
                    }
                }
            }
            if (kids) {
                Text("Films and series up to", color = Soft, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in listOf("", "U", "PG", "12", "15")) Pill(if (c.isEmpty()) "Any" else c, selected = cert == c) { cert = c }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Channels: ${groups.size} groups", color = Soft, fontSize = 13.sp)
                    Pill(if (pickGroups) "Hide the list" else "Choose groups…") { pickGroups = !pickGroups }
                }
                if (pickGroups) LazyColumn(Modifier.height(220.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(PanelLight).padding(6.dp)) {
                    items(app.allGroups, key = { it }) { g ->
                        Text(
                            (if (g in groups) "✓ " else "    ") + app.groupLabel(g), color = if (g in groups) Color.White else Soft, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().clickable { groups = if (g in groups) groups - g else groups + g }.padding(4.dp),
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Save", selected = true) {
                    app.editProfile(p.id, name, kids, if (kids) limit else 0, if (kids) bedtime else -1, colour, icon)
                    if (kids && (groups != p.groups || cert != app.certOf(p.id))) app.setKidsChannels(p.id, groups, cert)
                    onClose()
                }
                Pill("Cancel", onClick = onClose)
                Spacer(Modifier.weight(1f))
                Pill("🗑 Delete this profile") { app.deleteProfile(p.id); onClose() }
            }
        }
    }
}


/** + Add a profile (it goes to the TV at the next sync). */
@Composable
private fun AddProfileDialog(app: AppState, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var kids by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(440.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Add a profile", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
            Pill(if (kids) "✓ Kids' profile" else "Kids' profile") { kids = !kids }
            Text("Edit it afterwards for a picture, kids' channels and limits.", color = Soft, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Add", selected = true) { app.addProfile(name, kids); onClose() }
                Pill("Cancel", onClick = onClose)
            }
        }
    }
}
