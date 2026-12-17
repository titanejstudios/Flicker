package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.ChannelQuality
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.SportFollow
import com.titanejstudios.tuner.data.Sports
import com.titanejstudios.tuner.data.Spoilers
import com.titanejstudios.tuner.data.StreamProbe
import com.titanejstudios.tuner.data.WatchFor
import com.titanejstudios.tuner.integrations.Espn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Sport and the guide on Windows, like the TV: All fixtures (which of your channels shows a
// match), 🔎 Watch for, the spoiler shield and the real-4K check.

/** The PC's sport state (it lives in AppState as [AppState.sport]). */
class PcSportState {
    /** A match picked on All fixtures, and the channels showing it. */
    var choice by mutableStateOf<Pair<Espn.Fixture, List<Pair<Channel, Programme>>>?>(null)
    var finding by mutableStateOf<String?>(null)
    /** "Checking 4K channels… 3 of 12" while it runs. */
    var fourKProgress by mutableStateOf<String?>(null)
    /** Goes up when 4K results change (the channel list's badges). */
    var qualityVersion by mutableStateOf(0)
}

// ---------------- Spoiler shield ----------------

/** [p] as it should be shown: your teams' started matches lose their score, words and picture until watched. */
fun AppState.safe(p: Programme): Programme {
    if (!config.spoilerShield || config.teams.isEmpty()) return p
    val teams = config.teams.toSet()
    return if (Spoilers.hides(p.title, p.start, System.currentTimeMillis(), teams, config.spoilerSeen)) Spoilers.shield(p) else p
}

/** Watching it (live or catch-up) shows its details from then on. */
fun AppState.markSpoilerSeen(p: Programme?) {
    if (p == null || config.teams.isEmpty()) return
    val k = Spoilers.key(p.title, p.start, config.teams.toSet()) ?: return
    if (k in config.spoilerSeen) return
    config.spoilerSeen = config.spoilerSeen + k
}

// ---------------- 🔎 Watch for ----------------

/** What's coming up (this week) that mentions anything you're watching for. */
fun AppState.watchForMatches(): List<WatchFor.Match> =
    WatchFor.find(WatchFor.parse(config.watchFor), visibleChannels, guide, favourites, System.currentTimeMillis())

@Composable
fun WatchForSettings(app: AppState) {
    var words by remember { mutableStateOf("") }
    val list = remember(app.listsVersion) { WatchFor.parse(app.config.watchFor) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("🔎 Watch for", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text("Words to look out for in the guide – a team, a show, a person. Matches show on Home (shared with your TVs).", color = Soft, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(words, { words = it }, singleLine = true, placeholder = { Text("e.g. Newcastle, Gavin and Stacey") }, modifier = Modifier.width(360.dp))
            Pill("+ Add", selected = words.isNotBlank()) {
                val w = words.trim()
                if (w.isNotEmpty() && list.none { it.words.equals(w, true) }) {
                    app.config.watchFor = app.config.watchFor + WatchFor.Item(w, false).encode()
                    app.config.save()
                    app.listsVersion++
                    app.syncSoon()
                }
                words = ""
            }
        }
        if (list.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.words }) { it2 ->
                Pill("✕ " + it2.words) {
                    app.config.watchFor = app.config.watchFor.filterNot { l -> WatchFor.parse(listOf(l)).firstOrNull()?.words.equals(it2.words, true) }
                    app.config.save()
                    app.listsVersion++
                    app.syncSoon()
                }
            }
        }
    }
}

// ---------------- Real 4K ----------------

/** What we know about this channel's picture: "✓ Real 4K", "✗ Really 1080p"… (null: it doesn't claim 4K, or not checked). */
fun AppState.fourKBadge(c: Channel): String? {
    if (!ChannelQuality.claims4k(c.name, c.group)) return null
    val q = ChannelQuality.decode(config.channelQualityJson)[ChannelQuality.key(c.name)] ?: return null
    return ChannelQuality.label(q)
}

/** Checks every channel claiming 4K (a few seconds of each, 2 at a time) and keeps what they really send. */
fun AppState.checkFourK() {
    if (sport.fourKProgress != null) return
    val todo = visibleChannels.filter { ChannelQuality.claims4k(it.name, it.group) }.distinctBy { ChannelQuality.key(it.name) }
    if (todo.isEmpty()) return say("None of your channels say they're 4K")
    sport.fourKProgress = "Checking 4K channels… 0 of ${todo.size}"
    launchBackground {
        val gate = Semaphore(2)
        var done = 0
        val found = java.util.concurrent.ConcurrentHashMap<String, ChannelQuality.Q>()
        kotlinx.coroutines.coroutineScope {
            todo.forEach { c ->
                launch(Dispatchers.IO) {
                    gate.withPermit {
                        runCatching { StreamProbe.probe(c.url, "VLC/3.0.21 LibVLC/3.0.21") }
                            .onSuccess { r -> if (r.h > 0) found[ChannelQuality.key(c.name)] = ChannelQuality.Q(r.w, r.h, r.mbps, System.currentTimeMillis()) }
                        synchronized(found) { done++ }
                        withContext(Dispatchers.Main) { sport.fourKProgress = "Checking 4K channels… $done of ${todo.size}" }
                    }
                }
            }
        }
        val merged = ChannelQuality.merge(ChannelQuality.decode(config.channelQualityJson), found)
        config.channelQualityJson = ChannelQuality.encode(merged)
        config.save()
        withContext(Dispatchers.Main) {
            sport.fourKProgress = null
            sport.qualityVersion++
            val real = todo.count { ChannelQuality.verdict(merged[ChannelQuality.key(it.name)]) == ChannelQuality.Verdict.REAL }
            say("4K check: $real of ${todo.size} channels are really 4K")
        }
        AppLog.info("4K check on the PC: ${found.size} of ${todo.size} channels answered")
        syncSoon()
    }
}

