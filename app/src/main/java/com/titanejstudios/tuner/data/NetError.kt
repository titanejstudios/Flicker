package com.titanejstudios.tuner.data

/**
 * What went wrong with a connection, in a few plain words – without the server's address, your
 * network's or port numbers (Java's own messages include all of them).
 */
object NetError {
    fun brief(t: Throwable?): String {
        if (t == null) return "something went wrong"
        val chain = generateSequence(t) { it.cause }.take(5).toList()
        val msg = chain.joinToString(" ") { (it.message ?: "") + " " + it.javaClass.simpleName }.lowercase()
        return when {
            chain.any { it is java.net.SocketTimeoutException } || "timed out" in msg || "timeout" in msg || Regex("after \\d+ ?ms").containsMatchIn(msg) -> "it didn't answer in time"
            chain.any { it is java.net.UnknownHostException } || "unable to resolve host" in msg -> "no internet, or its address couldn't be found"
            "refused" in msg -> "it refused the connection"
            chain.any { it is java.net.ConnectException } || "failed to connect" in msg -> "couldn't connect"
            chain.any { it is javax.net.ssl.SSLException } || "ssl" in msg || "certificate" in msg -> "the secure connection failed"
            "reset" in msg || "unexpected end" in msg || "closed" in msg -> "the connection dropped"
            else -> Regex("\\b([45]\\d\\d)\\b").find(msg)?.let { "it said ${it.value}" } ?: "something went wrong"
        }
    }
}
