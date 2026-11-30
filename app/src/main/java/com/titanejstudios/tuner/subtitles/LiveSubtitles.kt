package com.titanejstudios.tuner.subtitles

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Http
import com.titanejstudios.tuner.data.Lite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Live subtitles: words made from the sound as you watch, on the device itself (Vosk speech
 * recognition, English). Not in the APK – the speech model and engine are an optional download
 * from Settings › Watching, and only offered on devices fast enough to run them alongside video.
 */
object LiveSubtitles {

    sealed class Status {
        /** This device is too slow / 32-bit / short of memory. */
        data class NotAvailable(val reason: String) : Status()
        object NotDownloaded : Status()
        data class Downloading(val percent: Int, val step: String) : Status()
        object Ready : Status()
        data class Failed(val message: String) : Status()
    }

    var status: Status by mutableStateOf(Status.NotDownloaded); private set
    /** Shown in the player (the user turned them on and they're downloaded). */
    var on by mutableStateOf(false); private set
    /** The words to show, and when they last changed. */
    var caption by mutableStateOf(""); internal set
    var captionAt by mutableLongStateOf(0L); internal set

    /** Read by the audio tap on every buffer, so a plain volatile. */
    @Volatile var listening = false; private set
    /** The full-screen player is showing (not Home's or the guide's small live pictures). */
    @Volatile private var inPlayer = false

    /** Live subtitles only listen in the full-screen player, so the speech model isn't loaded while browsing. */
    fun setInPlayer(value: Boolean) {
        inPlayer = value
        listening = on && value
        if (!value) {
            caption = ""
            stopEngines()
        }
    }

    private fun stopEngines() {
        Recognizer.stop()
        if (android.os.Build.VERSION.SDK_INT >= 33) GoogleSpeech.stop()
    }

    // --- Which speech engine ---------------------------------------------------------------------

    /** "flicker" (Vosk, downloaded) or "google" (Android 13+'s own speech recognition). */
    var engine by mutableStateOf("flicker"); private set
    /** Google's speech recognition can be tried on this box (Android 13 or later, with a speech service). */
    var googleAvailable by mutableStateOf(false); private set
    private val usingGoogle: Boolean get() = engine == "google" && googleAvailable

    /** Can be switched on now: Google's engine needs no download. */
    val usable: Boolean get() = usingGoogle || ready

    fun setEngine(context: Context, value: String) {
        val wasOn = on
        stopEngines()
        caption = ""
        engine = if (value == "google" && googleAvailable) "google" else "flicker"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("engine", engine).apply()
        AppLog.info("Live subtitles: speech engine " + if (engine == "google") "Google" else "Flicker's own")
        setOn(context, wasOn || engine == "google")
    }

