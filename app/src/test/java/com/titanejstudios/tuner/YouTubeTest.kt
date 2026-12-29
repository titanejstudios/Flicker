package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.YouTube
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTest {
    private fun v(id: String, title: String = "Some video $id", channel: String? = "UC$id", live: String? = null) = YouTube.Video(id, title, "Ch $id", null, 0L, channel, live = live)

    @Test
    fun upNextMixesTheChannelWithVideosLikeIt() {
        val out = YouTube.upNextMix(listOf(v("c1"), v("c2"), v("c3")), listOf(v("r1"), v("r2"), v("r3"), v("c2")), listOf(v("p1"), v("r1")))
        assertEquals(listOf("c1", "r1", "r2", "c2", "r3", "c3", "p1"), out.map { it.id })
        assertEquals(listOf("r1", "p1"), YouTube.upNextMix(emptyList(), listOf(v("r1")), listOf(v("p1"))).map { it.id })
        assertTrue(YouTube.upNextMix(emptyList(), emptyList(), emptyList()).isEmpty())
        assertEquals(12, YouTube.upNextMix((1..20).map { v("c$it") }, (1..20).map { v("r$it") }, emptyList()).size)
    }

    @Test
    fun becauseYouWatchedUsesDifferentChannels() {
        val l = listOf(v("live", live = "live"), v("a1", channel = "UCa"), v("a2", channel = "UCa"), v("words", title = "[HD] #1"), v("b1", channel = "UCb"), v("c1", channel = "UCc"))
        assertEquals(listOf("a1", "b1"), YouTube.becauseOf(l).map { it.id })
    }

    @Test
    fun onlyTheFullPermissionCanLike() {
        assertTrue(YouTube.canChange("https://www.googleapis.com/auth/youtube openid"))
        assertFalse(YouTube.canChange("https://www.googleapis.com/auth/youtube.readonly openid"))
        assertFalse(YouTube.canChange(null))
    }

    @Test
    fun commentsAreRead() {
        val l = YouTube.parseComments(JSONObject("""{"items":[
            {"snippet":{"totalReplyCount":2,"topLevelComment":{"snippet":{"authorDisplayName":"@sam","textDisplay":"Lovely & clear","likeCount":7,"publishedAt":"2026-12-01T10:00:00Z"}}}},
            {"snippet":{"totalReplyCount":0,"topLevelComment":{"snippet":{"authorDisplayName":"@x","textDisplay":"  "}}}}]}"""))
        assertEquals(1, l.size)
        assertEquals("sam", l[0].author)
        assertEquals("Lovely & clear", l[0].text)
        assertEquals(7L, l[0].likes)
        assertEquals(2, l[0].replies)
        assertTrue(l[0].at > 0)
        assertTrue(YouTube.parseComments(JSONObject("{}")).isEmpty())
    }

    @Test
    fun subscribingNamesTheChannel() {
        assertEquals("UCabc", YouTube.subscribeBody("UCabc").getJSONObject("snippet").getJSONObject("resourceId").getString("channelId"))
    }
}
