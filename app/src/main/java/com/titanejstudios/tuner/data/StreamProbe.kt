package com.titanejstudios.tuner.data

import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads a few seconds of a live channel – without playing it – to find the real picture size
 * and data rate, for "Check all 4K channels". Understands MPEG-TS (what IPTV channels mostly
 * send: H.264, HEVC or MPEG-2 inside) and HLS playlists. No regex anywhere (it runs per channel).
 */
object StreamProbe {
    class Result(val w: Int, val h: Int, val mbps: Double)

    /** Why a channel couldn't be checked: [offAir] = nothing was being sent (events-only channels, mostly). */
    class Failed(val offAir: Boolean, why: String) : java.io.IOException(why)

    /**
     * Opens [url], reads until the picture size turns up (big 4K streams can take a few seconds to
     * send it) and a few seconds of data rate, and gives both. Throws [Failed] if it couldn't. Blocking.
     */
    fun probe(url: String, userAgent: String): Result {
        val c = open(url, userAgent)
        try {
            val type = c.contentType.orEmpty().lowercase()
            if (type.contains("mpegurl") || url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                return probeHls(c.url.toString(), text, userAgent)
            }
            return c.inputStream.use { readTs(it) }
        } catch (e: java.net.SocketTimeoutException) {
            throw Failed(true, "nothing was sent")
        } finally {
            c.disconnect()
        }
    }

