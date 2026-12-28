package com.titanejstudios.tuner.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.util.Locale

/**
 * Streaming XMLTV parser. Guide files can be hundreds of MB, so nothing is held in memory:
 * each matching programme is handed to [onProgramme] as soon as it's read.
 */
object XmltvParser {

    private val countryPrefix = Regex("^[a-z]{2,3}\\s*[:|-]\\s*") // "UK: ", "US | "
    private val nonAlnum = Regex("[^a-z0-9]")

    /** Loose name key: "BBC One HD" and "bbc one" both become "bbcone". */
    fun normalise(name: String): String {
        var n = name.lowercase(Locale.ROOT)
            .replace(countryPrefix, "")
            .replace(nonAlnum, "")
        for (suffix in listOf("uhd", "fhd", "hd", "sd", "4k")) {
            if (n.length > suffix.length + 2 && n.endsWith(suffix)) {
                n = n.dropLast(suffix.length)
                break
            }
        }
        return n
    }

    /**
     * @param byEpgId     lowercase tvg-id -> playlist channel ids
     * @param byName      normalised channel name -> playlist channel ids
     * @param catchupFrom per-channel earlier start for channels with catch-up
     * @param onChannel   every <channel> in the file (id, first display name)
     * @param onProgramme each kept programme with the playlist channel id it belongs to
     */
    fun parse(
        input: InputStream,
        byEpgId: Map<String, List<String>>,
        byName: Map<String, List<String>>,
        from: Long,
        to: Long,
        catchupFrom: Map<String, Long> = emptyMap(),
        onChannel: (String, String) -> Unit = { _, _ -> },
        /** The guide's logo for a channel (called with the playlist channel ids it matched). */
        onChannelLogo: (List<String>, String) -> Unit = { _, _ -> },
        onProgramme: (String, Programme) -> Unit,
    ) {
        val earliest = minOf(from, catchupFrom.values.minOrNull() ?: from)
        val xmlToTargets = HashMap<String, List<String>>()
        var kept = 0

        var channelId: String? = null
        val displayNames = ArrayList<String>()
        var channelIcon: String? = null

        var progChannel: String? = null
        var progStart = 0L
        var progStop = 0L
        var progTitle: String? = null
        var progDesc: String? = null
        var progCategory: String? = null
        var progImage: String? = null
        var progSub: String? = null
        var progEpisode: String? = null
        var progFlags = ""

        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "channel" -> {
                            channelId = parser.getAttributeValue(null, "id")
                            displayNames.clear()
                            channelIcon = null
                        }
                        "display-name" -> if (channelId != null) displayNames += text(parser)
                        "programme" -> {
                            progChannel = parser.getAttributeValue(null, "channel")
                            progStart = parseTime(parser.getAttributeValue(null, "start"))
                            progStop = parseTime(parser.getAttributeValue(null, "stop"))
                            progTitle = null
                            progDesc = null
                            progCategory = null
                            progImage = null
                            progSub = null
                            progEpisode = null
                            progFlags = ""
                        }
                        "icon" -> {
                            val src = parser.getAttributeValue(null, "src")?.trim()?.takeIf { it.startsWith("http") }
                            if (progChannel != null) {
                                if (progImage == null) progImage = src
                            } else if (channelId != null && channelIcon == null) {
                                channelIcon = src
                            }
                        }
                        "title" -> if (progChannel != null && progTitle == null) progTitle = text(parser)
                        "desc" -> if (progChannel != null && progDesc == null) progDesc = text(parser)
                        "category" -> if (progChannel != null && progCategory == null) progCategory = text(parser)
                        "sub-title" -> if (progChannel != null && progSub == null) progSub = text(parser)
                        "episode-num" -> if (progChannel != null) {
                            val system = parser.getAttributeValue(null, "system")
                            val ep = ProgrammeExtra.episodeFromXmltv(system, text(parser))
                            // xmltv_ns (series and episode) wins over other numbering.
                            if (ep != null && (progEpisode == null || system.equals("xmltv_ns", ignoreCase = true))) progEpisode = ep
                        }
                        "new" -> if (progChannel != null && 'N' !in progFlags) progFlags += "N"
                        "premiere" -> if (progChannel != null && 'P' !in progFlags) progFlags += "P"
                        "last-chance" -> if (progChannel != null && 'L' !in progFlags) progFlags += "L"
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    when (parser.name) {
                        "channel" -> {
                            val id = channelId
                            if (id != null) {
                                onChannel(id, displayNames.firstOrNull() ?: id)
                                val targets = LinkedHashSet<String>()
                                byEpgId[id.lowercase(Locale.ROOT)]?.let { targets.addAll(it) }
                                for (n in displayNames) byName[normalise(n)]?.let { targets.addAll(it) }
                                if (targets.isNotEmpty()) {
                                    xmlToTargets[id] = targets.toList()
                                    channelIcon?.let { onChannelLogo(targets.toList(), it) }
                                }
                            }
                            channelId = null
                        }
                        "programme" -> {
                            val ch = progChannel
                            val title = progTitle
                            if (ch != null && title != null && progStart > 0 && progStop > progStart &&
                                progStop > earliest && progStart < to
                            ) {
                                val targets = xmlToTargets[ch] ?: byEpgId[ch.lowercase(Locale.ROOT)]
                                if (targets != null) {
                                    val p = Programme(
                                        progStart, progStop, title,
                                        progDesc?.takeIf { it.isNotBlank() },
                                        progCategory?.takeIf { it.isNotBlank() },
                                        progImage,
                                        ProgrammeExtra.pack(progFlags, progSub?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }, progEpisode),
                                    )
                                    for (t in targets) {
                                        if (progStop > (catchupFrom[t] ?: from)) {
                                            onProgramme(t, p)
                                            kept++
                                        }
                                    }
                                }
                            }
                            progChannel = null
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            // Truncated or slightly broken guide: keep whatever was read so far.
            if (kept == 0) throw e
        }
    }

