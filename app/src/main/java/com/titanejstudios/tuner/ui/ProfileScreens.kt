package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.reportsToPlex
import com.titanejstudios.tuner.setPlexReports
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.KidsRules
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.Store
import kotlinx.coroutines.delay

/** "Who's watching?" */
@Composable
fun ProfilePickerScreen(vm: TunerViewModel) {
    val current = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // Picking who's watching: get any profile changes from the other TVs first.
        vm.cloud.syncSoon(0L)
        vm.link.syncSoon(0L)
        delay(60)
        runCatching { current.requestFocus() }
    }
    Column(
        Modifier.fillMaxSize().skyBackground().padding(screenPadding(48.dp, 48.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Who's watching?", fontSize = if (narrowScreen()) 30.sp else 40.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
        Spacer(Modifier.height(36.dp))
        // Room round the edges, so the chosen profile can grow (and show its border) without being cut off.
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 28.dp, vertical = 20.dp),
        ) {
            items(vm.profiles.size, key = { vm.profiles[it].id }) { i ->
                val p = vm.profiles[i]
                FocusSurface(
                    onClick = { vm.switchProfile(p) },
                    baseColor = Color.Transparent,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .size(width = 200.dp, height = 230.dp)
                        .then(if (p.id == vm.activeProfile.id) Modifier.focusRequester(current) else Modifier),
                ) { focused ->
                    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        ProfileAvatar(p, 130.dp, i)
                        Spacer(Modifier.height(14.dp))
                        Text(p.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        if (p.kids) {
                            Text(
                                listOfNotNull(
                                    "Kids",
                                    if (p.dailyLimitMinutes > 0) "${p.dailyLimitMinutes} min a day" else null,
                                    if (p.bedtimeMinutes >= 0) "bed ${KidsRules.label(p.bedtimeMinutes)}" else null,
                                ).joinToString(" · "),
                                color = if (focused) Color.White else TunerColors.TextSecondary,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Add or edit profiles in Settings", color = TunerColors.TextSecondary, fontSize = 15.sp)
    }
}

private val limitChoices = listOf(0, 30, 60, 90, 120, 180)

/** Create or edit a profile, including kids settings. Scrolls, with Save always at the top. */
@Composable
fun ProfileEditScreen(vm: TunerViewModel) {
    val existing = vm.editingProfile
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var kids by remember { mutableStateOf(existing?.kids ?: false) }
    var groups by remember { mutableStateOf(existing?.allowedGroups ?: emptySet()) }
    var limit by remember { mutableIntStateOf(existing?.dailyLimitMinutes ?: 0) }
    var bedtime by remember { mutableIntStateOf(existing?.bedtimeMinutes ?: -1) }
    var colour by remember { mutableIntStateOf(existing?.colour ?: -1) }
    var icon by remember { mutableStateOf(existing?.icon ?: "") }
    var youtube by remember { mutableStateOf(existing?.youtube ?: true) }
    var ytOnly by remember { mutableStateOf(existing?.ytApprovedOnly ?: false) }
    var ytChannels by remember { mutableStateOf(existing?.ytChannels ?: emptyList()) }
    var maxCert by remember { mutableStateOf(existing?.maxCertificate ?: "") }
    var chores by remember { mutableStateOf(existing?.chores ?: emptyList()) }
    var choreCap by remember { mutableIntStateOf(existing?.choreCapMinutes ?: 60) }
    // Ticked here but not saved yet (null = not touched). One choice for all the kids' profiles.
    var plexLibraries by remember { mutableStateOf<Set<String>?>(null) }
    // This child's own (unlike Plex's).
    var siloLibraries by remember { mutableStateOf(existing?.siloLibraries ?: emptySet()) }
    // Home's "Learn something" shows (the starter list until a grown-up changes it).
    val starters = remember { com.titanejstudios.tuner.data.KidsShelf.STARTERS.map { it.name } }
    var learn by remember { mutableStateOf(existing?.learnShows ?: starters) }
    var addingLearn by remember { mutableStateOf(false) }
    var addingChore by remember { mutableStateOf<String?>(null) }
    var namingChore by remember { mutableStateOf(false) }
    var pickingChannels by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val narrow = narrowScreen()
    val first = remember { FocusRequester() }
    LaunchedEffect(pickingChannels) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    fun save() {
        if (kids) plexLibraries?.let { vm.setKidsPlexLibraries(it) }
        vm.saveProfile(
            Profile(
                id = existing?.id ?: vm.newProfileId(),
                name = name.trim().ifEmpty { if (kids) "Kids" else "Profile" },
                kids = kids,
                allowedGroups = if (kids) groups else emptySet(),
                dailyLimitMinutes = if (kids) limit else 0,
                bedtimeMinutes = if (kids) bedtime else -1,
                colour = colour,
                icon = icon,
                youtube = youtube,
                ytApprovedOnly = youtube && ytOnly,
                ytChannels = ytChannels,
                maxCertificate = maxCert,
                plexReports = vm.profiles.firstOrNull { it.id == existing?.id }?.plexReports ?: -1,
                chores = if (kids) chores else emptyList(),
                choreCapMinutes = choreCap,
                siloLibraries = if (kids) siloLibraries else emptySet(),
                learnShows = if (!kids || learn == starters) null else learn,
            )
        )
    }

    if (addingLearn) {
        TextInputDialog(title = "Add a show to Learn something", label = "Show's name", onDismiss = { addingLearn = false }) { name ->
            addingLearn = false
            val n = name.trim()
            if (n.isNotEmpty() && learn.none { com.titanejstudios.tuner.data.KidsShelf.plain(it) == com.titanejstudios.tuner.data.KidsShelf.plain(n) }) learn = learn + n
        }
    }
    if (confirmDelete && existing != null) {
        MenuDialog(
            title = "Delete ${existing.name}'s profile?",
            items = listOf(
                MenuItem("Delete profile") {
                    confirmDelete = false
                    vm.deleteProfile(existing)
                    vm.back()
                },
                MenuItem("Keep it") { confirmDelete = false },
            ),
            onDismiss = { confirmDelete = false },
        )
    }
    if (namingChore) {
        TextInputDialog(
            title = "A chore",
            hint = "e.g. Walk the dog",
            onDismiss = { namingChore = false },
            onDone = { namingChore = false; if (it.isNotBlank()) addingChore = it.trim() },
        )
    }
    addingChore?.let { name ->
        MenuDialog(
            title = "How many minutes is \"$name\" worth?",
            items = com.titanejstudios.tuner.data.Chores.minuteChoices.map { m ->
                MenuItem("$m minutes") {
                    chores = chores.filterNot { it.substringBefore('\t') == name } + com.titanejstudios.tuner.data.Chores.Chore(name, m).encode()
                    addingChore = null
                }
            },
            onDismiss = { addingChore = null },
        )
    }

    if (pickingChannels) {
        com.titanejstudios.tuner.ui.ApprovedChannelsPicker(vm, ytChannels, onChange = { ytChannels = it }, onDone = { pickingChannels = false })
        return
    }

    Column(Modifier.fillMaxSize().skyBackground().padding(screenPadding(64.dp, 24.dp))) {
        // Title with Save / Cancel always in view, however long the page gets.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (existing == null) "New profile" else "Edit profile", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TunerColors.TextPrimary)
            Spacer(Modifier.weight(1f))
            PillButton("✓ Save", { save() }, compact = true)
            Spacer(Modifier.width(10.dp))
            PillButton("Cancel", { vm.back() }, compact = true)
            if (existing != null && !narrow && vm.canDeleteProfile(existing)) {
                Spacer(Modifier.width(10.dp))
                PillButton("Delete profile", {
                    vm.deleteProfile(existing)
                    vm.back()
                }, compact = true)
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f).widthIn(max = 1000.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                )
            }
            item {
                WrapRow(10.dp) {
                    PillButton("Grown-up", { kids = false }, Modifier.focusRequester(first), selected = !kids)
                    PillButton("🧸 Kids", { kids = true }, selected = kids)
                }
            }
            // Profile picture: a colour and an icon (or the first letter of the name).
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileAvatar(Profile(existing?.id ?: "x", name.ifEmpty { "?" }, kids, colour = colour, icon = icon), 52.dp)
                    Spacer(Modifier.width(6.dp))
                    WrapRow(8.dp, Modifier.weight(1f)) {
                        AvatarColours.indices.forEach { c ->
                            FocusSurface(onClick = { colour = c }, shape = CircleShape, selected = colour == c, modifier = Modifier.size(38.dp)) { _ ->
                                Box(Modifier.fillMaxSize().padding(5.dp).clip(CircleShape).background(AvatarColours[c]))
                            }
                        }
                    }
                }
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(AvatarIcons.size) { k ->
                        val ic = AvatarIcons[k]
                        PillButton(ic.ifEmpty { "Aa" }, { icon = ic }, selected = icon == ic, compact = true)
                    }
                }
            }
            // A real photo: picked on this phone, or sent from a phone to the TV.
            item {
                val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
                    if (uri != null && existing != null) vm.profilePhotoFromUri(existing.id, uri)
                }
                val hasPhoto = existing != null && remember(com.titanejstudios.tuner.ui.ProfilePhotos.version) { com.titanejstudios.tuner.ui.ProfilePhotos.file(existing.id)?.exists() == true }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (existing == null) Text("📷 Save the profile first, then you can add a photo", color = TunerColors.TextSecondary, fontSize = 15.sp)
                    else if (vm.isPhone) PillButton("📷 Choose a photo", { runCatching { pick.launch("image/*") } }, compact = true)
                    else PillButton("📷 Photo from your phone", {
                        vm.navigate(com.titanejstudios.tuner.Screen.PhoneSetup)
                        vm.showNotice("Scan the code, then choose Profile photo on your phone")
                    }, compact = true)
                    if (hasPhoto && existing != null) PillButton("Remove photo", { vm.removeProfilePhoto(existing.id) }, compact = true)
                }
            }
            if (kids) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Daily TV time", color = TunerColors.TextSecondary, fontSize = 16.sp)
                        WrapRow(8.dp) {
                            limitChoices.forEach { m ->
                                PillButton(if (m == 0) "No limit" else "$m min", { limit = m }, selected = limit == m, compact = true)
                            }
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("⭐ Chores – jobs that earn extra TV. They ask, you tick them off on your phone (or here with the PIN)", color = TunerColors.TextSecondary, fontSize = 16.sp)
                        val list = com.titanejstudios.tuner.data.Chores.parse(chores)
                        list.forEach { c ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${c.name} · ${c.minutes} min", color = Color.White, fontSize = 16.sp)
                                PillButton("Remove", { chores = chores.filterNot { it.substringBefore('\t') == c.name } }, compact = true)
                            }
                        }
                        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val names = list.map { it.name }.toSet()
                            val ideas = com.titanejstudios.tuner.data.Chores.suggestions.filter { it !in names }
                            items(ideas.size) { i -> PillButton("+ ${ideas[i]}", { addingChore = ideas[i] }, compact = true) }
                            item { PillButton("+ Your own…", { namingChore = true }, compact = true) }
                        }
                        Text("Most chores can earn in a day", color = TunerColors.TextSecondary, fontSize = 14.sp)
                        WrapRow(8.dp) {
                            com.titanejstudios.tuner.data.Chores.capChoices.forEach { m ->
                                PillButton(if (m == 0) "No cap" else "$m min", { choreCap = m }, selected = choreCap == m, compact = true)
                            }
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Bedtime – no TV from this time until 6am (they get a gentle heads-up 10 minutes before, then 5 and 1)", color = TunerColors.TextSecondary, fontSize = 16.sp)
                        WrapRow(8.dp) {
                            KidsRules.bedtimeChoices.forEach { b ->
                                PillButton(KidsRules.label(b), { bedtime = b }, selected = bedtime == b, compact = true)
                            }
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Films and series up to – the UK age rating (anything older needs your PIN)", color = TunerColors.TextSecondary, fontSize = 16.sp)
                        WrapRow(8.dp) {
                            listOf("" to "Any age", "U" to "U", "PG" to "PG", "12" to "12", "15" to "15").forEach { (c, label) ->
                                PillButton(label, { maxCert = c }, selected = maxCert == c, compact = true)
                            }
                        }
                    }
                }
                if (vm.plexLinked) item {
                    LaunchedEffect(Unit) { vm.plexFeature.loadSections() }
                    val chosen = plexLibraries ?: vm.plexFeature.kidsSections
                    KidsPlexLibraries(
                        vm.plexFeature.sections, chosen, vm.plexFeature.libraryStatus,
                        onToggle = { s -> plexLibraries = if (s.id in chosen) chosen - s.id else chosen + s.id },
                        onRetry = { vm.plexFeature.loadSections(force = true) },
                    )
                }
                if (vm.media.hasSilo) item {
                    LaunchedEffect(Unit) { vm.media.loadKidsChoices() }
                    KidsSiloLibraries(
                        name.trim(), vm.media.kidsChoices, siloLibraries, vm.media.kidsChoicesStatus,
                        onToggle = { k -> siloLibraries = if (k in siloLibraries) siloLibraries - k else siloLibraries + k },
                        onRetry = { vm.media.loadKidsChoices() },
                    )
                }
                if (existing != null && vm.plexLinked) {
                    item { PlexUserPicker(vm, existing.id) }
                    item { PlexHistoryChoice(vm, existing.id) }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("YouTube – no Shorts, and it counts towards their TV time", color = TunerColors.TextSecondary, fontSize = 16.sp)
                        WrapRow(8.dp) {
                            PillButton("Only channels I pick", { youtube = true; ytOnly = true }, selected = youtube && ytOnly, compact = true)
                            PillButton("Search (strict SafeSearch)", { youtube = true; ytOnly = false }, selected = youtube && !ytOnly, compact = true)
                            PillButton("Off", { youtube = false }, selected = !youtube, compact = true)
                        }
                        if (youtube && ytOnly) {
                            PillButton(
                                if (ytChannels.isEmpty()) "Choose their channels…" else "Their channels (${ytChannels.size})…",
                                { pickingChannels = true },
                                compact = true,
                            )
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Learn something – educational shows on their Home: from their libraries, their channels, or the show's own YouTube" +
                                (if (youtube && ytOnly) " (only channels you've picked)" else ""),
                            color = TunerColors.TextSecondary, fontSize = 16.sp,
                        )
                        WrapRow(8.dp) {
                            (starters + learn).distinctBy { com.titanejstudios.tuner.data.KidsShelf.plain(it) }.forEach { show ->
                                val on = learn.any { com.titanejstudios.tuner.data.KidsShelf.plain(it) == com.titanejstudios.tuner.data.KidsShelf.plain(show) }
                                PillButton(if (on) "✓ $show" else show, {
                                    learn = if (on) learn.filter { com.titanejstudios.tuner.data.KidsShelf.plain(it) != com.titanejstudios.tuner.data.KidsShelf.plain(show) } else learn + show
                                }, selected = on, compact = true)
                            }
                            PillButton("➕ Add a show…", { addingLearn = true }, compact = true)
                        }
                    }
                }
                item {
                    Text(
                        "Groups they can watch (${groups.size} chosen) – everything else is hidden" +
                            if (groups.isEmpty()) ". Pick at least one, otherwise there'll be no channels." else "",
                        color = if (groups.isEmpty()) TunerColors.Gold else TunerColors.TextSecondary,
                        fontSize = 16.sp,
                    )
                }
                items(vm.allGroups.size, key = { "g" + vm.allGroups[it] }) { i ->
                    val g = vm.allGroups[i]
                    val on = g in groups
                    SettingRow(
                        g,
                        detail = if (on) "✓ Allowed" else null,
                        onClick = { groups = if (on) groups - g else groups + g },
                    )
                }
            }
            // And at the bottom too, for after picking groups.
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp, bottom = 20.dp)) {
                    PillButton("✓ Save", { save() })
                    PillButton("Cancel", { vm.back() })
                }
            }
            // On a phone there's no room for it beside Save at the top (it was a nameless sliver there).
            if (existing != null && narrow && vm.canDeleteProfile(existing)) item {
                PillButton("Delete profile", { confirmDelete = true }, Modifier.padding(bottom = 20.dp))
            }
        }
    }
}


