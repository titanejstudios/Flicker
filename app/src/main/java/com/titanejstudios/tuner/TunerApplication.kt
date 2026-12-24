package com.titanejstudios.tuner

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.titanejstudios.tuner.data.AppLog

class TunerApplication : Application(), ImageLoaderFactory {
    override fun attachBaseContext(base: android.content.Context) {
        // Boxes that run apps as 32-bit only have about 3–4 GB of room for everything, and each
        // background thread takes some: Flicker's pool of download/database threads is kept to 16
        // there (instead of up to 64). Has to be set before anything uses it, so it's done first.
        if (!com.titanejstudios.tuner.data.MemoryWatch.is64) System.setProperty("kotlinx.coroutines.io.parallelism", "16")
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()
        com.titanejstudios.tuner.data.Timings.appStartedAt = android.os.SystemClock.elapsedRealtime()
        // Safe mode must know about earlier crashes before anything else starts.
        com.titanejstudios.tuner.data.SafeMode.onAppStart(this)
        AppLog.init(this)
        // Before crash reports, which say what device this is and whether Lite mode is on.
        com.titanejstudios.tuner.data.Lite.init(this)
        // Crash reports to sentry.io (only with a built-in key, and while Settings › Help › Send crash reports is on).
        com.titanejstudios.tuner.data.CrashReports.init(this)
        com.titanejstudios.tuner.data.Timings.init(this)
        // After Lite (it uses the memory check).
        // Live subtitles were removed in 6.10.7: free the space their speech model took.
        runCatching {
            val old = java.io.File(filesDir, "live_subtitles")
            if (old.exists()) {
                val mb = old.walkBottomUp().filter { it.isFile }.sumOf { it.length() } / 1_048_576
                old.deleteRecursively()
                AppLog.info("Removed the old live subtitles speech model ($mb MB)")
            }
        }
        // Writes down what Flicker was doing if the screen stops responding.
        runCatching { com.titanejstudios.tuner.data.FreezeWatch.start() }
        com.titanejstudios.tuner.ui.ProfilePhotos.dir = java.io.File(filesDir, "avatars")
        if (com.titanejstudios.tuner.data.SafeMode.active) AppLog.info("Started in safe mode")
        AppLog.info("Device: " + com.titanejstudios.tuner.data.Lite.summary())
        runCatching { AppLog.info("At start: " + com.titanejstudios.tuner.data.MemoryWatch.summary(this)) }
        // Whether Android has prepared Flicker's code ahead (the baseline profile) – it does this in the
        // background a while after an update, so the first starts after one can be a little slower.
        runCatching {
            val f = androidx.profileinstaller.ProfileVerifier.getCompilationStatusAsync()
            f.addListener({
                runCatching {
                    val st = f.get()
                    AppLog.info("Ready-made code: " + when {
                        st.isCompiledWithProfile -> "prepared"
                        st.hasProfileEnqueuedForCompilation() -> "waiting for Android to prepare it (happens when the box is idle)"
                        else -> "not prepared (code ${st.profileInstallResultCode})"
                    })
                }
            }, { it.run() })
        }
        AppLog.info("Speed (typical): " + com.titanejstudios.tuner.data.Timings.summary())
        logHowItLastClosed()
        // Older Android (Fire OS 6/7) keeps no record of why: Flicker's own note tells us.
        com.titanejstudios.tuner.data.SafeMode.endedWhileOpen(this, updatedAt())?.let { what ->
            AppLog.warn(what)
            // Android 11+ has its own record (reported below), so only older ones report this.
            if (android.os.Build.VERSION.SDK_INT < 30) com.titanejstudios.tuner.data.CrashReports.reportExit(what, null, "closed-while-open")
            com.titanejstudios.tuner.data.SafeMode.noteExit("Closed while you were using it – most likely the TV ran out of memory", System.currentTimeMillis() - 1)
        }
    }

    private var lastTrimLogged = 0L

