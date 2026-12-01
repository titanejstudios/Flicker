package com.titanejstudios.tuner.data

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

object Http {
    const val USER_AGENT = "Tuner/1.0 (Linux; Android TV)"

    /** Bytes received by every download so far (the app shows "12 MB so far" while updating). */
    val received = java.util.concurrent.atomic.AtomicLong(0)

    /** Downloads in progress and what they're for, so a stuck one can be stopped ([abort]). */
    private val active = java.util.concurrent.ConcurrentHashMap<HttpURLConnection, String>()

    /** What downloads started on this thread are for ("channels", "guide"…). */
    private val purpose = ThreadLocal<String?>()

    /** Runs [block] with its downloads labelled [what], so [abort] can stop just those. */
    fun <T> labelled(what: String, block: () -> T): T {
        val old = purpose.get()
        purpose.set(what)
        try {
            return block()
        } finally {
            purpose.set(old)
        }
    }

    /** Stops the downloads labelled [what] (they fail with an error; whoever started them carries on). */
    fun abort(what: String) {
        active.entries.filter { it.value == what }.forEach { runCatching { it.key.disconnect() } }
    }

    /**
     * Counts what's read, so a long download can show it's still moving; and stops one that's
     * barely moving. A server that stops answering is caught by the 60-second read limit, but one
     * that keeps sending a few bytes now and then would otherwise hold things up for ever.
     */
    private class Counting(input: InputStream, private val conn: HttpURLConnection, private val host: String) : java.io.FilterInputStream(input) {
        private var windowStart = System.currentTimeMillis()
        private var windowBytes = 0L

        private fun progress(n: Int) {
            if (n <= 0) return
            received.addAndGet(n.toLong())
            windowBytes += n
            val now = System.currentTimeMillis()
            if (now - windowStart >= TRICKLE_WINDOW_MS) {
                if (tooSlow(windowBytes, now - windowStart)) {
                    throw IOException("$host is barely sending anything (${windowBytes / 1024} KB in ${(now - windowStart) / 1000} s)")
                }
                windowStart = now
                windowBytes = 0
            }
        }

        override fun read(): Int = super.read().also { if (it >= 0) progress(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { progress(it) }
        override fun close() {
            active.remove(conn)
            super.close()
        }
    }

    private const val TRICKLE_WINDOW_MS = 60_000L

    /** Under 20 KB in a whole minute: the server's stuck, not just slow. */
    fun tooSlow(bytes: Long, ms: Long): Boolean = ms >= TRICKLE_WINDOW_MS && bytes < 20 * 1024

    /** The internet wasn't there (the box just woke, Wi-Fi dropped) – worth trying again soon. */
    fun isOffline(t: Throwable?): Boolean {
        var e = t
        while (e != null) {
            if (e is java.net.UnknownHostException || e is java.net.NoRouteToHostException) return true
            val m = e.message.orEmpty()
            if ("Unable to resolve host" in m || "Network is unreachable" in m || "ENETUNREACH" in m) return true
            e = e.cause
        }
        return false
    }

    fun isOffline(message: String?): Boolean =
        message != null && ("Unable to resolve host" in message || "Network is unreachable" in message || "ENETUNREACH" in message)

    /** Opens a URL, following redirects (including http <-> https) and un-gzipping .gz files. */
    fun open(url: String): InputStream = openFinal(url).first

    /** Like [open], but also returns the URL after redirects (needed to resolve relative HLS links). */
    fun openFinal(url: String, connectTimeoutMs: Int = 20_000, readTimeoutMs: Int = 60_000, gunzip: Boolean = true): Pair<InputStream, String> {
        var current = url
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect without a location")
                current = URL(URL(current), location).toString()
                return@repeat
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IOException("HTTP $code from ${URL(current).host}")
            }
            active[conn] = purpose.get() ?: ""
            val raw = BufferedInputStream(Counting(conn.inputStream, conn, URL(current).host), 64 * 1024)
            return (if (gunzip) maybeGunzip(raw) else raw) to current
        }
        throw IOException("Too many redirects")
    }

    fun readText(url: String): String = open(url).bufferedReader().use { it.readText() }

    /** A downloaded file (gzipped or not), ready to read. */
    fun openFile(file: java.io.File): InputStream = maybeGunzip(BufferedInputStream(java.io.FileInputStream(file), 64 * 1024))

    private fun maybeGunzip(input: BufferedInputStream): InputStream {
        input.mark(4)
        val b1 = input.read()
        val b2 = input.read()
        input.reset()
        return if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(input, 64 * 1024) else input
    }
}
