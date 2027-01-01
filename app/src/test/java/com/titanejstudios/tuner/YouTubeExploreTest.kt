package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.YouTube
import com.titanejstudios.tuner.integrations.YouTubeBudget
import com.titanejstudios.tuner.integrations.YouTubeExplore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/** YouTube's daily allowance, kept searches, and Explore's categories. */
class YouTubeExploreTest {
    private fun v(id: String, kind: String? = null, title: String = "Video $id", at: Long = 0L, seconds: Int = 600) =
        YouTube.Video(id, title, "Ch", null, at, "UC$id", seconds, kind = kind)

    @Before
    fun clean() = YouTubeBudget.reset()

    @After
    fun after() = YouTubeBudget.reset()

    // 2027-01-01 12:00 UTC = 04:00 in California.
    private val noon = 1_798_804_800_000L

    @Test
    fun searchesCostAHundredAndLikesFifty() {
        assertEquals(100, YouTubeBudget.cost("https://www.googleapis.com/youtube/v3/search?part=snippet&q=x"))
        assertEquals(1, YouTubeBudget.cost("https://www.googleapis.com/youtube/v3/videos?part=snippet&id=x"))
        assertEquals(50, YouTubeBudget.cost("https://www.googleapis.com/youtube/v3/videos/rate?id=x", "POST"))
    }

    @Test
    fun theDayStartsAtMidnightInCalifornia() {
        assertEquals("2027-01-01", YouTubeBudget.day(noon))
        // 07:59 UTC on the 2nd is still the 1st in California; 08:00 is the 2nd.
        assertEquals("2027-01-01", YouTubeBudget.day(noon + 20 * 3_600_000L - 60_000L))
        assertEquals("2027-01-02", YouTubeBudget.day(noon + 20 * 3_600_000L))
        val reset = YouTubeBudget.nextReset(noon)
        assertEquals(noon + 20 * 3_600_000L, reset)
        assertEquals(0, TimeZone.getTimeZone("America/Los_Angeles").getOffset(reset) % 3_600_000)
    }

    @Test
    fun spendingIsCountedPerDayAndRunningOutLastsUntilTheReset() {
        var saved: String? = null
        YouTubeBudget.attach(null) { saved = it }
        YouTubeBudget.spent(100, noon)
        YouTubeBudget.spent(1, noon)
        assertEquals(101, YouTubeBudget.usedToday(noon))
        assertEquals(98, YouTubeBudget.searchesLeft(noon))
        // A new day starts from nothing.
        assertEquals(0, YouTubeBudget.usedToday(noon + 86_400_000L))
        YouTubeBudget.ranOut(noon)
        assertTrue(YouTubeBudget.isOut(noon + 3_600_000L))
        assertEquals(0, YouTubeBudget.searchesLeft(noon + 3_600_000L))
        assertFalse(YouTubeBudget.isOut(YouTubeBudget.nextReset(noon)))
        // What's saved comes back after a restart.
        val keep = saved
        YouTubeBudget.reset()
        YouTubeBudget.attach(keep) { }
        assertEquals(101, YouTubeBudget.usedToday(noon))
        assertTrue(YouTubeBudget.isOut(noon + 60_000L))
    }

    @Test
    fun theSameSearchIsOnlyPaidForOnce() {
        val key = YouTubeBudget.key("  Peppa  PIG ", false, "", null, null, null, 30)
        assertEquals(key, YouTubeBudget.key("peppa pig", false, "", null, null, null, 30))
        // Kids' (strict) searches are kept apart from grown-ups'.
        assertFalse(key == YouTubeBudget.key("peppa pig", true, "", null, null, null, 30))
        YouTubeBudget.remember(key, listOf(v("a")), noon)
        assertEquals(listOf("a"), YouTubeBudget.cached(key, noon + 5 * 3_600_000L)?.map { it.id })
        assertNull(YouTubeBudget.cached(key, noon + 7 * 3_600_000L))
        // "Live now" goes stale in an hour; Explore's rows last most of a day.
        val live = YouTubeBudget.key("", false, "live", null, null, "10", 30, "gb")
        YouTubeBudget.remember(live, listOf(v("l")), noon)
        assertNull(YouTubeBudget.cached(live, noon + 2 * 3_600_000L))
        val explore = YouTubeBudget.key("", false, "week", null, "date", "2", 30, "gb")
        YouTubeBudget.remember(explore, listOf(v("e")), noon)
        assertNotNull(YouTubeBudget.cached(explore, noon + 12 * 3_600_000L))
        assertNull(YouTubeBudget.cached(explore, noon + 21 * 3_600_000L))
    }

