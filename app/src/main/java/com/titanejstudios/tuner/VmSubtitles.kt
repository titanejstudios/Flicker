package com.titanejstudios.tuner

import androidx.lifecycle.viewModelScope
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.SubtitleText
import com.titanejstudios.tuner.integrations.OpenSubtitles
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.ui.SubtitleLook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).
// Subtitles for films and episodes: Plex's own, one-press OpenSubtitles, timing, tidying sound notes,
// shows always watched with them, and how they look.

/** The film's or show's name for "always on" (tidied, without its year: the Windows app does the same). */
internal fun TunerViewModel.subtitleShowKey(): String? =
    (if (mode is PlayMode.Vod) playingShowName else null)
        ?.let { norm(com.titanejstudios.tuner.data.FilmName.parse(it).first) }?.takeIf { it.isNotEmpty() }

/** This film or show always has subtitles on. */
val TunerViewModel.subtitlesAlwaysOn: Boolean get() = subtitleShowKey()?.let { it in subtitleShows } == true

fun TunerViewModel.toggleSubtitlesAlwaysOn() {
    val key = subtitleShowKey() ?: return
    val on = key !in subtitleShows
    subtitleShows = if (on) subtitleShows + key else subtitleShows - key
    store.subtitleShows = subtitleShows
    val name = playingShowName ?: "this"
    if (on) {
        playback.subtitlesOn(subtitleLanguage ?: "en")
        showNotice("Subtitles will always be on for $name")
    } else showNotice("Subtitles no longer always on for $name")
}

/**
 * A film or episode has started (provider or Plex): its saved subtitle timing, Plex's subtitles, and
 * – for a show always watched with them – subtitles on, fetched if it has none in your language.
 */
internal fun TunerViewModel.subtitlesOnStart(m: PlayMode.Vod) {
    subtitleStartJob?.cancel()
    subtitleCues = null
    plexSubtitles = null
    subtitleOffsetMs = store.subtitleOffset(m.contentId)
    val always = subtitlesAlwaysOn
    // Back to this profile's usual subtitles (the last show may have turned them on).
    playback.setLanguages(audioLanguage, subtitleLanguage, audioDescription)
    if (always) playback.subtitlesOn(subtitleLanguage ?: "en")
    subtitleStartJob = viewModelScope.launch {
        val plexItem = plexPlaying?.takeIf { "plex:" + it.ratingKey == m.contentId }
        if (plexItem != null) {
            val subs = withContext(Dispatchers.IO) {
                runCatching { Plex(store.plexClientId).subtitleStreams(plexItem.server, plexItem.ratingKey) }
                    .onFailure { AppLog.warn("Plex: couldn't list subtitles for ${plexItem.title}", it) }
                    .getOrNull()
            }
            if (stillOn(m)) plexSubtitles = subs.orEmpty()
        }
        if (!always) return@launch
        // Give the film a moment to say what subtitles it has.
        var waited = 0
        while (waited < 15_000 && playback.durationMs <= 0L) { delay(500); waited += 500 }
        delay(1_500)
        if (!stillOn(m)) return@launch
        val lang = subtitleLanguage ?: "en"
        val text = playback.tracks(androidx.media3.common.C.TRACK_TYPE_TEXT).filter { it.supported }
        val inLanguage = text.any { t -> t.group?.getTrackFormat(t.index)?.language?.let { sameLanguage(it, lang) } == true }
        if (inLanguage) {
            playback.subtitlesOn(lang)
            return@launch
        }
        if (getSubtitles(quiet = true)) return@launch
        // Something's better than nothing.
        if (text.isNotEmpty()) playback.selectTrack(text.first(), androidx.media3.common.C.TRACK_TYPE_TEXT)
    }
}

private fun TunerViewModel.stillOn(m: PlayMode.Vod) = (mode as? PlayMode.Vod)?.contentId == m.contentId

/** "en" and "eng", "en-GB"… */
internal fun sameLanguage(a: String, b: String): Boolean {
    fun base(s: String) = s.lowercase().substringBefore('-').substringBefore('_').let {
        when (it) { "eng" -> "en"; "fre", "fra" -> "fr"; "ger", "deu" -> "de"; "spa" -> "es"; "ita" -> "it"; "chi", "zho" -> "zh"; else -> it }
    }
    return base(a) == base(b)
}

