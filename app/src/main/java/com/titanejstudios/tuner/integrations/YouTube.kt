package com.titanejstudios.tuner.integrations

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * The YouTube Data API: searching, and the latest uploads from the channels you subscribe to.
 * Search uses your API key (or your sign-in); subscriptions need you signed in to YouTube.
 * Videos themselves play in YouTube's own embedded player (see YouTubeScreen).
 */
object YouTube {
    class Video(
        val id: String,
        val title: String,
        val channel: String,
        val thumb: String?,
        val publishedAt: Long,
        /** The uploader's channel (for "more from channels you watch"). */
        val channelId: String? = null,
        /** Length in seconds (0 = not known yet). */
        val seconds: Int = 0,
        /** "live" or "upcoming" (a premiere or scheduled stream), else null. */
        val live: String? = null,
        /** Views (0 = not known). */
        val views: Long = 0L,
        /** YouTube's category ("10" is music), or null when it's not known. */
        val kind: String? = null,
    ) {
        fun with(seconds: Int, live: String?) = Video(id, title, channel, thumb, publishedAt, channelId, seconds, live, views, kind)
        fun withViews(n: Long) = Video(id, title, channel, thumb, publishedAt, channelId, seconds, live, n, kind)
        fun withKind(k: String?) = if (k == kind) this else Video(id, title, channel, thumb, publishedAt, channelId, seconds, live, views, k)
    }

    /** One video's page: its description, views and likes. */
    class Details(val video: Video, val description: String, val views: Long, val likes: Long)

    /** "1.2M views" / "3.4K views" / "512 views". */
    fun viewsLabel(n: Long): String = when {
        n <= 0 -> ""
        n >= 1_000_000_000 -> String.format(Locale.UK, "%.1fB views", n / 1e9).replace(".0B", "B")
        n >= 1_000_000 -> String.format(Locale.UK, "%.1fM views", n / 1e6).replace(".0M", "M")
        n >= 1_000 -> String.format(Locale.UK, "%.1fK views", n / 1e3).replace(".0K", "K")
        else -> "$n views"
    }

    /** Topics for the trending row: YouTube's own video categories. */
    val TOPICS = listOf("" to "Everything", "10" to "Music", "20" to "Gaming", "17" to "Sport", "23" to "Comedy", "24" to "Entertainment", "25" to "News", "28" to "Science & tech")

    /** One of your own playlists. */
    class Playlist(val id: String, val title: String, val thumb: String?, val count: Int)

    /** A chapter in a video (from the timestamps in its description). */
    class Chapter(val start: Float, val title: String)

    /** A part of a video SponsorBlock says can be skipped ("sponsor", "selfpromo", "interaction"). */
    class Segment(val start: Float, val end: Float, val category: String)

    /** Seeing your subscriptions, likes and playlists. */
    const val SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
    /** The same, and liking videos and subscribing (sign-ins from before v6.47 only have [SCOPE]). */
    const val SCOPE_CHANGE = "https://www.googleapis.com/auth/youtube"

    /** A sign-in with these permissions can like and subscribe. */
    fun canChange(scopes: String?): Boolean = scopes.orEmpty().split(' ').any { it == SCOPE_CHANGE }

    /** Google wants a fresh sign-in before Flicker can like or subscribe. */
    class NeedsPermission : Exception("Sign in to YouTube again to like and subscribe")

    /** Somebody's comment under a video. */
    class Comment(val author: String, val text: String, val likes: Long, val at: Long, val replies: Int)

    /** The top comments on a video (empty when they're turned off). Needs the API key. 1 unit. */
    fun comments(id: String, apiKey: String): List<Comment> {
        val o = try {
            get("$API/commentThreads?part=snippet&order=relevance&maxResults=20&textFormat=plainText&videoId=$id", apiKey, null)
        } catch (e: IllegalStateException) {
            if ("disabled comments" in e.message.orEmpty().lowercase()) return emptyList()
            throw e
        }
        return parseComments(o)
    }

