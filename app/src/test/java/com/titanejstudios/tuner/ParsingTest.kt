package com.titanejstudios.tuner

import com.titanejstudios.tuner.apps.Updater
import com.titanejstudios.tuner.data.M3uParser
import com.titanejstudios.tuner.data.SeriesLinks
import com.titanejstudios.tuner.data.StreamAlternates
import com.titanejstudios.tuner.data.XmltvParser
import com.titanejstudios.tuner.integrations.OpenSubtitles
import com.titanejstudios.tuner.integrations.Tmdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playlist parsing, name matching and other text handling. */
class ParsingTest {

    @Test
    fun m3uKeepsOrderNumbersAndGroups() {
        val text = """
            #EXTM3U url-tvg="http://example.com/epg.xml"
            #EXTINF:-1 tvg-id="bbc1.uk" tvg-chno="101" tvg-logo="http://logo/bbc1.png" group-title="UK",BBC One HD
            http://example.com/live/1.ts
            #EXTINF:-1 tvg-chno="102" group-title="UK",BBC Two
            http://example.com/live/2.ts
            #EXTINF:-1 group-title="Sport",Sky Sports Main Event
            http://example.com/live/3.ts
        """.trimIndent()
        val r = M3uParser.parse(text.byteInputStream(), "s1")
        assertEquals("http://example.com/epg.xml", r.epgUrl)
        assertEquals(listOf("BBC One HD", "BBC Two", "Sky Sports Main Event"), r.channels.map { it.name })
        assertEquals(listOf(101, 102, 0), r.channels.map { it.number })
        assertEquals(listOf("UK", "UK", "Sport"), r.channels.map { it.group })
        assertEquals("bbc1.uk", r.channels[0].epgId)
        // Groups numbered in order of first appearance.
        assertEquals(0, r.channels[0].groupPos)
        assertEquals(1, r.channels[2].groupPos)
    }

    @Test
    fun guideNamesMatchLoosely() {
        assertEquals("bbcone", XmltvParser.normalise("BBC One HD"))
        assertEquals(XmltvParser.normalise("bbc one"), XmltvParser.normalise("UK: BBC One"))
    }

    @Test
    fun seriesLinkIgnoresNewAndEpisodeNumbers() {
        assertEquals(SeriesLinks.key("Doctor Who"), SeriesLinks.key("New: Doctor Who (S2 E4)"))
        assertFalse(SeriesLinks.key("Doctor Who") == SeriesLinks.key("Doctor Foster"))
    }

    @Test
    fun backupLinks() {
        assertEquals("http://x.com:8080/live/u/p/123.m3u8", StreamAlternates.otherFormat("http://x.com:8080/live/u/p/123.ts"))
        assertNull(StreamAlternates.otherFormat("http://x.com/movie/u/p/1.mp4"))
        assertEquals(StreamAlternates.nameKey("Sky Sports Main Event FHD"), StreamAlternates.nameKey("Sky Sports Main Event HD"))
    }

    @Test
    fun versionCompare() {
        assertTrue(Updater.newer("v5.4.1", "5.4"))
        assertTrue(Updater.newer("5.10", "5.9"))
        assertFalse(Updater.newer("5.4", "5.4"))
        assertFalse(Updater.newer("5.3", "5.4"))
    }

    @Test
    fun filmNamesAreCleanedForLookups() {
        assertEquals("The Matrix" to 1999, Tmdb.cleanTitle("EN - The Matrix (1999) 4K"))
        assertEquals("Paddington 2" to null, Tmdb.cleanTitle("|UK| Paddington 2 [HD]"))
        assertEquals("Dune: Part Two" to 2024, Tmdb.cleanTitle("Dune: Part Two - 2024"))
        assertEquals("1917" to null, Tmdb.cleanTitle("1917"))
    }

    @Test
    fun seasonAndEpisodeFromSubtitle() {
        assertEquals(2 to 4, OpenSubtitles.seasonEpisode("S2 E4  The Girl in the Fireplace"))
        assertNull(OpenSubtitles.seasonEpisode("A film"))
    }

    @Test
    fun xtreamStyleM3uLinkGivesTheAccountAddress() {
        assertEquals(
            "http://example.com:8080/player_api.php?username=me&password=pw",
            com.titanejstudios.tuner.data.XtreamClient.apiFromM3u("http://example.com:8080/get.php?username=me&password=pw&type=m3u_plus&output=ts"),
        )
        assertNull(com.titanejstudios.tuner.data.XtreamClient.apiFromM3u("https://example.com/my-list.m3u"))
        assertNull(com.titanejstudios.tuner.data.XtreamClient.apiFromM3u("http://example.com/get.php?type=m3u"))
    }

    @Test
    fun youTubeViewsSuggestionsAndKeyWords() {
        val yt = com.titanejstudios.tuner.integrations.YouTube
        assertEquals("1.2M views", yt.viewsLabel(1_234_567))
        assertEquals("3K views", yt.viewsLabel(3_000))
        assertEquals("512 views", yt.viewsLabel(512))
        assertEquals("", yt.viewsLabel(0))
        assertEquals(listOf("man utd", "man utd highlights"), yt.parseSuggestions("[\"man u\",[\"man utd\",\"man utd highlights\",\"man utd\"]]"))
        assertTrue(yt.parseSuggestions("not json").isEmpty())
        assertEquals("Spice World Movie Trailer", yt.keyWords("Spice World (1997) - The Movie | Official Trailer #spicegirls"))
    }

