package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.FilmName
import com.titanejstudios.tuner.data.Fuzzy
import com.titanejstudios.tuner.data.WatchItem
import com.titanejstudios.tuner.data.Watchlist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Checks the PC app's own rules (run on every GitHub build, before the installer's made). */
class DesktopTest {
    @Test
    fun updatesCompareVersionsProperly() {
        assertTrue(Updater.newer("6.5.10", "6.5.9"))
        assertTrue(Updater.newer("v7.0.0", "6.9.9"))
        assertFalse(Updater.newer("6.5.7", "6.5.7"))
        assertFalse(Updater.newer("6.5.6", "6.5.7"))
        assertTrue(Updater.newer("6.6", "6.5.9"))
    }

    @Test
    fun youTubesPageOnlyTakesAVideosId() {
        val p = YouTubePcPlayer.youTubePage("abc-_1');alert(1)//", 42, 7)
        assertTrue("videoId:'abc-_1alert1'" in p)
        assertTrue("start:42" in p)
        assertFalse("alert(" in p)
    }

    @Test
    fun knowsTheSteamDeckFromAPc() {
        assertTrue(PcSystem.isLinux("Linux"))
        assertFalse(PcSystem.isLinux("Windows 11"))
        assertTrue(PcSystem.isSteamDeck("Valve\n", "Galileo\n"))
        assertTrue(PcSystem.isSteamDeck("Valve", "Jupiter"))
        assertFalse(PcSystem.isSteamDeck("LENOVO", "Jupiter"))
        assertFalse(PcSystem.isSteamDeck(null, null))
        assertEquals("Windows", PcSystem.label(linux = false, deck = false))
        assertEquals("Steam Deck", PcSystem.label(linux = true, deck = true))
        assertEquals("Linux", PcSystem.label(linux = true, deck = false))
    }

    @Test
    fun eachComputerTakesItsOwnUpdate() {
        assertTrue(Updater.isForThisComputer("Flicker-6.46.0.msi", linux = false))
        assertFalse(Updater.isForThisComputer("Flicker-SteamDeck.AppImage", linux = false))
        assertTrue(Updater.isForThisComputer("Flicker-SteamDeck.AppImage", linux = true))
        assertFalse(Updater.isForThisComputer("Flicker-6.46.0.msi", linux = true))
        assertFalse(Updater.isForThisComputer("app-release.apk", linux = true))
    }

    @Test
    fun anUpdateTakesTheOldFilesPlace() {
        val dir = java.nio.file.Files.createTempDirectory("flicker update").toFile()
        val old = java.io.File(dir, "Flicker-SteamDeck.AppImage").apply { writeText("old") }
        val new = java.io.File(dir, ".Flicker-9.part").apply { writeText("new") }
        Updater.replaceAppImage(new, old)
        assertEquals("new", old.readText())
        assertTrue(old.canExecute())
        assertFalse(new.exists())
        dir.deleteRecursively()
    }

    @Test
    fun filesHaveAFullAddressOnLinux() {
        assertEquals("file:///home/deck/a%20b.ts", PcSystem.mediaAddress("file:/home/deck/a%20b.ts", linux = true))
        assertEquals("file:///home/deck/a.ts", PcSystem.mediaAddress("file:///home/deck/a.ts", linux = true))
        assertEquals("http://x/file:/a", PcSystem.mediaAddress("http://x/file:/a", linux = true))
        assertEquals("file:/C:/a.ts", PcSystem.mediaAddress("file:/C:/a.ts", linux = false))
        assertTrue("Exec=\"/home/deck/My Apps/Flicker-SteamDeck.AppImage\" --tray" in PcSystem.autostartText("/home/deck/My Apps/Flicker-SteamDeck.AppImage"))
    }

    @Test
    fun childrenSeeOnlyTheirSiloLibraries() {
        fun server(id: String, kind: String) = com.titanejstudios.tuner.integrations.MediaServer.Server(id, kind, "Home", "http://x", "1", "me", "t")
        val silo = server("srv", com.titanejstudios.tuner.integrations.SiloApi.KIND)
        val both = listOf(silo, server("jf", "jellyfin"))
        val kids = com.titanejstudios.tuner.integrations.KidsSilo
        assertEquals(emptyList(), kids.shown(both, emptySet()))
        assertEquals(listOf(silo), kids.shown(both, setOf("srv/7", "jf/1")))
        assertEquals(listOf("7"), kids.on(silo, setOf("srv/7", "other/8", "srv/silo:films")))
    }

    @Test
    fun searchForgivesSmallTypos() {
        assertTrue(Fuzzy.matches("strictley", "Strictly Come Dancing"))
        assertTrue(Fuzzy.matches("eastenders", "EastEnders"))
        assertTrue(Fuzzy.matches("lord rings", "The Lord of the Rings: The Two Towers"))
        assertTrue(Fuzzy.matches("bbc one", "BBC One HD"))
        assertFalse(Fuzzy.matches("football", "Gardeners' World"))
        assertFalse(Fuzzy.matches("", "Anything"))
        // Closer matches score higher.
        assertTrue(Fuzzy.score("news", "BBC News") > Fuzzy.score("nevs", "BBC News"))
    }

