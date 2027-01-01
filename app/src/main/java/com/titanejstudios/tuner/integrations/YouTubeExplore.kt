package com.titanejstudios.tuner.integrations

/**
 * YouTube's Explore tab: categories to browse. Most are YouTube's own video categories (so their
 * trending list costs 1 unit); a few YouTube hasn't got (Cooking, Documentaries…) are found by
 * searching instead. No Android in here.
 */
object YouTubeExplore {
    class Category(
        val id: String,
        val label: String,
        /** Shown as a line icon (see Glyphs). */
        val icon: String,
        /** YouTube's video category, or null for one found by searching. */
        val ytCategory: String?,
        /** The words to search on (with [ytCategory], if any), or null for the whole category. */
        val query: String? = null,
        /** Shown on kids' profiles. */
        val forKids: Boolean = false,
        /** Worth a "Live now" row. */
        val hasLive: Boolean = false,
        /** Which of YouTube's categories counts as this one, for "From your channels" and putting yours first. */
        val matches: String? = ytCategory,
        /** Long videos only (documentaries). */
        val long: Boolean = false,
    )

    val ALL = listOf(
        Category("music", "Music", "🎵", "10", forKids = true, hasLive = true),
        Category("gaming", "Gaming", "🎮", "20", forKids = true, hasLive = true),
        Category("sport", "Sport", "⚽", "17", hasLive = true),
        Category("news", "News", "📰", "25", hasLive = true),
        Category("comedy", "Comedy", "😂", "23"),
        Category("entertainment", "Entertainment", "🎭", "24"),
        Category("film", "Film & animation", "🎬", "1", forKids = true),
        Category("science", "Science & tech", "🧪", "28", forKids = true),
        Category("cars", "Cars", "🚗", "2"),
        Category("animals", "Pets & animals", "🐾", "15", forKids = true),
        Category("travel", "Travel", "✈", "19"),
        Category("howto", "How-to & style", "🛠", "26"),
        Category("learning", "Learning", "🎓", "27", forKids = true),
        Category("cooking", "Cooking", "🍳", null, query = "recipe|cooking", matches = "26"),
        Category("docs", "Documentaries", "🎞", null, query = "documentary", long = true, matches = "27"),
        Category("podcasts", "Podcasts", "🎙", null, query = "podcast full episode", matches = "22"),
        Category("kids", "Kids", "🧸", null, query = "for kids", forKids = true, matches = "1"),
    )

    fun byId(id: String?): Category? = ALL.firstOrNull { it.id == id }

    /** The categories a profile sees: kids only get the family ones. */
    fun forProfile(kids: Boolean): List<Category> = if (kids) ALL.filter { it.forKids } else ALL

    /**
     * [list] with the kinds of video a profile watches most first (recent viewing counts more), the
     * rest in their usual order. [watched]: (YouTube category, when, times played) for each video.
     */
    fun yoursFirst(list: List<Category>, watched: List<Triple<String?, Long, Int>>, now: Long = System.currentTimeMillis()): List<Category> {
        val score = HashMap<String, Double>()
        for ((kind, at, plays) in watched) {
            kind ?: continue
            val ageDays = ((now - at) / 86_400_000.0).coerceAtLeast(0.0)
            score[kind] = (score[kind] ?: 0.0) + plays.coerceAtLeast(1) / (1.0 + ageDays / 14.0)
        }
        if (score.isEmpty()) return list
        // A category of YouTube's own beats a searched one that borrows its kind (Cooking shares How-to's).
        return list.withIndex().sortedWith(
            compareByDescending<IndexedValue<Category>> { (_, c) -> c.matches?.let { score[it] } ?: 0.0 }
                .thenBy { (_, c) -> if (c.ytCategory == null) 1 else 0 }
                .thenBy { it.index }
        ).map { it.value }
    }

    /** The videos in [pool] that are this category (by their YouTube kind), no repeats, newest first. */
    fun fromYours(c: Category, pool: List<YouTube.Video>): List<YouTube.Video> {
        val kind = c.matches ?: return emptyList()
        // Searched categories borrow a broad kind (Cooking → How-to): also need the words in the title.
        val words = c.query?.split('|', ' ')?.map { it.lowercase() }?.filter { it.length > 3 && it != "full" && it != "episode" }.orEmpty()
        return pool.filter { v -> v.kind == kind && (c.ytCategory != null || words.isEmpty() || words.any { it in v.title.lowercase() }) }
            .distinctBy { it.id }.sortedByDescending { it.publishedAt }
    }

    /** Only the long ones ("Long videos", and Documentaries): 20 minutes or more. Lengths not known yet are kept. */
    fun longOnly(list: List<YouTube.Video>): List<YouTube.Video> = list.filter { it.seconds == 0 || it.seconds >= 20 * 60 }
}
