package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.WatchFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// "Watch for": names and words to look out for in the guide (Settings › Watch for; Home row).

fun TunerViewModel.watchForItems(): List<WatchFor.Item> = WatchFor.parse(watchFor)

fun TunerViewModel.addWatchFor(words: String) {
    val w = words.trim()
    if (w.length < 2) return
    if (watchForItems().any { it.words.equals(w, ignoreCase = true) }) return showNotice("Already watching for \"$w\"")
    setWatchFor(watchFor + WatchFor.Item(w, false).encode())
    showNotice("Watching for \"$w\" – anything coming up shows on Home")
}

fun TunerViewModel.removeWatchFor(words: String) {
    setWatchFor(watchFor.filterNot { it.substringBefore('\t').equals(words, ignoreCase = true) })
}

/** Turns recording everything that matches on or off. */
fun TunerViewModel.toggleWatchForRecord(words: String) {
    val items = watchForItems().map { if (it.words.equals(words, true)) WatchFor.Item(it.words, !it.record) else it }
    setWatchFor(items.map { it.encode() })
    val on = items.firstOrNull { it.words.equals(words, true) }?.record == true
    showNotice(if (on) "Recording everything with \"$words\" in the next week" else "No longer recording \"$words\"")
}

internal fun TunerViewModel.setWatchFor(lines: List<String>) {
    watchFor = lines
    store.watchFor = lines
    refreshWatchFor()
}

/** Looks through the coming week's guide again (after the guide loads, or the list changes). */
internal fun TunerViewModel.refreshWatchFor() {
    val items = watchForItems()
    if (items.isEmpty()) {
        watchForMatches = emptyList()
        return
    }
    val chans = allChannels.filter { isAllowed(it) }
    val guide = epg
    val favs = favourites.toSet()
    viewModelScope.launch {
        val found = withContext(Dispatchers.Default) { WatchFor.find(items, chans, guide, favs, System.currentTimeMillis()) }
        watchForMatches = found
        // The ones set to record: record each (once).
        found.filter { it.item.record && it.programme.start > System.currentTimeMillis() }.forEach { m ->
            if (recordingFor(m.channel, m.programme) == null) recordProgramme(m.channel, m.programme)
        }
    }
}

// ---------------- "What did they say?" ----------------

private var sayJob: kotlinx.coroutines.Job? = null

/**
 * Jumps back 10 seconds with subtitles on for just that bit (about 15 seconds), then puts them
 * back how they were.
 */
fun TunerViewModel.whatDidTheySay() {
    val wasOff = playback.subtitlesDisabled
    if (!playback.seekBy(-10_000L)) {
        showNotice(
            if (mode is PlayMode.Live && !timeshiftEnabled)
                "Live TV can't go back on this channel – turn on \"Pause live TV to storage\" in Settings › Playback"
            else "This can't go back"
        )
        return
    }
    if (!wasOff) {
        showNotice("⏪ Back 10 seconds")
        return
    }
    val tracks = playback.tracks(androidx.media3.common.C.TRACK_TYPE_TEXT).filter { it.supported }
    if (tracks.isEmpty()) {
        showNotice("⏪ Back 10 seconds (there are no subtitles on this)")
        return
    }
    val pick = tracks.firstOrNull { it.label.contains("English", ignoreCase = true) } ?: tracks.first()
    playback.selectTrack(pick, androidx.media3.common.C.TRACK_TYPE_TEXT)
    showNotice("⏪ Back 10 seconds, with subtitles for a moment")
    sayJob?.cancel()
    sayJob = viewModelScope.launch {
        kotlinx.coroutines.delay(15_000L)
        playback.subtitlesOff()
    }
}
