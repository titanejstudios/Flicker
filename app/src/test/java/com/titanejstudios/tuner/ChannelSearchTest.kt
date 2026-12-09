package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.ChannelSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelSearchTest {
    private fun hit(q: String, name: String, number: Int = 0) = ChannelSearch.score(q, name, number) > 0

    @Test
    fun spacesPunctuationAndPrefixesDontMatter() {
        assertTrue(hit("itv1", "UK | ITV 1 HD"))
        assertTrue(hit("itv 1", "ITV1"))
        assertTrue(hit("sky sports", "SKYSPORTS MAIN EVENT"))
        assertTrue(hit("e4", "[UK] E4 +1"))
        assertEquals(listOf("itv", "london"), ChannelSearch.words("ITV - London"))
    }

    @Test
    fun numberWordsMatchDigits() {
        assertTrue(hit("bbc one", "BBC 1 HD"))
        assertTrue(hit("bbc 2", "UK: BBC Two"))
        assertTrue(!hit("snooker", "BBC One"))
    }

    @Test
    fun aNumberFindsThatChannelFirst() {
        data class C(val name: String, val number: Int)
        val list = listOf(C("Channel 101 Gold", 5), C("BBC One", 101), C("Film4", 14))
        assertEquals("BBC One", ChannelSearch.find("101", list, { it.name }, { it.number }).first().name)
    }

    @Test
    fun closerNamesComeFirst() {
        val list = listOf("UK | BBC One Scotland HD", "BBC One", "CBBC")
        assertEquals(listOf("BBC One", "UK | BBC One Scotland HD"), ChannelSearch.find("bbc one", list, { it }))
    }
}
