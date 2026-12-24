package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.Plex
import com.titanejstudios.tuner.integrations.Tmdb
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseHeroTest {
    @Test
    fun plexBadgesFromTheLibraryList() {
        assertEquals(listOf("4K", "5.1"), Plex("test").qualityOf(JSONObject("""{"videoResolution":"4k","audioChannels":6}""")))
        assertEquals(listOf("1080P", "7.1"), Plex("test").qualityOf(JSONObject("""{"videoResolution":"1080","audioChannels":8}""")))
        assertEquals(listOf("SD"), Plex("test").qualityOf(JSONObject("""{"videoResolution":"sd","audioChannels":2}""")))
        assertEquals(emptyList<String>(), Plex("test").qualityOf(null))
    }

    @Test
    fun englishPngLogoFirst() {
        val o = JSONObject(
            """{"images":{"logos":[
                {"iso_639_1":"en","file_path":"/a.svg"},
                {"iso_639_1":"fr","file_path":"/b.png"},
                {"iso_639_1":"en","file_path":"/c.png"}
            ]}}""",
        )
        assertEquals("https://image.tmdb.org/t/p/w500/c.png", Tmdb.logoOf(o))
        // No English one: any PNG; none at all: no logo (the title's written instead).
        assertEquals("https://image.tmdb.org/t/p/w500/b.png", Tmdb.logoOf(JSONObject("""{"images":{"logos":[{"iso_639_1":"fr","file_path":"/b.png"}]}}""")))
        assertNull(Tmdb.logoOf(JSONObject("""{"images":{"logos":[]}}""")))
        assertNull(Tmdb.logoOf(JSONObject("{}")))
    }
}
