package com.titanejstudios.tuner.integrations

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Bookmakers' prices for fixtures, shown UK-style ("Newcastle 6/5 · Draw 12/5 · Arsenal 9/4").
 * Football: football-data.co.uk's fixtures file (the market average across bookmakers, main
 * English, Scottish and European leagues; updated a couple of times a week). US sports: ESPN's
 * own odds on the fixture. Prices only – no betting links.
 */
object Odds {
    class Row(val day: String, val home: String, val away: String, val h: Double, val d: Double, val a: Double)

    const val FIXTURES_URL = "https://www.football-data.co.uk/fixtures.csv"

    /** The fixtures file (blocking). */
    fun download(): String {
        val c = URL(FIXTURES_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Flicker)")
            if (c.responseCode != 200) throw IllegalStateException("football-data.co.uk said ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** football-data.co.uk's CSV: Date (dd/MM/yyyy), HomeTeam, AwayTeam and the average (else Bet365) prices. */
    fun parse(csv: String): List<Row> {
        val lines = csv.removePrefix("﻿").lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()
        val head = lines.first().split(',').map { it.trim() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } } ?: -1
        val date = col("Date"); val home = col("HomeTeam", "Home"); val away = col("AwayTeam", "Away")
        val h = col("AvgH", "BbAvH", "B365H"); val d = col("AvgD", "BbAvD", "B365D"); val a = col("AvgA", "BbAvA", "B365A")
        if (date < 0 || home < 0 || away < 0 || h < 0 || a < 0) return emptyList()
        return lines.drop(1).mapNotNull { l ->
            val p = l.split(',')
            fun at(i: Int) = p.getOrNull(i)?.trim().orEmpty()
            val hd = at(h).toDoubleOrNull() ?: return@mapNotNull null
            val ad = at(a).toDoubleOrNull() ?: return@mapNotNull null
            val dd = if (d >= 0) at(d).toDoubleOrNull() ?: Double.NaN else Double.NaN
            val day = at(date).let { s -> // dd/MM/yyyy (or dd/MM/yy) → yyyyMMdd
                val bits = s.split('/')
                if (bits.size != 3) return@mapNotNull null
                val y = if (bits[2].length == 2) "20" + bits[2] else bits[2]
                y + bits[1].padStart(2, '0') + bits[0].padStart(2, '0')
            }
            Row(day, at(home), at(away), hd, dd, ad)
        }
    }

    /** ESPN's odds on a fixture (American moneylines) as decimals, or null. */
    fun fromEspn(comp: JSONObject): Triple<Double, Double, Double>? {
        val o = comp.optJSONArray("odds")?.optJSONObject(0) ?: return null
        fun ml(key: String): Double? = o.optJSONObject(key)?.let { j ->
            j.opt("moneyLine")?.toString()?.toDoubleOrNull()
                ?: j.optJSONObject("current")?.optJSONObject("moneyLine")?.optString("american")?.replace("+", "")?.toDoubleOrNull()
        }?.let { americanToDecimal(it) }
        val h = ml("homeTeamOdds") ?: return null
        val a = ml("awayTeamOdds") ?: return null
        return Triple(h, ml("drawOdds") ?: Double.NaN, a)
    }

    fun americanToDecimal(ml: Double): Double = if (ml > 0) 1 + ml / 100.0 else 1 + 100.0 / -ml

    private val fractions = listOf(
        1 to 10, 1 to 8, 1 to 6, 1 to 5, 2 to 9, 1 to 4, 2 to 7, 3 to 10, 1 to 3, 4 to 11, 2 to 5, 4 to 9, 1 to 2, 8 to 15, 4 to 7,
        8 to 13, 4 to 6, 8 to 11, 4 to 5, 5 to 6, 10 to 11, 1 to 1, 11 to 10, 6 to 5, 5 to 4, 11 to 8, 6 to 4, 13 to 8, 7 to 4,
        15 to 8, 2 to 1, 85 to 40, 9 to 4, 12 to 5, 5 to 2, 13 to 5, 11 to 4, 14 to 5, 3 to 1, 10 to 3, 7 to 2, 4 to 1, 9 to 2, 5 to 1, 11 to 2, 6 to 1, 13 to 2, 7 to 1,
        15 to 2, 8 to 1, 9 to 1, 10 to 1, 11 to 1, 12 to 1, 14 to 1, 16 to 1, 18 to 1, 20 to 1, 25 to 1, 33 to 1, 40 to 1, 50 to 1,
        66 to 1, 80 to 1, 100 to 1,
    )

    /** 2.2 → "6/5", 2.0 → "Evens": the nearest usual UK price. */
    fun fractional(decimal: Double): String {
        val x = decimal - 1
        val (n, d) = fractions.minByOrNull { (n, d) -> kotlin.math.abs(n.toDouble() / d - x) } ?: (1 to 1)
        return if (n == d) "Evens" else "$n/$d"
    }

    /** "Newcastle 6/5 · Draw 12/5 · Arsenal 9/4". */
    fun label(home: String, away: String, p: Triple<Double, Double, Double>): String =
        listOfNotNull(
            "$home ${fractional(p.first)}",
            p.second.takeIf { !it.isNaN() && it > 1 }?.let { "Draw ${fractional(it)}" },
            "$away ${fractional(p.third)}",
        ).joinToString(" · ")

    private val aliases = mapOf(
        "man united" to "manchester united", "man utd" to "manchester united", "man city" to "manchester city",
        "nott'm forest" to "nottingham forest", "notts forest" to "nottingham forest", "spurs" to "tottenham",
        "wolves" to "wolverhampton", "sheffield weds" to "sheffield wednesday", "sheff weds" to "sheffield wednesday",
        "sheffield utd" to "sheffield united", "sheff utd" to "sheffield united", "west brom" to "west bromwich",
        "qpr" to "queens park rangers", "mk dons" to "milton keynes", "psg" to "paris saint-germain", "paris sg" to "paris saint-germain",
        "ath madrid" to "atletico madrid", "ath bilbao" to "athletic club", "inter" to "internazionale", "m'gladbach" to "monchengladbach",
        "bayern munich" to "bayern", "dortmund" to "borussia dortmund",
    )
    private val filler = setOf("fc", "afc", "cf", "sc", "the", "and", "&", "of", "de", "united", "city", "town", "county", "rovers", "athletic", "albion", "wanderers", "hotspur", "utd")

    private fun words(name: String): Set<String> {
        var s = java.text.Normalizer.normalize(name.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        aliases[s.trim()]?.let { s = it }
        return s.split(Regex("[^a-z0-9']+")).filter { it.length > 1 && it !in filler }.toSet()
    }

    /** Whether two names are the same club ("Newcastle" / "Newcastle United", "Man City" / "Manchester City"). */
    fun sameTeam(a: String, b: String): Boolean {
        // "Manchester United" is never "Manchester City".
        fun kind(n: String): String? = n.lowercase(Locale.ROOT).let { l ->
            val full = aliases[l.trim()] ?: l
            when {
                Regex("\\b(united|utd)\\b").containsMatchIn(full) -> "u"
                Regex("\\bcity\\b").containsMatchIn(full) -> "c"
                else -> null
            }
        }
        val ka = kind(a)
        val kb = kind(b)
        if (ka != null && kb != null && ka != kb) return false
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return a.equals(b, ignoreCase = true)
        return x.intersect(y).isNotEmpty()
    }

    /** The prices for a fixture on [day] ("yyyyMMdd", UK) between these teams, from the file's rows. */
    fun find(rows: List<Row>, day: String, home: String, away: String): Row? =
        rows.firstOrNull { it.day == day && sameTeam(it.home, home) && sameTeam(it.away, away) }

    fun ukDay(t: Long): String = SimpleDateFormat("yyyyMMdd", Locale.UK).apply { timeZone = TimeZone.getTimeZone("Europe/London") }.format(t)
}
