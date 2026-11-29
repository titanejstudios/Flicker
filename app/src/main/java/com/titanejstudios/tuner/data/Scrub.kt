package com.titanejstudios.tuner.data

/**
 * Takes private details out of text before it leaves the device in a crash report: links
 * (playlist links carry usernames and passwords), passwords, tokens, keys (including the VPN's)
 * and e-mail addresses. Shared with the PC version.
 */
object Scrub {
    private val urls = Regex("""(?i)\b(?:https?|rtmp|rtsp|udp|rtp|smb|ftp)://\S+""")
    private val secrets = Regex("""(?i)\b(username|user|password|pass|pwd|token|x-plex-token|api_?key|key|secret|auth|privatekey|private_key)\s*([=:])\s*[^\s&,;"']+""")
    // WireGuard keys and other long base64 strings.
    private val base64Keys = Regex("""[A-Za-z0-9+/]{40,}={0,2}""")
    private val emails = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")

    fun text(text: String?): String? = text?.let { t ->
        t.replace(urls, "[link]")
            .replace(secrets) { m -> m.groupValues[1] + m.groupValues[2] + "[hidden]" }
            .replace(base64Keys, "[hidden]")
            .replace(emails, "[email]")
    }
}
