package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.Programme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

// Moved out of TunerViewModel (6.19.1) to keep that file smaller; the state they use stays there.

// ---------------- Spoiler shield ----------------

fun TunerViewModel.toggleSpoilerShield() {
    spoilerShield = !spoilerShield
    store.spoilerShield = spoilerShield
}

/** [p] as it should be shown: your teams' started matches lose their score, words and picture until watched. */
fun TunerViewModel.spoilerSafe(p: Programme): Programme =
    if (spoilerShield && com.titanejstudios.tuner.data.Spoilers.hides(p.title, p.start, System.currentTimeMillis(), football.teams, spoilerSeen))
        com.titanejstudios.tuner.data.Spoilers.shield(p) else p

/** A recording's title without the score (recordings start a few minutes early, so allow for that). */
fun TunerViewModel.spoilerSafeTitle(title: String, start: Long): String {
    val s = start + 10 * 60_000L
    return if (spoilerShield && com.titanejstudios.tuner.data.Spoilers.hides(title, s, System.currentTimeMillis(), football.teams, spoilerSeen))
        com.titanejstudios.tuner.data.Spoilers.cleanTitle(title) else title
}

/** Watching it (live, catch-up or a recording) shows its details from then on. */
fun TunerViewModel.markSpoilerSeen(title: String, start: Long) {
    val k = com.titanejstudios.tuner.data.Spoilers.key(title, start, football.teams) ?: return
    if (k in spoilerSeen) return
    spoilerSeen = (spoilerSeen.toList() + k).takeLast(200).toSet()
    store.spoilerSeen = spoilerSeen
}

// ---------------- Chores for screen time ----------------

fun TunerViewModel.choresFor(p: Profile): List<com.titanejstudios.tuner.data.Chores.Chore> = com.titanejstudios.tuner.data.Chores.parse(p.chores)

fun TunerViewModel.choresDoneToday(p: Profile): Set<String> = com.titanejstudios.tuner.data.Chores.doneNames(store.choresDone(p.id, today()))

fun TunerViewModel.choreMinutesToday(p: Profile): Int = com.titanejstudios.tuner.data.Chores.earned(store.choresDone(p.id, today()))

/** Chores ticked off on each of the last 7 days (newest first): day label to "name +15". */
fun TunerViewModel.choreWeek(p: Profile): List<Pair<String, List<String>>> {
    val cal = java.util.Calendar.getInstance()
    val label = java.text.SimpleDateFormat("EEEE", java.util.Locale.UK)
    return (0 until 7).mapNotNull {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.time)
        val done = store.choresDone(p.id, day).map { l -> l.substringBefore('\t') + " +" + l.substringAfter('\t') + " min" }.sorted()
        val name = if (it == 0) "Today" else label.format(cal.time)
        cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        if (done.isEmpty()) null else name to done
    }
}

/** A grown-up ticks [chore] off for [kid]: the minutes go on today's time on every linked TV. */
fun TunerViewModel.approveChore(kid: Profile, chore: com.titanejstudios.tuner.data.Chores.Chore) {
    if (chore.name in choresDoneToday(kid)) return showNotice("${chore.name} is already ticked off today")
    val give = com.titanejstudios.tuner.data.Chores.grant(chore, choreMinutesToday(kid), kid.choreCapMinutes)
    if (give <= 0) return showNotice("${kid.name} has earned the most chores can give today (${kid.choreCapMinutes} min)")
    sendBonusTime(kid, give, chore.name)
    choresVersion++
}

/** The child says they've done [chore]: ask a grown-up's phone, or a grown-up here with the PIN. */
fun TunerViewModel.askChore(chore: com.titanejstudios.tuner.data.Chores.Chore) {
    val kid = activeProfile
    if (!kid.kids) return approveChore(kid, chore)
    if (chore.name in choresDoneToday(kid)) return showNotice("Already ticked off today – well done!")
    if (!link.linked) {
        if (pin != null) requestPin { approveChore(kid, chore) } else showNotice("Ask a grown-up to tick it off on Flicker")
        return
    }
    link.search()
    showNotice("📱 Asking a grown-up to tick off ${chore.name}…")
    viewModelScope.launch {
        delay(3_000)
        val phones = link.peers.filter { it.phone }.ifEmpty { link.peers }
        if (phones.isEmpty()) {
            if (pin != null) requestPin { approveChore(kid, chore) } else showNotice("Couldn't find a grown-up's phone – ask them to tick it off here")
            return@launch
        }
        phones.forEach { p ->
            link.send(p, JSONObject().put("kind", "askmore").put("profile", kid.id).put("name", kid.name).put("chore", chore.name).put("minutes", chore.minutes)) { }
        }
        showNotice("📱 Asked! The minutes appear when a grown-up says yes")
    }
}

/** Grown-up, here on the TV: tick it off with the PIN. */
fun TunerViewModel.approveChoreHere(chore: com.titanejstudios.tuner.data.Chores.Chore) {
    val kid = activeProfile
    if (pin == null) return showNotice("Set a PIN first (Settings › Profiles) so only grown-ups can tick chores off")
    // sendBonusTime asks for the PIN, but a kids' profile can't send – so check it here first.
    requestPin {
        val give = com.titanejstudios.tuner.data.Chores.grant(chore, choreMinutesToday(kid), kid.choreCapMinutes)
        if (chore.name in choresDoneToday(kid) || give <= 0) return@requestPin showNotice("Nothing more to earn for that today")
        store.addBonus(kid.id, today(), give)
        store.addChoreDone(kid.id, today(), chore.name, give)
        link.tvs.forEach { tv -> link.send(tv, JSONObject().put("kind", "bonus").put("profile", kid.id).put("minutes", give).put("chore", chore.name)) { } }
        if (!isBedtimeNow()) timesUp = false
        choresVersion++
        showNotice("⭐ ${chore.name} – +$give minutes")
    }
}
