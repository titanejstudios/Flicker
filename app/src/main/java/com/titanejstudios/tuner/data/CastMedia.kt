package com.titanejstudios.tuner.data

/**
 * What a Chromecast can be sent. Google's standard player on the TV plays HLS (.m3u8), DASH, MP4
 * and WebM; not plain MPEG-TS streams (so a live channel goes as its .m3u8 version where the
 * provider has one), and MKV only on some newer TVs. Nothing on the phone itself can be sent.
 */
object CastMedia {
    /** What to send: the link, its type, whether it's live, and a word of warning if it may not play. */
    class Ready(val url: String, val contentType: String, val live: Boolean, val warning: String? = null)

    /** Why it can't be cast at all, or what to send. */
    sealed class Plan {
        class Send(val ready: Ready) : Plan()
        class No(val why: String) : Plan()
    }

    private fun ext(url: String): String = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun plan(url: String?, live: Boolean): Plan {
        if (url.isNullOrBlank()) return Plan.No("Nothing's playing to cast")
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return Plan.No("This one's on the phone itself, so the TV can't reach it")
        val host = lower.substringAfter("://").substringBefore('/').substringBefore(':')
        if (host == "localhost" || host == "127.0.0.1") return Plan.No("This one's coming through the phone itself, so the TV can't reach it")
        // A live channel as a plain .ts stream: its .m3u8 version (Xtream providers have both).
        val url2 = if (ext(url) == "ts") StreamAlternates.otherFormat(url) ?: url else url
        return when (ext(url2)) {
            "m3u8", "m3u" -> Plan.Send(Ready(url2, "application/x-mpegURL", live))
            "mpd" -> Plan.Send(Ready(url2, "application/dash+xml", live))
            "mp4", "m4v", "mov" -> Plan.Send(Ready(url2, "video/mp4", live))
            "webm" -> Plan.Send(Ready(url2, "video/webm", live))
            "mp3" -> Plan.Send(Ready(url2, "audio/mpeg", live))
            "mkv" -> Plan.Send(Ready(url2, "video/x-matroska", live, "It's an MKV file – some TVs can't play those. If nothing happens, watch it on the phone instead."))
            "ts" -> Plan.Send(Ready(url2, "video/mp2t", live, "The TV may not play this channel's stream – if nothing happens, watch it on the phone instead."))
            "avi", "wmv", "flv" -> Plan.Send(Ready(url2, "video/mp4", live, "Chromecast can't usually play this kind of file."))
            // Live links without an ending are usually HLS; films without one, MP4.
            else -> Plan.Send(Ready(url2, if (live) "application/x-mpegURL" else "video/mp4", live))
        }
    }
}
