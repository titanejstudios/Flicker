package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.SportFollow
import com.titanejstudios.tuner.data.Sports
import com.titanejstudios.tuner.integrations.Espn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Part of TunerViewModel: the Sports page's "All fixtures" – which of your channels show a match.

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

/** The names a team might have in the guide ("Man Utd", "Manchester United", without "FC", "&" or "and"). */
internal fun teamNames(vararg names: String): List<String> {
    val base = names.map { it.trim() }.filter { it.isNotEmpty() }
    val withAliases = base + base.flatMap { n -> ALIASES.filter { (a, b) -> a.equals(n, true) || b.equals(n, true) }.flatMap { listOf(it.first, it.second) } }
    return withAliases.flatMap { n ->
        val plain = n.removeSuffix(" FC").removeSuffix(" AFC").removePrefix("AFC ").trim()
        listOf(n, plain, plain.replace(" & ", " and "), plain.replace(" and ", " & "))
    }.filter { it.length >= 3 }.distinctBy { it.lowercase() }
}

/**
 * Every channel of yours with this match on (both teams named, on at kick-off), best first:
 * your favourites, live broadcasts, and the one starting nearest kick-off. Event-channel listings
 * ("Next: A v B — Sun 29 Nov 16:30", "EPL02: Man Utd 15:00 Brentford 28/11") count too. Blocking.
 */
internal fun TunerViewModel.channelsShowing(m: Espn.Fixture): List<Pair<Channel, Programme>> {
    val ids = activeSources().map { it.id }
    val chans = allowedAll
    val byId = chans.associateBy { it.id }
    val favs = favouriteSet
    val homes = teamNames(m.home, m.homeFull)
    val aways = teamNames(m.away, m.awayFull)
    // One read of the guide: listings starting from a day before kick-off (all-day event channels)
    // to just after it, with the home team in the title – or in the description, for shows named
    // after themselves ("Saturday Night Football" – "Ipswich Town play host to Aston Villa…").
    // Both teams have to be named, so looking for the home team is enough.
    val hits = HashMap<String, MutableList<Programme>>()
    val seen = HashSet<String>()
    runCatching {
        db.findInWindow(ids, m.kickoff - 30 * 3_600_000L, m.kickoff + 31 * 60_000L, titleWords = homes, descWords = homes, limit = 4000)
    }.onFailure { AppLog.warn("All fixtures: couldn't search the guide", it) }.getOrDefault(emptyList()).forEach { (cid, p) ->
        if (cid in byId && seen.add(cid + "@" + p.start)) hits.getOrPut(cid) { ArrayList() } += p
    }
    val guide = shiftGuide(chans, hits)
    val kickTime = java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date(m.kickoff))
    val now = System.currentTimeMillis()
    val found = ArrayList<Triple<Channel, Programme, Int>>()
    for ((cid, list) in guide) {
        val c = byId[cid] ?: continue
        for (raw in list) {
            val both = homes.any { SportFollow.mentions(raw.title, it) } && aways.any { SportFollow.mentions(raw.title, it) }
            val desc = raw.desc.orEmpty()
            // Named in the description only: a live show about this match, not highlights or a preview.
            val inDesc = !both && desc.isNotBlank() &&
                homes.any { SportFollow.mentions(desc, it) } && aways.any { SportFollow.mentions(desc, it) } &&
                !Sports.looksLikeReplay(raw) && (Sports.looksLive(raw) || Sports.classify(raw, c.group, c.name) != null)
            if (!both && !inDesc) continue
            // Event-channel listings say when the match is; otherwise the programme itself must be on at kick-off.
            val p = Sports.normalise(raw, now)
                ?: if (raw.title.contains(kickTime)) raw.copy(start = m.kickoff, stop = m.kickoff + 2 * 3_600_000L) else continue
            if (p.stop <= m.kickoff || p.start > m.kickoff + 30 * 60_000L) continue
            var score = if (both) 100 else 90
            if (c.id in favs) score += 20
            if (Sports.looksLive(p)) score += 10
            if (p.title.startsWith("Next", ignoreCase = true)) score -= 15
            score -= (kotlin.math.abs(p.start - (m.kickoff - 30 * 60_000L)) / 60_000L).toInt().coerceAtMost(60) / 10
            found += Triple(c, p, score)
        }
    }
    // Favourites first, then UK channels, then the best picture (4K, then 1080p, 720p…), then the best match.
    fun region(c: Channel): Int = when (com.titanejstudios.tuner.data.Languages.tagOf(c)?.code) {
        "UK" -> 0
        null, "EN" -> 1
        else -> if (com.titanejstudios.tuner.data.Languages.tagOf(c)?.english == true) 2 else 3
    }
    return found.sortedByDescending { it.third }.distinctBy { it.first.id }
        .sortedWith(
            compareBy<Triple<Channel, Programme, Int>>({ if (it.first.id in favs) 0 else 1 }, { region(it.first) })
                .thenByDescending { com.titanejstudios.tuner.data.ChannelMerge.quality(it.first.name) }
                .thenByDescending { it.third },
        )
        .map { it.first to it.second }
}

/** Clicked a fixture: find its channels, then choose one (to watch now, or a reminder for later). */
fun TunerViewModel.chooseFixtureChannel(m: Espn.Fixture) {
    if (findingFixture != null) return
    findingFixture = "${m.home} v ${m.away}"
    viewModelScope.launch {
        val all = withContext(Dispatchers.IO) {
            runCatching { channelsShowing(m) }.onFailure { AppLog.warn("All fixtures: couldn't search the guide", it) }.getOrDefault(emptyList())
        }
        val guideEnd = withContext(Dispatchers.IO) { runCatching { db.guideEnd(activeSources().map { it.id }) }.getOrDefault(0L) }
        findingFixture = null
        if (all.isEmpty()) {
            showNotice(
                if (guideEnd > 0 && m.kickoff > guideEnd) "${m.home} v ${m.away} isn't in your TV guide yet – the guide doesn't reach that day"
                else "${m.home} v ${m.away} isn't on any of your channels",
            )
            return@launch
        }
        fixtureChoice = TeamFixture(m, all.first().first, all.first().second, true, all)
    }
}

/** "Check again" in a match's channel list: search the guide again and show the list afresh. */
fun TunerViewModel.checkFixtureAgain(f: TeamFixture) {
    if (findingFixture != null) return
    val m = f.match
    findingFixture = "${m.home} v ${m.away}"
    viewModelScope.launch {
        val all = withContext(Dispatchers.IO) {
            runCatching { channelsShowing(m) }.onFailure { AppLog.warn("Check again: couldn't search the guide", it) }.getOrDefault(emptyList())
        }
        findingFixture = null
        if (all.isEmpty()) {
            showNotice("${m.home} v ${m.away} still isn't on any of your channels")
            if (f.channels.isNotEmpty()) fixtureChoice = f
            return@launch
        }
        fixtureChoice = TeamFixture(m, all.first().first, all.first().second, true, all)
    }
}
