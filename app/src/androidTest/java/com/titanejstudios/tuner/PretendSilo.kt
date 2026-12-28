package com.titanejstudios.tuner

import android.os.SystemClock
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A pretend Silo (and IPTV provider) that the stress tests can break on purpose. Its films are 90
 * minutes of silence, made up as they're asked for, sent a little faster than they play.
 */
class PretendSilo {
    private val socket = ServerSocket(0, 200)
    val url = "http://127.0.0.1:${socket.localPort}"

    /** Nothing gets through: connections are cut and new ones dropped (the Wi-Fi's gone). */
    @Volatile var down = false
        set(value) { field = value; if (value) cut() }
    /** Starting a film is refused (the server's still getting going). */
    @Volatile var notReady = false
    /** Every answer takes this long. */
    @Volatile var slowMs = 0L
    /** Films stop arriving, without the connection closing. */
    @Volatile var stalled = false
    /** Sessions it hears nothing from for this long are closed. */
    @Volatile var forgetAfterMs = Long.MAX_VALUE
    /** Films in the kids' library (7), and in the grown-ups' (1). */
    @Volatile var kidsFilms = 2
    @Volatile var otherFilms = 1

    /** Session → when it was last heard from. */
    val open = ConcurrentHashMap<String, Long>()
    val starts = AtomicInteger()
    val ended = AtomicInteger()
    val asked = CopyOnWriteArrayList<String>()
    private val streams = ConcurrentHashMap.newKeySet<Socket>()
    val streaming: Int get() = streams.size