    /** Google's engine didn't work on this box: back to Flicker's own, and say so under the picture. */
    internal fun googleFailed(why: String) {
        AppLog.warn("Live subtitles: Google speech didn't work – $why. Back to Flicker's own engine.")
        if (!::appContext.isInitialized) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            engine = "flicker"
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("engine", "flicker").apply()
            googleProblem = why
            on = on && ready
            listening = on && inPlayer
            caption = "Google's speech didn't work on this box ($why)" + if (ready) " – using Flicker's own" else " – turned off"
            captionAt = System.currentTimeMillis()
        }
    }

    /** Why Google's engine didn't work last time (shown in Settings), or null. */
    var googleProblem by mutableStateOf<String?>(null); private set

    internal fun context(): Context? = if (::appContext.isInitialized) appContext else null

    // --- Falling behind ---------------------------------------------------------------------------

    private var behindSamples = 0L
    private var behindRate = 16_000
    private var behindSince = 0L

    /** Sound skipped because the speech engine couldn't keep up: logged at most once a minute. */
    internal fun noteBehind(samples: Int, rate: Int) {
        if (samples <= 0 || rate <= 0) return
        val now = System.currentTimeMillis()
        if (behindSince == 0L) behindSince = now
        behindSamples += samples
        behindRate = rate
        if (now - behindSince >= 60_000L) {
            AppLog.warn("Live subtitles can't keep up: skipped %.1f s of sound in the last minute (%s)".format(java.util.Locale.UK, behindSamples.toDouble() / behindRate, if (usingGoogle) "Google" else "Flicker's own engine"))
            behindSamples = 0
            behindSince = now
        }
    }

    // --- Speech model: standard, or more accurate (bigger) ---------------------------------------

    private const val SMALL_MODEL = "vosk-model-small-en-us-0.15"
    private const val LARGE_MODEL = "vosk-model-en-us-0.22-lgraph"

    /** "standard" or "accurate" (the bigger model, offered only where there's plenty of memory). */
    var accuracy by mutableStateOf("standard"); private set
    /** The bigger model is offered here: 64-bit and at least 4 GB (phones, and some boxes). */
    var accurateOffered by mutableStateOf(false); private set
    private val modelName: String get() = if (accuracy == "accurate" && accurateOffered) LARGE_MODEL else SMALL_MODEL

    /** About how much is downloaded, for the Settings row. */
    val DOWNLOAD_MB: Int get() = if (modelName == LARGE_MODEL) 135 else 55

    /** Switches model: the other one is downloaded in place of this one. */
    fun setAccuracy(context: Context, value: String, onDone: (String) -> Unit) {
        if (value == accuracy) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("accuracy", value).apply()
        val wasReady = ready
        remove(context)
        accuracy = value
        if (wasReady) download(context, onDone)
    }

    private const val ENGINE_VERSION = "0.3.47"
    private val MODEL_URLS: List<String> get() = listOf(
        "https://alphacephei.com/vosk/models/$modelName.zip",
        // A copy can be attached to a GitHub release tagged "live-subtitles", in case their site moves.
        "https://github.com/titanejstudios/Flicker/releases/download/live-subtitles/$modelName.zip",
    )
    // The speech engine for Android, straight from Maven Central (only this device's part is kept).
    private val ENGINE_URLS = listOf(
        "https://repo1.maven.org/maven2/com/alphacephei/vosk-android/$ENGINE_VERSION/vosk-android-$ENGINE_VERSION.aar",
        "https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/$ENGINE_VERSION/vosk-android-$ENGINE_VERSION.aar",
        "https://github.com/titanejstudios/Flicker/releases/download/live-subtitles/vosk-android-$ENGINE_VERSION.aar",
    )

    private const val PREFS = "live_subtitles"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private lateinit var appContext: Context
    private var abi: String? = null

    internal fun dir(ctx: Context = appContext) = File(ctx.filesDir, "live_subtitles")
    internal fun modelDir(ctx: Context = appContext) = File(dir(ctx), "model")
    internal fun engineFile(ctx: Context = appContext) = File(dir(ctx), "libvosk.so")
    private fun readyMark(ctx: Context) = File(dir(ctx), "ready")

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val (ok, reason) = runCatching { checkDevice(context) }.getOrDefault(false to "couldn't check this device")
        status = when {
            !ok -> Status.NotAvailable(reason)
            readyMark(context).exists() -> Status.Ready
            else -> Status.NotDownloaded
        }
        googleAvailable = android.os.Build.VERSION.SDK_INT >= 33 && GoogleSpeech.available(context)
        engine = if (prefs.getString("engine", "flicker") == "google" && googleAvailable) "google" else "flicker"
        accuracy = prefs.getString("accuracy", "standard") ?: "standard"
        loadLook(context)
        // An older download (from before there was a choice) is the standard model.
        on = usable && prefs.getBoolean("on", false)
        listening = on && inPlayer
    }

    /** Live subtitles can be used here, one way or the other. */
    val supported: Boolean get() = status !is Status.NotAvailable || googleAvailable
    val ready: Boolean get() = status == Status.Ready

    /**
     * Whether live subtitles can run here, and why not: 2 GB or more and 4+ cores. 64-bit or 32-bit
     * both work – many Google TV boxes have a 64-bit processor but run apps as 32-bit, and the
     * speech engine comes in both (the one matching how Flicker runs is downloaded).
     */
    private fun checkDevice(context: Context): Pair<Boolean, String> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        abi = engineAbi(android.os.Process.is64Bit(), android.os.Build.SUPPORTED_64_BIT_ABIS.toList(), android.os.Build.SUPPORTED_32_BIT_ABIS.toList())
        val cores = Runtime.getRuntime().availableProcessors()
        val reason = whyNot(abi != null, Lite.lowMemoryDevice, info.totalMem, cores)
        accurateOffered = reason == null && accurateFits(android.os.Process.is64Bit(), info.totalMem)
        com.titanejstudios.tuner.data.AppLog.info(
            "Live subtitles: " + (reason?.let { "not available – $it" } ?: "available") +
                " (Flicker runs as ${if (android.os.Process.is64Bit()) "64" else "32"}-bit, ${abi ?: "no supported engine"}, " +
                "${info.totalMem / 1_048_576} MB memory, $cores cores)",
        )
        return (reason == null) to (reason ?: "")
    }

    /** The speech engine to download: the kind matching how Flicker's running (64 or 32-bit), or null. */
    fun engineAbi(running64: Boolean, abis64: List<String>, abis32: List<String>): String? =
        if (running64) abis64.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
        else abis32.firstOrNull { it == "armeabi-v7a" || it == "x86" }

    /** The bigger, more accurate model needs about three times the memory: 64-bit and 4 GB or more only. */
    fun accurateFits(running64: Boolean, totalBytes: Long): Boolean = running64 && totalBytes >= 3_500_000_000L

    /** null = fine; otherwise the reason, in plain words. */
    fun whyNot(engineFound: Boolean, lowMemory: Boolean, totalBytes: Long, cores: Int): String? = when {
        !engineFound -> "this box's processor type isn't supported by the speech engine"
        lowMemory || (totalBytes in 1 until 1_700_000_000L) -> "this box has less than 2 GB of memory"
        cores in 1..3 -> "this box's processor only has ${cores} core${if (cores == 1) "" else "s"} (it needs 4)"
        else -> null
    }

    /** Turns them on or off in the player (remembered). */
    fun setOn(context: Context, value: Boolean) {
        on = value && usable
        listening = on && inPlayer
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        if (!on) {
            caption = ""
            stopEngines()
        }
    }

    /** The engine wouldn't start: stop trying until it's downloaded again. */
    internal fun engineFailed(message: String) {
        listening = false
        on = false
        caption = ""
        status = Status.Failed("the speech engine wouldn't start ($message)")
        runCatching { readyMark(appContext).delete() }
    }

    // --- Download -------------------------------------------------------------------------------

    fun download(context: Context, onDone: (String) -> Unit = {}) {
        if (status is Status.NotAvailable || ready || downloadJob?.isActive == true) return
        val ctx = context.applicationContext
        downloadJob = scope.launch {
            val tmp = File(ctx.cacheDir, "live_subtitles").apply { deleteRecursively(); mkdirs() }
            try {
                val base = dir(ctx).apply { deleteRecursively(); mkdirs() }
                val abi = abi ?: throw IOException("this device isn't supported")
                status = Status.Downloading(0, "speech engine")
                val aar = fetch(ENGINE_URLS, File(tmp, "engine.aar")) { p -> status = Status.Downloading(p / 5, "speech engine") }
                if (!unzip(aar, "jni/$abi/libvosk.so") { _ -> engineFile(ctx) }) throw IOException("the speech engine for $abi wasn't in the download")
                aar.delete()
                status = Status.Downloading(20, "English speech model")
                val zip = fetch(MODEL_URLS, File(tmp, "model.zip")) { p -> status = Status.Downloading(20 + p * 3 / 4, "English speech model") }
                status = Status.Downloading(95, "unpacking")
                val model = modelDir(ctx)
                val got = unzip(zip, null) { name ->
                    // "vosk-model-small-en-us-0.15/am/final.mdl" -> model/am/final.mdl (the same for the bigger model)
                    val rel = name.substringAfter('/', "")
                    if (rel.isEmpty() || rel.contains("..")) null else File(model, rel)
                }
                if (!got || !File(model, "am").exists()) throw IOException("the speech model download wasn't complete")
                zip.delete()
                readyMark(ctx).writeText("$modelName $ENGINE_VERSION")
                status = Status.Ready
                AppLog.info("Live subtitles downloaded (" + (base.walkTopDown().sumOf { it.length() } / 1_000_000) + " MB)")
                setOn(ctx, true)
                onDone("💬 Live subtitles are ready – they're on in the player's Subtitles menu")
            } catch (e: Throwable) {
                AppLog.warn("Live subtitles download failed", e)
                dir(ctx).deleteRecursively()
                status = Status.Failed(e.message ?: "download failed")
                onDone("Live subtitles couldn't download – " + (e.message ?: "try again later"))
            } finally {
                tmp.deleteRecursively()
            }
        }
    }

    /** Takes it off the device again. */
    fun remove(context: Context) {
        if (!usingGoogle) setOn(context, false)
        Recognizer.stop()
        downloadJob?.cancel()
        dir(context).deleteRecursively()
        if (status !is Status.NotAvailable) status = Status.NotDownloaded
    }

    /** Space used on the device, in MB. */
    fun sizeMb(context: Context): Long = dir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1_000_000

    private fun fetch(urls: List<String>, to: File, progress: (Int) -> Unit): File {
        var last: Throwable? = null
        for (url in urls) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", Http.USER_AGENT)
                }
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} from ${URL(url).host}")
                val total = conn.contentLengthLong
                var got = 0L
                var shown = -1
                conn.inputStream.use { input ->
                    to.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            val p = if (total > 0) (got * 100 / total).toInt() else 0
                            if (p != shown) { shown = p; progress(p) }
                        }
                    }
                }
                if (total > 0 && got < total) throw IOException("the download stopped early")
                return to
            } catch (e: Throwable) {
                last = e
                AppLog.warn("Live subtitles: couldn't get ${URL(url).host}", e)
            }
        }
        throw IOException(last?.message ?: "couldn't download")
    }

    /** Unzips [only] that entry (or every entry when null) to wherever [target] says. */
    private fun unzip(zip: File, only: String?, target: (String) -> File?): Boolean {
        var any = false
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || (only != null && e.name != only)) continue
                val f = target(e.name) ?: continue
                f.parentFile?.mkdirs()
                f.outputStream().use { z.copyTo(it) }
                any = true
            }
        }
        return any
    }

    /** From the audio tap (16 kHz mono, or the sound's own rate if lower). */
    fun hear(samples: ShortArray, rate: Int) {
        if (usingGoogle && android.os.Build.VERSION.SDK_INT >= 33) {
            if (rate == 16_000) GoogleSpeech.offer(samples)
        } else Recognizer.offer(samples, rate)
    }

    /** Seek or new channel. */
    fun restart() {
        if (usingGoogle && android.os.Build.VERSION.SDK_INT >= 33) {
            history.setLength(0)
            caption = ""
            GoogleSpeech.reset()
        } else Recognizer.reset()
    }

    // --- Showing the words ----------------------------------------------------------------------

    private val history = StringBuilder()
    /** Finished sentences not yet shown in "whole sentences" style (shown together once there's a pause). */
    private var lastSentence = ""

    /** "rolling" (moves as words arrive) or "sentences" (each finished sentence stays up until the next). */
    var style by mutableStateOf("rolling"); private set
    /** Lines shown: 2, 3 or 4. */
    var lines by mutableStateOf(3); private set

    fun setLook(context: Context, style: String = this.style, lines: Int = this.lines) {
        this.style = if (style == "sentences") "sentences" else "rolling"
        this.lines = lines.coerceIn(2, 4)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("style", this.style).putInt("lines", this.lines).apply()
        // Redraw what's up now in the new style.
        if (this.style == "sentences") showSentence(lastSentence) else show(history.toString())
    }

    internal fun loadLook(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        style = if (p.getString("style", "rolling") == "sentences") "sentences" else "rolling"
        lines = p.getInt("lines", 3).coerceIn(2, 4)
    }

    /** A finished sentence: kept for the next few seconds' captions. */
    internal fun finished(text: String) {
        if (text.isBlank()) return
        if (history.isNotEmpty()) history.append(' ')
        history.append(text)
        trimHistory(history, LINE_CHARS)
        lastSentence = text.trim()
        if (style == "sentences") showSentence(lastSentence) else show(history.toString())
    }

    /** The words still being heard (not shown in "whole sentences" style). */
    internal fun partial(text: String) {
        if (style == "sentences") return
        show(if (text.isBlank()) history.toString() else (history.toString() + " " + text).trim())
    }

    internal fun clear() {
        history.setLength(0)
        lastSentence = ""
        caption = ""
    }

    private fun show(all: String) {
        caption = rollUp(all, LINE_CHARS, lines)
        captionAt = System.currentTimeMillis()
    }

    private fun showSentence(text: String) {
        // A long sentence shows its end (the newest words).
        caption = rollUp(text, LINE_CHARS, lines)
        captionAt = System.currentTimeMillis()
    }

    /** About 50 letters a line: fewer lines filling up means the text moves less often. */
    const val LINE_CHARS = 50

    /**
     * Keeps the words to about a dozen lines by dropping whole lines from the start, so the
     * remaining lines break in exactly the same places (nothing on screen jumps).
     */
    fun trimHistory(history: StringBuilder, width: Int, keepLines: Int = 12) {
        if (history.length <= width * (keepLines + 4)) return
        val all = rollUp(history.toString(), width, Int.MAX_VALUE).split("\n")
        if (all.size <= keepLines) return
        history.setLength(0)
        history.append(all.takeLast(keepLines).joinToString(" "))
    }

    /**
     * Like TV subtitles: the words split into lines of up to [width] characters (whole words), and
     * only the last [lines] shown. New words go on the bottom line; when it's full, it moves up.
     */
    fun rollUp(text: String, width: Int, lines: Int): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val out = ArrayList<StringBuilder>()
        for (w in words) {
            val cur = out.lastOrNull()
            if (cur == null || cur.length + 1 + w.length > width) out.add(StringBuilder(w.take(width)))
            else cur.append(' ').append(w)
        }
        return out.takeLast(lines).joinToString("\n")
    }

    /** The last [max] characters, starting at a whole word. */
    fun tail(text: String, max: Int): String {
        val t = text.trim()
        if (t.length <= max) return t
        val cut = t.substring(t.length - max)
        val space = cut.indexOf(' ')
        return if (space in 0 until cut.length - 1) cut.substring(space + 1) else cut
    }
}