/** Which of your Plex libraries kids' profiles can see ([chosen], by id): OK ticks one or takes the tick off. */
@Composable
internal fun KidsPlexLibraries(
    sections: List<com.titanejstudios.tuner.integrations.Plex.Section>,
    chosen: Set<String>,
    status: String?,
    onToggle: (com.titanejstudios.tuner.integrations.Plex.Section) -> Unit,
    onRetry: () -> Unit,
) {
    val labels = remember(sections) { plexLibraryLabels(sections) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Plex libraries for kids – the same for all your kids' profiles" + if (chosen.isEmpty()) ". None are ticked, so they can't see Plex." else "",
            color = TunerColors.TextSecondary, fontSize = 16.sp,
        )
        if (sections.isEmpty()) {
            Text(status ?: "Looking for your Plex libraries…", color = TunerColors.TextSecondary, fontSize = 15.sp)
            PillButton("Try again", onRetry, compact = true)
        }
        sections.forEach { s ->
            SettingRow(
                (if (s.isShows) "📺 " else "🎬 ") + (labels[s.id] ?: s.title),
                detail = if (s.id in chosen) "✓ Allowed" else null,
                onClick = { onToggle(s) },
            )
        }
    }
}

/**
 * With one Plex account: whether this profile's watching goes to it, or stays in Flicker (its own
 * Continue watching and watched ticks, synced between your devices, and nothing on the account).
 */
