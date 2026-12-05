package com.titanejstudios.tuner.listen

import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Listen only (phones): keeps the sound of what's playing going with the screen off or Flicker in
 * the background, with play/pause on the lock screen and in the notification shade. Uses the main
 * player's own media session, so nothing restarts when you switch it on.
 */
class ListenService : MediaSessionService() {
    private var added: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session?.let { s -> runCatching { addSession(s); added = s } }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiped away from recent apps: stop the sound too. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.let { runCatching { it.pause() } }
        stopSelf()
    }

    override fun onDestroy() {
        added?.let { s -> runCatching { removeSession(s) } }
        added = null
        super.onDestroy()
    }

    companion object {
        /** The main player's session (set by the player before the service starts). */
        @Volatile
        var session: MediaSession? = null

        fun start(context: Context, s: MediaSession?) {
            session = s ?: return
            runCatching { context.startService(Intent(context, ListenService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ListenService::class.java)) }
        }
    }
}
