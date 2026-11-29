package com.titanejstudios.tuner.subtitles

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import com.titanejstudios.tuner.data.AppLog
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Live subtitles using Google's own speech recognition, built into Android 13 and later (Google TV
 * included). Much better with British voices and names than Flicker's own engine, and it uses none
 * of Flicker's memory. The player's sound is handed over through a pipe (Android 13's "audio
 * source"), so the microphone isn't used and no permission is needed.
 *
 * It's a "try it and see": some boxes don't allow it. If it fails, Flicker logs why and goes back
 * to its own engine.
 */
@RequiresApi(33)
internal object GoogleSpeech {
    private const val RATE = 16_000

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var language = "en-GB"
    @Volatile private var out: OutputStream? = null
    @Volatile private var running = false
    @Volatile private var wanted = false
    private var failuresInARow = 0
    private var heardAnything = false

    private val queue = LinkedBlockingQueue<ShortArray>(400)
    @Volatile private var writer: Thread? = null

    /** Whether this Android has a speech service that could do it. */
    fun available(context: Context): Boolean = runCatching {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context) || SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)

    /** From the audio tap (16 kHz mono): never blocks. */
    fun offer(samples: ShortArray) {
        if (!wanted) {
            wanted = true
            main.post { startSession() }
        }
        if (!queue.offer(samples)) {
            // Behind by more than a few seconds: drop the oldest sound, keep the words on screen.
            var dropped = 0
            while (queue.size > 100) dropped += queue.poll()?.size ?: break
            LiveSubtitles.noteBehind(dropped, RATE)
            queue.offer(samples)
        }
        ensureWriter()
    }

    fun stop() {
        wanted = false
        queue.clear()
        main.post { endSession() }
    }

    /** New channel or a seek: start a fresh session. */
    fun reset() {
        queue.clear()
        if (running) main.post {
            endSession()
            if (wanted) startSession()
        }
    }

    private fun ensureWriter() {
        if (writer?.isAlive == true) return
        synchronized(this) {
            if (writer?.isAlive == true) return
            writer = Thread({ writeLoop() }, "google-speech").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun writeLoop() {
        try {
            while (true) {
                val s = queue.poll(30, TimeUnit.SECONDS) ?: if (wanted) continue else return
                val o = out ?: continue
                val buf = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                buf.asShortBuffer().put(s)
                try {
                    o.write(buf.array())
                } catch (_: Exception) {
                    // The session ended (Google closed its end): the next one opens a new pipe.
                    out = null
                }
            }
        } finally {
            writer = null
        }
    }

    private fun startSession() {
        if (running || !wanted) return
        val ctx = LiveSubtitles.context() ?: return
        try {
            val r = recognizer ?: (if (SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
                AppLog.info("Live subtitles: using Google's on-device speech recognition")
                SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            } else {
                AppLog.info("Live subtitles: using Google's speech recognition (this box has no on-device version, so it may use the internet)")
                SpeechRecognizer.createSpeechRecognizer(ctx)
            }).also {
                it.setRecognitionListener(listener)
                recognizer = it
            }
            val (read, write) = ParcelFileDescriptor.createPipe()
            out = ParcelFileDescriptor.AutoCloseOutputStream(write)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                // Keep going for as long as there's sound, sending each finished sentence.
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            r.startListening(intent)
            runCatching { read.close() }
            running = true
        } catch (e: Throwable) {
            AppLog.warn("Live subtitles: Google speech wouldn't start", e)
            giveUp("it wouldn't start (${e.javaClass.simpleName})")
        }
    }

    private fun endSession() {
        running = false
        runCatching { out?.close() }
        out = null
        runCatching { recognizer?.cancel() }
        if (!wanted) {
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private fun restartSoon() {
        running = false
        runCatching { out?.close() }
        out = null
        if (wanted) main.postDelayed({ startSession() }, 300)
    }

    private fun giveUp(why: String) {
        wanted = false
        endSession()
        runCatching { recognizer?.destroy() }
        recognizer = null
        LiveSubtitles.googleFailed(why)
    }

    private fun words(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val w = words(partialResults)
            if (w.isNotBlank()) {
                heardAnything = true
                failuresInARow = 0
            }
            LiveSubtitles.partial(w)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            heardAnything = true
            failuresInARow = 0
            LiveSubtitles.finished(words(segmentResults))
        }

        override fun onEndOfSegmentedSession() = restartSoon()

        override fun onResults(results: Bundle?) {
            LiveSubtitles.finished(words(results))
            restartSoon()
        }

        override fun onError(error: Int) {
            when (error) {
                // Quiet for a while, or the session simply ran its course: carry on.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    if (language == "en-GB") {
                        AppLog.info("Live subtitles: Google has no British English here – trying US English")
                        language = "en-US"
                        restartSoon()
                    } else giveUp("this box has no English for it")
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> giveUp("this box only allows it with the microphone")
                else -> {
                    failuresInARow++
                    AppLog.warn("Live subtitles: Google speech error $error (${failuresInARow} in a row)")
                    if (failuresInARow >= 4 && !heardAnything) giveUp("it kept failing (error $error)")
                    else if (failuresInARow >= 8) giveUp("it kept failing (error $error)")
                    else {
                        running = false
                        runCatching { out?.close() }
                        out = null
                        runCatching { recognizer?.cancel() }
                        if (wanted) main.postDelayed({ startSession() }, 1_000L * failuresInARow)
                    }
                }
            }
        }
    }
}
