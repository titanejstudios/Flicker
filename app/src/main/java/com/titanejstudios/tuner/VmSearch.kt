package com.titanejstudios.tuner

import android.app.Application
import android.content.Intent
import org.json.JSONObject
import android.net.Uri
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaMetadata
import com.titanejstudios.tuner.apps.InstalledApps
import com.titanejstudios.tuner.apps.TvApp
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Catchup
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Database
import com.titanejstudios.tuner.data.HealthCheck
import com.titanejstudios.tuner.data.Genres
import com.titanejstudios.tuner.data.HomeFeed
import com.titanejstudios.tuner.data.VoiceMatch
import com.titanejstudios.tuner.data.WatchStats
import com.titanejstudios.tuner.tv.LiveChannelSync
import com.titanejstudios.tuner.data.WhatsOn
import com.titanejstudios.tuner.ui.SubtitleLook
import com.titanejstudios.tuner.ui.TunerColors
import com.titanejstudios.tuner.data.RecordingPaths
import com.titanejstudios.tuner.data.SeriesLink
import com.titanejstudios.tuner.data.SeriesLinks
import com.titanejstudios.tuner.data.StreamAlternates
import com.titanejstudios.tuner.data.Episode
import com.titanejstudios.tuner.data.Profile
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.RecStatus
import com.titanejstudios.tuner.data.Recording
import com.titanejstudios.tuner.data.Reminder
import com.titanejstudios.tuner.data.Repository
import com.titanejstudios.tuner.data.ResumeEntry
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.Taste
import com.titanejstudios.tuner.data.Recommend
import com.titanejstudios.tuner.data.Languages
import com.titanejstudios.tuner.data.CatchupApps
import com.titanejstudios.tuner.data.Source
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.data.XmltvChannel
import com.titanejstudios.tuner.data.XmltvParser
import com.titanejstudios.tuner.data.XtreamClient
import com.titanejstudios.tuner.data.FollowedSeries
import com.titanejstudios.tuner.data.KidsRules
import com.titanejstudios.tuner.data.SafeMode
import com.titanejstudios.tuner.data.VodCache
import com.titanejstudios.tuner.data.WatchItem
import com.titanejstudios.tuner.data.Watchlist
import com.titanejstudios.tuner.data.FamilyPick
import com.titanejstudios.tuner.data.ComingEpisode
import com.titanejstudios.tuner.features.FootballFeature
import com.titanejstudios.tuner.features.PlexFeature
import com.titanejstudios.tuner.features.SelfTest
import com.titanejstudios.tuner.features.UpdateFeature
import com.titanejstudios.tuner.integrations.CinemaLights
import com.titanejstudios.tuner.playback.StreamCushion
import com.titanejstudios.tuner.playback.VolumeLevels
import com.titanejstudios.tuner.data.SportFollow
import com.titanejstudios.tuner.data.ChannelMerge
import com.titanejstudios.tuner.data.Sports
import com.titanejstudios.tuner.integrations.NasBackup
import com.titanejstudios.tuner.integrations.OpenSubtitles
import com.titanejstudios.tuner.integrations.Tmdb
import com.titanejstudios.tuner.integrations.Omdb
import com.titanejstudios.tuner.integrations.TvSync
import com.titanejstudios.tuner.integrations.AppState
import com.titanejstudios.tuner.integrations.HomeAssistantWebhook
import com.titanejstudios.tuner.integrations.ReminderAlarms
import com.titanejstudios.tuner.integrations.TvShare
import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.PhoneSetupServer
import com.titanejstudios.tuner.integrations.RemoteHandler
import com.titanejstudios.tuner.playback.MultiViewController
import com.titanejstudios.tuner.playback.PlaybackController
import com.titanejstudios.tuner.recording.RecordingScheduler
import com.titanejstudios.tuner.tv.GuideRefreshWorker
import com.titanejstudios.tuner.tv.HomeScreen
import com.titanejstudios.tuner.ui.hhmm
import com.titanejstudios.tuner.ui.dayLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Part of TunerViewModel, split out by subject (functions only; its state stays in the view model).

/** Main Search › "▶ Search YouTube for …": YouTube's results for what's typed. */
fun TunerViewModel.searchYouTubeNow() {
    val q = searchQuery.trim()
    if (q.length < 2 || !youTubeAllowed || youTubeApprovedOnly || !youtube.canSearch || searchYouTubeBusy) return
    searchYouTubeJob?.cancel()
    searchYouTubeBusy = true
    searchYouTubeJob = viewModelScope.launch {
        val found = youtube.quickSearch(q, activeProfile.kids)
        searchYouTubeBusy = false
        if (searchQuery.trim() != q) return@launch
        searchYouTube = found
        searchYouTubeDone = q
        if (found.isEmpty()) {
            showNotice(if (com.titanejstudios.tuner.integrations.YouTubeBudget.isOut()) com.titanejstudios.tuner.integrations.YouTubeBudget.label() else "Nothing on YouTube for \"$q\"")
        } else rememberSearch(q)
    }
}

