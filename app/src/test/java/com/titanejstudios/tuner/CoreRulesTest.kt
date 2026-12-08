package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.Channel
import com.titanejstudios.tuner.data.M3uParser
import com.titanejstudios.tuner.data.Programme
import com.titanejstudios.tuner.data.SportFollow
import com.titanejstudios.tuner.data.StreamAlternates
import com.titanejstudios.tuner.data.SyncCrypto
import com.titanejstudios.tuner.data.XmltvParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The core rules that keep channels playing, playlists reading and sync safe (no Android needed). */
class CoreRulesTest {
    private val hour = 3_600_000L

    @Test
    fun backupStreamsTryTheOtherFormatThenBestQualityFirst() {
        assertEquals("http://p.tv/live/u/p/123.m3u8", StreamAlternates.otherFormat("http://p.tv/live/u/p/123.ts"))
        assertEquals("http://p.tv/live/u/p/123.ts?x=1", StreamAlternates.otherFormat("http://p.tv/live/u/p/123.m3u8?x=1"))
        assertNull(StreamAlternates.otherFormat("http://p.tv/movie/u/p/9.mkv"))
        val fhd = Channel("1", "Sky Sports Main Event FHD", "Sport", null, "http://p.tv/live/u/p/1.ts", null)
        val hd = Channel("2", "Sky Sports Main Event HD", "Sport", null, "http://p.tv/live/u/p/2.ts", null)
        val sd = Channel("3", "Sky Sports Main Event SD", "Sport", null, "http://p.tv/live/u/p/3.ts", null)
        val other = Channel("4", "BBC One HD", "UK", null, "http://p.tv/live/u/p/4.ts", null)
        val index = StreamAlternates.index(listOf(fhd, hd, sd, other))
        val tries = StreamAlternates.forChannel(fhd, index)
        assertEquals("http://p.tv/live/u/p/1.m3u8", tries.first())    // the same stream, other format, first
        assertTrue(tries.indexOf(hd.url) < tries.indexOf(sd.url))      // then HD before SD
        assertFalse(fhd.url in tries)                                   // never itself
        assertFalse(other.url in tries)                                 // never a different channel
    }

    @Test
    fun syncedPasswordsOnlyOpenWithTheSameAccount() {
        val locked = SyncCrypto.encrypt("hunter2", "Someone@Example.com")
        assertTrue(SyncCrypto.isEncrypted(locked))
        assertFalse(locked.contains("hunter2"))
        assertEquals("hunter2", SyncCrypto.decrypt(locked, "someone@example.com"))   // the email's case doesn't matter
        assertNull(SyncCrypto.decrypt(locked, "someone.else@example.com"))
        assertEquals("plain", SyncCrypto.decrypt("plain", null))                       // never encrypted: as it is
        assertNotEquals(locked, SyncCrypto.encrypt("hunter2", "someone@example.com")) // a fresh salt every time
    }

    @Test
    fun awkwardPlaylistsStillRead() {
        val text = "﻿#EXTM3U url-tvg=\"http://g/x.xml\"\r\n" +
            "#EXTINF:-1 tvg-id=\"bbc1\" tvg-logo=\"http://l/1.png\" group-title=\"UK\",BBC One, HD\r\n" +
            "http://s/1.ts\r\n" +
            "\r\n" +
            "#EXTINF:-1,No Group Channel\n" +
            "http://s/2.ts\n" +
            "#EXTINF:-1 group-title=\"UK\",Missing link\n"
        val r = M3uParser.parse(text.byteInputStream())
        assertEquals("http://g/x.xml", r.epgUrl)
        assertEquals(2, r.channels.size)                         // the one with no link is left out
        assertEquals("BBC One, HD", r.channels[0].name)          // a comma in the name is kept
        assertEquals("UK", r.channels[0].group)
        assertEquals("http://s/2.ts", r.channels[1].url)
        assertTrue(r.channels[1].group.isNotBlank())             // no group: put somewhere, not blank
    }

    @Test
    fun guideTimesWithAndWithoutOffsets() {
        val utc = XmltvParser.parseTime("20261205180000 +0000")
        assertEquals(utc, XmltvParser.parseTime("20261205190000 +0100"))
        assertEquals(utc + hour, XmltvParser.parseTime("20261205190000 +0000"))
        assertEquals(0L, XmltvParser.parseTime("2026"))
        assertEquals(0L, XmltvParser.parseTime(null))
    }