    /** Connects, following moves between http and https too (Java's own stops at those), and checks the answer. */
    private fun open(url: String, userAgent: String): HttpURLConnection {
        var at = url
        repeat(6) {
            val c = (URL(at).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent)
            }
            try {
                c.connect()
            } catch (e: java.io.IOException) {
                c.disconnect()
                throw Failed(false, "couldn't connect")
            }
            val code = try {
                c.responseCode
            } catch (e: java.io.IOException) {
                c.disconnect()
                throw Failed(e is java.net.SocketTimeoutException, "no answer")
            }
            if (code in 200..299) return c
            val next = if (code in 300..399) c.getHeaderField("Location") else null
            c.disconnect()
            if (next == null) throw refused(code)
            at = resolve(at, next)
        }
        throw Failed(false, "moved too many times")
    }

    /** "Not found" is how providers answer for a channel that's off; anything else is them saying no. */
    fun refused(code: Int): Failed = Failed(code == 404 || code == 410, "HTTP $code")

    /**
     * Reads the stream, looking for the picture size for up to [seconds]; the data rate is measured
     * after the first second (servers send a burst first). Nothing is kept, however much is sent.
     */
    fun readTs(input: java.io.InputStream, seconds: Int = 15, rateSeconds: Int = 4): Result {
        val finder = SizeFinder()
        val chunk = ByteArray(64 * 1024)
        val start = System.nanoTime()
        val deadline = start + seconds * 1_000_000_000L
        var total = 0L
        var rateFromNs = 0L
        var rateFromBytes = 0L
        try {
            while (System.nanoTime() < deadline && total < MAX_BYTES) {
                val n = input.read(chunk)
                if (n < 0) break
                total += n
                val now = System.nanoTime()
                if (rateFromNs == 0L && now - start > 1_000_000_000L) {
                    rateFromNs = now
                    rateFromBytes = total
                }
                if (finder.size == null) finder.feed(chunk, n)
                // Found the size and have a few seconds of rate: enough.
                if (finder.size != null && rateFromNs > 0 && now - rateFromNs > rateSeconds * 1_000_000_000L) break
            }
        } catch (e: java.io.IOException) {
            // Cut off part-way: what was read may still be enough.
            if (finder.finish() == null) throw Failed(total < LITTLE, "stopped sending")
        }
        val end = System.nanoTime()
        val s = finder.finish() ?: throw Failed(total < LITTLE, if (total < LITTLE) "nothing was sent" else "no picture size found")
        val mbps = if (rateFromNs > 0 && end - rateFromNs > 1_500_000_000L) (total - rateFromBytes) * 8.0 / ((end - rateFromNs) / 1e9) / 1e6 else 0.0
        return Result(s.first, s.second, mbps)
    }

    private const val MAX_BYTES = 64L * 1024 * 1024
    /** Less than this and the channel wasn't really sending anything. */
    private const val LITTLE = 100L * 1024

    /** An HLS playlist: the biggest variant's size and bandwidth if it says, else the first segment read as TS. */
    private fun probeHls(url: String, text: String, userAgent: String): Result {
        val lines = text.lines().map { it.trim() }
        var best: Triple<Int, Int, Long>? = null
        var bestUri: String? = null
        for ((i, line) in lines.withIndex()) {
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
            val attrs = line.substringAfter(':')
            val res = attr(attrs, "RESOLUTION")
            val bw = attr(attrs, "BANDWIDTH")?.toLongOrNull() ?: 0L
            val w = res?.substringBefore('x')?.toIntOrNull() ?: 0
            val h = res?.substringAfter('x', "")?.toIntOrNull() ?: 0
            if (best == null || h > best.second || (h == best.second && bw > best.third)) {
                best = Triple(w, h, bw)
                bestUri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            }
        }
        best?.let { (w, h, bw) -> if (h > 0) return Result(w, h, bw / 1e6) }
        // A media playlist (or a master without sizes): read a segment.
        var target = url
        val media = bestUri?.let { uri ->
            val c = open(resolve(url, uri), userAgent)
            target = c.url.toString()
            try { c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } } finally { c.disconnect() }
        } ?: text
        val mLines = media.lines().map { it.trim() }
        val idx = mLines.indexOfFirst { it.startsWith("#EXTINF:") }
        if (idx < 0) throw Failed(true, "empty playlist")
        val dur = mLines[idx].substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
        val seg = mLines.drop(idx + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: throw Failed(true, "empty playlist")
        val c = open(resolve(target, seg), userAgent)
        try {
            // The whole piece's size comes from the server if it says, so it needn't all be read (or kept).
            val declared = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val finder = SizeFinder()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            c.inputStream.use { input ->
                while (total < MAX_BYTES && (finder.size == null || declared <= 0)) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    total += n
                    if (finder.size == null) finder.feed(chunk, n)
                }
            }
            val s = finder.finish() ?: throw Failed(total < LITTLE, "no picture size found")
            val bytes = if (declared > 0) declared else total
            return Result(s.first, s.second, if (dur > 0) bytes * 8.0 / dur / 1e6 else 0.0)
        } finally {
            c.disconnect()
        }
    }

    private fun attr(attrs: String, name: String): String? {
        var i = 0
        while (i < attrs.length) {
            val eq = attrs.indexOf('=', i)
            if (eq < 0) return null
            val key = attrs.substring(i, eq).trim()
            var j = eq + 1
            val value: String
            if (j < attrs.length && attrs[j] == '"') {
                val close = attrs.indexOf('"', j + 1).let { if (it < 0) attrs.length else it }
                value = attrs.substring(j + 1, close)
                j = close + 1
            } else {
                val comma = attrs.indexOf(',', j).let { if (it < 0) attrs.length else it }
                value = attrs.substring(j, comma)
                j = comma
            }
            if (key.equals(name, ignoreCase = true)) return value
            i = attrs.indexOf(',', j).let { if (it < 0) attrs.length else it + 1 }
        }
        return null
    }

    private fun resolve(base: String, ref: String): String = runCatching { URL(URL(base), ref).toString() }.getOrDefault(ref)

    // ---------------- MPEG-TS ----------------

    /** The picture size in some MPEG-TS that's all here already. */
    fun tsPictureSize(data: ByteArray): Pair<Int, Int>? = SizeFinder().run { feed(data, data.size); finish() }

    /**
     * Finds the picture size in MPEG-TS as it arrives: the video stream (from the PAT/PMT), then its
     * sequence header. Each byte is looked at once and then let go, so a long wait for the header (a
     * second or two of 4K is several MB) costs neither time nor memory.
     */
    class SizeFinder {
        var size: Pair<Int, Int>? = null
            private set
        private var ts = ByteArray(0) // the end of the last piece: less than a packet or two
        private var synced = false
        private var pmtPid = -1
        private var videoPid = -1
        private var videoType = 0
        private var es = ByteArray(8 * 1024) // the video's own bytes not looked at yet
        private var esLen = 0

        fun feed(bytes: ByteArray, n: Int) {
            if (size != null) return
            val d = ts + bytes.copyOf(n)
            var p = 0
            while (size == null) {
                if (!synced) {
                    // Two packet starts, 188 bytes apart.
                    while (p + 188 < d.size && !(d[p] == SYNC && d[p + 188] == SYNC)) p++
                    if (p + 188 >= d.size) break
                    synced = true
                }
                if (p + 188 > d.size) break
                if (d[p] != SYNC) { synced = false; continue }
                packet(d, p)
                p += 188
            }
            ts = d.copyOfRange(p, d.size)
        }

        /** Nothing more is coming: the size, from whatever there is. */
        fun finish(): Pair<Int, Int>? {
            if (size != null) return size
            if (ts.size == 188 && ts[0] == SYNC) packet(ts, 0)
            if (size == null) scan(last = true)
            return size
        }

        private fun packet(d: ByteArray, p: Int) {
            val end = p + 188
            val pusi = (d[p + 1].toInt() and 0x40) != 0
            val pid = ((d[p + 1].toInt() and 0x1F) shl 8) or (d[p + 2].toInt() and 0xFF)
            val afc = (d[p + 3].toInt() shr 4) and 3
            if (afc == 2 || afc == 0) return
            var off = p + 4
            if (afc == 3) off += 1 + (d[off].toInt() and 0xFF)
            if (off >= end) return
            when {
                pid == 0 && pusi && pmtPid < 0 -> pmtPid = patPmtPid(d, off, end)
                pid == pmtPid && pusi && videoPid < 0 -> pmtVideo(d, off, end)?.let { (vp, vt) -> videoPid = vp; videoType = vt }
                pid == videoPid -> {
                    val n = end - off
                    if (esLen + n > es.size) es = es.copyOf(maxOf(es.size * 2, esLen + n))
                    System.arraycopy(d, off, es, esLen, n)
                    esLen += n
                    scan(last = false)
                }
            }
        }

        /** Looks through the new bytes for the sequence header (PES headers included – start codes are searched for). */
        private fun scan(last: Boolean) {
            var i = 0
            while (i + 4 <= esLen) {
                if (es[i] != ZERO || es[i + 1] != ZERO || es[i + 2] != ONE) { i++; continue }
                val b = es[i + 3].toInt() and 0xFF
                val header = when (videoType) {
                    0x1B -> (b and 0x1F) == 7
                    0x24 -> ((b shr 1) and 0x3F) == 33
                    else -> b == 0xB3
                }
                if (header) {
                    // Wait until the whole header is here.
                    if (!last && esLen - i < HEADER_ROOM) break
                    val part = es.copyOfRange(i + 3, minOf(esLen, i + HEADER_ROOM))
                    size = when (videoType) {
                        0x1B -> h264Sps(nal(part, 0))
                        0x24 -> hevcSps(nal(part, 0))
                        else -> mpeg2Size(part)
                    }
                    if (size != null) return
                }
                i += 3
            }
            // Keep only what hasn't been looked at (a start code can be split between packets).
            if (i > 0) {
                System.arraycopy(es, i, es, 0, esLen - i)
                esLen -= i
            }
        }

        private companion object {
            const val SYNC: Byte = 0x47
            const val ZERO: Byte = 0
            const val ONE: Byte = 1
            const val HEADER_ROOM = 1_100
        }
    }

    /** MPEG-2 sequence header, from its 0xB3. */
    private fun mpeg2Size(d: ByteArray): Pair<Int, Int>? {
        if (d.size < 4) return null
        val w = ((d[1].toInt() and 0xFF) shl 4) or ((d[2].toInt() and 0xF0) shr 4)
        val h = ((d[2].toInt() and 0x0F) shl 8) or (d[3].toInt() and 0xFF)
        return if (w > 0 && h > 0) w to h else null
    }

    private fun patPmtPid(d: ByteArray, from: Int, end: Int): Int {
        val o = from + 1 + (d[from].toInt() and 0xFF) // pointer field
        if (o + 8 >= end) return -1
        val len = ((d[o + 1].toInt() and 0x0F) shl 8) or (d[o + 2].toInt() and 0xFF)
        var i = o + 8
        val stop = minOf(end, o + 3 + len - 4)
        while (i + 4 <= stop) {
            val prog = ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
            val pid = ((d[i + 2].toInt() and 0x1F) shl 8) or (d[i + 3].toInt() and 0xFF)
            if (prog != 0) return pid
            i += 4
        }
        return -1
    }

    private fun pmtVideo(d: ByteArray, from: Int, end: Int): Pair<Int, Int>? {
        val o = from + 1 + (d[from].toInt() and 0xFF)
        if (o + 12 >= end) return null
        val len = ((d[o + 1].toInt() and 0x0F) shl 8) or (d[o + 2].toInt() and 0xFF)
        val infoLen = ((d[o + 10].toInt() and 0x0F) shl 8) or (d[o + 11].toInt() and 0xFF)
        var i = o + 12 + infoLen
        val stop = minOf(end, o + 3 + len - 4)
        while (i + 5 <= stop) {
            val type = d[i].toInt() and 0xFF
            val pid = ((d[i + 1].toInt() and 0x1F) shl 8) or (d[i + 2].toInt() and 0xFF)
            val esLen = ((d[i + 3].toInt() and 0x0F) shl 8) or (d[i + 4].toInt() and 0xFF)
            if (type == 0x1B || type == 0x24 || type == 0x02 || type == 0x01) return pid to type
            i += 5 + esLen
        }
        return null
    }

    /** A NAL unit from [from] to the next start code, without the emulation-prevention bytes. */
    private fun nal(d: ByteArray, from: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(256)
        var zeros = 0
        var i = from
        while (i < d.size && out.size() < 1024) {
            val b = d[i].toInt() and 0xFF
            if (zeros >= 2 && b == 1) break
            if (zeros >= 2 && b == 3) { zeros = 0; i++; continue }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
            i++
        }
        return out.toByteArray()
    }

    private class Bits(val d: ByteArray, var pos: Int = 0) {
        fun u(n: Int): Int {
            var v = 0
            repeat(n) {
                val byte = pos shr 3
                val bit = if (byte < d.size) (d[byte].toInt() shr (7 - (pos and 7))) and 1 else 0
                v = (v shl 1) or bit
                pos++
            }
            return v
        }
        fun skip(n: Int) { pos += n }
        fun ue(): Int {
            var zeros = 0
            while (u(1) == 0 && zeros < 31) zeros++
            return (1 shl zeros) - 1 + if (zeros > 0) u(zeros) else 0
        }
        fun se(): Int { val k = ue(); return if (k % 2 == 1) (k + 1) / 2 else -(k / 2) }
    }

    /** H.264 sequence parameter set → width × height (cropping applied). */
    fun h264Sps(n: ByteArray): Pair<Int, Int>? = runCatching {
        val b = Bits(n, 8) // past the NAL header
        val profile = b.u(8)
        b.skip(16) // constraint flags, level
        b.ue()
        var chroma = 1
        if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
            chroma = b.ue()
            if (chroma == 3) b.skip(1)
            b.ue(); b.ue(); b.skip(1)
            if (b.u(1) == 1) {
                for (k in 0 until if (chroma != 3) 8 else 12) {
                    if (b.u(1) == 1) {
                        val size = if (k < 6) 16 else 64
                        var last = 8
                        var next = 8
                        for (j in 0 until size) {
                            if (next != 0) next = (last + b.se() + 256) % 256
                            last = if (next == 0) last else next
                        }
                    }
                }
            }
        }
        b.ue()
        when (b.ue()) {
            0 -> b.ue()
            1 -> { b.skip(1); b.se(); b.se(); repeat(b.ue()) { b.se() } }
        }
        b.ue(); b.skip(1)
        val wMbs = b.ue() + 1
        val hMaps = b.ue() + 1
        val frameMbsOnly = b.u(1)
        if (frameMbsOnly == 0) b.skip(1)
        b.skip(1)
        var w = wMbs * 16
        var h = (2 - frameMbsOnly) * hMaps * 16
        if (b.u(1) == 1) {
            val l = b.ue(); val r = b.ue(); val t = b.ue(); val bo = b.ue()
            val cx = if (chroma == 0) 1 else 2
            val cy = (if (chroma == 1) 2 else 1) * (2 - frameMbsOnly)
            w -= (l + r) * cx
            h -= (t + bo) * cy
        }
        (w to h).takeIf { it.first in 16..8192 && it.second in 16..8192 }
    }.getOrNull()

    /** HEVC sequence parameter set → width × height (before any cropping – close enough to tell 4K). */
    fun hevcSps(n: ByteArray): Pair<Int, Int>? = runCatching {
        val b = Bits(n, 16) // past the 2-byte NAL header
        b.skip(4)
        val maxSub = b.u(3)
        b.skip(1)
        b.skip(96) // general profile, tier, level
        val subProfile = BooleanArray(maxSub)
        val subLevel = BooleanArray(maxSub)
        for (k in 0 until maxSub) { subProfile[k] = b.u(1) == 1; subLevel[k] = b.u(1) == 1 }
        if (maxSub > 0) for (k in maxSub until 8) b.skip(2)
        for (k in 0 until maxSub) {
            if (subProfile[k]) b.skip(88)
            if (subLevel[k]) b.skip(8)
        }
        b.ue()
        if (b.ue() == 3) b.skip(1)
        val w = b.ue()
        val h = b.ue()
        (w to h).takeIf { it.first in 16..8192 && it.second in 16..8192 }
    }.getOrNull()
}