/**
 * One press: Plex's subtitles in your language if it's a Plex film, else the best match on
 * OpenSubtitles. True if some were added. [quiet]: no "add a key" or "none found" notices.
 */
internal suspend fun TunerViewModel.getSubtitles(quiet: Boolean = false): Boolean {
    val m = mode as? PlayMode.Vod ?: return false
    val lang = subtitleLanguage ?: "en"
    plexSubtitles?.filter { it.usable && it.language?.let { l -> sameLanguage(l, lang) } != false }
        ?.sortedWith(compareBy({ it.forced }, { it.hearingImpaired && !subtitleTidy }, { it.language == null }))
        ?.firstOrNull()
        ?.let { if (usePlexSubtitleNow(it)) return true }
    val key = openSubtitlesKey
    if (key == null) {
        if (!quiet) showNotice("Add your free OpenSubtitles key in Settings › Films & series to fetch subtitles")
        return false
    }
    val (title, year, se) = subtitleQuery(m)
    if (!quiet) showNotice("Finding $lang subtitles for $title…")
    val hits = withContext(Dispatchers.IO) {
        runCatching { OpenSubtitles.search(key, title, lang, if (se == null) year else null, se?.first, se?.second) }
            .onFailure { AppLog.warn("OpenSubtitles search failed", it) }.getOrNull()
    }
    if (!stillOn(m)) return false
    val best = OpenSubtitles.best(hits.orEmpty())
    if (best == null) {
        if (!quiet) showNotice(if (hits == null) "Couldn't reach OpenSubtitles" else "No $lang subtitles found for $title")
        return false
    }
    return useOpenSubtitleNow(key, best, m)
}

fun TunerViewModel.getSubtitlesNow() {
    viewModelScope.launch { getSubtitles() }
}

/** What to search OpenSubtitles for: the film or show, its year, and season and episode. */
internal fun TunerViewModel.subtitleQuery(m: PlayMode.Vod): Triple<String, Int?, Pair<Int, Int>?> {
    val se = OpenSubtitles.seasonEpisode(m.subtitle)
    val name = if (se != null) playingShowName ?: m.title else m.title
    val (title, year) = Tmdb.cleanTitle(name)
    return Triple(title, year, se)
}

private suspend fun TunerViewModel.useOpenSubtitleNow(key: String, hit: OpenSubtitles.Hit, m: PlayMode.Vod): Boolean {
    val f = withContext(Dispatchers.IO) { runCatching { OpenSubtitles.download(key, hit, File(app.cacheDir, "subs")) } }
        .onFailure { showNotice(it.message ?: "Couldn't download the subtitles") }.getOrNull() ?: return false
    if (!stillOn(m)) return false
    val text = withContext(Dispatchers.IO) { runCatching { f.readText() }.getOrNull() }
    addSubtitleText(text, f, hit.language)
    showNotice("Subtitles on – ${hit.release.take(60)}" + if (subtitleOffsetMs != 0L) " (${SubtitleText.offsetLabel(subtitleOffsetMs)})" else "")
    return true
}

/** Picked from the list of OpenSubtitles results. */
fun TunerViewModel.useOpenSubtitle(hit: OpenSubtitles.Hit) {
    val key = openSubtitlesKey ?: return
    val m = mode as? PlayMode.Vod ?: return
    closeSubtitleHits()
    showNotice("Downloading subtitles…")
    viewModelScope.launch { useOpenSubtitleNow(key, hit, m) }
}

/** One of Plex's subtitles, from the Subtitles menu. */
fun TunerViewModel.usePlexSubtitle(stream: Plex.SubStream) {
    viewModelScope.launch {
        if (!usePlexSubtitleNow(stream)) showNotice("Couldn't get those subtitles from Plex")
    }
}

