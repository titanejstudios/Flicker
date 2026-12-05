package com.titanejstudios.tuner.car

import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.Database
import com.titanejstudios.tuner.data.Store
import java.util.concurrent.Executors

/**
 * Flicker in the car (Android Auto): the sound of your channels – favourites, recently watched
 * and radio – chosen on the car's screen, with the steering wheel's next/previous changing channel.
 * Sound only: Android Auto doesn't allow video from apps outside Google Play, and never while driving.
 *
 * Runs on its own (the car starts it without opening Flicker), with its own player.
 */
class CarAudioService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Sound only: no picture is decoded (less work for the phone, less data).
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        session = MediaLibrarySession.Builder(this, player, Callback()).build()
        AppLog.info("Android Auto: ready")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        io.shutdown()
        super.onDestroy()
    }

    // ---------------- What's on the car's screen ----------------

    private fun allChannels(): List<Channel> = runCatching {
        Database.get(this).loadChannels(store.sources.map { it.id })
    }.getOrDefault(emptyList())

    /** A folder's channels: "fav", "recent" or "radio". */
    private fun channelsIn(folder: String, all: List<Channel>): List<Channel> {
        val byId = all.associateBy { it.id }
        val profile = store.activeProfileId
        val hidden = store.hiddenChannels
        return when (folder) {
            FAV -> store.favourites(profile).mapNotNull { byId[it] }
            RECENT -> store.recents(profile).mapNotNull { byId[it] }.take(30)
            RADIO -> all.filter { it.group.contains("radio", true) || it.name.contains("radio", true) }.take(300)
            else -> emptyList()
        }.filter { it.id !in hidden }
    }

    /** What's on now on each of [channels] ("" if the guide doesn't know). */
    private fun nowOn(channels: List<Channel>): Map<String, String> = runCatching {
        val t = System.currentTimeMillis()
        Database.get(this).loadEpg(store.sources.map { it.id }, t - 3 * 3_600_000L, t + 3_600_000L, emptyMap(), channels.mapTo(HashSet()) { it.id })
            .mapValues { (_, list) -> list.firstOrNull { it.start <= t && it.stop > t }?.title.orEmpty() }
    }.getOrDefault(emptyMap())

    private fun folder(id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS).build(),
        ).build()

    private fun channelItem(folder: String, c: Channel, now: String?) = MediaItem.Builder()
        .setMediaId("$folder|${c.id}")
        .setUri(Uri.parse(c.url))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(c.name)
                .setArtist(now?.ifEmpty { null } ?: c.group)
                .setArtworkUri(c.logo?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
                .setIsBrowsable(false).setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                .build(),
        ).build()

    private fun <T> later(work: () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        io.execute {
            try {
                f.set(work())
            } catch (e: Exception) {
                AppLog.warn("Android Auto: couldn't load", e)
                f.setException(e)
            }
        }
        return f
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            com.google.common.util.concurrent.Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Flicker"), params))

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = later {
            if (parentId == ROOT) {
                LibraryResult.ofItemList(ImmutableList.of(folder(FAV, "★ Favourites"), folder(RECENT, "Recently watched"), folder(RADIO, "📻 Radio")), params)
            } else {
                val list = channelsIn(parentId, allChannels())
                val from = (page * pageSize).coerceAtLeast(0)
                val pageList = list.drop(from).take(if (pageSize > 0) pageSize else list.size)
                val now = nowOn(pageList)
                LibraryResult.ofItemList(ImmutableList.copyOf(pageList.map { channelItem(parentId, it, now[it.id]) }), params)
            }
        }

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = later {
            val (folder, id) = mediaId.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val c = allChannels().firstOrNull { it.id == id }
            if (c == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(channelItem(folder, c, null), null)
        }

        /**
         * A channel picked on the car's screen (or by voice): it plays, with the rest of its folder
         * lined up either side so the steering wheel's next/previous change channel.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = later {
            val all = allChannels()
            val picked = mediaItems.firstOrNull()
            val parts = picked?.mediaId?.split('|', limit = 2)
            val folderName = parts?.getOrNull(0).orEmpty()
            val id = parts?.getOrNull(1)
            // By voice ("play BBC Radio 2"): the request's words, matched to a channel's name.
            val query = picked?.requestMetadata?.searchQuery
            val (list, index) = when {
                id != null -> {
                    val inFolder = channelsIn(folderName, all).ifEmpty { all.filter { it.id == id } }
                    inFolder to inFolder.indexOfFirst { it.id == id }.coerceAtLeast(0)
                }
                !query.isNullOrBlank() -> {
                    val hits = search(query, all)
                    hits to 0
                }
                else -> channelsIn(FAV, all).ifEmpty { channelsIn(RECENT, all) } to 0
            }
            if (list.isEmpty()) throw IllegalStateException("No channel found")
            val now = nowOn(list)
            val folder = if (id != null) folderName else FAV
            list.getOrNull(index)?.let { AppLog.info("Android Auto: playing ${it.name}") }
            MediaSession.MediaItemsWithStartPosition(list.map { channelItem(folder, it, now[it.id]) }, index, C.TIME_UNSET)
        }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> = later {
            val all = allChannels().associateBy { it.id }
            mediaItems.mapNotNull { m ->
                val parts = m.mediaId.split('|', limit = 2)
                all[parts.getOrNull(1)]?.let { channelItem(parts[0], it, null) }
            }.toMutableList()
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = later {
            val n = search(query, allChannels()).size
            session.notifySearchResultChanged(browser, query, n, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = later {
            val hits = search(query, allChannels())
            val now = nowOn(hits.take(50))
            LibraryResult.ofItemList(ImmutableList.copyOf(hits.take(50).map { channelItem(SEARCH, it, now[it.id]) }), params)
        }
    }

    /** Channels whose name has all the words of [query] (favourites first). */
    private fun search(query: String, all: List<Channel>): List<Channel> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() && it != "play" && it != "on" && it != "flicker" }
        if (words.isEmpty()) return emptyList()
        val favs = store.favourites(store.activeProfileId).toSet()
        return all.filter { c -> words.all { it in c.name.lowercase() } && c.id !in store.hiddenChannels }
            .sortedWith(compareByDescending<Channel> { it.id in favs }.thenBy { it.name.length })
            .take(100)
    }

    companion object {
        private const val ROOT = "root"
        private const val FAV = "fav"
        private const val RECENT = "recent"
        private const val RADIO = "radio"
        private const val SEARCH = "search"
    }
}
