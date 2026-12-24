package com.titanejstudios.tuner.data

import java.net.HttpURLConnection
import java.net.URL

/**
 * Why something won't play, from what the server really sent (a provider often answers "OK" with a
 * message, or nothing, instead of the video). Shared with the Windows app.
 */
object StreamReason {
    /** [text]: in plain words. [hls]: it's a playlist after all, to be played as one. */
    class Answer(val text: String, val hls: Boolean = false, val video: Boolean = false)

    /** Asks for the start of [url] and says what came. Blocking; never throws. */
    fun look(url: String): Answer = runCatching {
        var at = url
        repeat(5) {
            val conn = URL(at).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 7_000
                conn.readTimeout = 7_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", Http.USER_AGENT)
                conn.setRequestProperty("Range", "bytes=0-4095")
                val code = conn.responseCode
                if (code in 300..399) {
                    at = URL(URL(at), conn.getHeaderField("Location") ?: return@runCatching Answer("it was sent on to nowhere")).toString()
                    return@repeat
                }
                val body = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { s ->
                    val buf = ByteArray(4096)
                    var n = 0
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    buf.copyOf(n)
                } ?: ByteArray(0)
                return@runCatching explain(code, conn.contentType, body)
            } finally {
                conn.disconnect()
            }
        }
        Answer("it kept being sent on somewhere else")
    }.getOrElse { Answer("there was no answer (${it.javaClass.simpleName.removeSuffix("Exception")})") }

    fun explain(code: Int, type: String?, body: ByteArray): Answer {
        val text = message(body)
        val said = text?.let { ": “$it”" } ?: ""
        return when {
            code == 404 || code == 410 -> Answer("the file isn't there any more$said")
            code == 401 || code == 403 -> Answer("it was refused – perhaps too many streams at once, or your account$said")
            code == 429 || code == 458 -> Answer("too many streams at once$said")
            code >= 500 -> Answer("the server has a problem ($code)$said")
            code >= 400 -> Answer("the server said no ($code)$said")
            body.isEmpty() -> Answer("it sent nothing at all")
            String(body, 0, minOf(7, body.size), Charsets.ISO_8859_1) == "#EXTM3U" -> Answer("it's a playlist", hls = true)
            text != null -> Answer("it sent a message instead of the video$said")
            type.orEmpty().let { it.startsWith("text/") || "json" in it || "html" in it } -> Answer("it sent a web page instead of the video")
            else -> Answer("it's a kind of video that couldn't be read here", video = true)
        }
    }

    /** The words in a short text or web page (no links: they can have your password in); null when it isn't text. */
    private fun message(body: ByteArray): String? {
        if (body.isEmpty() || body.any { it in 0..8 }) return null
        val s = String(body, Charsets.UTF_8)
        if ('\uFFFD' in s.dropLast(4)) return null
        val words = s.replace(Regex("(?is)<(script|style).*?</\\1>"), " ").replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\S*://\\S*"), "…").replace(Regex("\\s+"), " ").trim()
        return words.takeIf { w -> w.any { it.isLetter() } }?.let { if (it.length > 120) it.take(117) + "…" else it }
    }

    /** A player's own error, in words. */
    fun ofCode(name: String): String = when {
        "DECOD" in name -> "this device can't decode it"
        "AUDIO_TRACK" in name -> "the sound couldn't be started"
        "DRM" in name -> "it's copy-protected"
        "TIMEOUT" in name || "NETWORK" in name -> "the connection failed"
        else -> "it couldn't be read as a video"
    }
}
