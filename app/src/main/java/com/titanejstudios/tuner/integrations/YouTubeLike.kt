package com.titanejstudios.tuner.integrations

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * What to offer with a YouTube video. YouTube doesn't give apps its own related list, and a search on
 * a video's title finds the same thing again, so: for a song, similar artists (and a little more of its
 * own); for anything else, its subject. One search either way. Shared with the Windows app.
 */
object YouTubeLike {
    /** A song's artist and name. */
    class Song(val artist: String, val name: String)

    const val MUSIC = "10"

    // ---------------- Reading titles ----------------

    /** Just the words, lower case, no accents: " i m with you " (spaces around, so whole words can be looked for). */
    fun words(s: String): String = " " + java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).lowercase()
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.replace("'", "").replace("’", "")
        .replace("&", " and ").split(notWord).filter { it.isNotEmpty() }.joinToString(" ") + " "

    private val notWord = Regex("[^\\p{L}\\p{N}]+")
    private val brackets = Regex("[\\[(（【][^\\])）】]*[\\])）】]")
    private val dash = Regex("\\s+[-–—|]\\s+|\\s*[–—]\\s*|:\\s+")
    private val guest = Regex("\\s(?:ft|feat|featuring)\\b\\.?.*$", RegexOption.IGNORE_CASE)
    private val extras = Regex("\\s(?:official|lyrics?|audio|video|visuali[sz]er|live|remaster(?:ed)?|hd|hq|4k|karaoke|cover|acoustic|instrumental)\\b.*$", RegexOption.IGNORE_CASE)

    /** The artist a channel belongs to: "AvrilLavigneVEVO" and "Avril Lavigne - Topic" are Avril Lavigne. */
    fun artistOf(channel: String): String {
        val c = channel.trim().removeSuffix(" - Topic").trim()
        if (!c.endsWith("VEVO", ignoreCase = true)) return c.replace(Regex("\\s+(?:Official|Music|TV)$", RegexOption.IGNORE_CASE), "").trim()
        return c.dropLast(4).replace(Regex("(?<=\\p{Ll})(?=\\p{Lu})"), " ").trim()
    }

    /** "Avril Lavigne - I'm With You (Official Video)" → Avril Lavigne, I'm With You. Null if it doesn't read like a song. */
    fun song(title: String, channel: String): Song? {
        val plain = title.replace(brackets, " ").trim()
        val parts = plain.split(dash, limit = 2).map { it.trim() }.filter { it.isNotEmpty() }
        val own = artistOf(channel)
        // ("I'm With You | Glastonbury 2024": what comes after isn't the name.)
        fun name(s: String) = s.split(dash).first().replace(guest, "").replace(extras, "").trim().trim('"', '“', '”', '\'', '|', '-', ' ')
        val s = when {
            parts.size == 2 && words(parts[1].replace(guest, "")) == words(own) -> Song(own, name(parts[0]))
            parts.size == 2 -> Song(parts[0].replace(guest, "").trim(), name(parts[1]))
            parts.size == 1 && own.isNotBlank() -> Song(own, name(parts[0]))
            else -> return null
        }
        return s.takeIf { words(it.name).isNotBlank() && words(it.artist).isNotBlank() }
    }

    /** [title] is [song] again: its lyrics, a live one, a cover… */
    fun sameSong(title: String, channel: String, song: Song): Boolean {
        val name = words(song.name)
        val t = words(title)
        if (name !in t) return false
        // One word ("Hello") is in plenty of other titles: only with the artist too, or as the whole name.
        return name.trim().contains(' ') || words(song.artist) in words("$title $channel ${artistOf(channel)}") ||
            song(title, channel)?.let { words(it.name) == name } == true
    }

    /** Two titles that are as good as the same (most of their words are). */
    fun nearCopy(a: String, b: String): Boolean {
        val x = words(a).trim().split(' ').toSet()
        val y = words(b).trim().split(' ').toSet()
        if (x.size < 3 || y.size < 3) return x == y
        // (Part 3 and part 4 aren't copies.)
        if (x.filter { w -> w.all { it.isDigit() } } != y.filter { w -> w.all { it.isDigit() } }) return false
        return x.intersect(y).size >= 0.8 * minOf(x.size, y.size)
    }

    // ---------------- What to search for ----------------

    private fun quoted(s: String) = "\"" + s.replace("\"", " ").trim() + "\""

    /** Any of these artists (YouTube takes | for "or"). */
    fun artistsQuery(artists: List<String>): String = artists.map { quoted(it) }.joinToString("|")

    /**
     * For what isn't a song: its title's main words, or what its uploader says it's about (their tags),
     * the ones the title mentions first. Not the channel's own name, which only finds that channel.
     */
    fun subjectQuery(title: String, channel: String, tags: List<String>): String {
        val t = words(title)
        val own = words(channel)
        val about = tags.map { it.trim() }.filter { tag ->
            val w = words(tag)
            tag.length in 4..40 && w.isNotBlank() && w !in own && own !in w && !nearCopy(tag, title)
        }.distinctBy { words(it) }
        val said = about.filter { tag -> words(tag).trim().split(' ').all { " $it " in t } }.sortedByDescending { words(it).trim().count { c -> c == ' ' } }
        val picked = (said + about.filter { words(it).trim().contains(' ') }).distinct().take(3)
        return (listOf(YouTube.keyWords(title)) + picked.map { quoted(it) }).filter { it.isNotBlank() }.joinToString("|")
    }

    // ---------------- Choosing from what was found ----------------

    /**
     * Songs to go with [song]: the [others] in turn (most similar first), with one of the artist's own
     * after every three. At most one other version of the song itself, no song twice, no hour-long mixes.
     */
    fun arrangeSongs(found: List<YouTube.Video>, song: Song, others: List<String>, max: Int = 20): List<YouTube.Video> {
        val own = words(song.artist)
        val byArtist = LinkedHashMap<String, ArrayDeque<YouTube.Video>>()
        others.forEach { byArtist[words(it)] = ArrayDeque() }
        val mine = ArrayDeque<YouTube.Video>()
        val again = ArrayDeque<YouTube.Video>()
        val rest = ArrayDeque<YouTube.Video>()
        val seen = HashSet<String>()
        for (v in found) {
            if (v.live != null || v.seconds > 900) continue
            if (sameSong(v.title, v.channel, song)) {
                // A different take on it, not the same recording with the words on.
                if (words(v.title).let { " live " in it || " acoustic " in it }) again += v
                continue
            }
            val who = words(v.title + " " + artistOf(v.channel))
            val s = song(v.title, v.channel)
            if (s != null && !seen.add(words(s.name))) continue
            val theirs = byArtist.keys.firstOrNull { it in who }
            when {
                theirs != null -> byArtist.getValue(theirs) += v
                own in who -> mine += v
                else -> rest += v
            }
        }
        val out = ArrayList<YouTube.Video>()
        var turn = 0
        while (out.size < max) {
            val left = byArtist.values.filter { it.isNotEmpty() }
            if (left.isEmpty()) break
            // One from each before anyone's second.
            for (q in left) {
                out += q.removeFirst()
                if (++turn % 3 == 0) mine.removeFirstOrNull()?.let { out += it }
            }
        }
        again.firstOrNull()?.let { out.add(minOf(4, out.size), it) }
        // (With no similar artists known: the artist's own, and whatever else came up.)
        if (out.size < 8) out += mine.take(6) + rest
        return out.distinctBy { it.id }.take(max)
    }

    /** Videos about the same thing as [of]: no near-copies of it or of each other, and at most [each] from one channel. */
    fun arrange(found: List<YouTube.Video>, of: YouTube.Video, each: Int = 2, max: Int = 20): List<YouTube.Video> {
        val out = ArrayList<YouTube.Video>()
        val from = HashMap<String, Int>()
        for (v in found) {
            if (v.id == of.id || nearCopy(v.title, of.title) || out.any { nearCopy(it.title, v.title) }) continue
            val c = v.channelId ?: v.channel
            if ((from[c] ?: 0) >= each) continue
            from[c] = (from[c] ?: 0) + 1
            out += v
            if (out.size == max) break
        }
        return out
    }

    /** YouTube's categories, in the groups people think of: null when it isn't known. */
    private fun group(kind: String?): String? = when (kind) {
        null, "" -> null
        "1", "23", "24", "30", "43", "44" -> "entertainment"
        "22", "26", "19", "15" -> "life"
        "27", "28", "35" -> "learning"
        else -> kind
    }

    /** Your recommendations to show under [of]: the same kind of video as it (music under music, news under news). */
    fun sameKind(list: List<YouTube.Video>, of: YouTube.Video): List<YouTube.Video> {
        val g = group(of.kind) ?: return emptyList()
        val same = list.filter { group(it.kind) == g }
        return if (of.kind != MUSIC) same else song(of.title, of.channel)?.let { s -> same.filterNot { sameSong(it.title, it.channel, s) } } ?: same
    }

    /** [list] without other versions of the song [of] is (its channel's lyric video of it, say). Not a song: as it is. */
    fun withoutSameSong(list: List<YouTube.Video>, of: YouTube.Video): List<YouTube.Video> {
        if (of.kind != MUSIC) return list
        val s = song(of.title, of.channel) ?: return list
        return list.filterNot { sameSong(it.title, it.channel, s) }
    }

    // ---------------- Similar artists (Deezer's public catalogue: free, no key) ----------------

    private fun deezer(path: String): JSONObject {
        val c = (URL("https://api.deezer.com/$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 6_000
        }
        try {
            return JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            c.disconnect()
        }
    }

    private fun artists(o: JSONObject): List<Pair<Long, String>> {
        val a = o.optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { it.optLong("id") to it.optString("name") } }.filter { it.first > 0 && it.second.isNotBlank() }
    }

    /** Artists like [artist], most similar first. Null when there's no artist of exactly that name (so it may not be a song at all). */
    fun similarArtists(artist: String, max: Int = 6): List<String>? {
        // "YUNGBLUD & Avril Lavigne": as it's written, then the first of them.
        for (name in listOf(artist, artist.split(Regex("\\s*(?:,|&|\\+| x | X | and | vs\\.? )\\s*")).first()).distinct()) {
            val id = artists(deezer("search/artist?limit=10&q=" + URLEncoder.encode(name, "UTF-8"))).firstOrNull { words(it.second) == words(name) }?.first ?: continue
            return artists(deezer("artist/$id/related?limit=20")).map { it.second }.filter { words(it) != words(name) }.distinct().take(max)
        }
        return null
    }

    // ---------------- All together ----------------

    /** [of] with its kind, and videos like it. */
    class Like(val of: YouTube.Video, val videos: List<YouTube.Video>)

    /** Looks for videos like [v] (blocking): one search and a unit or two. Fails if YouTube does. */
    fun find(v: YouTube.Video, apiKey: String?, access: String?, strict: Boolean): Like {
        val about = runCatching { YouTube.about(v.id, apiKey, access) }.getOrNull()
        val of = v.withKind(about?.kind ?: v.kind)
        // (A concert or an hour of "relaxing music" isn't a song.)
        val song = if (of.kind == MUSIC && of.seconds <= 900) song(of.title, of.channel) else null
        if (song != null) {
            // (Deezer not answering isn't the same as it not being a song.)
            val asked = runCatching { similarArtists(song.artist) }
            val others = asked.getOrNull().orEmpty()
            if (others.isNotEmpty()) {
                val found = YouTube.search(artistsQuery(others + song.artist), apiKey, access, strict = strict, category = MUSIC, max = 50)
                return Like(of, arrangeSongs(found.filter { it.id != v.id }, song, others))
            }
            if (asked.isFailure || asked.getOrNull() != null) {
                // Its sort of music, from what YouTube says about it ("Pop music", "Rock music").
                val sort = about?.topics.orEmpty().filter { it.endsWith("music") && it != "Music" }.take(2)
                val found = YouTube.search((sort + quoted(song.artist)).joinToString("|"), apiKey, access, strict = strict, category = MUSIC, max = 50)
                return Like(of, arrangeSongs(found.filter { it.id != v.id }, song, emptyList()))
            }
        }
        val q = subjectQuery(of.title, of.channel, about?.tags.orEmpty())
        if (q.isBlank()) return Like(of, emptyList())
        val found = YouTube.search(q, apiKey, access, strict = strict, max = 50)
        return Like(of, arrange(found.filter { v.channelId == null || it.channelId != v.channelId }, of))
    }
}
