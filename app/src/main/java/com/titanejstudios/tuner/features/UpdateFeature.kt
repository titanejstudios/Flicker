package com.titanejstudios.tuner.features

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.apps.Updater
import com.titanejstudios.tuner.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import com.titanejstudios.tuner.data.AppLog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Checking a GitHub repo's releases for a newer APK and installing it. Moved out of TunerViewModel in 5.3. */
class UpdateFeature(private val context: Context, private val store: Store, private val scope: CoroutineScope) {
    var repo by mutableStateOf(store.updateRepo); private set
    var status by mutableStateOf<String?>(null); private set
    private var available: Updater.Release? = null
    /** A newer version found by the daily check – shown as a pop-up until you choose. */
    var offered by mutableStateOf<Updater.Release?>(null); private set

    /** While the update downloads: 0–1, or -1 when its size isn't known. Null otherwise. */
    var progress by mutableStateOf<Float?>(null); private set
    /** "12.3 of 28.7 MB · 13 Mbps" while it downloads. */
    var progressText by mutableStateOf<String?>(null); private set

    /**
     * The update downloads on a thread of its own. On the shared background threads it could wait
     * minutes behind the guide and film look-ups on a Fire Stick before it even started.
     */
    private val lane by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "flicker-update").apply { isDaemon = true } }
            .asCoroutineDispatcher()
    }

    /** Install pressed: downloading (if it isn't already here) and handing it to Android. */
    var installing by mutableStateOf(false); private set

    /** The update being (or already) downloaded in the background, so Install is quick. */
    private var fetch: Pair<String, Deferred<Result<File>>>? = null

    private fun apkFile(version: String) = File(context.cacheDir, "update-" + version.replace(Regex("[^0-9A-Za-z.]"), "") + ".apk")

    /** Starts downloading [rel] (once; a failed try starts again). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun prefetch(rel: Updater.Release): Deferred<Result<File>> {
        fetch?.let { (v, d) ->
            if (v == rel.version && !(d.isCompleted && d.getCompleted().isFailure)) return d
        }
        val f = apkFile(rel.version)
        val asked = System.currentTimeMillis()
        val d = scope.async(lane) {
            runCatching {
                // Older downloads (and the old single "update.apk") aren't needed.
                context.cacheDir.listFiles()?.filter { it.name.startsWith("update") && it.name != f.name && it.name != f.name + ".part" }?.forEach { it.delete() }
                if (!f.exists() || f.length() == 0L) {
                    val start = System.currentTimeMillis()
                    val waited = start - asked
                    AppLog.info("Downloading update ${rel.version}" + if (waited > 2_000) " (started after ${waited / 1000} s)" else "")
                    var lastShown = 0L
                    Updater.download(rel.apkUrl, f) { got, total ->
                        progress = if (total > 0) got.toFloat() / total else -1f
                        val now = System.currentTimeMillis()
                        if (now - lastShown >= 500 || got == total) {
                            lastShown = now
                            progressText = sizeAndSpeed(got, total, now - start)
                        }
                    }
                    val secs = (System.currentTimeMillis() - start).coerceAtLeast(1) / 1000.0
                    AppLog.info(
                        String.format(
                            java.util.Locale.UK, "Update downloaded: %.0f MB in %.0f s (%.1f Mbps)",
                            f.length() / 1_048_576.0, secs, f.length() * 8 / 1_000_000.0 / secs,
                        ),
                    )
                }
                f
            }.onFailure { AppLog.warn("Update download failed: ${it.message}") }
                .also {
                    progress = null
                    progressText = null
                }
        }
        fetch = rel.version to d
        return d
    }

    private fun sizeAndSpeed(got: Long, total: Long, ms: Long): String {
        val mb = got / 1_048_576.0
        val mbps = if (ms > 0) got * 8 / 1_000_000.0 / (ms / 1000.0) else 0.0
        return if (total > 0) String.format(java.util.Locale.UK, "%.1f of %.1f MB · %.0f Mbps", mb, total / 1_048_576.0, mbps)
        else String.format(java.util.Locale.UK, "%.1f MB · %.0f Mbps", mb, mbps)
    }

    /** Fetches [rel] ahead of time – not over mobile data (it's around 30 MB). */
    private fun prefetchQuietly(rel: Updater.Release) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        if (cm?.isActiveNetworkMetered == true) return
        prefetch(rel)
    }

    /** After an update: the new version and its release notes, shown once. */
    var whatsNew by mutableStateOf<Pair<String, String>?>(null); private set

    /** On start: if Flicker has just been updated, fetch that release's notes for "What's new". */
    fun checkWhatsNew() {
        val now = installedVersion
        val last = store.lastSeenVersion
        if (last == null) {
            // A fresh install: nothing's "new" yet.
            store.lastSeenVersion = now
            return
        }
        if (last == now || !Updater.newer(now, last)) {
            store.lastSeenVersion = now
            return
        }
        val r = repo
        scope.launch {
            val notes = if (r == null) null else withContext(Dispatchers.IO) { runCatching { Updater.notesFor(r, now) }.getOrNull() }
            val text = notes?.let { Updater.tidyNotes(it) }?.takeIf { it.isNotBlank() }
            store.lastSeenVersion = now
            if (text != null) whatsNew = now to text
        }
    }

    fun closeWhatsNew() {
        whatsNew = null
    }

    /**
     * Once a day: quietly looks for a newer release. Skips versions you've said "Later" to
     * until the next day's check finds them again, and never asks twice for the same one in a day.
     */
    fun autoCheck() {
        val r = repo ?: return
        val now = System.currentTimeMillis()
        if (now - store.updateCheckedAt < 20 * 3_600_000L) return
        store.updateCheckedAt = now
        scope.launch {
            val rel = withContext(lane) { runCatching { Updater.latest(r) }.getOrNull() } ?: return@launch
            if (!Updater.newer(rel.version, installedVersion)) return@launch
            AppLog.info("Update ${rel.version} found")
            available = rel
            status = "Version ${rel.version} is available – press Install"
            offered = rel
            prefetchQuietly(rel)
        }
    }

    /** "Later" on the pop-up: ask again tomorrow. */
    fun later() {
        store.updateDismissed = offered?.version
        offered = null
    }

    /** "Install now" on the pop-up (it stays up, showing the download, until Android takes over). */
    fun installOffered() {
        val rel = offered ?: return
        available = rel
        install()
    }

    /** "Hide" while it downloads: carries on, and Android asks when it's ready. */
    fun hideOffer() {
        offered = null
    }

    val installedVersion: String get() = Updater.installedVersion(context)

    /** Settings were restored from a backup or another TV. */
    fun reload() {
        repo = store.updateRepo
    }

    fun changeRepo(value: String?) {
        repo = value?.trim()?.removePrefix("https://github.com/")?.removeSuffix(".git")?.trim('/')?.takeIf { it.contains('/') }
        store.updateRepo = repo
        check()
    }

    fun check() {
        val r = repo ?: return
        status = "Checking GitHub…"
        scope.launch {
            val result = withContext(lane) { runCatching { Updater.latest(r) } }
            result.onSuccess { rel ->
                available = rel?.takeIf { Updater.newer(it.version, installedVersion) }
                status = when {
                    rel == null -> "No release with an APK found in $r"
                    available != null -> "Version ${rel.version} is available – press Install"
                    else -> "You're up to date ($installedVersion)"
                }
                available?.let { prefetchQuietly(it) }
            }.onFailure { status = "Couldn't check – ${com.titanejstudios.tuner.data.NetError.brief(it)}" }
        }
    }

    fun install() {
        val rel = available
        if (rel == null) {
            check()
            return
        }
        if (installing) return
        installing = true
        status = "Downloading ${rel.version}…"
        scope.launch {
            val got = prefetch(rel).await()
            val err = got.exceptionOrNull() ?: withContext(lane) {
                runCatching { Updater.install(context, got.getOrThrow()) }.exceptionOrNull()
            }
            if (err != null) {
                // Start afresh next time (a bad file is thrown away).
                fetch = null
                withContext(Dispatchers.IO) { apkFile(rel.version).delete() }
            }
            installing = false
            offered = null
            status = if (err == null) "Confirm the update on screen" else "Update failed: ${err.message}"
        }
    }
}
