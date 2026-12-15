package com.titanejstudios.tuner.data

import org.json.JSONObject

/** Your own name and logo for a channel, kept separately so playlist updates don't undo them. */
object ChannelLooks {
    class Look(val name: String?, val logo: String?)

    fun parse(json: String): Map<String, Look> = runCatching {
        val o = JSONObject(json)
        o.keys().asSequence().mapNotNull { id ->
            val l = o.optJSONObject(id) ?: return@mapNotNull null
            val n = l.optString("name").takeIf { it.isNotBlank() }
            val g = l.optString("logo").takeIf { it.isNotBlank() }
            if (n == null && g == null) null else id to Look(n, g)
        }.toMap()
    }.getOrDefault(emptyMap())

    fun toJson(map: Map<String, Look>): String = JSONObject().apply {
        map.forEach { (id, l) -> put(id, JSONObject().apply { l.name?.let { put("name", it) }; l.logo?.let { put("logo", it) } }) }
    }.toString()

    fun apply(channels: List<Channel>, looks: Map<String, Look>): List<Channel> =
        if (looks.isEmpty()) channels else channels.map { c ->
            val l = looks[c.id] ?: return@map c
            c.copy(name = l.name ?: c.name, logo = l.logo ?: c.logo)
        }

    private val prefix = Regex("^\\s*(\\[[^]]*]|\\([^)]*\\)|[A-Z]{2,4}\\s*[|:\\-–»]+)\\s*")
    private val tags = Regex("(?i)\\b(fhd|uhd|4k|hd|sd|hevc|h\\.?265|raw|backup|vip|50fps|60fps)\\b|[ᴬ-ᵡ]+|[|]+")

    private val spaces = Regex("\\s{2,}")

    private val acronyms = setOf(
        "BBC", "ITV", "TNT", "BT", "CNN", "MTV", "HBO", "AMC", "TLC", "ESPN", "RTE", "RTÉ", "STV", "UTV", "S4C", "NBA", "NFL",
        "UFC", "WWE", "PBS", "ABC", "CBS", "NBC", "CBBC", "GB", "UK", "US", "USA", "TV", "DAZN", "LFC", "MUTV", "QVC", "RT", "TCM",
    )

    /** "UK| SKY SPORTS MAIN EVENT FHD ᴿᴬᵂ" → "Sky Sports Main Event". */
    fun tidy(name: String): String {
        var s = name
        repeat(2) { s = s.replace(prefix, "") }
        s = s.replace(tags, " ").replace(spaces, " ").trim(' ', '-', '–', ':', '|')
        if (s.isEmpty()) return name.trim()
        // Shouting in capitals: make it Title Case (but leave BBC, ITV, TNT and anything with a number alone).
        if (s == s.uppercase() && s.any { it.isLetter() }) {
            s = s.split(' ').joinToString(" ") { w ->
                if (w.uppercase() in acronyms || w.any { it.isDigit() }) w else w.lowercase().replaceFirstChar { it.titlecase() }
            }
        }
        return s
    }
}
