package com.titanejstudios.tuner.data

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Watch time per day, by channel and by kind of programme. Stored as JSON:
 * { "20261122": { "c": { "BBC One": 3600 }, "g": { "Sport": 1800 } } }. Keeps 35 days.
 * Since 6.12.4 a day can also hold "h" (hour of the day → seconds), "y" (YouTuber → seconds),
 * "d" (device → seconds, filled in when devices are added together), "i" (title → picture) and
 * "v" (title → YouTube video id).
 */
object WatchStats {
    private const val KEEP_DAYS = 35

    class Summary(
        val totalSeconds: Long,
        /** Last 7 days, oldest first: label ("Mon") to seconds. */
        val days: List<Pair<String, Long>>,
        val channels: List<Pair<String, Long>>,
        val genres: List<Pair<String, Long>>,
        val previousWeekSeconds: Long,
        /** Programmes, films and videos watched most this week. */
        val titles: List<Pair<String, Long>> = emptyList(),
        /** Each of the 7 days, oldest first, for tapping a bar. */
        val dayDetails: List<Day> = emptyList(),
        /** YouTubers watched most. */
        val youtubers: List<Pair<String, Long>> = emptyList(),
        /** Which devices it was watched on (only when more than one device was added in). */
        val devices: List<Pair<String, Long>> = emptyList(),
        /** Watching late (after [lateFrom] or before 6am), across the week. */
        val lateSeconds: Long = 0,
        /** Hour late time starts (21 = 9pm). */
        val lateFrom: Int = 21,
        /** Title → picture, title → YouTube video id. */
        val pictures: Map<String, String> = emptyMap(),
        val videoIds: Map<String, String> = emptyMap(),
        /** "29 Nov – 5 Dec". */
        val range: String = "",
    )

    class Day(val label: String, val date: String, val seconds: Long, val titles: List<Pair<String, Long>>, val lateSeconds: Long)

    /** Adds seconds to one key of a numbered part ("h", "y") for one day. */
    fun addPart(json: String, day: String, part: String, key: String, seconds: Long): String {
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val d = root.optJSONObject(day) ?: JSONObject().also { root.put(day, it) }
        val t = d.optJSONObject(part) ?: JSONObject().also { d.put(part, it) }
        val k = key.take(80)
        if (t.length() < 200 || t.has(k)) t.put(k, t.optLong(k) + seconds)
        return root.toString()
    }

    /** Remembers a text value ("i" picture, "v" video id) for a title on one day. */
    fun putInfo(json: String, day: String, part: String, key: String, value: String): String {
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val d = root.optJSONObject(day) ?: JSONObject().also { root.put(day, it) }
        val t = d.optJSONObject(part) ?: JSONObject().also { d.put(part, it) }
        val k = key.take(80)
        if (t.length() < 200 || t.has(k)) t.put(k, value)
        return root.toString()
    }

    /** Marks every day's time as watched on [device] (before adding devices together). */
    fun tagDevice(json: String, device: String): String {
        val root = try { JSONObject(json) } catch (e: Exception) { return json }
        for (day in root.keys()) {
            val d = root.optJSONObject(day) ?: continue
            if (d.has("d")) continue
            val c = d.optJSONObject("c") ?: continue
            var total = 0L
            for (k in c.keys()) total += c.optLong(k)
            if (total > 0) d.put("d", JSONObject().put(device.take(40), total))
        }
        return root.toString()
    }

    /** Adds time to a programme / film / video title for one day. */
    fun addTitle(json: String, day: String, title: String, seconds: Long): String {
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val d = root.optJSONObject(day) ?: JSONObject().also { root.put(day, it) }
        val t = d.optJSONObject("t") ?: JSONObject().also { d.put("t", it) }
        val k = title.take(80)
        if (t.length() < 200 || t.has(k)) t.put(k, t.optLong(k) + seconds)
        return root.toString()
    }