    @Test
    fun collectionsAndBookmarksSurviveSaving() {
        val film = WatchItem("f1", false, "Elf (2003)", "http://x/elf.jpg", "Christmas", 1L, url = "http://x/elf.mp4")
        val map = mapOf("Christmas films" to listOf(film))
        val back = Watchlist.decodeCollections(Watchlist.encodeCollections(map))
        assertEquals("Elf (2003)", back["Christmas films"]?.single()?.name)
        val b = Watchlist.Bookmark("b1", "f1", "Elf", null, null, "http://x/elf.mp4", null, 61_000L, 5L)
        val bb = Watchlist.decodeBookmarks(Watchlist.encodeBookmarks(listOf(b))).single()
        assertEquals(61_000L, bb.posMs)
        assertEquals(null, bb.subtitle)
        assertEquals(emptyMap(), Watchlist.decodeCollections("not json"))
    }

    @Test
    fun filmNamesLoseTheirExtras() {
        assertEquals("Elf" to "2003", FilmName.parse("Elf (2003)"))
    }
}

/** The PC's side of sharing a channel layout, and Emby/Jellyfin addresses. */
class DesktopLayoutTest {
    @Test
    fun aNewerLayoutIsTakenAnOlderOneIsNot() {
        val tv = Config()
        tv.groupOrder = listOf("Sport", "UK", "Films")
        tv.hiddenGroups = setOf("Adult")
        tv.groupNames = mapOf("UK| Entertainment" to "UK")
        tv.hideOffline = true
        tv.layoutAt = 2_000L
        val pc = Config()
        pc.layoutAt = 1_000L
        assertTrue(pc.applyLayout(tv.layoutJson()))
        assertEquals(listOf("Sport", "UK", "Films"), pc.groupOrder)
        assertEquals(setOf("Adult"), pc.hiddenGroups)
        assertEquals("UK", pc.groupNames["UK| Entertainment"])
        assertTrue(pc.hideOffline)
        // The same (or older) again: nothing changes.
        assertFalse(pc.applyLayout(tv.layoutJson()))
        // Turned off on the PC: it keeps its own.
        pc.syncLayout = false
        tv.layoutAt = 3_000L
        tv.groupOrder = listOf("Films")
        assertFalse(pc.applyLayout(tv.layoutJson()))
        assertEquals(listOf("Sport", "UK", "Films"), pc.groupOrder)
    }

    @Test
    fun mediaServerAddressesAreTidied() {
        val m = com.titanejstudios.tuner.integrations.MediaServer
        assertEquals("http://192.168.1.20:8096", m.normalise("192.168.1.20"))
        assertTrue(m.isLocalAddress("http://10.0.0.5:8096"))
        assertFalse(m.isLocalAddress("https://media.example.org"))
    }

    @Test
    fun eachProfileHasItsOwnChannelsAndPlaces() {
        fun at(id: String, t: Long) = Resume(id, id, null, null, "http://x", 1, 100, t, null)
        val c = Config()
        c.profiles = listOf(PcProfile("main", "Mark", false, emptySet()), PcProfile("h", "Hannah", false, emptySet()))
        c.resumeBy = emptyMap()
        c.doneBy = emptyMap()
        c.doneOld = emptyMap()
        c.resumeOld = mapOf("hers" to at("hers", 1), "his" to at("his", 2))
        c.activeProfile = "main"
        c.recents = listOf("bbc1")
        assertEquals(setOf("hers", "his"), c.resume.keys)
        c.activeProfile = "h"
        assertEquals(emptyList(), c.recents)
        assertEquals(null, c.lastChannel)
        assertTrue(c.resume.isEmpty())
        // The TV says who started what: this PC's old list is shared out.
        val sections = org.json.JSONObject().put("started", org.json.JSONObject().put("hannah", org.json.JSONArray(listOf("v:hers"))))
            .put("resume_own", org.json.JSONObject().put("hannah", org.json.JSONObject().put("r", org.json.JSONArray().put(at("tv", 3).toJson())).put("d", org.json.JSONObject())))
        assertTrue(c.applyPlaces(sections))
        assertEquals(setOf("hers", "tv"), c.resume.keys)
        c.done = c.done + ("tv" to 9L)
        c.resume = c.resume - "tv"
        assertFalse(c.applyPlaces(sections))
        c.activeProfile = "main"
        assertEquals(setOf("his"), c.resume.keys)
        assertEquals("bbc1", c.lastChannel)
        assertTrue(c.done.isEmpty())
    }
}