    internal fun parseComments(o: JSONObject): List<Comment> {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val thread = items.optJSONObject(i)?.optJSONObject("snippet") ?: return@mapNotNull null
            val c = thread.optJSONObject("topLevelComment")?.optJSONObject("snippet") ?: return@mapNotNull null
            val text = c.optString("textDisplay").trim().ifEmpty { return@mapNotNull null }
            Comment(
                c.optString("authorDisplayName").removePrefix("@"), text, c.optLong("likeCount"),
                runCatching { iso.parse(c.optString("publishedAt").take(19))?.time }.getOrNull() ?: 0L, thread.optInt("totalReplyCount"),
            )
        }
    }

    // ---------------- Liking and subscribing (needs SCOPE_CHANGE; 50 units each) ----------------

    /** You've liked this video. 1 unit. */
    fun isLiked(id: String, access: String): Boolean =
        get("$API/videos/getRating?id=$id", null, access).optJSONArray("items")?.optJSONObject(0)?.optString("rating") == "like"

    fun like(id: String, on: Boolean, access: String) {
        send("POST", "$API/videos/rate?id=$id&rating=" + if (on) "like" else "none", null, access)
    }

    /** Your subscription to a channel (its own id, for unsubscribing), or null. 1 unit. */
    fun subscriptionTo(channelId: String, access: String): String? =
        get("$API/subscriptions?part=id&mine=true&forChannelId=$channelId", null, access).optJSONArray("items")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }

    fun subscribe(channelId: String, access: String): String? =
        send("POST", "$API/subscriptions?part=snippet", subscribeBody(channelId), access)?.optString("id")?.takeIf { it.isNotBlank() }

    internal fun subscribeBody(channelId: String): JSONObject =
        JSONObject().put("snippet", JSONObject().put("resourceId", JSONObject().put("kind", "youtube#channel").put("channelId", channelId)))

    fun unsubscribe(subscriptionId: String, access: String) {
        send("DELETE", "$API/subscriptions?id=" + URLEncoder.encode(subscriptionId, "UTF-8"), null, access)
    }

    private fun send(method: String, url: String, body: JSONObject?, access: String): JSONObject? {
        if (YouTubeBudget.isOut()) throw IllegalStateException(YouTubeBudget.USED_UP)
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $access")
        }
        try {
            if (method == "POST") {
                val bytes = body?.toString().orEmpty().toByteArray()
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            YouTubeBudget.spent(YouTubeBudget.cost(url, method))
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code == 401) throw GoogleDrive.Unauthorised()
            if (code == 403 && "insufficient" in text.lowercase()) throw NeedsPermission()
            if (code == 403 && "quota" in text.lowercase()) {
                YouTubeBudget.ranOut()
                throw IllegalStateException(YouTubeBudget.USED_UP)
            }
            if (code !in 200..299) throw IllegalStateException(runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull() ?: "YouTube said $code")
            return if (text.isBlank()) null else JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    /**
     * What to offer after a video: one from its channel first, then two like it for each further one
     * from the channel, then your recommendations. No repeats.
     */
    fun upNextMix(channel: List<Video>, related: List<Video>, recommended: List<Video>, max: Int = 12): List<Video> {
        val out = ArrayList<Video>()
        var c = 0
        var r = 0
        while (c < channel.size || r < related.size) {
            if (c < channel.size) out += channel[c++]
            repeat(2) { if (r < related.size) out += related[r++] }
        }
        return (out + recommended).distinctBy { it.id }.take(max)
    }

    /** The videos to base "Because you watched…" on: the last [max] properly watched, each from a different channel. */
    fun becauseOf(watched: List<Video>, max: Int = 2): List<Video> =
        watched.filter { it.live == null && keyWords(it.title).isNotBlank() }.distinctBy { it.channelId ?: it.channel }.take(max)
    const val NO_YOUTUBE = "Google didn't give Flicker the YouTube permission – the YouTube box was probably left unticked. " +
        "Sign in again and tick it (or press Select all) on Google's page."

    private const val API = "https://www.googleapis.com/youtube/v3"

    /**
     * Videos matching [query] (only ones allowed to play in other apps). 100 of the 10,000 daily units.
     * [filter]: "" any, "long" over 20 minutes, "live" live now, "week" from the last 7 days,
     * "month" from the last 30 days. The same search within a few hours is answered from what was
     * found last time, free (see YouTubeBudget); [fresh] asks YouTube again anyway. [local]: UK
     * videos in English first (for browsing a category, which has no words to go on).
     */
    fun search(query: String, apiKey: String?, access: String?, strict: Boolean = false, filter: String = "", channelId: String? = null, order: String? = null, category: String? = null, max: Int = 30, fresh: Boolean = false, local: Boolean = false): List<Video> {
        val key = YouTubeBudget.key(query, strict, filter, channelId, order, category, max, if (local) "gb" else "")
        if (!fresh) YouTubeBudget.cached(key)?.let { return it }
        return searchYouTube(query, apiKey, access, strict, filter, channelId, order, category, max, local).also { YouTubeBudget.remember(key, it) }
    }

    /** A search already kept from the last few hours (nothing is asked of YouTube), or null. */
    fun searchKept(query: String, strict: Boolean = false, filter: String = "", channelId: String? = null, order: String? = null, category: String? = null, max: Int = 30, local: Boolean = false): List<Video>? =
        YouTubeBudget.cached(YouTubeBudget.key(query, strict, filter, channelId, order, category, max, if (local) "gb" else ""))

    private fun searchYouTube(query: String, apiKey: String?, access: String?, strict: Boolean, filter: String, channelId: String?, order: String?, category: String?, max: Int, local: Boolean): List<Video> {
        val q = URLEncoder.encode(query, "UTF-8")
        val safe = if (strict) "strict" else "moderate"
        val extra = when (filter) {
            "long" -> "&videoDuration=long"
            "live" -> "&eventType=live"
            "week" -> "&publishedAfter=" + URLEncoder.encode(isoTime(System.currentTimeMillis() - 7 * 86_400_000L), "UTF-8")
            "month" -> "&publishedAfter=" + URLEncoder.encode(isoTime(System.currentTimeMillis() - 30 * 86_400_000L), "UTF-8")
            else -> ""
        } + (channelId?.let { "&channelId=$it" } ?: "") + (order?.let { "&order=$it" } ?: "") + (category?.let { "&videoCategoryId=$it" } ?: "") +
            (if (local) "&regionCode=GB&relevanceLanguage=en" else "")
        val o = get("$API/search?part=snippet&type=video&videoEmbeddable=true&safeSearch=$safe&maxResults=$max&q=$q$extra", apiKey, access)
        val items = o.optJSONArray("items") ?: return emptyList()
        val found = (0 until items.length()).mapNotNull { i ->
            val it = items.optJSONObject(i) ?: return@mapNotNull null
            val id = it.optJSONObject("id")?.optString("videoId")?.takeIf { v -> v.isNotBlank() } ?: return@mapNotNull null
            video(id, it.optJSONObject("snippet"))
        }
        return withoutShorts(found.distinctBy { it.id }, apiKey, access)
    }

    /** What a video's about: its category, its uploader's tags, and its topics ("Pop music"). */
    class About(val kind: String?, val tags: List<String>, val topics: List<String>)

    /** 1 unit. */
    fun about(id: String, apiKey: String?, access: String?): About? {
        val it = get("$API/videos?part=snippet,topicDetails&id=$id", apiKey, access).optJSONArray("items")?.optJSONObject(0) ?: return null
        val sn = it.optJSONObject("snippet")
        fun list(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { i -> a.optString(i) }.filter { s -> s.isNotBlank() }
        return About(
            sn?.optString("categoryId")?.takeIf { c -> c.isNotBlank() }, list(sn?.optJSONArray("tags")),
            // Wikipedia pages: ".../wiki/Pop_music".
            list(it.optJSONObject("topicDetails")?.optJSONArray("topicCategories")).map { u -> u.substringAfterLast('/').replace('_', ' ') },
        )
    }

    /** [list] with the kinds that aren't known yet filled in (1 unit per 50; as it was if YouTube can't say). */
    fun withKinds(list: List<Video>, apiKey: String?, access: String?): List<Video> {
        val kinds = HashMap<String, String>()
        for (batch in list.filter { it.kind == null }.chunked(50)) {
            val items = runCatching { get("$API/videos?part=snippet&id=" + batch.joinToString(",") { it.id }, apiKey, access) }.getOrNull()?.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) items.optJSONObject(i)?.let { o -> o.optJSONObject("snippet")?.optString("categoryId")?.takeIf { it.isNotBlank() }?.let { kinds[o.optString("id")] = it } }
        }
        return if (kinds.isEmpty()) list else list.map { v -> kinds[v.id]?.let { v.withKind(it) } ?: v }
    }

    /**
     * Drops YouTube Shorts: upright videos of 3 minutes or less (and anything titled #shorts).
     * One unit per 50 videos. If YouTube can't say, everything's kept.
     */
    fun withoutShorts(list: List<Video>, apiKey: String?, access: String?): List<Video> {
        val tagged = list.filterNot { "#short" in it.title.lowercase() }
        val shorts = HashSet<String>()
        val info = HashMap<String, Triple<Int, String?, String?>>()
        for (batch in tagged.chunked(50)) {
            val o = runCatching {
                get("$API/videos?part=contentDetails,player,snippet&maxWidth=480&id=" + batch.joinToString(",") { it.id }, apiKey, access)
            }.getOrNull() ?: continue
            val items = o.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val v = items.optJSONObject(i) ?: continue
                val seconds = seconds(v.optJSONObject("contentDetails")?.optString("duration").orEmpty())
                val player = v.optJSONObject("player")
                val w = player?.optInt("embedWidth") ?: 0
                val h = player?.optInt("embedHeight") ?: 0
                if (seconds in 1..180 && h > w && w > 0) shorts += v.optString("id")
                val live = v.optJSONObject("snippet")?.optString("liveBroadcastContent")?.takeIf { it == "live" || it == "upcoming" }
                info[v.optString("id")] = Triple(seconds, live, v.optJSONObject("snippet")?.optString("categoryId")?.takeIf { it.isNotBlank() })
            }
        }
        // Lengths and LIVE badges for the tiles, while we're asking.
        return tagged.filterNot { it.id in shorts }.map { v -> info[v.id]?.let { (sec, live, kind) -> v.with(sec, live).withKind(kind ?: v.kind) } ?: v }
    }

    /** Videos you've liked (signed in). 1 unit. */
    fun liked(access: String): List<Video> {
        val o = get("$API/videos?part=snippet,contentDetails&myRating=like&maxResults=50", null, access)
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.optJSONObject(i) ?: return@mapNotNull null
            val id = it.optString("id").takeIf { v -> v.isNotBlank() } ?: return@mapNotNull null
            video(id, it.optJSONObject("snippet"))?.with(seconds(it.optJSONObject("contentDetails")?.optString("duration").orEmpty()), null)
        }.filterNot { it.seconds in 1..60 }.distinctBy { it.id }
    }

    /** Your own playlists (signed in). 1 unit. */
    fun myPlaylists(access: String): List<Playlist> =
        playlistsFrom(get("$API/playlists?part=snippet,contentDetails&mine=true&maxResults=50", null, access))

    /** A channel's own playlists (its Playlists tab). 1 unit. */
    fun channelPlaylists(channelId: String, apiKey: String?, access: String?): List<Playlist> =
        playlistsFrom(get("$API/playlists?part=snippet,contentDetails&channelId=$channelId&maxResults=50", apiKey, access))

    fun playlistsToJson(list: List<Playlist>): String {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("img", it.thumb).put("n", it.count)) }
        return a.toString()
    }

    fun playlistsFromJson(json: String?): List<Playlist> = runCatching {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Playlist(o.getString("id"), o.optString("t"), o.optString("img").takeIf { it.isNotBlank() && it != "null" }, o.optInt("n"))
        }
    }.getOrDefault(emptyList())

    private fun playlistsFrom(o: JSONObject): List<Playlist> {
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.optJSONObject(i) ?: return@mapNotNull null
            val sn = it.optJSONObject("snippet") ?: return@mapNotNull null
            val thumbs = sn.optJSONObject("thumbnails")
            val thumb = listOf("high", "medium", "standard", "default").firstNotNullOfOrNull { k -> thumbs?.optJSONObject(k)?.optString("url")?.takeIf { u -> u.isNotBlank() } }
            Playlist(it.optString("id"), unescape(sn.optString("title")), thumb, it.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0)
        }.filter { it.id.isNotBlank() && it.count > 0 }
    }

    /** The videos in a playlist, in its order (up to 50). */
    fun playlistVideos(playlistId: String, apiKey: String?, access: String?): List<Video> {
        val o = get("$API/playlistItems?part=snippet&maxResults=50&playlistId=$playlistId", apiKey, access)
        val items = o.optJSONArray("items") ?: return emptyList()
        val list = (0 until items.length()).mapNotNull { i ->
            val sn = items.optJSONObject(i)?.optJSONObject("snippet") ?: return@mapNotNull null
            val id = sn.optJSONObject("resourceId")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            video(id, sn)
        }
        return withoutShorts(list.distinctBy { it.id }, apiKey, access)
    }

    /** One page of a channel's uploads, and where the next page is (null at the end). */
    class Page(val videos: List<Video>, val playlistId: String, val next: String?)

    /**
     * A page of a channel's uploads, newest first: 50 at a time, about 2 units a page. The first
     * page finds which uploads list the channel has (without Shorts if it can); the rest follow on.
     */
    fun uploadsPage(channelId: String, playlistId: String?, pageToken: String?, apiKey: String?, access: String?): Page {
        val tok = pageToken?.let { "&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""
        val tries = playlistId?.let { listOf(it) } ?: listOf("UULF" + channelId.drop(2), "UU" + channelId.drop(2))
        var last: Throwable? = null
        for (pl in tries) {
            val o = runCatching { get("$API/playlistItems?part=snippet&maxResults=50&playlistId=$pl$tok", apiKey, access) }
                .onFailure { last = it }.getOrNull() ?: continue
            val items = o.optJSONArray("items") ?: JSONArray()
            val list = (0 until items.length()).mapNotNull { i ->
                val sn = items.optJSONObject(i)?.optJSONObject("snippet") ?: return@mapNotNull null
                val id = sn.optJSONObject("resourceId")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                video(id, sn)
            }
            val next = o.optString("nextPageToken").takeIf { it.isNotBlank() }
            return Page(withoutShorts(list.distinctBy { it.id }, apiKey, access), pl, next)
        }
        throw last ?: java.io.IOException("Couldn't load this channel")
    }

    /** A channel's videos: newest (about 1 unit) or most popular (a search, 100 units). */
    fun channelVideos(channelId: String, popular: Boolean, apiKey: String?, access: String?, strict: Boolean): List<Video> =
        if (popular) search("", apiKey, access, strict, channelId = channelId, order = "viewCount")
        else uploads(listOf(channelId), 30, apiKey, access)

    /** One video's details: its description (for chapters) and uploader. 1 unit. */
    fun videoInfo(id: String, apiKey: String?, access: String?): Pair<Video?, String> {
        val o = get("$API/videos?part=snippet,contentDetails&id=$id", apiKey, access)
        val it = o.optJSONArray("items")?.optJSONObject(0) ?: return null to ""
        val sn = it.optJSONObject("snippet")
        val v = video(id, sn)?.with(seconds(it.optJSONObject("contentDetails")?.optString("duration").orEmpty()), sn?.optString("liveBroadcastContent")?.takeIf { l -> l == "live" || l == "upcoming" })
        return v to (sn?.optString("description") ?: "")
    }

    /** What's trending in [region] (optionally one topic). No Shorts. 1 unit. */
    fun trending(categoryId: String, apiKey: String?, access: String?, region: String = "GB"): List<Video> {
        val cat = if (categoryId.isBlank()) "" else "&videoCategoryId=$categoryId"
        val o = get("$API/videos?part=snippet,contentDetails,statistics&chart=mostPopular&regionCode=$region&maxResults=40$cat", apiKey, access)
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.optJSONObject(i) ?: return@mapNotNull null
            val id = it.optString("id").takeIf { v -> v.isNotBlank() } ?: return@mapNotNull null
            val sec = seconds(it.optJSONObject("contentDetails")?.optString("duration").orEmpty())
            if (sec in 1..60) return@mapNotNull null
            val sn = it.optJSONObject("snippet")
            video(id, sn)?.with(sec, null)?.withViews(it.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: 0L)
                ?.withKind(sn?.optString("categoryId")?.takeIf { k -> k.isNotBlank() } ?: categoryId.takeIf { k -> k.isNotBlank() })
        }.filterNot { "#short" in it.title.lowercase() }
    }

    /** A video's page: description, views, likes. 1 unit. */
    fun details(id: String, apiKey: String?, access: String?): Details? {
        val o = get("$API/videos?part=snippet,contentDetails,statistics&id=$id", apiKey, access)
        val it = o.optJSONArray("items")?.optJSONObject(0) ?: return null
        val sn = it.optJSONObject("snippet")
        val st = it.optJSONObject("statistics")
        val views = st?.optString("viewCount")?.toLongOrNull() ?: 0L
        val v = video(id, sn)?.with(seconds(it.optJSONObject("contentDetails")?.optString("duration").orEmpty()), sn?.optString("liveBroadcastContent")?.takeIf { l -> l == "live" || l == "upcoming" })
            ?.withViews(views) ?: return null
        return Details(v, sn?.optString("description").orEmpty(), views, st?.optString("likeCount")?.toLongOrNull() ?: 0L)
    }

    /** The channels you subscribe to, with their pictures (signed in). 1 unit per 50. */
    fun mySubscriptions(access: String, max: Int = 40): List<Channel> {
        val out = ArrayList<Channel>()
        var page: String? = null
        do {
            val o = get("$API/subscriptions?part=snippet&mine=true&maxResults=50&order=relevance" + (page?.let { "&pageToken=$it" } ?: ""), null, access)
            o.optJSONArray("items")?.let { a ->
                for (i in 0 until a.length()) {
                    val sn = a.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                    val id = sn.optJSONObject("resourceId")?.optString("channelId")?.takeIf { it.startsWith("UC") } ?: continue
                    val thumbs = sn.optJSONObject("thumbnails")
                    val thumb = listOf("medium", "high", "default").firstNotNullOfOrNull { k -> thumbs?.optJSONObject(k)?.optString("url")?.takeIf { u -> u.isNotBlank() } }
                    out += Channel(id, unescape(sn.optString("title")), thumb)
                }
            }
            page = o.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (page != null && out.size < max)
        return out.distinctBy { it.id }.take(max)
    }

    /**
     * Streams live right now on [channelIds] (from each channel's live-streams list, "UULV…").
     * About 1 unit per channel, plus 1 per 50 to check which are on now.
     */
    fun liveNow(channelIds: List<String>, apiKey: String?, access: String?): List<Video> {
        val found = ArrayList<Video>()
        for (ch in channelIds) {
            val o = runCatching { get("$API/playlistItems?part=snippet&maxResults=2&playlistId=UULV${ch.drop(2)}", apiKey, access) }.getOrNull() ?: continue
            val items = o.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val sn = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                val id = sn.optJSONObject("resourceId")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: continue
                video(id, sn)?.let { found += it }
            }
        }
        val live = HashSet<String>()
        for (batch in found.distinctBy { it.id }.chunked(50)) {
            val o = runCatching { get("$API/videos?part=snippet&id=" + batch.joinToString(",") { it.id }, apiKey, access) }.getOrNull() ?: continue
            val items = o.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val v = items.optJSONObject(i) ?: continue
                if (v.optJSONObject("snippet")?.optString("liveBroadcastContent") == "live") live += v.optString("id")
            }
        }
        return found.filter { it.id in live }.distinctBy { it.id }.map { it.with(0, "live") }
    }

    /** What people search for, starting with [q] (Google's search suggestions for YouTube). */
    fun suggestions(q: String): List<String> {
        if (q.isBlank()) return emptyList()
        val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=en-GB&q=" + URLEncoder.encode(q, "UTF-8")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
        }
        try {
            if (c.responseCode != 200) return emptyList()
            return parseSuggestions(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            c.disconnect()
        }
    }

    /** ["q", ["one", "two", …]] → the list. */
    fun parseSuggestions(text: String): List<String> = runCatching {
        val a = JSONArray(text).getJSONArray(1)
        (0 until a.length()).map { a.getString(it) }.filter { it.isNotBlank() }.distinct().take(8)
    }.getOrDefault(emptyList())

    /** The words in a title worth searching on for "more like this" (no brackets, hashtags or filler). */
    fun keyWords(title: String): String {
        val filler = setOf("the", "a", "an", "and", "or", "of", "in", "on", "to", "for", "with", "my", "i", "is", "are", "you", "your", "official", "video", "full", "new", "vs", "ft", "feat", "episode", "ep", "part")
        return title.replace(Regex("[\\[(][^\\])]*[\\])]"), " ").replace(Regex("#\\S+"), " ")
            .split(Regex("[^\\p{L}\\p{N}']+")).filter { it.length > 1 && it.lowercase() !in filler }.take(5).joinToString(" ")
    }

    private val chapterLine = Regex("^\\s*[\\[(]?((?:\\d{1,2}:)?\\d{1,2}:\\d{2})[\\])]?\\s*[-–—:|]?\\s*(.+)$")

    /** Chapters from the "0:00 Intro / 2:15 …" lines in a description (YouTube's own rules: starts at 0:00, at least 3). */
    fun chapters(description: String): List<Chapter> {
        val out = ArrayList<Chapter>()
        for (line in description.lines()) {
            val m = chapterLine.find(line.trim()) ?: continue
            val parts = m.groupValues[1].split(':').map { it.toIntOrNull() ?: 0 }
            val t = parts.fold(0) { acc, p -> acc * 60 + p }.toFloat()
            val title = m.groupValues[2].trim().trimStart('-', '–', ':', '|').trim()
            if (title.isEmpty()) continue
            if (out.isNotEmpty() && t <= out.last().start) continue
            out += Chapter(t, title)
        }
        return if (out.size >= 3 && out.first().start == 0f) out else emptyList()
    }

    /** SponsorBlock (sponsor.ajay.app, free and public): sponsor reads, self-promotion and "please subscribe" bits. */
    fun sponsorSegments(id: String): List<Segment> {
        val cats = URLEncoder.encode("[\"sponsor\",\"selfpromo\",\"interaction\"]", "UTF-8")
        val c = (URL("https://sponsor.ajay.app/api/skipSegments?videoID=$id&categories=$cats").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
        }
        try {
            if (c.responseCode != 200) return emptyList()
            val a = JSONArray(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            return (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val seg = o.optJSONArray("segment") ?: return@mapNotNull null
                val s = seg.optDouble(0).toFloat()
                val e = seg.optDouble(1).toFloat()
                if (e - s < 1f) null else Segment(s, e, o.optString("category"))
            }.sortedBy { it.start }
        } finally {
            c.disconnect()
        }
    }

    private fun isoTime(t: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(java.util.Date(t))

    /** "PT1H2M3S" → 3723. */
    private fun seconds(iso: String): Int {
        val m = Regex("P(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").find(iso) ?: return 0
        val (d, h, mi, s) = m.destructured
        return (d.toIntOrNull() ?: 0) * 86_400 + (h.toIntOrNull() ?: 0) * 3_600 + (mi.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
    }

    /** The newest uploads from every channel you subscribe to, newest first. About 1 unit per channel. */
    fun subscriptionsFeed(access: String, perChannel: Int = 5, channels: Int = 80): Pair<List<Channel>, List<Video>> {
        val subs = mySubscriptions(access, channels)
        return subs to uploads(subs.map { it.id }, perChannel, null, access)
    }

    /** A YouTube channel (for a grown-up to approve for a kids' profile). */
    class Channel(val id: String, val title: String, val thumb: String?)

    /** The channel with this handle ("@Numberblocks"), or null. 1 unit. */
    fun channelByHandle(handle: String, apiKey: String?, access: String?): Channel? {
        val h = URLEncoder.encode(if (handle.startsWith("@")) handle else "@$handle", "UTF-8")
        val it = get("$API/channels?part=snippet&forHandle=$h", apiKey, access).optJSONArray("items")?.optJSONObject(0) ?: return null
        val id = it.optString("id").takeIf { v -> v.startsWith("UC") } ?: return null
        val sn = it.optJSONObject("snippet")
        val thumbs = sn?.optJSONObject("thumbnails")
        val thumb = listOf("medium", "high", "default").firstNotNullOfOrNull { k -> thumbs?.optJSONObject(k)?.optString("url")?.takeIf { u -> u.isNotBlank() } }
        return Channel(id, unescape(sn?.optString("title").orEmpty()), thumb)
    }

    /** Channels matching [query] (strict SafeSearch). 100 units. */
    fun searchChannels(query: String, apiKey: String?, access: String?): List<Channel> {
        val q = URLEncoder.encode(query, "UTF-8")
        val o = get("$API/search?part=snippet&type=channel&safeSearch=strict&maxResults=20&q=$q", apiKey, access)
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.optJSONObject(i) ?: return@mapNotNull null
            val id = it.optJSONObject("id")?.optString("channelId")?.takeIf { v -> v.startsWith("UC") } ?: return@mapNotNull null
            val sn = it.optJSONObject("snippet")
            val thumbs = sn?.optJSONObject("thumbnails")
            val thumb = listOf("medium", "high", "default").firstNotNullOfOrNull { k -> thumbs?.optJSONObject(k)?.optString("url")?.takeIf { u -> u.isNotBlank() } }
            Channel(id, unescape(sn?.optString("channelTitle").orEmpty().ifBlank { sn?.optString("title").orEmpty() }), thumb)
        }
    }

    /** The newest normal videos (no Shorts) from [channelIds], newest first. About 1 unit per channel. */
    fun uploads(channelIds: List<String>, perChannel: Int, apiKey: String?, access: String?): List<Video> {
        // Six channels at a time (one after another took several seconds with lots of subscriptions).
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        val out = try {
            channelIds.map { ch ->
                pool.submit<List<Video>> {
                    // A channel's uploads playlist is its id with "UC" swapped for "UU"; "UULF" is the same
                    // without Shorts (or live streams). Not every channel has the second: then sort them out after.
                    val o = runCatching { get("$API/playlistItems?part=snippet&maxResults=$perChannel&playlistId=UULF${ch.drop(2)}", apiKey, access) }.getOrNull()
                        ?: runCatching { get("$API/playlistItems?part=snippet&maxResults=$perChannel&playlistId=UU${ch.drop(2)}", apiKey, access) }.getOrNull()
                        ?: return@submit emptyList()
                    val items = o.optJSONArray("items") ?: return@submit emptyList()
                    (0 until items.length()).mapNotNull { i ->
                        val sn = items.optJSONObject(i)?.optJSONObject("snippet") ?: return@mapNotNull null
                        val id = sn.optJSONObject("resourceId")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        video(id, sn)
                    }
                }
            }.flatMap { f -> runCatching { f.get(30, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
        } finally {
            pool.shutdown()
        }
        val all = out.distinctBy { it.id }.sortedByDescending { it.publishedAt }
        // Always asked now (1 unit per 50): it also gives each video's length and LIVE badge.
        return withoutShorts(all, apiKey, access)
    }

    fun toJson(list: List<Video>): String {
        val a = JSONArray()
        list.forEach { a.put(videoJson(it)) }
        return a.toString()
    }

    fun fromJson(json: String?): List<Video> = runCatching {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            videoFromJson(o)
        }
    }.getOrDefault(emptyList())

    fun videoJson(v: Video): JSONObject =
        JSONObject().put("id", v.id).put("t", v.title).put("c", v.channel).put("img", v.thumb).put("at", v.publishedAt).put("cid", v.channelId)
            .put("s", v.seconds).put("live", v.live).put("vw", v.views).put("k", v.kind)

    fun videoFromJson(o: JSONObject): Video = Video(
        o.getString("id"), o.optString("t"), o.optString("c"),
        o.optString("img").takeIf { it.isNotBlank() && it != "null" }, o.optLong("at"),
        o.optString("cid").takeIf { it.startsWith("UC") },
        o.optInt("s"),
        o.optString("live").takeIf { it == "live" || it == "upcoming" },
        o.optLong("vw"),
        o.optString("k").takeIf { it.isNotBlank() && it != "null" },
    )

    fun channelsToJson(list: List<Channel>): String {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("img", it.thumb)) }
        return a.toString()
    }

    fun channelsFromJson(json: String?): List<Channel> = runCatching {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Channel(o.getString("id"), o.optString("t"), o.optString("img").takeIf { it.isNotBlank() && it != "null" })
        }
    }.getOrDefault(emptyList())

    private fun video(id: String, sn: JSONObject?): Video? {
        sn ?: return null
        val title = unescape(sn.optString("title"))
        if (title == "Private video" || title == "Deleted video") return null
        val thumbs = sn.optJSONObject("thumbnails")
        val thumb = listOf("high", "medium", "standard", "default").firstNotNullOfOrNull { k -> thumbs?.optJSONObject(k)?.optString("url")?.takeIf { it.isNotBlank() } }
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val at = runCatching { iso.parse(sn.optString("publishedAt").take(19))?.time }.getOrNull() ?: 0L
        val channelId = sn.optString("videoOwnerChannelId").takeIf { it.startsWith("UC") } ?: sn.optString("channelId").takeIf { it.startsWith("UC") }
        val channelName = sn.optString("videoOwnerChannelTitle").ifBlank { sn.optString("channelTitle") }
        return Video(id, title, unescape(channelName), thumb, at, channelId)
    }

    /** Search titles come back with &amp; and &#39; in them. */
    private fun unescape(s: String): String = s.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")

    private fun get(url: String, apiKey: String?, access: String?): JSONObject {
        // Used up for today (YouTube said so): asking again only fails.
        if (YouTubeBudget.isOut()) throw IllegalStateException(YouTubeBudget.USED_UP)
        val full = if (access == null && apiKey != null) "$url&key=$apiKey" else url
        val c = (URL(full).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            access?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        try {
            val code = c.responseCode
            YouTubeBudget.spent(YouTubeBudget.cost(url))
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code == 401) throw GoogleDrive.Unauthorised()
            if (code == 403 && "insufficient" in text.lowercase()) throw IllegalStateException(NO_YOUTUBE)
            if (code == 403 && "quota" in text.lowercase()) {
                YouTubeBudget.ranOut()
                throw IllegalStateException(YouTubeBudget.USED_UP)
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull() ?: "YouTube said $code"
                throw IllegalStateException(msg)
            }
            return JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    /** "3 days ago" for a video's upload time. */
    fun age(t: Long, now: Long = System.currentTimeMillis()): String {
        if (t <= 0) return ""
        val mins = (now - t) / 60_000
        return when {
            mins < 60 -> "${mins.coerceAtLeast(1)} min ago"
            mins < 24 * 60 -> "${mins / 60} hours ago"
            mins < 7 * 24 * 60 -> "${mins / (24 * 60)} days ago"
            mins < 60 * 24 * 60 -> "${mins / (7 * 24 * 60)} weeks ago"
            else -> "${mins / (30 * 24 * 60)} months ago"
        }
    }
}