    /** Android asking Flicker to use less memory: logged (it often comes just before Android closes an app), and images let go. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_UI_HIDDEN) return
        val rt = Runtime.getRuntime()
        val now = System.currentTimeMillis()
        if (now - lastTrimLogged > 60_000L || level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            lastTrimLogged = now
            val what = when (level) {
                TRIM_MEMORY_RUNNING_MODERATE -> "the TV is getting low on memory"
                TRIM_MEMORY_RUNNING_LOW -> "the TV is low on memory"
                TRIM_MEMORY_RUNNING_CRITICAL -> "the TV is very low on memory – Android may close apps"
                else -> "memory level $level"
            }
            AppLog.warn("Android: $what (Flicker using ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} MB + ${android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576} MB native, while: ${com.titanejstudios.tuner.data.SafeMode.doing})")
        }
        // Worth suggesting Lite mode next time Flicker opens.
        // Only real shortages while Flicker is on screen: phones send the higher "background" levels
        // every time you leave the app, which made Lite mode get suggested on every open.
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) com.titanejstudios.tuner.data.Lite.noteRanLow()
        // Pictures are the easiest thing to give back; they reload when needed.
        if (level >= TRIM_MEMORY_RUNNING_LOW) runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
    }

    /**
     * Android 11+ keeps why an app last stopped – including the ones Flicker can't log itself:
     * the TV running out of memory, a freeze ("not responding"), or a crash inside the video decoder.
     * Writes any new ones to the problem log (and makes them the "closed unexpectedly" notice).
     */
    /** When this version of Flicker was installed. */
    private fun updatedAt(): Long = runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }.getOrDefault(0L)

    private fun logHowItLastClosed() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val prefs = getSharedPreferences("exit_reasons", MODE_PRIVATE)
            val seen = prefs.getLong("seen_at", 0L)
            val exits = am.getHistoricalProcessExitReasons(packageName, 0, 5).filter { it.timestamp > seen }
            if (exits.isEmpty()) return
            prefs.edit().putLong("seen_at", exits.maxOf { it.timestamp }).apply()
            val fmt = java.text.SimpleDateFormat("d MMM HH:mm:ss", java.util.Locale.UK)
            for (e in exits.sortedBy { it.timestamp }) {
                // The first lines of Android's report say where it was stuck or crashed.
                val trace = if (e.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE || e.reason == android.app.ApplicationExitInfo.REASON_ANR) {
                    runCatching { e.traceInputStream?.bufferedReader()?.use { r -> usefulTrace(r.readLines(), e.reason == android.app.ApplicationExitInfo.REASON_ANR) } }.getOrNull()
                } else null
                val outOfMemory = trace != null && listOf("Out of memory", "OutOfMemory", "mark stack", "Failed anonymous mmap").any { it in trace }
                val why = if (outOfMemory) "Flicker ran out of memory" else when (e.reason) {
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "the TV ran out of memory"
                    android.app.ApplicationExitInfo.REASON_ANR -> "it froze (Android said \"not responding\")"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "a crash in the TV's own code (often the video or sound decoder)"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "a crash"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "Android stopped it (signal ${e.status})"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "it used too much of the TV's power"
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED, android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "you closed it"
                    android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "it closed itself"
                    android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "it was updated"
                    android.app.ApplicationExitInfo.REASON_OTHER -> "Android closed it (other)"
                    else -> "reason ${e.reason}"
                }
                val memory = if (e.pss > 0) " · it was using ${e.pss / 1024} MB" else ""
                // Installing an update can end the old Flicker with a signal: that's expected.
                val updating = com.titanejstudios.tuner.data.SafeMode.wasUpdate(e.timestamp, updatedAt()) &&
                    e.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE && e.reason != android.app.ApplicationExitInfo.REASON_ANR
                val unexpected = !updating && e.reason in setOf(
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY, android.app.ApplicationExitInfo.REASON_ANR,
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE, android.app.ApplicationExitInfo.REASON_SIGNALED,
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                )
                val line = "Last closed ${fmt.format(java.util.Date(e.timestamp))}: ${if (updating) "it was updated" else why}$memory" + (e.description?.let { " ($it)" } ?: "")
                if (unexpected) {
                    AppLog.warn(line + (trace?.let { "\n$it" } ?: ""))
                    // Sentry reports crashes in the TV's own code and freezes itself; the rest only Android knows about.
                    // Not when it was only in the background: Android closing a background app for
                    // room is normal (a phone does it all the time), and buried the real crashes.
                    val background = e.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE
                    if (!background && e.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE && e.reason != android.app.ApplicationExitInfo.REASON_ANR) {
                        com.titanejstudios.tuner.data.CrashReports.reportExit(line, trace, if (outOfMemory) "out-of-memory" else "reason-${e.reason}")
                    }
                    com.titanejstudios.tuner.data.SafeMode.noteExit("${why.replaceFirstChar { it.uppercase() }}$memory", e.timestamp)
                } else AppLog.info(line)
            }
        }.onFailure { AppLog.warn("Couldn't read how Flicker last closed", it) }
    }

    /**
     * The part of Android's report that says what Flicker was doing: for a freeze, the main
     * thread's stack (not the memory statistics at the top); for a native crash, the signal and backtrace.
     */
    private fun usefulTrace(lines: List<String>, anr: Boolean): String {
        val keep = ArrayList<String>()
        if (anr) {
            val start = lines.indexOfFirst { it.startsWith("\"main\"") }
            if (start >= 0) {
                for (l in lines.drop(start)) {
                    if (l.isBlank()) break
                    keep += l
                    if (keep.size >= 30) break
                }
            }
        } else {
            lines.filter { it.startsWith("signal ") || it.startsWith("Abort message") || it.startsWith("Cause:") }.take(3).forEach { keep += it }
            val bt = lines.indexOfFirst { it.trim() == "backtrace:" }
            if (bt >= 0) keep += lines.drop(bt).take(20)
        }
        // Keep the out-of-memory signs the caller looks for.
        lines.firstOrNull { l -> listOf("Out of memory", "OutOfMemory", "Failed anonymous mmap").any { it in l } }?.let { keep.add(0, it.trim()) }
        return (if (keep.isEmpty()) lines.take(15) else keep).joinToString("\n")
    }

    /** Logos and programme pictures are cached on disk so they appear instantly next time. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        // Lite mode: half the pictures kept in memory, each at half the size (no see-through needed for posters).
        // Also on boxes that run apps as 32-bit: they only get about 3 GB of room in all for everything, pictures included.
        // 32-bit: no more than 3 pictures decoded at once.
        .apply { if (!com.titanejstudios.tuner.data.MemoryWatch.is64) dispatcher(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(3)) }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (com.titanejstudios.tuner.data.Lite.on || !com.titanejstudios.tuner.data.MemoryWatch.is64) 0.10 else 0.20).build() }
        .allowRgb565(com.titanejstudios.tuner.data.Lite.on)
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("images"))
                // Posters and logos kept between starts (Home appears with its pictures straight away).
                .maxSizeBytes(if ((cacheDir.usableSpace) > 4L * 1024 * 1024 * 1024) 400L * 1024 * 1024 else 150L * 1024 * 1024)
                .build()
        }
        .components { add(com.titanejstudios.tuner.integrations.SiloPosters.Loader) }
        .respectCacheHeaders(false) // many IPTV logo hosts send "no-cache"
        .crossfade(false)
        .build()
}