/** Search opened: this profile's recent searches. */
fun TunerViewModel.loadRecentSearches() {
    recentSearches = store.recentSearches(activeProfile.id)
}

/** Keeps [query] at the top of this profile's recent searches (10 at most). */
fun TunerViewModel.rememberSearch(query: String) {
    val q = query.trim()
    if (q.length < 2) return
    recentSearches = (listOf(q) + store.recentSearches(activeProfile.id).filterNot { it.equals(q, ignoreCase = true) }).take(10)
    store.setRecentSearches(activeProfile.id, recentSearches)
}

fun TunerViewModel.forgetSearch(query: String) {
    recentSearches = recentSearches.filterNot { it == query }
    store.setRecentSearches(activeProfile.id, recentSearches)
}

fun TunerViewModel.clearRecentSearches() {
    recentSearches = emptyList()
    store.setRecentSearches(activeProfile.id, emptyList())
}

internal fun TunerViewModel.updateSearch(query: String) {
    searchQuery = query
    searchJob?.cancel()
    // Stopped typing for a couple of seconds and it found something: keep it (not half-typed words).
    saveSearchJob?.cancel()
    if (query.trim().length >= 2) saveSearchJob = viewModelScope.launch {
        delay(2_500)
        val r = searchResults
        val found = r.channels.isNotEmpty() || r.programmes.isNotEmpty() || r.films.isNotEmpty() || r.seriesFound.isNotEmpty() ||
            searchPlex.isNotEmpty() || searchMedia.isNotEmpty()
        if (found && searchQuery == query) rememberSearch(query)
    }
    searchJob = viewModelScope.launch {
        delay(250)
        val q = query.trim()
        // Two letters at least, but a channel number can be a single digit.
        if (q.length < 2 && !(q.isNotEmpty() && q.all { it.isDigit() })) {
            searchResults = SearchResults(emptyList(), emptyList())
            searchPlexJob?.cancel()
            searchMediaJob?.cancel()
            searchPlex = emptyList()
            searchMedia = emptyList()
            searchWaiting = emptySet()
            searchMissed = emptySet()
            searchYouTube = emptyList()
            return@launch
        }
        // YouTube isn't asked as you type: each search is 1% of the day's allowance (shared by every
        // device), and a remote keyboard's pauses made several per word. It's a button instead
        // (searchYouTubeNow) – unless the same search was done lately, which is free.
        searchYouTubeJob?.cancel()
        searchYouTubeBusy = false
        searchYouTube = if (youTubeAllowed && !youTubeApprovedOnly) youtube.keptSearch(q, activeProfile.kids).orEmpty() else emptyList()
        searchYouTubeDone = if (searchYouTube.isNotEmpty()) q else ""
        // Emby and Jellyfin, alongside (on the network: a moment later, like Plex).
        searchMediaJob?.cancel()
        searchMedia = emptyList()
        searchPlexJob?.cancel()
        searchPlex = emptyList()
        searchWaiting = emptySet()
        searchMissed = emptySet()
        if (serversShown.isNotEmpty()) {
            val place = if (activeProfile.kids) "Silo" else "Your server"
            searchWaiting = searchWaiting + place
            searchMediaJob = viewModelScope.launch {
                // Kids: only what's in the Silo libraries ticked for them.
                if (activeProfile.kids) {
                    val theirs = media.kidsSearch(q)
                    searchMedia = theirs.take(100)
                    searchMedia = (theirs + media.kidsSearchAtServer(q)).distinctBy { it.serverId + "|" + it.id }.take(100)
                    if (media.kidsIncomplete) searchMissed = searchMissed + place
                    searchWaiting = searchWaiting - place
                    return@launch
                }
                searchMedia = withContext(Dispatchers.IO) { media.searchNow(q) }.take(40)
                searchWaiting = searchWaiting - place
            }
        }
        // Plex is searched alongside (it's on the network, so its results can arrive a moment later).
        if (plexLinked && (!activeProfile.kids || kidsHavePlex)) {
            searchWaiting = searchWaiting + "Plex"
            searchPlexJob = viewModelScope.launch {
                val found = plexFeature.find(q, activeProfile.kids)
                searchPlex = if (activeProfile.kids) found.entries else found.entries.take(40)
                if (found.missed) searchMissed = searchMissed + "Plex"
                searchWaiting = searchWaiting - "Plex"
            }
        }
        // Your IPTV films and series: loaded from what's saved on the device if Films & TV hasn't
        // been opened yet (search used to find only Plex then). The results update when they're in.
        if (hasVod && (movies == null || series == null)) {
            if (movies == null) loadMovies()
            if (series == null) loadSeries()
            viewModelScope.launch {
                val loaded = withTimeoutOrNull(60_000) { snapshotFlow { movies != null && series != null }.first { it } }
                if (loaded == true && searchQuery.trim() == q) updateSearch(searchQuery)
            }
        }
        val filmPool = if (hasVod) movies.orEmpty() else emptyList()
        val seriesPool = if (hasVod) series.orEmpty() else emptyList()
        val pool = channels.filter { isAllowed(it) }
        // "4K" / "UHD": every channel that says it's 4K (name or category), real ones first.
        val fourK = if (com.titanejstudios.tuner.data.ChannelQuality.isFourKQuery(q)) fourKChannels() else null
        val ids = activeSources().map { it.id }
        searchResults = withContext(Dispatchers.IO) {
            val needle = q.lowercase()
            val matchedChannels = fourK ?: pool.withIndex().associate { (i, c) -> c.id to (if (c.number > 0) c.number else i + 1) }.let { nums ->
                com.titanejstudios.tuner.data.ChannelSearch.find(q, pool, { it.name }, { nums[it.id] ?: 0 })
            }
            val byId = pool.associateBy { it.id }
            val t = System.currentTimeMillis()
            val progs = db.searchProgrammes(ids, q, t - 7 * 86_400_000L, 600)
                .mapNotNull { (id, p) -> byId[id]?.let { it to p } }
                .filter { (c, p) -> p.stop > t || Catchup.isAvailable(c, p, t) }
                .distinctBy { (c, p) -> c.id + "@" + p.start }
                .take(200)
            val words = needle.split(Regex("\\s+")).filter { it.isNotBlank() }
            fun hit(name: String) = name.lowercase().let { n -> words.all { it in n } }
            // Exact matches first, then near misses (small typos).
            fun <T> find(pool: List<T>, name: (T) -> String): List<T> {
                val exact = pool.filter { hit(name(it)) }
                if (exact.size >= 40) return exact.take(40)
                val near = pool.asSequence().filter { !hit(name(it)) }
                    .map { it to com.titanejstudios.tuner.data.Fuzzy.score(q, name(it)) }.filter { it.second > 0 }
                    .sortedByDescending { it.second }.map { it.first }.take(40 - exact.size).toList()
                return exact + near
            }
            val films = find(filmPool) { it.name }
            val shows = find(seriesPool) { it.name }
            val chans = if (matchedChannels.size >= 10) matchedChannels
            else matchedChannels + pool.filter { it !in matchedChannels && com.titanejstudios.tuner.data.Fuzzy.matches(q, it.name) }.take(20)
            SearchResults(chans, progs, films, shows)
        }
        // An actor's name: their films you've got ("Tom Hanks").
        val key = tmdbKey
        if (key != null && filmPool.isNotEmpty() && q.contains(' ') && q.length >= 5) {
            val (actor, theirs) = withContext(Dispatchers.IO) {
                val person = Tmdb.findPerson(key, q) ?: return@withContext null to emptyList<VodItem>()
                fun norm(s: String) = FilmName.parse(s).first.lowercase().filter { it.isLetterOrDigit() }
                val by = filmPool.groupBy { norm(it.name) }
                person.second to runCatching { Tmdb.personFilms(key, person.first) }.getOrDefault(emptyList()).mapNotNull { by[norm(it.title)]?.firstOrNull() }
            }
            if (actor != null && theirs.isNotEmpty() && searchQuery.trim() == q) {
                val r = searchResults
                searchResults = SearchResults(r.channels, r.programmes, (theirs + r.films).distinctBy { it.id }.take(50), r.seriesFound, actor)
            }
        }
    }
}

internal fun TunerViewModel.openEpgMapping(channel: Channel) {
    mappingChannel = channel
    epgCandidates = null
    navigate(Screen.EpgMap)
    viewModelScope.launch {
        epgCandidates = withContext(Dispatchers.IO) { db.xmltvChannels(channel.sourceId).distinctBy { it.id } }
    }
}

internal fun TunerViewModel.setEpgOverride(channel: Channel, xmltvId: String?) {
    val updated = epgOverrides.toMutableMap()
    if (xmltvId == null) updated.remove(channel.id) else updated[channel.id] = xmltvId
    epgOverrides = updated
    store.epgOverrides = updated
    back()
    showNotice(if (xmltvId == null) "Back to automatic matching – updating the guide…" else "Guide match saved – updating the guide…")
    sources.firstOrNull { it.id == channel.sourceId }?.let { refresh(listOf(it)) }
}