private suspend fun TunerViewModel.usePlexSubtitleNow(stream: Plex.SubStream): Boolean {
    val m = mode as? PlayMode.Vod ?: return false
    val item = plexPlaying?.takeIf { "plex:" + it.ratingKey == m.contentId } ?: return false
    if (!stream.usable) return false
    val text = withContext(Dispatchers.IO) {
        runCatching { Plex(store.plexClientId).subtitleText(item.server, stream) }
            .onFailure { AppLog.warn("Plex: couldn't download subtitles for ${item.title}", it) }.getOrNull()
    } ?: return false
    if (!stillOn(m)) return false
    val ext = when (stream.codec.lowercase()) { "vtt", "webvtt" -> "vtt"; "ass" -> "ass"; "ssa" -> "ssa"; else -> "srt" }
    val raw = withContext(Dispatchers.IO) {
        File(app.cacheDir, "subs").apply { mkdirs() }.let { d -> File(d, "plex_${stream.id}.$ext").also { it.writeText(text) } }
    }
    addSubtitleText(text, raw, stream.language ?: subtitleLanguage ?: "en")
    showNotice("Subtitles on – ${stream.label}")
    return true
}

/**
 * Adds a subtitle file: as cues (so it can be tidied and its timing moved) when it's .srt or .vtt,
 * else ([file], e.g. .ass) as it is.
 */
internal suspend fun TunerViewModel.addSubtitleText(text: String?, file: File, language: String) {
    val cues = withContext(Dispatchers.Default) { text?.let { SubtitleText.parse(it) } }.orEmpty()
    if (cues.isEmpty()) {
        subtitleCues = null
        playback.addSubtitleFile(file, language)
        return
    }
    subtitleCues = cues to language
    applySubtitleCues()
}

/** Writes the added subtitles, tidied and timed as chosen, and puts them on screen. */
internal suspend fun TunerViewModel.applySubtitleCues() {
    val (cues, language) = subtitleCues ?: return
    val tidy = subtitleTidy
    val offset = subtitleOffsetMs
    val seq = ++subtitleFileSeq
    val f = withContext(Dispatchers.IO) {
        val shown = SubtitleText.shift(if (tidy) SubtitleText.tidy(cues) else cues, offset)
        val dir = File(app.cacheDir, "subs").apply { mkdirs() }
        // A new name each time, so the player reads it again; the last one goes.
        dir.listFiles()?.filter { it.name.startsWith("now_") }?.forEach { it.delete() }
        File(dir, "now_$seq.srt").also { it.writeText(SubtitleText.toSrt(shown)) }
    }
    if (seq == subtitleFileSeq) playback.addSubtitleFile(f, language)
}

/** Subtitles [deltaMs] later (or earlier): remembered for this film or episode. */
fun TunerViewModel.nudgeSubtitles(deltaMs: Long) {
    val m = mode as? PlayMode.Vod ?: return
    if (subtitleCues == null) {
        showNotice("Timing can be changed for subtitles from Plex or OpenSubtitles – use Get subtitles first")
        return
    }
    subtitleOffsetMs = if (deltaMs == 0L) 0L else (subtitleOffsetMs + deltaMs).coerceIn(-30_000L, 30_000L)
    store.saveSubtitleOffset(m.contentId, subtitleOffsetMs)
    viewModelScope.launch { applySubtitleCues() }
}

fun TunerViewModel.toggleSubtitleTidy() {
    subtitleTidy = !subtitleTidy
    store.subtitleTidy = subtitleTidy
    if (subtitleCues != null) viewModelScope.launch { applySubtitleCues() }
    showNotice(
        if (subtitleTidy) "Sound notes and speaker names will be taken out of downloaded and Plex subtitles"
        else "Subtitles shown as they come"
    )
}

fun TunerViewModel.toggleSubtitleYellow() {
    subtitleYellow = !subtitleYellow
    store.subtitleYellow = subtitleYellow
    SubtitleLook.yellow = subtitleYellow
}

fun TunerViewModel.toggleSubtitleBold() {
    subtitleBold = !subtitleBold
    store.subtitleBold = subtitleBold
    SubtitleLook.bold = subtitleBold
}

fun TunerViewModel.toggleSubtitleRaised() {
    subtitleRaised = !subtitleRaised
    store.subtitleRaised = subtitleRaised
    SubtitleLook.raised = subtitleRaised
}
