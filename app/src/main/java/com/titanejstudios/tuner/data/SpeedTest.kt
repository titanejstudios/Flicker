package com.titanejstudios.tuner.data

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * The speed test (shared by the TV app and the PC app): your internet (Cloudflare's free speed
 * test – download, upload and ping), your TV provider (a film from it if there is one, which shows
 * its real speed; otherwise a channel for a few seconds) and your Plex server. Plain Java, no
 * Android, so it runs on the PC too. Every part is optional and a failure in one never stops the rest.
 */
object SpeedTest {
    private const val CF = "https://speed.cloudflare.com"

    /** One measurement: Mbps (or ms for ping), and a line saying what it was. */
    class Part(val name: String, val mbps: Double?, val note: String)

    /** How long each download is measured for (stops sooner once enough has arrived). */
    private const val WINDOW_MS = 8_000L

    /** Ping: the quickest of five tiny requests to Cloudflare (ms), or null. */
    fun ping(): Long? {
        val times = (1..5).mapNotNull {
            runCatching {
                val t0 = System.nanoTime()
                val c = open("$CF/__down?bytes=0", 5_000)
                c.inputStream.use { s -> s.readBytes() }
                c.disconnect()
                (System.nanoTime() - t0) / 1_000_000
            }.getOrNull()
        }
        return times.minOrNull()
    }

    /** Download speed from Cloudflare (Mbps). */
    fun download(): Double? = runCatching { measure(open("$CF/__down?bytes=60000000", 10_000), 60_000_000L) }.getOrNull()

    /** Upload speed to Cloudflare (Mbps): 8 MB sent. */
    fun upload(): Double? = runCatching {
        val size = 8_000_000
        val body = ByteArray(64 * 1024)
        val c = (URL("$CF/__up").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setFixedLengthStreamingMode(size)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        val t0 = System.nanoTime()
        c.outputStream.use { out ->
            var sent = 0
            while (sent < size) {
                val n = minOf(body.size, size - sent)
                out.write(body, 0, n)
                sent += n
            }
        }
        c.responseCode
        val secs = (System.nanoTime() - t0) / 1e9
        c.disconnect()
        size * 8 / secs / 1e6
    }.getOrNull()

    /** How fast [url] arrives (Mbps), reading for up to 8 seconds. Live channels arrive at their own speed. */
    fun stream(url: String, userAgent: String? = null): Double? = streamResult(url, userAgent).first

    /**
     * [stream], and when nothing arrived, why: "the provider said 403 (refused)", "couldn't connect"…
     * Follows redirects itself, including http → https (Java won't), which providers' load
     * balancers often use – the first version stopped there and reported nothing.
     */
    fun streamResult(url: String, userAgent: String? = null): Pair<Double?, String?> {
        var target = url
        try {
            repeat(6) {
                val c = open(target, 10_000)
                c.instanceFollowRedirects = false
                if (userAgent != null) c.setRequestProperty("User-Agent", userAgent)
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: return null to "the provider sent a redirect with nowhere to go"
                    target = URL(URL(target), next).toString()
                    c.disconnect()
                    return@repeat
                }
                if (code !in 200..299) {
                    c.disconnect()
                    return null to "the provider said $code" + when (code) {
                        401, 403 -> " (refused – the account may be in use on another device, or out of connections)"
                        404 -> " (not found)"
                        429 -> " (too many requests)"
                        in 500..599 -> " (a problem on its side)"
                        else -> ""
                    }
                }
                val r = measure(c, Long.MAX_VALUE)
                return r to (if (r == null) "it answered but sent almost nothing" else null)
            }
            return null to "too many redirects"
        } catch (e: java.net.SocketTimeoutException) {
            return null to "it didn't answer in time"
        } catch (e: Exception) {
            return null to "couldn't connect (${e.javaClass.simpleName})"
        }
    }

    private fun open(url: String, timeoutMs: Int): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Flicker speed test")
    }

    /** Reads until [limit] bytes or the time window; Mbps over the time after the first bytes. */
    private fun measure(c: HttpURLConnection, limit: Long): Double? {
        try {
            if (c.responseCode !in 200..299) return null
            c.inputStream.use { s ->
                val buf = ByteArray(64 * 1024)
                // The first read includes connecting: start the clock after it.
                var total = s.read(buf).toLong().coerceAtLeast(0)
                val t0 = System.nanoTime()
                var bytes = 0L
                while (total + bytes < limit) {
                    val n = s.read(buf)
                    if (n < 0) break
                    bytes += n
                    if ((System.nanoTime() - t0) / 1_000_000 >= WINDOW_MS) break
                }
                val secs = (System.nanoTime() - t0) / 1e9
                if (secs < 0.2 || bytes < 100_000) return null
                return bytes * 8 / secs / 1e6
            }
        } finally {
            c.disconnect()
        }
    }

    fun mbps(v: Double): String = if (v >= 10) String.format(Locale.UK, "%.0f Mbps", v) else String.format(Locale.UK, "%.1f Mbps", v)

    /**
     * What [mbps] is enough for, keeping about 50% spare (speeds go up and down). [needs] is a
     * stream's own bitrate in Mbps when it's known (the channel playing, a Plex film).
     */
    fun verdict(mbps: Double, needs: Double? = null, needsName: String? = null): String {
        if (needs != null && needs > 0) {
            val name = needsName ?: "This"
            return when {
                mbps >= needs * 1.5 -> "$name uses ${mbps(needs)} – enough, with room to spare"
                mbps >= needs * 1.1 -> "$name uses ${mbps(needs)} – enough, but only just (may buffer at busy times)"
                else -> "$name uses ${mbps(needs)} – not enough, so it will buffer"
            }
        }
        return when {
            mbps >= 60 -> "Enough for any 4K, even the highest quality"
            mbps >= 38 -> "Enough for most 4K (top-quality 4K may buffer)"
            mbps >= 25 -> "4K may buffer at busy times; HD is fine"
            mbps >= 12 -> "Fine for HD; 4K will buffer"
            mbps >= 8 -> "HD may buffer at busy times; SD is fine"
            mbps >= 4.5 -> "Fine for SD; HD will buffer"
            else -> "Too slow for smooth TV"
        }
    }

    fun pingVerdict(ms: Long): String = when {
        ms <= 30 -> "excellent"
        ms <= 60 -> "good"
        ms <= 120 -> "fine"
        else -> "slow – channels may take longer to start"
    }
}