    @Test
    fun aTeamsMatchCountsOnceADay() {
        val now = 100 * hour
        val c1 = Channel("s/1", "Sky Sports Main Event", "Sport", null, "http://x/1", null)
        val c2 = Channel("s/2", "TNT Sports 1", "Sport", null, "http://x/2", null)
        // The same game listed twice with different titles and start times, plus a repeat later.
        val build = Programme(now + 2 * hour, now + 4 * hour, "Live: Newcastle v Arsenal", null, "Sport")
        val match = Programme(now + 2 * hour + 15 * 60_000L, now + 4 * hour, "Newcastle v Arsenal", null, "Sport")
        val epg = mapOf("s/1" to listOf(build), "s/2" to listOf(match))
        val found = SportFollow.find(setOf("Newcastle"), listOf(c1, c2), epg, favourites = emptySet(), now = now)
        assertEquals(1, found.size)
        assertEquals("s/1", found[0].channel.id)   // the earliest listing
        // A match on another day is a different match.
        val next = Programme(now + 30 * hour, now + 32 * hour, "Live: Chelsea v Newcastle", null, "Sport")
        val two = SportFollow.find(setOf("Newcastle"), listOf(c1), mapOf("s/1" to listOf(build, next)), emptySet(), now, hoursAhead = 48)
        assertEquals(2, two.map { it.key }.distinct().size)
    }
}

class WatchTimeTest {
    @Test
    fun lateWatchingYouTubersAndDevices() {
        val cal = java.util.Calendar.getInstance().apply { set(2026, 11, 5, 20, 0, 0) }
        val now = cal.timeInMillis
        val day = com.titanejstudios.tuner.data.WatchStats.dayKey(now)
        val ws = com.titanejstudios.tuner.data.WatchStats
        var phone = ws.add("{}", day, "YouTube", "YouTube", 3600)
        phone = ws.addPart(phone, day, "y", "MrBeast", 3000)
        phone = ws.addPart(phone, day, "h", "21", 1800)
        phone = ws.addPart(phone, day, "h", "19", 1800)
        phone = ws.addTitle(phone, day, "▶ Bus video", 3600)
        phone = ws.putInfo(phone, day, "v", "▶ Bus video", "abc123")
        val tv = ws.add("{}", day, "CBBC", "Kids", 1200)
        val merged = ws.merge(ws.tagDevice(phone, "Pixel"), ws.tagDevice(tv, "Living room TV"))
        val s = ws.summary(merged, now, bedtimeMinutes = 20 * 60 + 30)
        assertEquals(4800L, s.totalSeconds)
        assertEquals(1800L, s.lateSeconds)                      // after 8pm (bedtime 8:30)
        assertEquals(listOf("Pixel", "Living room TV"), s.devices.map { it.first })
        assertEquals("MrBeast", s.youtubers.first().first)
        assertEquals("abc123", s.videoIds["▶ Bus video"])
        assertEquals(4800L, s.dayDetails.last().seconds)       // today is the last bar
        // A week back is empty, and 9pm is the default late time.
        assertEquals(0L, ws.summary(merged, now, weeksBack = 1).totalSeconds)
        assertEquals(21, ws.lateFromHour(-1))
    }
}

class SpoilerTest {
    private val sp = com.titanejstudios.tuner.data.Spoilers

    @Test
    fun scoresComeOutOfTitles() {
        assertEquals("Newcastle v Arsenal", sp.cleanTitle("Newcastle 2-1 Arsenal"))
        assertEquals("Highlights: Newcastle v Arsenal", sp.cleanTitle("Highlights: Newcastle 3 – 0 Arsenal"))
        assertEquals("Premier League 2024-25 Review", sp.cleanTitle("Premier League 2024-25 Review"))
    }

    @Test
    fun onlyStartedUnwatchedMatchesOfYourTeams() {
        val teams = setOf("Newcastle")
        val now = 1_000_000_000_000L
        assertTrue(sp.hides("Newcastle v Arsenal", now - 3_600_000L, now, teams, emptySet()))
        assertFalse(sp.hides("Newcastle v Arsenal", now + 3_600_000L, now, teams, emptySet()))   // not started
        assertFalse(sp.hides("Chelsea v Arsenal", now - 3_600_000L, now, teams, emptySet()))     // not your team
        val seen = setOf(sp.key("Newcastle v Arsenal", now - 3_600_000L, teams)!!)
        // Watched once: the recording (a few minutes later) and highlights that day show too.
        assertFalse(sp.hides("Highlights: Newcastle 2-1 Arsenal", now - 600_000L, now, teams, seen))
        val p = Programme(now - 3_600_000L, now, "Newcastle 2-1 Arsenal", "Isak scores twice", "Sport", image = "http://x/p.jpg")
        val hidden = sp.shield(p)
        assertEquals("Newcastle v Arsenal", hidden.title)
        assertNull(hidden.image)
        assertFalse(hidden.desc!!.contains("Isak"))
    }
}

class MultiPresetsTest {
    private val mp = com.titanejstudios.tuner.data.MultiPresets

