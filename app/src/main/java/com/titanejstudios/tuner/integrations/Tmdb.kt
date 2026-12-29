package com.titanejstudios.tuner.integrations

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Film and series details from The Movie Database (themoviedb.org) with your own free key:
 * proper posters, plot, cast, rating and a trailer. IPTV providers' own info is often patchy.
 */
object Tmdb {
    class Info(
        val title: String,
        val year: String?,
        val overview: String?,
        val rating: Double?,
        val runtimeMinutes: Int?,
        val poster: String?,
        val backdrop: String?,
        val genres: List<String>,
        val cast: List<String>,
        /** YouTube video id of the trailer, if there is one. */
        val trailerKey: String?,
        /** IMDb's id ("tt0133093"), for its rating. */
        val imdbId: String? = null,
        /** How many people rated it on TMDB (a 10.0 from 2 votes means little). */
        val votes: Int = 0,
        /** UK age rating: "U", "PG", "12", "15" or "18" (from the US one if there's no UK one). */
        val certificate: String? = null,
        /** The film series it belongs to ("Harry Potter Collection"), if any. */
        val collectionId: Long? = null,
        val collectionName: String? = null,
        /** The cast's TMDB ids and names (for "what else are they in?"). */
        val castIds: List<Pair<Long, String>> = emptyList(),
        /** Headshots by TMDB person id (only those TMDB has a photo for). */
        val castPhotos: Map<Long, String> = emptyMap(),
        /** TMDB's own id (for episode details). */
        val id: Long = 0,
        /** Series: the next episode to be shown, if one's announced. */
        val nextAir: Upcoming? = null,
        /** A series: how many seasons and episodes TMDB knows of (null for films / unknown). */
        val seasons: Int? = null,
        val episodes: Int? = null,
        /** The title's own logo (a transparent PNG), for the big panel on Films & TV. */
        val logo: String? = null,
    )

    /** An episode that hasn't been shown yet. [date] is "2026-12-03". */
    class Upcoming(val date: String, val season: Int, val episode: Int, val name: String?)

    /** One episode's name and plot ("Previously on…"). Null if TMDB doesn't know it. Blocking. */
    fun episode(apiKey: String, tvId: Long, season: Int, episode: Int): Pair<String, String?>? = runCatching {
        val o = get(apiKey, "$API/tv/$tvId/season/$season/episode/$episode?language=en-GB")
        o.optString("name") to o.optString("overview").takeIf { it.isNotBlank() }
    }.getOrNull()

    /** An episode's date ("2026-11-03"), plot and picture. */
    class EpisodeFacts(val aired: String?, val overview: String?, val still: String?)