    @Test
    fun youTubeSkipStepsSpeedUpWhenHeld() {
        assertEquals(10f, com.titanejstudios.tuner.ui.stepFor(0, false), 0f)
        assertEquals(30f, com.titanejstudios.tuner.ui.stepFor(10, false), 0f)
        assertEquals(60f, com.titanejstudios.tuner.ui.stepFor(25, false), 0f)
        assertEquals(30f, com.titanejstudios.tuner.ui.stepFor(0, true), 0f)
    }

    @Test
    fun newHomeRowsSlotInAfterTheirNeighbour() {
        val order = com.titanejstudios.tuner.ui.orderedHomeRows(listOf("Continue", "Sport", "Favourites"))
        assertEquals(com.titanejstudios.tuner.ui.HomeRow.YouTubeLive, order[order.indexOf(com.titanejstudios.tuner.ui.HomeRow.Sport) + 1])
        assertEquals(com.titanejstudios.tuner.ui.HomeRow.entries.size, order.size)
    }

    @Test
    fun plexProgressKeptInFlicker() {
        val pp = com.titanejstudios.tuner.data.PlexPrivate
        assertNull(pp.mark("1", 10_000, 3_600_000, "Film", null, null, "srv", now = 5))
        val half = pp.mark("1", 1_800_000, 3_600_000, "Film", null, null, "srv", now = 5)!!
        assertFalse(half.watched)
        assertEquals(1_800_000L, half.positionMs)
        val done = pp.mark("1", 3_500_000, 3_600_000, "Film", null, null, "srv", now = 9)!!
        assertTrue(done.watched)
        assertEquals(0L, done.positionMs)
        // Newer wins when two devices both have it; round trip through JSON keeps everything.
        val merged = pp.merge(mapOf("1" to half), mapOf("1" to done, "2" to half))
        assertTrue(merged["1"]!!.watched)
        assertEquals(2, merged.size)
        val back = pp.parse(pp.toJson(merged).toString())
        assertEquals(setOf("1", "2"), back.keys)
        assertTrue(back["1"]!!.watched)
        assertEquals("srv", back["2"]!!.server)
    }

    @Test
    fun profilePlexChoiceSurvivesSync() {
        val p = com.titanejstudios.tuner.data.Profile("p1", "Hannah", plexReports = 0)
        val back = com.titanejstudios.tuner.data.Store.profilesFromJson(com.titanejstudios.tuner.data.Store.profilesToJson(listOf(p)))
        assertEquals(0, back.single().plexReports)
        val old = com.titanejstudios.tuner.data.Store.profilesFromJson(org.json.JSONArray("[{\"id\":\"a\",\"name\":\"Mark\"}]"))
        assertEquals(-1, old.single().plexReports)
    }

    @Test
    fun everySettingsSectionIsInAGroup() {
        val src = java.io.File("src/main/java/com/titanejstudios/tuner/ui/SettingsScreen.kt").readText()
        val titles = Regex("section\\(\"([^\"]+)\"\\)").findAll(src).map { it.groupValues[1] }.toSet()
        assertTrue(titles.size > 20)
        val grouped = com.titanejstudios.tuner.ui.SettingsGroups.all.flatMap { it.sections }.toSet()
        assertEquals(emptySet<String>(), titles - grouped)
        assertEquals("quick", com.titanejstudios.tuner.ui.SettingsGroups.all.first().key)
    }

    @Test
    fun liteAdviceAndTimings() {
        val lite = com.titanejstudios.tuner.data.Lite
        assertNotNull(lite.adviceReason(true, "under 2 GB of memory", 900, false, false))
        assertNotNull(lite.adviceReason(false, "enough memory", 300, false, false))
        assertNotNull(lite.adviceReason(false, "enough memory", 2000, false, true))
        assertNull(lite.adviceReason(false, "enough memory", 2000, false, false))
        assertEquals(3L, com.titanejstudios.tuner.data.Timings.median(listOf(9, 1, 3)))
        assertEquals(5L, com.titanejstudios.tuner.data.Timings.median(listOf(4, 6, 100, 1)))
        assertEquals("1.5 s", com.titanejstudios.tuner.data.Timings.seconds(1_500))
    }

    @Test
    fun speedTestVerdicts() {
        val st = com.titanejstudios.tuner.data.SpeedTest
        assertTrue(st.verdict(38.0).startsWith("Enough for most 4K"))
        assertTrue(st.verdict(70.0).startsWith("Enough for any 4K"))
        assertTrue(st.verdict(9.0).startsWith("HD may buffer"))
        assertTrue(st.verdict(50.0, 32.0, "Sky Sports 4K").contains("enough, with room to spare"))
        assertTrue(st.verdict(36.0, 32.0, "Sky Sports 4K").contains("only just"))
        assertTrue(st.verdict(20.0, 32.0, "Sky Sports 4K").contains("not enough"))
        assertEquals("38 Mbps", st.mbps(38.2))
        assertEquals("4.5 Mbps", st.mbps(4.46))
    }
}