    @Test
    fun setsSaveReplaceAndSurviveJson() {
        var list = mp.save(emptyList(), com.titanejstudios.tuner.data.MultiPresets.Preset("Saturday football", listOf("a", "b", "c")))
        list = mp.save(list, com.titanejstudios.tuner.data.MultiPresets.Preset("News", listOf("d", "e")))
        list = mp.save(list, com.titanejstudios.tuner.data.MultiPresets.Preset("saturday FOOTBALL", listOf("x", "y", "z", "w", "v")))
        assertEquals(listOf("saturday FOOTBALL", "News"), list.map { it.name })   // same name replaces, newest first
        assertEquals(4, list[0].channelIds.size.coerceAtMost(4))
        val back = mp.fromJson(mp.toJson(list))
        assertEquals(listOf("x", "y", "z", "w"), back[0].channelIds)            // at most four pictures
        assertEquals(4, mp.tiles(back[0]))
        assertEquals(2, mp.tiles(back[1]))
        assertTrue(mp.fromJson("not json").isEmpty())
    }
}

class AdBreaksTest {
    private val ab = com.titanejstudios.tuner.data.AdBreaks

    @Test
    fun breaksAreLearnedPerChannel() {
        assertEquals(180, ab.lengthFor("{}", "itv"))
        var j = ab.learn("{}", "itv", 140)          // came back after 2:20
        assertEquals(160, ab.lengthFor(j, "itv"))   // half-way to start with
        j = ab.learn(j, "itv", 140)
        assertTrue(ab.lengthFor(j, "itv") in 141..159)
        assertEquals(180, ab.lengthFor(j, "c4"))    // other channels unchanged
        j = ab.learn(j, "c4", 5000)                 // silly values are capped
        assertTrue(ab.lengthFor(j, "c4") <= 420)
        assertEquals("2:40", ab.text(160))
        assertEquals("0:09", ab.text(9))
    }
}

class ChoresTest {
    private val ch = com.titanejstudios.tuner.data.Chores

    @Test
    fun choresEarnUpToTheDailyCap() {
        val list = ch.parse(listOf("🛏 Make your bed\t15", "📚 Homework\t30", "broken", "Zero\t0"))
        assertEquals(2, list.size)
        val bed = list[0]
        assertEquals(15, ch.grant(bed, earnedToday = 0, cap = 60))
        assertEquals(10, ch.grant(bed, earnedToday = 50, cap = 60))   // only what's left under the cap
        assertEquals(0, ch.grant(bed, earnedToday = 60, cap = 60))
        assertEquals(15, ch.grant(bed, earnedToday = 500, cap = 0))   // no cap
        val done = setOf("🛏 Make your bed\t15", "📚 Homework\t30")
        assertEquals(45, ch.earned(done))
        assertTrue("📚 Homework" in ch.doneNames(done))
        assertEquals("A b\t20", com.titanejstudios.tuner.data.Chores.Chore("A\tb", 20).encode())
    }

    @Test
    fun choresTravelWithTheProfile() {
        val p = com.titanejstudios.tuner.data.Profile("k", "Sam", kids = true, chores = listOf("Tidy\t10"), choreCapMinutes = 90)
        val back = com.titanejstudios.tuner.data.Store.profilesFromJson(com.titanejstudios.tuner.data.Store.profilesToJson(listOf(p))).single()
        assertEquals(listOf("Tidy\t10"), back.chores)
        assertEquals(90, back.choreCapMinutes)
    }
}

class WatchForAndLooksTest {
    @Test
    fun watchForFindsWholeWordsOncePerProgramme() {
        val now = 1_000_000_000_000L
        val hour = 3_600_000L
        val bbc = Channel("1", "BBC One", "UK", null, "http://x/1", null)
        val hd = Channel("2", "BBC One HD", "UK", null, "http://x/2", null)
        val epg = mapOf(
            "1" to listOf(
                Programme(now + hour, now + 2 * hour, "Planet Earth III", "Narrated by David Attenborough.", "Nature"),
                Programme(now + 3 * hour, now + 4 * hour, "Attenboroughs Unite", null, "Comedy"),   // not the whole word
            ),
            "2" to listOf(Programme(now + hour, now + 2 * hour, "Planet Earth III", "Narrated by David Attenborough.", "Nature")),
        )
        val items = com.titanejstudios.tuner.data.WatchFor.parse(listOf("Attenborough\t1", "nothing matches"))
        assertTrue(items[0].record)
        val found = com.titanejstudios.tuner.data.WatchFor.find(items, listOf(bbc, hd), epg, favourites = setOf("2"), now = now)
        assertEquals(1, found.size)
        assertEquals("2", found[0].channel.id)       // the favourite copy
    }