    /** Convenience wrapper that collects everything into a map (used in tests). */
    fun parseToMap(
        input: InputStream,
        byEpgId: Map<String, List<String>>,
        byName: Map<String, List<String>>,
        from: Long,
        to: Long,
        catchupFrom: Map<String, Long> = emptyMap(),
    ): Map<String, List<Programme>> {
        val result = HashMap<String, ArrayList<Programme>>()
        parse(input, byEpgId, byName, from, to, catchupFrom) { id, p -> result.getOrPut(id) { ArrayList() }.add(p) }
        return result.mapValues { (_, list) -> list.sortedBy { it.start }.distinctBy { it.start } }
    }

    private fun text(parser: XmlPullParser): String = try {
        parser.nextText().trim()
    } catch (e: Exception) {
        ""
    }

    /**
     * "20261227193000 +0000": also without seconds, with "+01:00" or "+01", or with no offset (UTC).
     * 0 if it isn't a time. (Worked out by hand: SimpleDateFormat goes wrong if two guides are read at once.)
     */
    fun parseTime(value: String?): Long {
        val t = value?.trim() ?: return 0
        var digits = 0
        while (digits < t.length && t[digits] in '0'..'9') digits++
        if (digits < 12) return 0
        fun number(from: Int, to: Int): Int {
            var n = 0
            for (i in from until to) n = n * 10 + (t[i] - '0')
            return n
        }
        val month = number(4, 6)
        val day = number(6, 8)
        if (month !in 1..12 || day !in 1..31) return 0
        val seconds = number(8, 10) * 3600L + number(10, 12) * 60L + if (digits >= 14) number(12, 14) else 0
        return (daysSince1970(number(0, 4), month, day) * 86_400L + seconds - offsetSeconds(t, digits)) * 1000L
    }

    /** "+0100", "+01:00" or "+01" after the digits (0 for anything else). */
    private fun offsetSeconds(t: String, from: Int): Long {
        var i = from
        while (i < t.length && t[i] == ' ') i++
        if (i >= t.length || (t[i] != '+' && t[i] != '-')) return 0
        val sign = if (t[i] == '-') -1L else 1L
        val d = t.substring(i + 1).filter { it in '0'..'9' }.take(4)
        if (d.length < 2) return 0
        return sign * (d.take(2).toInt() * 3600L + (d.drop(2).toIntOrNull() ?: 0) * 60L)
    }

    private fun daysSince1970(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1L else year.toLong()
        val era = Math.floorDiv(y, 400L)
        val ofEra = y - era * 400
        val ofYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        return era * 146_097 + ofEra * 365 + ofEra / 4 - ofEra / 100 + ofYear - 719_468
    }
}