// ---------------- All fixtures ----------------

/** Short names British guides use for some clubs, and the full ones (both ways). */
private val ALIASES = listOf(
    "Man Utd" to "Manchester United", "Man United" to "Manchester United", "Man City" to "Manchester City",
    "Spurs" to "Tottenham Hotspur", "Tottenham" to "Tottenham Hotspur", "Wolves" to "Wolverhampton Wanderers",
    "Nott'm Forest" to "Nottingham Forest", "Nottm Forest" to "Nottingham Forest", "Forest" to "Nottingham Forest",
    "Sheff Utd" to "Sheffield United", "Sheff Wed" to "Sheffield Wednesday", "QPR" to "Queens Park Rangers",
    "West Brom" to "West Bromwich Albion", "Brighton" to "Brighton and Hove Albion", "Newcastle" to "Newcastle United",
    "West Ham" to "West Ham United", "Leeds" to "Leeds United", "Ipswich" to "Ipswich Town", "Coventry" to "Coventry City",
    "Leicester" to "Leicester City", "Norwich" to "Norwich City", "Stoke" to "Stoke City", "Hull" to "Hull City",
    "Bayern" to "Bayern Munich", "PSG" to "Paris Saint-Germain", "Inter" to "Inter Milan", "Atletico" to "Atletico Madrid",
)

private fun teamNames(vararg names: String): List<String> {
    val base = names.map { it.trim() }.filter { it.isNotEmpty() }
    val withAliases = base + base.flatMap { n -> ALIASES.filter { (a, b) -> a.equals(n, true) || b.equals(n, true) }.flatMap { listOf(it.first, it.second) } }
    return withAliases.flatMap { n ->
        val plain = n.removeSuffix(" FC").removeSuffix(" AFC").removePrefix("AFC ").trim()
        listOf(n, plain, plain.replace(" & ", " and "), plain.replace(" and ", " & "))
    }.filter { it.length >= 3 }.distinctBy { it.lowercase() }
}

/** Your channels with this match on (both teams named, on at kick-off), favourites and UK channels first. */
fun AppState.channelsShowing(m: Espn.Fixture): List<Pair<Channel, Programme>> {
    val homes = teamNames(m.home, m.homeFull)
    val aways = teamNames(m.away, m.awayFull)
    val kickTime = SimpleDateFormat("HH:mm", Locale.UK).format(Date(m.kickoff))
    val now = System.currentTimeMillis()
    val favs = favourites
    val found = ArrayList<Triple<Channel, Programme, Int>>()
    for (c in visibleChannels) {
        for (raw in guide[c.id].orEmpty()) {
            if (raw.stop < m.kickoff - 30 * 3_600_000L || raw.start > m.kickoff + 31 * 60_000L) continue
            if (homes.none { SportFollow.mentions(raw.title, it) || raw.desc?.let { d -> SportFollow.mentions(d, it) } == true }) continue
            val both = homes.any { SportFollow.mentions(raw.title, it) } && aways.any { SportFollow.mentions(raw.title, it) }
            val desc = raw.desc.orEmpty()
            val inDesc = !both && desc.isNotBlank() && homes.any { SportFollow.mentions(desc, it) } && aways.any { SportFollow.mentions(desc, it) } &&
                !Sports.looksLikeReplay(raw) && (Sports.looksLive(raw) || Sports.classify(raw, c.group, c.name) != null)
            if (!both && !inDesc) continue
            val p = Sports.normalise(raw, now)
                ?: if (raw.title.contains(kickTime)) raw.copy(start = m.kickoff, stop = m.kickoff + 2 * 3_600_000L) else continue
            if (p.stop <= m.kickoff || p.start > m.kickoff + 30 * 60_000L) continue
            var score = if (both) 100 else 90
            if (c.id in favs) score += 20
            if (Sports.looksLive(p)) score += 10
            if (p.title.startsWith("Next", ignoreCase = true)) score -= 15
            found += Triple(c, p, score)
        }
    }
    fun region(c: Channel): Int = when (com.titanejstudios.tuner.data.Languages.tagOf(c)?.code) {
        "UK" -> 0
        null, "EN" -> 1
        else -> 2
    }
    return found.sortedByDescending { it.third }.distinctBy { it.first.id }
        .sortedWith(
            compareBy<Triple<Channel, Programme, Int>>({ if (it.first.id in favs) 0 else 1 }, { region(it.first) })
                .thenByDescending { com.titanejstudios.tuner.data.ChannelMerge.quality(it.first.name) }
                .thenByDescending { it.third },
        )
        .map { it.first to it.second }
}

