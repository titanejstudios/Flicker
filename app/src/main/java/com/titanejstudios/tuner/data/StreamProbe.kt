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

    /** Opens [url], reads up to ~8 s / 6 MB, and works the picture size out. Null if it couldn't. Blocking. */
    fun probe(url: String, userAgent: String, seconds: Int = 8): Result? {
        val c = open(url, userAgent)
        try {
            val type = c.contentType.orEmpty().lowercase()
            if (type.contains("mpegurl") || url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                return probeHls(url, text, userAgent)
            }
            return readTs(c, seconds)
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String, userAgent: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
        }

    /** Reads the stream for [seconds]: the data rate is measured after the first second (servers send a burst first). */
    private fun readTs(c: HttpURLConnection, seconds: Int): Result? {
        val buf = java.io.ByteArrayOutputStream(1 shl 20)
        val chunk = ByteArray(64 * 1024)
        val start = System.nanoTime()
        val deadline = start + seconds * 1_000_000_000L
        var rateFromNs = 0L
        var rateFromBytes = 0L
        var size: Pair<Int, Int>? = null
        c.inputStream.use { input ->
            while (System.nanoTime() < deadline && buf.size() < 6 * 1024 * 1024) {
                val n = input.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
                val now = System.nanoTime()
                if (rateFromNs == 0L && now - start > 1_000_000_000L) {
                    rateFromNs = now
                    rateFromBytes = buf.size().toLong()
                }
                // Found the size and have a few seconds of rate: enough.
                if (size == null && buf.size() > 512 * 1024) size = tsPictureSize(buf.toByteArray())
                if (size != null && rateFromNs > 0 && now - rateFromNs > 4_000_000_000L) break
            }
        }
        val end = System.nanoTime()
        val s = size ?: tsPictureSize(buf.toByteArray()) ?: return null
        val mbps = if (rateFromNs > 0 && end - rateFromNs > 1_500_000_000L) (buf.size() - rateFromBytes) * 8.0 / ((end - rateFromNs) / 1e9) / 1e6 else 0.0
        return Result(s.first, s.second, mbps)
    }

    /** An HLS playlist: the biggest variant's size and bandwidth if it says, else the first segment read as TS. */
    private fun probeHls(url: String, text: String, userAgent: String): Result? {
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
        val target = bestUri?.let { resolve(url, it) } ?: url
        val media = if (bestUri != null) open(target, userAgent).let { c ->
            try { c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } } finally { c.disconnect() }
        } else text
        val mLines = media.lines().map { it.trim() }
        val idx = mLines.indexOfFirst { it.startsWith("#EXTINF:") }
        if (idx < 0) return null
        val dur = mLines[idx].substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
        val seg = mLines.drop(idx + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        val c = open(resolve(target, seg), userAgent)
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        val s = tsPictureSize(bytes) ?: return null
        return Result(s.first, s.second, if (dur > 0) bytes.size * 8.0 / dur / 1e6 else 0.0)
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

    /** The picture size in some MPEG-TS: the video stream (from the PAT/PMT), then its sequence header. */
    fun tsPictureSize(data: ByteArray): Pair<Int, Int>? {
        var start = 0
        while (start < 188 && start < data.size) {
            if (data[start] == 0x47.toByte() && (start + 188 >= data.size || data[start + 188] == 0x47.toByte())) break
            start++
        }
        if (start >= 188) return null
        var pmtPid = -1
        var videoPid = -1
        var videoType = 0
        val es = java.io.ByteArrayOutputStream()
        var p = start
        while (p + 188 <= data.size) {
            if (data[p] != 0x47.toByte()) { p++; continue }
            val pusi = (data[p + 1].toInt() and 0x40) != 0
            val pid = ((data[p + 1].toInt() and 0x1F) shl 8) or (data[p + 2].toInt() and 0xFF)
            val afc = (data[p + 3].toInt() shr 4) and 3
            var off = p + 4
            if (afc == 2 || afc == 0) { p += 188; continue }
            if (afc == 3) off += 1 + (data[off].toInt() and 0xFF)
            if (off >= p + 188) { p += 188; continue }
            when {
                pid == 0 && pusi && pmtPid < 0 -> pmtPid = patPmtPid(data, off, p + 188)
                pid == pmtPid && pusi && videoPid < 0 -> pmtVideo(data, off, p + 188)?.let { (vp, vt) -> videoPid = vp; videoType = vt }
                pid == videoPid -> {
                    es.write(data, off, p + 188 - off)
                    if (es.size() > 64 * 1024) {
                        videoSize(es.toByteArray(), videoType)?.let { return it }
                        if (es.size() > 3 * 1024 * 1024) return null
                    }
                }
            }
            p += 188
        }
        return if (videoPid >= 0) videoSize(es.toByteArray(), videoType) else null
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

    /** From the video's own bytes (PES headers included – start codes are searched for). */
    fun videoSize(es: ByteArray, streamType: Int): Pair<Int, Int>? {
        var i = 0
        while (i + 4 < es.size) {
            if (es[i] == 0.toByte() && es[i + 1] == 0.toByte() && es[i + 2] == 1.toByte()) {
                val b = es[i + 3].toInt() and 0xFF
                when (streamType) {
                    0x1B -> if ((b and 0x1F) == 7) return h264Sps(nal(es, i + 3))
                    0x24 -> if (((b shr 1) and 0x3F) == 33) return hevcSps(nal(es, i + 3))
                    else -> if (b == 0xB3 && i + 7 < es.size) {
                        val w = ((es[i + 4].toInt() and 0xFF) shl 4) or ((es[i + 5].toInt() and 0xF0) shr 4)
                        val h = ((es[i + 5].toInt() and 0x0F) shl 8) or (es[i + 6].toInt() and 0xFF)
                        if (w > 0 && h > 0) return w to h
                    }
                }
                i += 3
            } else i++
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
