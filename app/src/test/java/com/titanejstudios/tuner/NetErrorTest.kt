package com.titanejstudios.tuner

import com.titanejstudios.tuner.data.NetError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NetErrorTest {
    @Test
    fun noAddressesJustWhatHappened() {
        val e = java.net.SocketTimeoutException("failed to connect to example.com/203.0.113.5 (port 443) from /192.168.1.120 (port 56774) after 20000ms")
        val s = NetError.brief(e)
        assertEquals("it didn't answer in time", s)
        assertFalse(s.contains("192.168") || s.contains("example.com"))
        assertEquals("no internet, or its address couldn't be found", NetError.brief(java.net.UnknownHostException("example.com")))
        assertEquals("it refused the connection", NetError.brief(java.net.ConnectException("Connection refused")))
        assertEquals("it said 503", NetError.brief(IllegalStateException("Server said 503")))
    }
}
