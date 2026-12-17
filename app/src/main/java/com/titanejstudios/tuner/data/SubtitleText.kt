package com.titanejstudios.tuner.data

/**
 * Subtitle files (SubRip .srt and WebVTT) as cues, so their timing can be moved and hearing-impaired
 * notes ("[DOOR SLAMS]", "JOHN:") taken out. By hand, not regex (see Languages: regex on Android
 * uses native memory). Shared with the Windows app.
 */
object SubtitleText {
    class Cue(val startMs: Long, val endMs: Long, val text: String)

    /** The cues in an .srt or .vtt file's text (empty if it's neither, e.g. .ass). */
    fun parse(src: String): List<Cue> {
        val out = ArrayList<Cue>()
        val lines = src.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val arrow = line.indexOf("-->")
            if (arrow < 0) { i++; continue }
            val start = time(line.substring(0, arrow))
            // WebVTT can have settings after the end time ("00:01.000 --> 00:02.000 line:90%").
            val end = time(line.substring(arrow + 3).trim().substringBefore(' '))
            i++
            val text = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                // A cue number with no blank line before the next cue's times (badly made files).
                if (i + 1 < lines.size && lines[i + 1].contains("-->") && lines[i].trim().all { it.isDigit() }) break
                if (text.isNotEmpty()) text.append('\n')
                text.append(lines[i].trimEnd())
                i++
            }
            if (start != null && end != null && end > start) out += Cue(start, end, text.toString())
        }
        return out
    }

    /** "01:02:03,456", "01:02:03.456" or "02:03.456" → ms. */
    internal fun time(s: String): Long? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val parts = t.replace(',', '.').split(':')
        if (parts.size !in 2..3) return null
        val h = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0L
        val m = parts[parts.size - 2].toLongOrNull() ?: return null
        val sec = parts.last().substringBefore('.').toLongOrNull() ?: return null
        val frac = parts.last().substringAfter('.', "0").take(3).padEnd(3, '0').toLongOrNull() ?: return null
        return ((h * 60 + m) * 60 + sec) * 1000 + frac
    }

    /** Every cue [ms] later (or earlier, if negative); ones moved to before the start are dropped. */
    fun shift(cues: List<Cue>, ms: Long): List<Cue> = if (ms == 0L) cues else cues.mapNotNull { c ->
        val end = c.endMs + ms
        if (end <= 0) null else Cue((c.startMs + ms).coerceAtLeast(0), end, c.text)
    }

    /**
     * Without sound notes in [brackets] or (brackets), speaker names ("JOHN:", "- MAN 2:") and lines
     * that are only a ♪. Cues left empty are dropped.
     */
    fun tidy(cues: List<Cue>): List<Cue> = cues.mapNotNull { c ->
        val text = tidyText(c.text)
        if (text.isEmpty()) null else Cue(c.startMs, c.endMs, text)
    }

    internal fun tidyText(text: String): String {
        val lines = text.split('\n').mapNotNull { raw ->
            var line = withoutBrackets(raw).trim()
            val dash = line.startsWith("-")
            if (dash) line = line.drop(1).trim()
            line = withoutSpeaker(line)
            if (line.isEmpty() || line.all { it == '♪' || it == '#' || it.isWhitespace() || it == '-' }) return@mapNotNull null
            if (dash) "- $line" else line
        }
        // One line left of a two-person exchange doesn't need its dash.
        return if (lines.size == 1 && lines[0].startsWith("- ")) lines[0].drop(2) else lines.joinToString("\n")
    }

    private fun withoutBrackets(s: String): String {
        val out = StringBuilder()
        var depth = 0
        for (ch in s) {
            when (ch) {
                '[', '(' -> depth++
                ']', ')' -> if (depth > 0) depth-- else out.append(ch)
                else -> if (depth == 0) out.append(ch)
            }
        }
        return out.toString().replace("  ", " ")
    }

    /** "JOHN: Hello" → "Hello" (a name in capitals, before a colon near the start). */
    private fun withoutSpeaker(line: String): String {
        val colon = line.indexOf(':')
        if (colon !in 1..24) return line
        val name = line.substring(0, colon)
        // Not a time ("10:30") and not ordinary speech: capitals, with at least two letters.
        if (name.count { it.isLetter() } < 2 || name.any { it.isLowerCase() }) return line
        if (!name.all { it.isLetter() || it.isDigit() || it == ' ' || it == '\'' || it == '.' || it == '-' || it == '#' }) return line
        if (name.all { it.isDigit() || it == ' ' }) return line
        return line.substring(colon + 1).trim()
    }

    /** As a SubRip (.srt) file. */
    fun toSrt(cues: List<Cue>): String {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            sb.append(i + 1).append('\n').append(stamp(c.startMs)).append(" --> ").append(stamp(c.endMs)).append('\n')
                .append(c.text).append("\n\n")
        }
        return sb.toString()
    }

    private fun stamp(ms: Long): String {
        val h = ms / 3_600_000
        val m = ms / 60_000 % 60
        val s = ms / 1000 % 60
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.UK, h, m, s, ms % 1000)
    }

    /** "+0.5 s", "-1.0 s" or "On time". */
    fun offsetLabel(ms: Long): String =
        if (ms == 0L) "On time" else (if (ms > 0) "+" else "−") + "%.1f s".format(java.util.Locale.UK, kotlin.math.abs(ms) / 1000.0)
}