    @Test
    fun keptSearchesComeBackAfterARestart() {
        var saved: String? = null
        val now = System.currentTimeMillis()
        YouTubeBudget.attachSearches(null, { saved = it }, now)
        val key = YouTubeBudget.key("trolls", true, "", null, null, null, 30)
        YouTubeBudget.remember(key, listOf(v("t1", kind = "1")), now)
        YouTubeBudget.reset()
        YouTubeBudget.attachSearches(saved, { }, now)
        val back = YouTubeBudget.cached(key, now)
        assertEquals(listOf("t1"), back?.map { it.id })
        assertEquals("1", back?.first()?.kind)
    }

    @Test
    fun kidsOnlyGetFamilyCategories() {
        val kids = YouTubeExplore.forProfile(kids = true).map { it.id }
        assertTrue("news" !in kids && "comedy" !in kids && "podcasts" !in kids)
        assertTrue("kids" in kids && "animals" in kids && "learning" in kids)
        assertEquals(YouTubeExplore.ALL.size, YouTubeExplore.forProfile(kids = false).size)
        // Every id is different (they're list keys and saved pins).
        assertEquals(YouTubeExplore.ALL.size, YouTubeExplore.ALL.map { it.id }.toSet().size)
    }

    @Test
    fun whatYouWatchMostComesFirst() {
        val now = noon
        val watched = listOf(Triple<String?, Long, Int>("2", now, 3), Triple<String?, Long, Int>("20", now - 60 * 86_400_000L, 5), Triple<String?, Long, Int>(null, now, 9))
        val order = YouTubeExplore.yoursFirst(YouTubeExplore.ALL, watched, now).map { it.id }
        assertEquals("cars", order[0])
        assertEquals("gaming", order[1])
        // Nothing watched: the usual order.
        assertEquals(YouTubeExplore.ALL.map { it.id }, YouTubeExplore.yoursFirst(YouTubeExplore.ALL, emptyList(), now).map { it.id })
        // A category of YouTube's own before a searched one that shares its kind (How-to before Cooking).
        val howto = YouTubeExplore.yoursFirst(YouTubeExplore.ALL, listOf(Triple<String?, Long, Int>("26", now, 1)), now).map { it.id }
        assertTrue(howto.indexOf("howto") < howto.indexOf("cooking"))
    }

    @Test
    fun fromYoursPicksTheCategorysVideos() {
        val cars = YouTubeExplore.byId("cars")!!
        val pool = listOf(v("a", "2", at = 1), v("b", "10"), v("c", "2", at = 5), v("a", "2", at = 1), v("d", null))
        assertEquals(listOf("c", "a"), YouTubeExplore.fromYours(cars, pool).map { it.id })
        // A searched category needs its words too: not every How-to video is cooking.
        val cooking = YouTubeExplore.byId("cooking")!!
        val howto = listOf(v("r", "26", title = "Easy bread recipe"), v("m", "26", title = "Fix a tap"))
        assertEquals(listOf("r"), YouTubeExplore.fromYours(cooking, howto).map { it.id })
    }

    @Test
    fun longVideosAreTwentyMinutesOrMore() {
        val l = YouTubeExplore.longOnly(listOf(v("short", seconds = 300), v("long", seconds = 1_500), v("unknown", seconds = 0)))
        assertEquals(listOf("long", "unknown"), l.map { it.id })
    }
}
