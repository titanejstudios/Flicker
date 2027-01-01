package com.titanejstudios.tuner.features

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.CastMedia

/**
 * Casting from a phone to a TV with Chromecast built in (or a Chromecast, or Google TV) on the same
 * Wi-Fi, using Google's standard player on the TV. Only where Google Play services are (phones;
 * never Fire TV). All of it runs on the main thread, as Google's Cast library asks.
 */
class CastFeature(private val app: Application) {
    /** Casting works on this device (Google Play services are here, and Cast started). */
    var ready by mutableStateOf(false); private set

    /** A TV that can be cast to. */
    class Device(val id: String, val name: String, val about: String?)

    var devices by mutableStateOf<List<Device>>(emptyList()); private set
    /** The TV being cast to (null: not casting). */
    var connectedTo by mutableStateOf<String?>(null); private set
    var connecting by mutableStateOf(false); private set
    /** What's on the TV now, once it's been sent. */
    var title by mutableStateOf<String?>(null); private set
    var live by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    /** Something went wrong (shown under the controls), or a warning about what was sent. */
    var status by mutableStateOf<String?>(null); private set

    /** What to send once a TV's connected. */
    class Media(val ready: CastMedia.Ready, val title: String, val subtitle: String?, val image: String?, val startMs: Long)

    private var context: CastContext? = null
    private var router: MediaRouter? = null
    private var pending: Media? = null
    private var looking = false
    private val selector: MediaRouteSelector by lazy {
        MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build()
    }

    /** Starts Cast (once; phones only). Quietly does nothing where Google Play services aren't. */
    fun start() {
        if (context != null) return
        runCatching {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) != ConnectionResult.SUCCESS) return
            CastContext.getSharedInstance(app, java.util.concurrent.Executors.newSingleThreadExecutor())
                .addOnSuccessListener { c ->
                    context = c
                    router = MediaRouter.getInstance(app)
                    c.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
                    // Already casting (Flicker reopened): pick it up.
                    c.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let { attach(it) }
                    ready = true
                }
                .addOnFailureListener { AppLog.warn("Cast couldn't start", it) }
        }.onFailure { AppLog.warn("Cast couldn't start", it) }
    }

    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
    }

    private fun refresh() {
        val r = router ?: return
        devices = r.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
            .map { Device(it.id, it.name, it.description?.takeIf { d -> d.isNotBlank() }) }
    }

    /** The "Cast to" list is open: look for TVs on the Wi-Fi. */
    fun startLooking() {
        val r = router ?: return
        if (looking) return
        looking = true
        r.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        refresh()
    }

    fun stopLooking() {
        if (!looking) return
        looking = false
        router?.removeCallback(routes)
    }

    /** Send [media] to the TV: now if one's connected, else once [pick] has connected one. */
    fun cast(media: Media) {
        pending = media
        status = media.ready.warning
        context?.sessionManager?.currentCastSession?.takeIf { it.isConnected }?.let { load(it) }
    }

    /** Connect to [device] (then what's waiting is sent). */
    fun pick(device: Device) {
        val r = router ?: return
        val route = r.routes.firstOrNull { it.id == device.id } ?: return
        connecting = true
        r.selectRoute(route)
    }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = attach(session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            connecting = false
            status = "Couldn't connect to the TV – check it's on and on the same Wi-Fi"
        }
        override fun onSessionEnded(session: CastSession, error: Int) = detach()
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
        override fun onSessionStarting(session: CastSession) { connecting = true }
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = detach()
    }

    private val progress = RemoteMediaClient.ProgressListener { pos, dur ->
        positionMs = pos
        if (dur > 0) durationMs = dur
    }

    private val mediaStatus = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val c = client() ?: return
            playing = c.isPlaying || c.isBuffering
        }
    }

    private fun client(): RemoteMediaClient? = context?.sessionManager?.currentCastSession?.remoteMediaClient

    private fun attach(session: CastSession) {
        connecting = false
        connectedTo = session.castDevice?.friendlyName ?: "the TV"
        session.remoteMediaClient?.let { c ->
            c.registerCallback(mediaStatus)
            c.addProgressListener(progress, 1_000L)
            c.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE)?.let { if (title == null) title = it }
        }
        if (pending != null) load(session)
    }

    private fun detach() {
        client()?.let {
            it.unregisterCallback(mediaStatus)
            it.removeProgressListener(progress)
        }
        connecting = false
        connectedTo = null
        title = null
        playing = false
    }

    private fun load(session: CastSession) {
        val m = pending ?: return
        val c = session.remoteMediaClient ?: return
        pending = null
        val meta = MediaMetadata(if (m.ready.live) MediaMetadata.MEDIA_TYPE_GENERIC else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, m.title)
            m.subtitle?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
            m.image?.takeIf { it.startsWith("http") }?.let { addImage(WebImage(android.net.Uri.parse(it))) }
        }
        val info = MediaInfo.Builder(m.ready.url)
            .setStreamType(if (m.ready.live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(m.ready.contentType)
            .setMetadata(meta)
            .build()
        title = m.title
        live = m.ready.live
        positionMs = m.startMs
        durationMs = 0L
        c.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).setCurrentTime(if (m.ready.live) 0L else m.startMs).build())
            .setResultCallback { r ->
                if (!r.status.isSuccess) {
                    AppLog.warn("Cast: the TV couldn't play ${m.ready.contentType} (${r.status.statusCode})")
                    status = "The TV couldn't play this one – watch it on the phone instead"
                }
            }
    }

    fun togglePause() {
        client()?.togglePlayback()
    }

    fun seekTo(ms: Long) {
        client()?.seek(MediaSeekOptions.Builder().setPosition(ms.coerceAtLeast(0L)).build())
        positionMs = ms.coerceAtLeast(0L)
    }

    fun seekBy(ms: Long) = seekTo(positionMs + ms)

    /** The TV's volume up or down a step. */
    fun volume(up: Boolean) {
        val s = context?.sessionManager?.currentCastSession ?: return
        runCatching { s.volume = (s.volume + if (up) 0.05 else -0.05).coerceIn(0.0, 1.0) }
    }

    /** Stops casting; where the TV had got to (to carry on from on the phone). */
    fun stop(): Long {
        val at = client()?.approximateStreamPosition?.takeIf { it > 0 } ?: positionMs
        runCatching { client()?.stop() }
        context?.sessionManager?.endCurrentSession(true)
        pending = null
        status = null
        detach()
        return at
    }

    fun clearStatus() {
        status = null
    }
}