    fun dayKey(t: Long): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(t))

    /** Adds [seconds] for one day; returns the new JSON (old days trimmed). */
    fun add(json: String, day: String, channel: String, genre: String?, seconds: Long): String {
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val d = root.optJSONObject(day) ?: JSONObject().also { root.put(day, it) }
        val c = d.optJSONObject("c") ?: JSONObject().also { d.put("c", it) }
        c.put(channel, c.optLong(channel) + seconds)
        val g = d.optJSONObject("g") ?: JSONObject().also { d.put("g", it) }
        val gk = genre?.takeIf { it.isNotBlank() } ?: "Other"
        g.put(gk, g.optLong(gk) + seconds)
        // Trim
        val keys = root.keys().asSequence().toList().sorted()
        if (keys.size > KEEP_DAYS) keys.take(keys.size - KEEP_DAYS).forEach { root.remove(it) }
        return root.toString()
    }

    /** Two devices' stats added together (a kid's week across every TV). */
    fun merge(a: String, b: String): String {
        val ra = try { JSONObject(a) } catch (e: Exception) { JSONObject() }
        val rb = try { JSONObject(b) } catch (e: Exception) { return ra.toString() }
        for (day in rb.keys()) {
            val db = rb.optJSONObject(day) ?: continue
            val da = ra.optJSONObject(day) ?: JSONObject().also { ra.put(day, it) }
            for (part in listOf("c", "g", "t", "h", "y", "d")) {
                val pb = db.optJSONObject(part) ?: continue
                val pa = da.optJSONObject(part) ?: JSONObject().also { da.put(part, it) }
                for (k in pb.keys()) pa.put(k, pa.optLong(k) + pb.optLong(k))
            }
            for (part in listOf("i", "v")) {
                val pb = db.optJSONObject(part) ?: continue
                val pa = da.optJSONObject(part) ?: JSONObject().also { da.put(part, it) }
                for (k in pb.keys()) if (!pa.has(k)) pa.put(k, pb.optString(k))
            }
        }
        return ra.toString()
    }

    /** Late = from [bedtimeMinutes] (or 9pm when there's no bedtime) until 6am. */
    fun lateFromHour(bedtimeMinutes: Int): Int = if (bedtimeMinutes in 0 until 24 * 60) bedtimeMinutes / 60 else 21

    private fun isLate(hour: Int, from: Int): Boolean = hour < 6 || (from >= 6 && hour >= from)

    /**
     * The 7 days ending on [now]'s day. [weeksBack] 1 = the week before, and so on (35 days are kept,
     * so up to 3 back).
     */
    fun summary(json: String, now: Long, weeksBack: Int = 0, bedtimeMinutes: Int = -1): Summary {
        val end = now - weeksBack * 7 * 86_400_000L
        val lateFrom = lateFromHour(bedtimeMinutes)
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val cal = Calendar.getInstance().apply { timeInMillis = end }
        val label = SimpleDateFormat("EEE", Locale.UK)
        val dateText = SimpleDateFormat("EEEE d MMM", Locale.UK)
        val days = ArrayList<Pair<String, Long>>()
        val details = ArrayList<Day>()
        val channels = HashMap<String, Long>()
        val genres = HashMap<String, Long>()
        val titles = HashMap<String, Long>()
        val youtubers = HashMap<String, Long>()
        val devices = HashMap<String, Long>()
        val pictures = HashMap<String, String>()
        val videoIds = HashMap<String, String>()
        var late = 0L
        val thisWeek = ArrayList<String>()
        cal.add(Calendar.DAY_OF_YEAR, -6)
        val firstDay = cal.time
        repeat(7) {
            val key = dayKey(cal.timeInMillis)
            thisWeek += key
            val d = root.optJSONObject(key)
            var total = 0L
            d?.optJSONObject("c")?.let { c ->
                for (k in c.keys()) {
                    val v = c.optLong(k)
                    total += v
                    channels[k] = (channels[k] ?: 0L) + v
                }
            }
            d?.optJSONObject("g")?.let { g -> for (k in g.keys()) genres[k] = (genres[k] ?: 0L) + g.optLong(k) }
            val dayTitles = HashMap<String, Long>()
            d?.optJSONObject("t")?.let { t -> for (k in t.keys()) { titles[k] = (titles[k] ?: 0L) + t.optLong(k); dayTitles[k] = t.optLong(k) } }
            d?.optJSONObject("y")?.let { y -> for (k in y.keys()) youtubers[k] = (youtubers[k] ?: 0L) + y.optLong(k) }
            d?.optJSONObject("d")?.let { y -> for (k in y.keys()) devices[k] = (devices[k] ?: 0L) + y.optLong(k) }
            d?.optJSONObject("i")?.let { y -> for (k in y.keys()) pictures[k] = y.optString(k) }
            d?.optJSONObject("v")?.let { y -> for (k in y.keys()) videoIds[k] = y.optString(k) }
            var dayLate = 0L
            d?.optJSONObject("h")?.let { h -> for (k in h.keys()) { val hr = k.toIntOrNull() ?: continue; if (isLate(hr, lateFrom)) dayLate += h.optLong(k) } }
            late += dayLate
            days += label.format(cal.time) to total
            details += Day(label.format(cal.time), dateText.format(cal.time), total, dayTitles.entries.sortedByDescending { it.value }.take(8).map { it.key to it.value }, dayLate)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        val range = SimpleDateFormat("d MMM", Locale.UK).let { f -> f.format(firstDay) + " – " + f.format(Date(end)) }
        val root = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val label = SimpleDateFormat("EEE", Locale.UK)
        val days = ArrayList<Pair<String, Long>>()
        val channels = HashMap<String, Long>()
        val genres = HashMap<String, Long>()
        val titles = HashMap<String, Long>()
        val thisWeek = ArrayList<String>()
        cal.add(Calendar.DAY_OF_YEAR, -6)
        repeat(7) {
            val key = dayKey(cal.timeInMillis)
            thisWeek += key
            val d = root.optJSONObject(key)
            var total = 0L
            d?.optJSONObject("c")?.let { c ->
                for (k in c.keys()) {
                    val v = c.optLong(k)
                    total += v
                    channels[k] = (channels[k] ?: 0L) + v
                }
            }
            d?.optJSONObject("g")?.let { g -> for (k in g.keys()) genres[k] = (genres[k] ?: 0L) + g.optLong(k) }
            d?.optJSONObject("t")?.let { t -> for (k in t.keys()) titles[k] = (titles[k] ?: 0L) + t.optLong(k) }
            days += label.format(cal.time) to total
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        // The 7 days before that, for "up/down on last week".
        cal.timeInMillis = end
        cal.add(Calendar.DAY_OF_YEAR, -13)
        var previous = 0L
        repeat(7) {
            root.optJSONObject(dayKey(cal.timeInMillis))?.optJSONObject("c")?.let { c -> for (k in c.keys()) previous += c.optLong(k) }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return Summary(
            totalSeconds = days.sumOf { it.second },
            days = days,
            channels = channels.entries.sortedByDescending { it.value }.take(10).map { it.key to it.value },
            genres = genres.entries.sortedByDescending { it.value }.take(8).map { it.key to it.value },
            previousWeekSeconds = previous,
            titles = titles.entries.sortedByDescending { it.value }.take(15).map { it.key to it.value },
            dayDetails = details,
            youtubers = youtubers.entries.sortedByDescending { it.value }.take(10).map { it.key to it.value },
            devices = devices.entries.sortedByDescending { it.value }.map { it.key to it.value },
            lateSeconds = late,
            lateFrom = lateFrom,
            pictures = pictures,
            videoIds = videoIds,
            range = range,
        )
    }

    /** "9pm", "10pm", "midnight". */
    fun hourText(h: Int): String = when {
        h == 0 || h == 24 -> "midnight"
        h == 12 -> "midday"
        h < 12 -> "${h}am"
        else -> "${h - 12}pm"
    }

    /** One line: "Mostly YouTube, busiest on Friday". */
    fun headline(s: Summary): String? {
        if (s.totalSeconds <= 0) return null
        val top = s.genres.firstOrNull()?.takeIf { it.second * 2 > s.totalSeconds }?.first
        val busiest = s.dayDetails.maxByOrNull { it.seconds }?.takeIf { it.seconds > 0 }
        val day = busiest?.date?.substringBefore(' ')
        return when {
            top != null && day != null -> "Mostly ${top.lowercase().takeIf { top != "YouTube" } ?: top}, busiest on $day"
            day != null -> "Busiest on $day"
            else -> null
        }
    }

    fun hoursText(seconds: Long): String {
        val m = seconds / 60
        return when {
            m < 1 -> "0m"
            m < 60 -> "${m}m"
            else -> "${m / 60}h ${m % 60}m"
        }
    }
}
