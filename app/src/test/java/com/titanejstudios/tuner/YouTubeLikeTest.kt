package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.YouTube
import com.titanejstudios.tuner.integrations.YouTubeLike
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLikeTest {
    private var n = 0
    private fun v(title: String, channel: String = "A channel", kind: String? = null, seconds: Int = 200, cid: String? = "UC$channel") =
        YouTube.Video("v${n++}", title, channel, null, 0L, cid, seconds, kind = kind)

    private fun said(title: String, channel: String) = YouTubeLike.song(title, channel)?.let { it.artist + " / " + it.name }

    @Test
    fun songsAreReadFromTheirTitles() {
        assertEquals("Avril Lavigne / I'm With You", said("Avril Lavigne - I'm With You (Official Video)", "AvrilLavigneVEVO"))
        assertEquals("Avril Lavigne / I'm With You", said("Avril Lavigne - I'm With You | Glastonbury 2024", "BBC Music"))
        assertEquals("Avril Lavigne / Complicated", said("Complicated", "Avril Lavigne - Topic"))
        assertEquals("Avril Lavigne / Complicated", said("Complicated (Official Lyric Video)", "AvrilLavigneVEVO"))
        assertEquals("Adele / Hello", said("Hello - Adele", "Adele"))
        assertEquals("Mark Ronson / Uptown Funk", said("Mark Ronson - Uptown Funk ft. Bruno Mars", "MarkRonsonVEVO"))
        assertEquals("a-ha / Take On Me", said("a-ha - Take On Me (Official Video) [Remastered in 4K]", "a-ha"))
        assertNull(YouTubeLike.song("[]", ""))
    }

    @Test
    fun theSameSongIsSpotted() {
        val s = YouTubeLike.song("Avril Lavigne - I'm With You (Official Video)", "AvrilLavigneVEVO")!!
        for (t in listOf("Avril Lavigne - I'm with You (Lyrics)", "YUNGBLUD & Avril Lavigne - I’m With You (Live from…)", "I'M WITH YOU karaoke", "Im With You cover"))
            assertTrue(t, YouTubeLike.sameSong(t, "x", s))
        assertFalse(YouTubeLike.sameSong("Avril Lavigne - Complicated", "AvrilLavigneVEVO", s))
        // A one-word name is in plenty of other titles.
        val hello = YouTubeLike.Song("Adele", "Hello")
        assertTrue(YouTubeLike.sameSong("Hello (cover)", "x", hello))
        assertTrue(YouTubeLike.sameSong("Adele Hello live", "x", hello))
        assertFalse(YouTubeLike.sameSong("Lionel Richie - Say Hello Again", "x", hello))
    }

    @Test
    fun aSongIsFollowedBySimilarArtists() {
        val song = YouTubeLike.Song("Avril Lavigne", "I'm With You")
        val found = listOf(
            v("Avril Lavigne - I'm With You (Lyrics)", "7clouds"), v("Avril Lavigne - I'm With You (Audio)", "Avril Lavigne"),
            v("Avril Lavigne - Complicated"), v("Avril Lavigne - Complicated (Lyrics)", "7clouds"), v("Avril Lavigne - Sk8er Boi"),
            v("Michelle Branch - Everywhere", "michellebranchVEVO"), v("Michelle Branch - Breathe"), v("Michelle Branch - Everywhere (Live)"),
            v("Evanescence - My Immortal"), v("Evanescence - Bring Me To Life"), v("Kelly Clarkson - Because Of You"),
            v("Best of Evanescence", seconds = 5_000), v("Avril Lavigne - I'm With You (Live in Dublin)"), v("Avril Lavigne - I'm With You (Acoustic)"),
        )
        val out = YouTubeLike.arrangeSongs(found, song, listOf("Michelle Branch", "Evanescence", "Kelly Clarkson")).map { it.title }
        assertEquals(
            listOf(
                "Michelle Branch - Everywhere", "Evanescence - My Immortal", "Kelly Clarkson - Because Of You", "Avril Lavigne - Complicated",
                "Avril Lavigne - I'm With You (Live in Dublin)", "Michelle Branch - Breathe", "Evanescence - Bring Me To Life",
            ),
            out.take(7),
        )
        assertEquals(1, out.count { "I'm With You" in it })
        assertEquals(1, out.count { "Complicated" in it })
        assertFalse(out.any { "Best of" in it })
    }

    @Test
    fun withNoSimilarArtistsItsTheirOwnSongsAndTheRest() {
        val out = YouTubeLike.arrangeSongs(listOf(v("Someone - A Tune"), v("Avril Lavigne - Complicated"), v("Avril Lavigne - I'm With You")), YouTubeLike.Song("Avril Lavigne", "I'm With You"), emptyList())
        assertEquals(listOf("Avril Lavigne - Complicated", "Someone - A Tune"), out.map { it.title })
    }

    @Test
    fun otherVideosAreFoundByTheirSubject() {
        val q = YouTubeLike.subjectQuery("Why Does Everyone In The UK Look Rich Except You?", "UK Finance Simplified", listOf("uk finance simplified", "personal finance uk", "rich", "car finance", "debt", "cost of living"))
        assertEquals("Why Does Everyone UK Look|\"rich\"|\"personal finance uk\"|\"car finance\"", q)
        assertEquals("Fixing old boat", YouTubeLike.subjectQuery("Fixing an old boat", "x", emptyList()))
        assertEquals("\"Avril Lavigne\"|\"Evanescence\"", YouTubeLike.artistsQuery(listOf("Avril Lavigne", "Evanescence")))
    }

    @Test
    fun nearCopiesAndOneChannelDontFillTheRow() {
        val of = v("How to fix a leaking tap at home", "Handy")
        val out = YouTubeLike.arrange(
            listOf(v("How to fix a leaking tap at home!!", "Copy"), v("Changing a washer", "A"), v("Changing a washer", "B"), v("Bleeding a radiator", "A"), v("Unblocking a sink", "A"), v("Plumbing basics part 3", "C"), v("Plumbing basics part 4", "C")),
            of,
        )
        assertEquals(listOf("Changing a washer", "Bleeding a radiator", "Plumbing basics part 3", "Plumbing basics part 4"), out.map { it.title })
    }

    @Test
    fun recommendationsAreTheSameKindOfThing() {
        val song = v("Avril Lavigne - I'm With You", "AvrilLavigneVEVO", "10")
        val l = listOf(v("Protesters rally", "Associated Press", "25"), v("Busted - Year 3000", "Busted", "10"), v("Avril Lavigne - I'm With You (Live)", "x", "10"), v("A sketch", "x", "23"), v("Not known", "x"))
        assertEquals(listOf("Busted - Year 3000"), YouTubeLike.sameKind(l, song).map { it.title })
        assertEquals(listOf("A sketch"), YouTubeLike.sameKind(l, v("Panel show", "x", "24")).map { it.title })
        assertTrue(YouTubeLike.sameKind(l, v("Not known", "x")).isEmpty())
        assertEquals(4, YouTubeLike.withoutSameSong(l, song).size)
    }

    @Test
    fun theKindIsKeptWithAVideo() {
        assertEquals(listOf("10", null), YouTube.fromJson(YouTube.toJson(listOf(v("a", kind = "10"), v("b")))).map { it.kind })
        assertEquals("10", v("a", kind = "10").with(5, null).withViews(3).kind)
    }

    @Test
    fun deezerForReal() {
        assertEquals("", listOf("Avril Lavigne", "YUNGBLUD & Avril Lavigne", "a-ha", "Adele", "Stormzy", "UK Finance Simplified", "Relaxing music for sleep")
            .joinToString("\n") { a -> "DEEZER $a -> " + runCatching { YouTubeLike.similarArtists(a) } })
    }
}