    fun closeSessions() { open.clear(); cut() }
    private fun cut() { streams.toList().forEach { runCatching { it.close() } } }
    fun stop() { runCatching { socket.close() }; cut() }

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
            }
        }
    }

    private fun film(library: String, i: Int): String = when {
        library == "7" && i == 0 -> """{"content_id":"kid","type":"movie","title":"Aardvark Adventures","year":2012,"content_rating":"U"}"""
        library == "7" && i == 1 -> """{"content_id":"teen","type":"movie","title":"Big Scary Film","year":2013,"content_rating":"15"}"""
        library == "7" && i == kidsFilms - 1 -> """{"content_id":"last","type":"movie","title":"Zog and the Zebra","year":2018,"content_rating":"U"}"""
        library == "1" && i == 0 -> """{"content_id":"adult","type":"movie","title":"Heat","year":1995,"content_rating":"18"}"""
        else -> """{"content_id":"f$library-$i","type":"movie","title":"${NAMES[i % NAMES.size]} ${i / NAMES.size}","year":${1960 + i % 60},"content_rating":"U","genres":["Family","Comedy"],"poster_url":"/art/$i.jpg","overview":"A film about something or other, number $i, told at about the length these usually are."}"""
    }

    private fun page(path: String, library: String, total: Int): String {
        val from = Regex("cursor=(\\d+)").find(path)?.groupValues?.get(1)?.toInt() ?: 0
        val to = minOf(total, from + 200)
        return """{"items":[${(from until to).joinToString(",") { film(library, it) }}],"page":{"has_more":${to < total},"next_cursor":"$to"}}"""
    }

    private fun answer(method: String, path: String, body: String): Pair<Int, String> = when {
        path == "/api/v2/user/libraries" -> 200 to """{"items":[{"id":"1","name":"Films","type":"movies"},{"id":"7","name":"Kids Films","type":"movies"}]}"""
        path.startsWith("/api/v2/catalog?library_id=7") -> 200 to page(path, "7", kidsFilms)
        path.startsWith("/api/v2/catalog?library_id=1") -> 200 to page(path, "1", otherFilms)
        path.startsWith("/api/v2/catalog?type=movie") -> 200 to page(path, "1", otherFilms)
        path.startsWith("/api/v2/catalog?") -> 200 to """{"items":[${film("1", 0)}],"page":{"has_more":false}}"""
        path == "/api/v2/playback/capabilities" -> 200 to """{"installation_id":"inst"}"""
        path.endsWith("/versions") -> 200 to """{"items":[{"file_id":"f"}]}"""
        path == "/api/v2/playback/start" -> if (notReady) 503 to """{"detail":"starting up"}""" else {
            val id = "s" + starts.incrementAndGet()
            open[id] = SystemClock.elapsedRealtime()
            val at = Regex("\"start_position\":([0-9.]+)").find(body)?.groupValues?.get(1) ?: "0"
            200 to """{"outcome":"playable","session_id":"$id","playback_plan":{"delivery":"original_http","stream":{"url":"/stream/$id"},"timeline":{"timeline_offset_seconds":0,"player_start_seconds":$at}}}"""
        }
        path.startsWith("/api/v2/playback/") -> {
            val id = path.removePrefix("/api/v2/playback/").substringBefore('/')
            if (method == "DELETE") { if (open.remove(id) != null) ended.incrementAndGet(); 200 to "{}" }
            else if (open.computeIfPresent(id) { _, _ -> SystemClock.elapsedRealtime() } != null) 200 to "{}" else 404 to "{}"
        }
        path == "/list.m3u" -> 200 to ("#EXTM3U\n" + (1..200).joinToString("") { "#EXTINF:-1 group-title=\"${if (it <= 100) "Kids TV" else "Grown ups"}\",Channel $it\n$url/live/$it.ts\n" })
        else -> 404 to "{}"
    }

    private fun alive(session: String): Boolean {
        val heard = open[session] ?: return false
        if (SystemClock.elapsedRealtime() - heard < forgetAfterMs) return true
        open.remove(session)
        return false
    }

    private fun serve(s: Socket) {
        val r = s.getInputStream().bufferedReader()
        val (method, path) = (r.readLine() ?: return).split(' ')
        var length = 0
        var from = 0L
        while (true) {
            val h = r.readLine() ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt()
            if (h.startsWith("Range:", true)) from = h.substringAfter("bytes=").substringBefore('-').trim().toLongOrNull() ?: 0L
        }
        val body = String(CharArray(length) { r.read().toChar() })
        if (down) return
        if (slowMs > 0) Thread.sleep(slowMs)
        val out = s.getOutputStream()
        val session = path.removePrefix("/stream/")
        if (session != path || path.startsWith("/live/")) {
            if (session != path && !alive(session)) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            streams += s
            try {
                val status = if (from > 0) "206 Partial Content\r\nContent-Range: bytes $from-${SIZE - 1}/$SIZE" else "200 OK"
                out.write("HTTP/1.1 $status\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: ${SIZE - from}\r\nConnection: close\r\n\r\n".toByteArray())
                var at = from
                if (at < HEADER.size) { out.write(HEADER, at.toInt(), HEADER.size - at.toInt()); at = HEADER.size.toLong() }
                // Three seconds at once, then half as fast again as it plays.
                val piece = ByteArray(RATE / 10)
                var sent = 0L
                val began = SystemClock.elapsedRealtime()
                while (at < SIZE) {
                    if (stalled) { Thread.sleep(100); continue }
                    if (session != path && !alive(session)) return
                    val n = minOf(piece.size.toLong(), SIZE - at).toInt()
                    out.write(piece, 0, n)
                    at += n
                    sent += n
                    val due = (sent - 3L * RATE) * 1000 / (RATE * 3 / 2) - (SystemClock.elapsedRealtime() - began)
                    if (due > 0) Thread.sleep(minOf(due, 500))
                }
                out.flush()
            } finally {
                streams -= s
            }
            return
        }
        asked += "$method $path"
        val (code, text) = answer(method, path, body)
        val bytes = text.toByteArray()
        out.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private companion object {
        /** Bytes a second: 48 kHz, two channels, 16 bits. */
        const val RATE = 192_000
        const val DATA = 90L * 60 * RATE
        const val SIZE = DATA + 44
        val HEADER: ByteArray = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((DATA + 36).toInt()); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(2); putInt(48_000); putInt(RATE); putShort(4); putShort(16); put("data".toByteArray()); putInt(DATA.toInt())
        }.array()
        val NAMES = listOf("Tiny Trains", "The Paper Boat", "Moon Rabbit", "Captain Custard", "Snowy Owls", "The Lost Kite", "Pirate Gran", "Dinosaur Bus", "Hedgehog Hotel", "The Upside Down House")
    }
}