@Composable
private fun PlexHistoryChoice(vm: TunerViewModel, profileId: String) {
    val p = vm.profiles.firstOrNull { it.id == profileId } ?: return
    if (vm.plexUserNameOf(profileId).isNotEmpty()) return // its own Plex Home user keeps its own history
    val on = vm.reportsToPlex(p)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Plex history – " + (if (on) "goes to your Plex account" else "kept in Flicker, just for ${p.name}") + (if (p.plexReports == -1) " (automatic)" else ""),
            color = TunerColors.TextSecondary, fontSize = 16.sp,
        )
        WrapRow(8.dp) {
            PillButton("Your Plex account", { vm.setPlexReports(profileId, 1) }, selected = p.plexReports == 1, compact = true)
            PillButton("Just in Flicker", { vm.setPlexReports(profileId, 0) }, selected = p.plexReports == 0, compact = true)
            PillButton("Automatic", { vm.setPlexReports(profileId, -1) }, selected = p.plexReports == -1, compact = true)
        }
    }
}

/** Which Plex Home user this profile watches as (their own Continue watching and watched list). */
@Composable
private fun PlexUserPicker(vm: TunerViewModel, profileId: String) {
    var current by remember { mutableStateOf(vm.plexUserNameOf(profileId)) }
    var asking by remember { mutableStateOf<com.titanejstudios.tuner.integrations.Plex.HomeUser?>(null) }
    var pin by remember { mutableStateOf("") }
    val users = vm.plexHomeUsers
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Plex user – " + (current.ifEmpty { "the main account" }) + "  (Plex Home users have their own Continue watching)",
            color = TunerColors.TextSecondary, fontSize = 16.sp,
        )
        if (users == null) {
            PillButton("Choose a Plex Home user…", { vm.loadPlexHomeUsers() }, compact = true)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    PillButton("Main account", {
                        vm.setProfilePlexUser(profileId, null, null)
                        current = ""
                        asking = null
                    }, selected = current.isEmpty(), compact = true)
                }
                items(users.filter { !it.admin }.size) { i ->
                    val u = users.filter { !it.admin }[i]
                    PillButton((if (u.protected) "🔒 " else "") + u.title, {
                        if (u.protected) {
                            asking = u
                            pin = ""
                        } else vm.setProfilePlexUser(profileId, u, null) { ok -> if (ok) current = u.title }
                    }, selected = current == u.title, compact = true)
                }
            }
        }
        asking?.let { u ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { c -> c.isDigit() }.take(4) },
                    label = { Text("${u.title}'s Plex PIN") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    modifier = Modifier.width(220.dp),
                )
                PillButton("OK", {
                    vm.setProfilePlexUser(profileId, u, pin) { ok -> if (ok) { current = u.title; asking = null } }
                }, compact = true)
            }
        }
    }
}

/** Which Silo libraries this child can see ([chosen], by key): OK ticks one or takes the tick off. Each child has their own. */
@Composable
internal fun KidsSiloLibraries(
    child: String,
    libraries: List<com.titanejstudios.tuner.features.MediaServerFeature.KidsChoice>,
    chosen: Set<String>,
    status: String?,
    onToggle: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Silo libraries for ${child.ifEmpty { "this profile" }} – just for this profile" + if (chosen.isEmpty()) ". None are ticked, so they can't see Silo." else "",
            color = TunerColors.TextSecondary, fontSize = 16.sp,
        )
        if (libraries.isEmpty()) {
            Text(status ?: "Looking for your Silo libraries…", color = TunerColors.TextSecondary, fontSize = 15.sp)
            if (status != null) PillButton("Try again", onRetry, compact = true)
        }
        libraries.forEach { l ->
            SettingRow(
                (if (l.shows) "📺 " else "🎬 ") + l.name,
                detail = if (l.key in chosen) "✓ Allowed" else null,
                onClick = { onToggle(l.key) },
            )
        }
    }
}