/** Clicked a fixture: find its channels, then choose one. */
fun AppState.chooseFixture(m: Espn.Fixture) {
    if (sport.finding != null) return
    sport.finding = "${m.home} v ${m.away}"
    launchBackground {
        val list = withContext(Dispatchers.Default) { runCatching { channelsShowing(m) }.getOrDefault(emptyList()) }
        withContext(Dispatchers.Main) {
            sport.finding = null
            if (list.isEmpty()) say("${m.home} v ${m.away} isn't on any of your channels (or not in the guide yet)")
            else sport.choice = m to list
        }
    }
}

private val dayFmt = SimpleDateFormat("EEE d MMM", Locale.UK)

/** Every fixture this week (football leagues and cups, rugby, NFL, NBA, NHL, MLB): pick one for its channel. */
@Composable
fun FixturesView(app: AppState, onBack: () -> Unit) {
    val f = app.fixtures
    LaunchedEffect(Unit) { f.load() }
    var sport by remember { mutableStateOf<String?>(null) }
    var league by remember { mutableStateOf<String?>(null) }
    val all = f.entries.orEmpty()
    val sports = remember(all) { all.map { it.sport }.distinctBy { it.key } }
    val inSport = all.filter { sport == null || it.sport.key == sport }
    val leagues = remember(inSport) { inSport.groupBy { it.competition }.entries.sortedBy { e -> e.value.minOf { it.order } }.map { it.key to it.value.size } }
    val shown = inSport.filter { league == null || it.competition == league }
    val byDay = remember(shown) { shown.groupBy { dayFmt.format(Date(it.fixture.kickoff)) } }
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("← Sport") { onBack() }
            Text("All fixtures", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            Text(f.progress ?: "This week · click one to pick its channel", color = Soft, fontSize = 13.sp)
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Pill("All (${all.size})", selected = sport == null) { sport = null; league = null } }
            items(sports, key = { it.key }) { s ->
                Pill("${s.emoji} ${s.label} (${all.count { it.sport.key == s.key }})", selected = sport == s.key) { sport = s.key; league = null }
            }
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Pill("All leagues", selected = league == null) { league = null } }
            items(leagues, key = { it.first }) { (name, n) -> Pill("$name ($n)", selected = league == name) { league = name } }
        }
        Spacer(Modifier.height(10.dp))
        f.problem?.let { Text(it, color = Soft, fontSize = 14.sp) }
        if (f.entries == null) Text("Getting this week's fixtures from ESPN…", color = Soft, fontSize = 14.sp)
        // Today first, always (matches arrive a competition at a time).
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(sport, league) { runCatching { listState.scrollToItem(0) } }
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            byDay.forEach { (day, list) ->
                item(key = "h-$day") { Text(day, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) }
                items(list, key = { it.fixture.id + it.fixture.kickoff }) { e ->
                    val m = e.fixture
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Panel).clickable { app.chooseFixture(m) }.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (m.state == "in") "LIVE" else if (m.timeKnown) SimpleDateFormat("HH:mm", Locale.UK).format(Date(m.kickoff)) else "TBC",
                            color = if (m.state == "in") LiveRed else Soft, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(64.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text("${e.sport.emoji} ${m.home} v ${m.away}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.competition, color = Soft, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    app.sport.finding?.let { what ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Text("Finding $what in your guide…", color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(20.dp).clip(RoundedCornerShape(10.dp)).background(Panel).padding(12.dp))
        }
    }
    app.sport.choice?.let { (m, list) -> FixtureChannels(app, m, list) }
}

/** The channels showing a match: watch now, or a reminder for later. */
@Composable
private fun FixtureChannels(app: AppState, m: Espn.Fixture, list: List<Pair<Channel, Programme>>) {
    val now = System.currentTimeMillis()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable { app.sport.choice = null }, contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(620.dp).heightIn(max = 600.dp).clip(RoundedCornerShape(16.dp)).background(Panel).clickable(enabled = false) {}.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("${m.home} v ${m.away}", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(SimpleDateFormat("EEE d MMM, HH:mm", Locale.UK).format(Date(m.kickoff)) + (m.competition?.let { " · $it" } ?: ""), color = Soft, fontSize = 14.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(list, key = { it.first.id }) { (c, p) ->
                    val on = p.start <= now && p.stop > now
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(PanelLight)
                            .clickable {
                                app.sport.choice = null
                                if (on) {
                                    app.page = Page.Live
                                    app.playChannel(c)
                                } else app.toggleReminder(c, p)
                            }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NetImage(c.logo, Modifier.size(width = 60.dp, height = 34.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name + (app.fourKBadge(c)?.let { "  ·  $it" } ?: ""), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(p.title, color = Soft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(if (on) "▶ Watch" else if (app.hasReminder(c, p)) "🔔 Reminder set" else "🔔 Remind me", color = Gold, fontSize = 13.sp)
                    }
                }
            }
            Pill("Close") { app.sport.choice = null }
        }
    }
}
