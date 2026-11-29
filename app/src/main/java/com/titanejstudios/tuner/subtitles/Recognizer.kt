package com.titanejstudios.tuner.subtitles

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.titanejstudios.tuner.data.AppLog
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The few Vosk functions used, from the downloaded libvosk.so (not shipped in the APK). */
interface VoskLib : Library {
    fun vosk_set_log_level(level: Int)
    fun vosk_model_new(path: String): Pointer?
    fun vosk_model_free(model: Pointer)
    fun vosk_recognizer_new(model: Pointer, sampleRate: Float): Pointer?
    fun vosk_recognizer_accept_waveform_s(recognizer: Pointer, data: ShortArray, length: Int): Int
    fun vosk_recognizer_result(recognizer: Pointer): String?
    fun vosk_recognizer_partial_result(recognizer: Pointer): String?
    fun vosk_recognizer_reset(recognizer: Pointer)
    fun vosk_recognizer_free(recognizer: Pointer)
}

/**
 * Turns the player's sound into words on its own thread. The audio tap hands over 16 kHz mono
 * chunks; if this falls more than a few seconds behind, old sound is skipped rather than drifting late.
 */
internal object Recognizer {
    private class Chunk(val samples: ShortArray, val rate: Int)

    /** Wakes the thread up (to reset or stop). */
    private val WAKE = Chunk(ShortArray(0), 0)
    private val queue = java.util.concurrent.LinkedBlockingDeque<Chunk>()
    /** Sound waiting to be heard, in samples. */
    private val queued = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var resetWanted = false
    @Volatile private var stopWanted = false

    @Volatile private var thread: Thread? = null

    private var lib: VoskLib? = null
    private var model: Pointer? = null
    private var recognizer: Pointer? = null
    private var rate = 0
    private var lastPartialAt = 0L
    // How fast it's working: time spent hearing vs. length of sound heard.
    private var busyMs = 0L
    private var heardSamples = 0L

    /**
     * From the audio thread: never blocks. The player decodes sound in bursts, so a few seconds can
     * arrive at once; only when it's more than [MAX_BEHIND_S] behind is the oldest sound skipped
     * (the words already on screen stay).
     */
    fun offer(samples: ShortArray, rate: Int) {
        queue.offer(Chunk(samples, rate))
        if (queued.addAndGet(samples.size) > rate * MAX_BEHIND_S) {
            var dropped = 0
            while (queued.get() > rate * KEEP_S) {
                val c = queue.pollFirst() ?: break
                queued.addAndGet(-c.samples.size)
                dropped += c.samples.size
            }
            LiveSubtitles.noteBehind(dropped, rate)
        }
        ensureRunning()
    }

    /** Seek or new channel: start afresh. */
    fun reset() {
        clearQueue()
        resetWanted = true
        queue.offer(WAKE)
    }

    /** Turned off: free the model's memory. */
    fun stop() {
        clearQueue()
        stopWanted = true
        queue.offer(WAKE)
    }

    private fun clearQueue() {
        queue.clear()
        queued.set(0)
    }

    private const val MAX_BEHIND_S = 6
    private const val KEEP_S = 1

    @Synchronized
    private fun ensureRunning() {
        if (thread?.isAlive == true) return
        thread = Thread({ loop() }, "live-subtitles").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    private fun loop() {
        try {
            while (true) {
                val c = queue.poll(30, TimeUnit.SECONDS)
                if (c != null && c !== WAKE) queued.addAndGet(-c.samples.size)
                when {
                    // Turned off, or no sound for a while (paused, stopped): free the memory until it's needed again.
                    stopWanted || c == null -> {
                        stopWanted = false
                        resetWanted = false
                        free()
                        LiveSubtitles.clear()
                        if (queue.isEmpty()) return
                        continue
                    }
                    resetWanted -> {
                        resetWanted = false
                        recognizer?.let { lib?.vosk_recognizer_reset(it) }
                        LiveSubtitles.clear()
                    }
                }
                if (c != null && c !== WAKE && LiveSubtitles.listening) feed(c)
            }
        } catch (e: Throwable) {
            AppLog.warn("Live subtitles stopped", e)
            free()
        } finally {
            thread = null
        }
    }

    private fun feed(c: Chunk) {
        val r = recognizerFor(c.rate) ?: return
        val l = lib ?: return
        val started = android.os.SystemClock.elapsedRealtime()
        val done = l.vosk_recognizer_accept_waveform_s(r, c.samples, c.samples.size) != 0
        noteSpeed(android.os.SystemClock.elapsedRealtime() - started, c.samples.size, c.rate)
        if (done) {
            LiveSubtitles.finished(text(l.vosk_recognizer_result(r), "text"))
        } else {
            val now = System.currentTimeMillis()
            if (now - lastPartialAt > 250) {
                lastPartialAt = now
                LiveSubtitles.partial(text(l.vosk_recognizer_partial_result(r), "partial"))
            }
        }
    }

    /** Once a minute of sound: how fast it's keeping up (over 1× means it can't). */
    private fun noteSpeed(ms: Long, samples: Int, rate: Int) {
        if (rate <= 0) return
        busyMs += ms
        heardSamples += samples
        if (heardSamples >= rate * 60L) {
            val factor = busyMs / 1000.0 / (heardSamples.toDouble() / rate)
            AppLog.info("Live subtitles: working at %.2f× real time%s".format(java.util.Locale.UK, factor, if (factor > 0.9) " – this box is struggling to keep up" else ""))
            busyMs = 0
            heardSamples = 0
        }
    }

    private fun recognizerFor(sampleRate: Int): Pointer? {
        if (recognizer != null && sampleRate == rate) return recognizer
        val l = lib ?: run {
            val file = LiveSubtitles.engineFile()
            if (!file.exists()) return null
            try {
                Native.load(file.absolutePath, VoskLib::class.java).also {
                    it.vosk_set_log_level(-1)
                    lib = it
                }
            } catch (e: Throwable) {
                AppLog.warn("Live subtitles: the speech engine wouldn't start", e)
                LiveSubtitles.engineFailed(e.message ?: e.javaClass.simpleName)
                return null
            }
        }
        val m = model ?: run {
            val started = System.currentTimeMillis()
            val loaded = l.vosk_model_new(LiveSubtitles.modelDir().absolutePath) ?: run {
                AppLog.warn("Live subtitles: the speech model wouldn't load")
                return null
            }
            AppLog.info("Live subtitles: speech model loaded in ${System.currentTimeMillis() - started} ms")
            model = loaded
            loaded
        }
        recognizer?.let { l.vosk_recognizer_free(it) }
        recognizer = l.vosk_recognizer_new(m, sampleRate.toFloat())
        rate = sampleRate
        return recognizer
    }

    private fun free() {
        val l = lib ?: return
        recognizer?.let { l.vosk_recognizer_free(it) }
        recognizer = null
        model?.let { l.vosk_model_free(it) }
        model = null
        rate = 0
    }

    private fun text(json: String?, key: String): String =
        runCatching { JSONObject(json ?: return "").optString(key) }.getOrDefault("")
}