    @Test
    fun channelNamesTidyAndYourOwnLooksStick() {
        val cl = com.titanejstudios.tuner.data.ChannelLooks
        assertEquals("Sky Sports Main Event", cl.tidy("UK| SKY SPORTS MAIN EVENT FHD ᴿᴬᵂ"))
        assertEquals("BBC One", cl.tidy("UK: BBC One HD"))
        assertEquals("ITV1", cl.tidy("ITV1"))
        val c = Channel("a", "UK| ITV1 HD", "UK", "http://old.png", "http://x", null)
        val looks = cl.parse(cl.toJson(mapOf("a" to com.titanejstudios.tuner.data.ChannelLooks.Look("ITV1", "http://new.png"))))
        val out = cl.apply(listOf(c), looks).single()
        assertEquals("ITV1", out.name)
        assertEquals("http://new.png", out.logo)
        assertEquals("http://x", out.url)
    }
}

class LikePickTest {
    @Test
    fun picksYouCanWatchCountAsAvailable() {
        val part = com.titanejstudios.tuner.integrations.Tmdb.Part("Gladiator", "2000", null)
        val none = com.titanejstudios.tuner.LikePick(part, false, null, null, null)
        assertFalse(none.available)
        val ch = Channel("1", "Film4", "Films", null, "http://x/1", null)
        val onTv = com.titanejstudios.tuner.LikePick(part, false, null, null, ch to Programme(1L, 2L, "Gladiator", null, "Film"))
        assertTrue(onTv.available)
    }
}

class GlyphsTest {
    @Test
    fun leadingEmojiBecomesAnIcon() {
        val g = com.titanejstudios.tuner.ui.Glyphs
        val (tv, words) = g.split("📺 Watch on TV")
        assertTrue(tv != null)
        assertEquals("Watch on TV", words)
        assertEquals(null to "Plain words", g.split("Plain words"))
        val (gear, rest) = g.split("⚙️ Settings")          // with the emoji variation mark
        assertTrue(gear != null)
        assertEquals("Settings", rest)
        val (none, kept) = g.split("🦄 Unicorn")             // no icon for it: just the words
        assertNull(none)
        assertEquals("Unicorn", kept)
    }
}

class PlainTagTest {
    @Test
    fun tagsStopShouting() {
        assertEquals("Live on YouTube", com.titanejstudios.tuner.ui.plainTag("● LIVE ON YOUTUBE"))
        assertEquals("Top pick for you", com.titanejstudios.tuner.ui.plainTag("✨ TOP PICK FOR YOU"))
        assertEquals("New on Plex", com.titanejstudios.tuner.ui.plainTag("NEW ON PLEX"))
        assertEquals("Missed it?", com.titanejstudios.tuner.ui.plainTag("Missed it?"))
    }
}

class OddsTest {
    private val o = com.titanejstudios.tuner.integrations.Odds

    @Test
    fun pricesReadMatchAndShowUkStyle() {
        val csv = "﻿Div,Date,Time,HomeTeam,AwayTeam,B365H,B365D,B365A,AvgH,AvgD,AvgA\n" +
            "E0,13/12/2026,15:00,Newcastle,Arsenal,2.2,3.4,3.2,2.25,3.4,3.25\n" +
            "E0,13/12/2026,17:30,Man City,Man United,1.5,4.5,6.0,1.5,4.6,6.0\n"
        val rows = o.parse(csv)
        assertEquals(2, rows.size)
        assertEquals("20261213", rows[0].day)
        val r = o.find(rows, "20261213", "Newcastle United", "Arsenal")!!
        assertEquals("Newcastle 5/4 · Draw 12/5 · Arsenal 9/4", o.label("Newcastle", "Arsenal", Triple(r.h, r.d, r.a)))
        assertNull(o.find(rows, "20261213", "Manchester United", "Arsenal"))           // not Man City's game
        assertTrue(o.find(rows, "20261213", "Manchester City", "Manchester United") != null)
        assertFalse(o.sameTeam("Manchester United", "Man City"))
        assertEquals("Evens", o.fractional(2.0))
        assertEquals("1/2", o.fractional(1.5))
        assertEquals(2.5, o.americanToDecimal(150.0), 0.001)
        assertEquals(1.5, o.americanToDecimal(-200.0), 0.001)
    }

    @Test
    fun newLeaguesAreListed() {
        val e = com.titanejstudios.tuner.integrations.Espn
        assertTrue(e.LEAGUES.any { it.first == "ger.2" } && e.LEAGUES.any { it.first == "sco.3" })
        assertTrue(e.CUPS.any { it.first == "ger.dfb_pokal" })
        assertTrue(e.SPORTS.any { it.key == "college" })
    }
}