    private val seasonFacts = object : LinkedHashMap<String, Map<Int, EpisodeFacts>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<Int, EpisodeFacts>>?) = size > 12
    }

    /** A whole season in one go, by episode number (the last dozen seasons are kept). Blocking. */
    fun seasonEpisodes(apiKey: String, tvId: Long, season: Int): Map<Int, EpisodeFacts> {
        val k = "$tvId/$season"
        synchronized(seasonFacts) { seasonFacts[k]?.let { return it } }
        val facts = parseSeason(get(apiKey, "$API/tv/$tvId/season/$season?language=en-GB"))
        synchronized(seasonFacts) { seasonFacts[k] = facts }
        return facts
    }

    internal fun parseSeason(o: JSONObject): Map<Int, EpisodeFacts> {
        val a = o.optJSONArray("episodes") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { e ->
            e.optInt("episode_number") to EpisodeFacts(
                e.optString("air_date").takeIf { it.length == 10 },
                e.optString("overview").takeIf { it.isNotBlank() },
                e.optString("still_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w300" + it },
            )
        }
    }

    /** How many episodes a season has (to find the last one of the season before). Blocking. */
    fun seasonLength(apiKey: String, tvId: Long, season: Int): Int = runCatching {
        get(apiKey, "$API/tv/$tvId/season/$season?language=en-GB").optJSONArray("episodes")?.length() ?: 0
    }.getOrDefault(0)

    /** A series' next announced episode (fresh, not cached). Blocking. */
    fun upcoming(apiKey: String, name: String): Pair<Info, Upcoming>? {
        val info = lookup(apiKey, name, isSeries = true) ?: return null
        val o = runCatching { get(apiKey, "$API/tv/${info.id}?language=en-GB") }.getOrNull() ?: return null
        val n = o.optJSONObject("next_episode_to_air") ?: return null
        val date = n.optString("air_date").takeIf { it.length == 10 } ?: return null
        return info to Upcoming(date, n.optInt("season_number"), n.optInt("episode_number"), n.optString("name").takeIf { it.isNotBlank() })
    }

    /** A well-known actor called [name] (TMDB id and their proper name), or null. Blocking. */
    fun findPerson(apiKey: String, name: String): Pair<Long, String>? = runCatching {
        val q = URLEncoder.encode(name.trim(), "UTF-8")
        val r = get(apiKey, "$API/search/person?query=$q&language=en-GB").optJSONArray("results") ?: return null
        val o = r.optJSONObject(0) ?: return null
        if (o.optString("known_for_department") != "Acting" || o.optDouble("popularity", 0.0) < 3.0) return null
        o.optLong("id") to o.optString("name")
    }.getOrNull()

    /** An actor's best-known films, newest first. */
    fun personFilms(apiKey: String, personId: Long): List<Part> {
        val a = get(apiKey, "$API/person/$personId/movie_credits?language=en-GB").optJSONArray("cast") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.optInt("vote_count") >= 50 && it.optString("release_date").isNotBlank() }
            .sortedByDescending { it.optDouble("popularity") }
            .take(20)
            .sortedByDescending { it.optString("release_date") }
            .map { o ->
                Part(o.optString("title"), o.optString("release_date").take(4), o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w342" + it })
            }
    }

    /** What an actor's been in: films and series, each their best-known 20, newest first. */
    class Credits(val films: List<Part>, val shows: List<Part>)

    /**
     * An actor's films and series (not chat shows, news, or one-off appearances as themselves). [from]
     * (a TMDB id, and whether it's a series) is the title you came from: always listed. Blocking.
     */
    fun personCredits(apiKey: String, personId: Long, from: Pair<Long, Boolean>? = null): Credits =
        parseCredits(get(apiKey, "$API/person/$personId/combined_credits?language=en-GB"), from)

    /** TMDB's combined_credits answer → [Credits] (separate so it can be tested). */
    internal fun parseCredits(o: JSONObject, from: Pair<Long, Boolean>? = null): Credits {
        val a = o.optJSONArray("cast") ?: return Credits(emptyList(), emptyList())
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        fun isFrom(j: JSONObject) = from != null && from.first != 0L && j.optLong("id") == from.first &&
            j.optString("media_type") == (if (from.second) "tv" else "movie")
        fun pick(list: List<JSONObject>, dateKey: String, titleKey: String): List<Part> {
            val best = list
                .filter { it.optString(dateKey).isNotBlank() }
                .distinctBy { it.optLong("id") }
                .sortedByDescending { it.optDouble("popularity") }
                .take(20)
            // The one you came from, even if it's not among their best known.
            val came = all.firstOrNull { isFrom(it) && it.optString(dateKey).isNotBlank() }
            return (if (came != null && best.none { it.optLong("id") == came.optLong("id") }) best + came else best)
                .sortedByDescending { it.optString(dateKey) }
                .map { j ->
                    Part(j.optString(titleKey), j.optString(dateKey).take(4), j.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w342" + it })
                }
        }
        // Smaller films count too (20 votes), but not ones hardly anyone's seen.
        val films = all.filter { it.optString("media_type") == "movie" && it.optInt("vote_count") >= 20 }
        // Chat shows, news and reality aren't what they've "been in", and nor is a guest spot as
        // themselves – but a show they're a regular in as themselves is (Would I Lie to You?).
        val notShows = setOf(10763, 10764, 10767)
        val shows = all.filter { j ->
            // Older and British shows have few TMDB votes (The Smell of Reeves and Mortimer).
            if (j.optString("media_type") != "tv" || j.optInt("vote_count") < 3) return@filter false
            val g = j.optJSONArray("genre_ids")
            if (g != null && (0 until g.length()).any { g.optInt(it) in notShows }) return@filter false
            !playsThemselves(j.optString("character")) || j.optInt("episode_count") >= 3
        }
        return Credits(pick(films, "release_date", "title"), pick(shows, "first_air_date", "name"))
    }

    /** "Himself", "Self - Guest", "Herself (archive footage)"… (by hand, not a regex: see Languages). */
    internal fun playsThemselves(character: String): Boolean {
        val c = character.trim().lowercase()
        return listOf("self", "himself", "herself", "themselves", "themself").any { w ->
            c == w || (c.startsWith(w) && !c[w.length].isLetter())
        }
    }

    /** One film in a series, in release order. */
    class Part(
        val title: String,
        val year: String?,
        val poster: String?,
        /** Wide picture, description and score (filled for the "Popular on…" rows). */
        val backdrop: String? = null,
        val overview: String? = null,
        val rating: Double? = null,
    ) {
        /** "Nativity (2023)": looked up by this, it's always this one and not another of the same name. */
        val fullName: String get() = title + (year?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
    }

    /** A streaming service, by its TMDB watch-provider id. */
    class Service(val key: String, val name: String, val providerId: Int)

    /** The services with a "Popular on…" row (UK ids). */
    val SERVICES = listOf(
        Service("netflix", "Netflix", 8),
        Service("apple", "Apple TV+", 350),
        Service("disney", "Disney+", 337),
        Service("prime", "Prime Video", 9),
        Service("now", "NOW", 39),
        Service("iplayer", "BBC iPlayer", 38),
        Service("itvx", "ITVX", 41),
        Service("c4", "Channel 4", 103),
    )

    private val popularOn = HashMap<String, Pair<Long, List<Part>>>()

    /** What's popular on [service] in the UK right now (films or series), most popular first. Kept for 6 hours. */
    fun popularOn(apiKey: String, service: Service, isSeries: Boolean): List<Part> {
        val k = service.key + (if (isSeries) ":tv" else ":film")
        synchronized(popularOn) { popularOn[k]?.let { (at, l) -> if (System.currentTimeMillis() - at < 6 * 3_600_000L) return l } }
        val kind = if (isSeries) "tv" else "movie"
        val a = get(
            apiKey,
            "$API/discover/$kind?language=en-GB&watch_region=GB&with_watch_providers=${service.providerId}" +
                "&with_watch_monetization_types=flatrate&sort_by=popularity.desc&vote_count.gte=10",
        ).optJSONArray("results") ?: return emptyList()
        val parts = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val title = o.optString(if (isSeries) "name" else "title").ifBlank { return@mapNotNull null }
            Part(
                title, o.optString(if (isSeries) "first_air_date" else "release_date").take(4).ifBlank { null },
                o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w342" + it },
                o.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w1280" + it },
                o.optString("overview").ifBlank { null },
                o.optDouble("vote_average").takeIf { !it.isNaN() && it > 0 },
            )
        }.take(20)
        synchronized(popularOn) { popularOn[k] = System.currentTimeMillis() to parts }
        return parts
    }

    private val collections = HashMap<Long, List<Part>>()

    /** The films in a series, oldest first (released ones only). */
    fun collection(apiKey: String, id: Long): List<Part> {
        synchronized(collections) { collections[id]?.let { return it } }
        val a = get(apiKey, "$API/collection/$id?language=en-GB").optJSONArray("parts") ?: return emptyList()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val parts = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { it.optString("release_date") to it }
            .filter { (d, _) -> d.isNotBlank() && d <= today }
            .sortedBy { it.first }
            .map { (d, o) ->
                Part(
                    o.optString("title"), d.take(4),
                    o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w342" + it },
                )
            }
        synchronized(collections) { collections[id] = parts }
        return parts
    }

    private val recs = HashMap<String, List<Part>>()

    /** TMDB's "if you liked this…" for a film or series (released ones, best known first). */
    fun recommendations(apiKey: String, id: Long, isSeries: Boolean): List<Part> {
        if (id <= 0L) return emptyList()
        val k = (if (isSeries) "tv:" else "film:") + id
        synchronized(recs) { recs[k]?.let { return it } }
        val kind = if (isSeries) "tv" else "movie"
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        // Series (UK ones especially) have fewer votes: a lower bar, and TMDB's "similar" too when
        // its recommendations come up short – the series card's More like this was often empty.
        val minVotes = if (isSeries) 5 else 20
        fun results(path: String) = runCatching { get(apiKey, "$API/$kind/$id/$path?language=en-GB").optJSONArray("results") }.getOrNull()
            ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        var found = results("recommendations").filter { it.optInt("vote_count") >= minVotes }
        if (found.size < 6) {
            val have = found.map { it.optLong("id") }.toSet()
            found = found + results("similar").filter { it.optInt("vote_count") >= minVotes && it.optLong("id") !in have }
        }
        val parts = found
            .mapNotNull { o ->
                val date = o.optString(if (isSeries) "first_air_date" else "release_date")
                if (date.isBlank() || date > today) return@mapNotNull null
                Part(
                    o.optString(if (isSeries) "name" else "title").ifBlank { return@mapNotNull null }, date.take(4),
                    o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w342" + it },
                )
            }
            .take(16)
        synchronized(recs) { recs[k] = parts }
        return parts
    }

    private const val API = "https://api.themoviedb.org/3"
    private const val IMAGES = "https://image.tmdb.org/t/p/"
    // The most recent few hundred (Films & TV's big panel looks up each poster you stop on).
    private val cache = object : LinkedHashMap<String, Info?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Info?>?) = size > 400
    }

    private val bracketTag = Regex("^\\s*[|\\[(][A-Za-z0-9 +]{1,8}[|\\])]\\s*[-:|]?\\s*")
    private val plainTag = Regex("^[A-Z]{2,3}\\s*[-:|]\\s+")
    private val yearInBrackets = Regex("[(\\[]\\s*((?:19|20)\\d{2})\\s*[)\\]]")
    private val yearAtEnd = Regex("\\s[-–]?\\s*((?:19|20)\\d{2})$")
    private val qualityWords = Regex(
        "\\b(4k|uhd|fhd|hd|sd|hdr|hevc|h\\.?265|x265|1080p|720p|2160p|multi[- ]?subs?|multi|vostfr|vost|dubbed|subbed)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val emptyBrackets = Regex("[(\\[]\\s*[)\\]]")
    private val spaces = Regex("\\s+")

    /** "EN - The Matrix (1999) 4K" → ("The Matrix", 1999). */
    fun cleanTitle(raw: String): Pair<String, Int?> {
        var s = raw.trim()
        var guard = 0
        while (guard++ < 4) {
            val before = s
            s = s.replace(bracketTag, "").replace(plainTag, "")
            if (s == before) break
        }
        var year: Int? = null
        yearInBrackets.find(s)?.let { m ->
            year = m.groupValues[1].toInt()
            s = s.removeRange(m.range)
        }
        s = s.replace(qualityWords, " ").replace(emptyBrackets, " ")
        if (year == null) {
            yearAtEnd.find(s.trim())?.let { m ->
                year = m.groupValues[1].toInt()
                s = s.trim().removeRange(m.range)
            }
        }
        s = s.replace(spaces, " ").trim().trim('-', '–', ':', '|', ' ')
        return s to year
    }

    /** Looks a film or series up by its (messy) IPTV name. Returns null when nothing matches. Blocking. */
    fun lookup(apiKey: String, name: String, isSeries: Boolean, preferRecent: Boolean = false): Info? {
        val cacheKey = (if (isSeries) "tv:" else "film:") + (if (preferRecent) "new:" else "") + name
        synchronized(cache) { if (cache.containsKey(cacheKey)) return cache[cacheKey] }
        val (title, year) = cleanTitle(name)
        if (title.isEmpty()) return null
        val kind = if (isSeries) "tv" else "movie"
        val q = URLEncoder.encode(title, "UTF-8")
        // primary_release_year: the year it first came out, not any re-release ("Oldboy" 2003 was
        // re-released in 2013, so "year=2013" found it instead of the 2013 remake).
        val yearParam = year?.let { if (isSeries) "&first_air_date_year=$it" else "&primary_release_year=$it" } ?: ""
        var results = get(apiKey, "$API/search/$kind?query=$q$yearParam&language=en-GB").optJSONArray("results")
        // A wrong year in the name is common – try again without it.
        if ((results == null || results.length() == 0) && year != null) {
            results = get(apiKey, "$API/search/$kind?query=$q&language=en-GB").optJSONArray("results")
        }
        val id = results?.let { (if (preferRecent) newestMatch(it, title, isSeries) else null) ?: bestMatch(it, title, isSeries, year) }?.optLong("id")?.takeIf { it > 0 }
        val info = id?.let { details(apiKey, kind, it) }
        synchronized(cache) { cache[cacheKey] = info }
        return info
    }

    /**
     * The search result that is really [title]: one with exactly that name (the most popular if
     * several), else the most popular of the top few whose name contains it or is contained in it
     * ("Dr. Seuss' The Grinch" is the 2018 film, not "The Grinch Musical!"), else TMDB's first.
     */
    internal fun bestMatch(results: org.json.JSONArray, title: String, isSeries: Boolean, year: Int? = null): JSONObject? {
        fun n(s: String) = com.titanejstudios.tuner.data.PlainText.letters(s)
        val want = n(title)
        val top = (0 until minOf(6, results.length())).mapNotNull { results.optJSONObject(it) }
        if (top.isEmpty() || want.isEmpty()) return top.firstOrNull()
        fun names(o: JSONObject) = listOf(o.optString(if (isSeries) "name" else "title"), o.optString(if (isSeries) "original_name" else "original_title")).map { n(it) }.filter { it.isNotEmpty() }
        // Several with the name (a remake): the one from the year in your provider's title, if it says.
        fun fromYear(list: List<JSONObject>): List<JSONObject> {
            val y = year ?: return list
            val dateKey = if (isSeries) "first_air_date" else "release_date"
            return list.filter { o -> o.optString(dateKey).take(4).toIntOrNull()?.let { kotlin.math.abs(it - y) <= 1 } == true }.ifEmpty { list }
        }
        val exact = top.filter { o -> names(o).any { it == want } }
        if (exact.isNotEmpty()) return fromYear(exact).maxByOrNull { it.optDouble("popularity", 0.0) }
        val close = top.filter { o -> names(o).any { it.contains(want) || want.contains(it) } }
        return fromYear(close).maxByOrNull { it.optDouble("popularity", 0.0) } ?: top.first()
    }

    /**
     * For a chart (what's on now): of the results called exactly [title], the newest – if it came out
     * in the last three years. "Pride and Prejudice" in this week's Top 10 is the 2026 series, not
     * the better-known 1995 one. It has to be reasonably well known next to the others of that name,
     * as anything in a chart is: "Nativity" at Christmas is the 2009 film, not a little-seen 2023
     * documentary. Null when there's no such recent one (then [bestMatch] picks).
     */
    internal fun newestMatch(results: org.json.JSONArray, title: String, isSeries: Boolean, nowYear: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)): JSONObject? {
        fun n(s: String) = com.titanejstudios.tuner.data.PlainText.letters(s)
        val want = n(title)
        if (want.isEmpty()) return null
        val dateKey = if (isSeries) "first_air_date" else "release_date"
        val named = (0 until minOf(10, results.length())).mapNotNull { results.optJSONObject(it) }
            .filter { o -> listOf(o.optString(if (isSeries) "name" else "title"), o.optString(if (isSeries) "original_name" else "original_title")).any { n(it) == want } }
        val best = named.maxOfOrNull { it.optDouble("popularity", 0.0) } ?: return null
        return named
            .filter { (it.optString(dateKey).take(4).toIntOrNull() ?: 0) in (nowYear - 3)..nowYear }
            .filter { it.optDouble("popularity", 0.0) >= best / 4 }
            .maxByOrNull { it.optString(dateKey) }
    }

    private fun details(apiKey: String, kind: String, id: Long): Info {
        val o = get(apiKey, "$API/$kind/$id?append_to_response=credits,videos,external_ids,release_dates,content_ratings,images&include_image_language=en,null&language=en-GB")
        val date = o.optString("release_date").ifEmpty { o.optString("first_air_date") }
        val runtime = o.optInt("runtime", 0).takeIf { it > 0 }
            ?: o.optJSONArray("episode_run_time")?.optInt(0, 0)?.takeIf { it > 0 }
        val genres = o.optJSONArray("genres")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty()
        val cast = o.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
            (0 until minOf(6, a.length())).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
        }.orEmpty()
        var trailer: String? = null
        o.optJSONObject("videos")?.optJSONArray("results")?.let { a ->
            for (i in 0 until a.length()) {
                val v = a.optJSONObject(i) ?: continue
                if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                    trailer = v.optString("key").takeIf { it.isNotBlank() }
                    if (trailer != null) break
                }
            }
        }
        return Info(
            title = o.optString("title").ifEmpty { o.optString("name") },
            year = date.take(4).takeIf { it.length == 4 },
            overview = o.optString("overview").takeIf { it.isNotBlank() },
            rating = o.optDouble("vote_average", 0.0).takeIf { it > 0.0 },
            runtimeMinutes = runtime,
            poster = o.optString("poster_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w500" + it },
            backdrop = o.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { IMAGES + "w1280" + it },
            genres = genres,
            cast = cast,
            trailerKey = trailer,
            imdbId = (o.optString("imdb_id").takeIf { it.startsWith("tt") } ?: o.optJSONObject("external_ids")?.optString("imdb_id"))?.takeIf { it.startsWith("tt") },
            votes = o.optInt("vote_count", 0),
            certificate = certificateOf(o),
            collectionId = o.optJSONObject("belongs_to_collection")?.optLong("id")?.takeIf { it > 0 },
            collectionName = o.optJSONObject("belongs_to_collection")?.optString("name")?.takeIf { it.isNotBlank() },
            castIds = o.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
                (0 until minOf(8, a.length())).mapNotNull { i -> a.optJSONObject(i)?.let { c -> c.optLong("id") to c.optString("name") } }
                    .filter { it.first > 0 && it.second.isNotBlank() }
            }.orEmpty(),
            castPhotos = o.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
                (0 until minOf(8, a.length())).mapNotNull { i ->
                    val c = a.optJSONObject(i) ?: return@mapNotNull null
                    val path = c.optString("profile_path").takeIf { it.startsWith("/") } ?: return@mapNotNull null
                    c.optLong("id").takeIf { it > 0 }?.let { it to IMAGES + "w185" + path }
                }.toMap()
            }.orEmpty(),
            id = id,
            seasons = o.optInt("number_of_seasons", 0).takeIf { it > 0 },
            episodes = o.optInt("number_of_episodes", 0).takeIf { it > 0 },
            logo = logoOf(o),
        )
    }

    /** The English logo if there is one, else one with no words (PNGs only: the posters can't show SVG). */
    internal fun logoOf(o: JSONObject): String? {
        val a = o.optJSONObject("images")?.optJSONArray("logos") ?: return null
        val pngs = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("file_path").let { p -> p.startsWith("/") && p.endsWith(".png", true) } }
        val pick = pngs.firstOrNull { it.optString("iso_639_1") == "en" } ?: pngs.firstOrNull()
        return pick?.let { IMAGES + "w500" + it.optString("file_path") }
    }

    /** The UK age rating from a film's release dates or a show's content ratings (US one, translated, if no UK one). */
    private fun certificateOf(o: JSONObject): String? {
        val byCountry = HashMap<String, String>()
        o.optJSONObject("release_dates")?.optJSONArray("results")?.let { a ->
            for (i in 0 until a.length()) {
                val r = a.optJSONObject(i) ?: continue
                val dates = r.optJSONArray("release_dates") ?: continue
                for (j in 0 until dates.length()) {
                    val c = dates.optJSONObject(j)?.optString("certification")?.trim().orEmpty()
                    if (c.isNotEmpty()) {
                        byCountry.putIfAbsent(r.optString("iso_3166_1"), c)
                        break
                    }
                }
            }
        }
        o.optJSONObject("content_ratings")?.optJSONArray("results")?.let { a ->
            for (i in 0 until a.length()) {
                val r = a.optJSONObject(i) ?: continue
                val c = r.optString("rating").trim()
                if (c.isNotEmpty()) byCountry.putIfAbsent(r.optString("iso_3166_1"), c)
            }
        }
        byCountry["GB"]?.let { gb -> ukCertificate(gb)?.let { return it } }
        return ukCertificate(byCountry["US"])
    }

    /** Any age rating ("12A", "gb/15", "PG-13", "TV-MA"…) as a UK one: U, PG, 12, 15 or 18 (null if unknown). */
    fun ukCertificate(raw: String?): String? {
        val c = raw?.trim()?.uppercase()?.substringAfterLast('/')?.removePrefix("UK-") ?: return null
        return when (c) {
            "U", "UC" -> "U"
            "PG" -> "PG"
            "12", "12A" -> "12"
            "15" -> "15"
            "18", "R18" -> "18"
            "G", "TV-Y", "TV-G" -> "U"
            "TV-Y7", "TV-PG" -> "PG"
            "PG-13", "TV-14" -> "12"
            "R" -> "15"
            "NC-17", "TV-MA" -> "18"
            else -> null
        }
    }

    /** Accepts either kind of TMDB key: the short "API key" or the long "read access token". */
    private fun get(apiKey: String, url: String): JSONObject {
        val key = apiKey.trim()
        val bearer = key.length > 40
        val full = if (bearer) url else url + (if ('?' in url) "&" else "?") + "api_key=" + URLEncoder.encode(key, "UTF-8")
        val conn = (URL(full).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            if (bearer) setRequestProperty("Authorization", "Bearer $key")
        }
        // Read in full and closed (not disconnected), so the connection goes back to Android's pool
        // and is used again: a new secure connection per call left native memory behind, which
        // thousands of category lookups piled up until a 32-bit TV ran out (Sentry FLICKER-D/E/F).
        try {
            val code = conn.responseCode
            if (code == 401) throw IOException("TMDB didn't accept the key – check it in Settings")
            if (code != 200) throw IOException("TMDB said $code")
            return JSONObject(conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } catch (e: Exception) {
            runCatching { conn.errorStream?.close() }
            conn.disconnect()
            throw e
        }
    }

    /** TMDB's own score, labelled ("TMDB 7.1") so it isn't mistaken for IMDb's. */
    fun ratingText(r: Double?): String? = r?.takeIf { it > 0.0 }?.let { String.format(Locale.UK, "TMDB %.1f", it) }

    /** One film or show in this week's trending list. */
    class Trend(
        val rank: Int,
        val title: String,
        val year: String?,
        val isTv: Boolean,
        val overview: String?,
        val rating: Double?,
        val backdrop: String?,
        val poster: String?,
    )

    /**
     * What's trending this week, most popular first (TMDB's top 20): films and TV together
     * ([kind] "all"), or just one of them ("movie" / "tv").
     */
    fun trending(apiKey: String, kind: String = "all"): List<Trend> =
        get(apiKey, "$API/trending/$kind/week?language=en-GB").optJSONArray("results")?.let { trends(it, kind) }.orEmpty()

    internal fun trends(arr: org.json.JSONArray, kind: String): List<Trend> {
        val out = ArrayList<Trend>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val type = if (kind == "all") r.optString("media_type") else kind
            if (type != "movie" && type != "tv") continue
            val tv = type == "tv"
            val title = if (tv) r.optString("name") else r.optString("title")
            if (title.isBlank()) continue
            val date = if (tv) r.optString("first_air_date") else r.optString("release_date")
            out += Trend(
                rank = out.size + 1,
                title = title,
                year = date.take(4).takeIf { it.length == 4 },
                isTv = tv,
                overview = r.optString("overview").takeIf { it.isNotBlank() },
                rating = r.optDouble("vote_average", 0.0).takeIf { it > 0.0 },
                backdrop = r.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }?.let { IMAGES + "w780" + it },
                poster = r.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }?.let { IMAGES + "w342" + it },
            )
        }
        return out
    }

    // ---------------- Facts for Flicker's own categories ----------------

    /**
     * Genres, language, votes and year for a (messy) IPTV name, from one search (two if the year in
     * the name is wrong) – no details call. Null when TMDB has nothing; throws when TMDB can't be reached.
     */
    fun facts(apiKey: String, name: String, isSeries: Boolean): com.titanejstudios.tuner.data.TitleFacts? {
        val (title, year) = cleanTitle(name)
        if (title.isEmpty()) return null
        val kind = if (isSeries) "tv" else "movie"
        val q = URLEncoder.encode(title, "UTF-8")
        // primary_release_year: the year it first came out, not any re-release ("Oldboy" 2003 was
        // re-released in 2013, so "year=2013" found it instead of the 2013 remake).
        val yearParam = year?.let { if (isSeries) "&first_air_date_year=$it" else "&primary_release_year=$it" } ?: ""
        var results = get(apiKey, "$API/search/$kind?query=$q$yearParam&language=en-GB").optJSONArray("results")
        if ((results == null || results.length() == 0) && year != null) {
            results = get(apiKey, "$API/search/$kind?query=$q&language=en-GB").optJSONArray("results")
        }
        val r = results?.let { bestMatch(it, title, isSeries, year) } ?: return null
        return factsOf(r, isSeries)
    }

    internal fun factsOf(r: JSONObject, isSeries: Boolean): com.titanejstudios.tuner.data.TitleFacts {
        val ids = r.optJSONArray("genre_ids")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
        val date = r.optString(if (isSeries) "first_air_date" else "release_date")
        return com.titanejstudios.tuner.data.TitleFacts(
            genres = com.titanejstudios.tuner.data.SmartCategories.tmdbGenres(ids),
            lang = r.optString("original_language").takeIf { it.isNotBlank() && it != "null" },
            votes = r.optInt("vote_count", 0),
            score = r.optDouble("vote_average", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            year = date.take(4).toIntOrNull(),
        )
    }

    /** TMDB's keyword id for a word ("christmas"), or null. */
    fun keywordId(apiKey: String, word: String): Long? {
        val arr = get(apiKey, "$API/search/keyword?query=" + URLEncoder.encode(word, "UTF-8")).optJSONArray("results") ?: return null
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        return (all.firstOrNull { it.optString("name").equals(word, ignoreCase = true) } ?: all.firstOrNull())?.optLong("id")?.takeIf { it > 0 }
    }

    /** The most popular films (or shows) with a keyword: (title, year) – [pages] of 20. */
    fun withKeyword(apiKey: String, keywordId: Long, isSeries: Boolean, pages: Int = 15): List<Pair<String, Int?>> {
        val kind = if (isSeries) "tv" else "movie"
        val out = ArrayList<Pair<String, Int?>>()
        for (page in 1..pages) {
            val o = get(apiKey, "$API/discover/$kind?with_keywords=$keywordId&sort_by=popularity.desc&page=$page&language=en-GB")
            val arr = o.optJSONArray("results") ?: break
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                val t = r.optString(if (isSeries) "name" else "title").takeIf { it.isNotBlank() } ?: continue
                out += t to r.optString(if (isSeries) "first_air_date" else "release_date").take(4).toIntOrNull()
            }
            if (page >= o.optInt("total_pages", 1)) break
        }
        return out
    }
}
