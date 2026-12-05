package com.titanejstudios.tuner.data

import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Tries a playlist before it's saved: logs in (Xtream) or reads the start of the playlist (M3U).
 * Says in plain words what's wrong, so a typo is spotted on the spot rather than an empty Home.
 */
object SourceCheck {

    /** null when it worked, otherwise why not. Runs on a background thread (it goes online). */
    fun check(src: Source): String? = try {
        when (src) {
            is Source.Xtream -> checkXtream(src)
            is Source.M3u -> checkM3u(src)
        }
    } catch (e: Exception) {
        // Can't find the server: a typo, or no internet at all? Ask for a well-known address.
        if (e is UnknownHostException && runCatching { java.net.InetAddress.getByName("connectivitycheck.gstatic.com") }.isFailure) {
            "This device isn't connected to the internet"
        } else reason(e, src is Source.Xtream)
    }

    private fun checkXtream(src: Source.Xtream): String? {
        val server = XtreamClient.normaliseServer(src.server)
        if (!server.startsWith("http://") && !server.startsWith("https://")) return "The server address should start with http:// (e.g. http://provider.com:8080)"
        val info = try {
            JSONObject(Http.readText(XtreamClient.loginUrl(src)))
        } catch (e: org.json.JSONException) {
            return "That server answered, but not like an IPTV login – check the address (and the port, e.g. :8080)"
        }
        return xtreamProblem(info)
    }

    /** What's wrong with an Xtream login reply (null when it's fine). */
    fun xtreamProblem(info: JSONObject): String? {
        val user = info.optJSONObject("user_info") ?: return "That server answered, but not like an IPTV login – check the address (and the port, e.g. :8080)"
        if (user.optInt("auth", 0) != 1) return "Wrong username or password"
        val status = user.optString("status")
        val exp = user.optString("exp_date").toLongOrNull()
        return when {
            status.equals("Expired", true) || (exp != null && exp > 0 && exp * 1000 < System.currentTimeMillis()) -> "This account has expired – renew it with your provider"
            status.equals("Banned", true) || status.equals("Disabled", true) -> "Your provider says this account is ${status.lowercase()}"
            else -> null
        }
    }

    private fun checkM3u(src: Source.M3u): String? {
        val url = src.playlistUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "The playlist link should start with http:// or https://"
        // An Xtream-style link (get.php?username=…): the login says more than the playlist would.
        XtreamClient.apiFromM3u(url)?.let { api ->
            runCatching { JSONObject(Http.readText(api)) }.getOrNull()?.let { info -> xtreamProblem(info)?.let { return it } }
        }
        // The first few KB are enough to see it's a playlist (the whole thing can be big).
        val head = Http.open(url).use { input ->
            val buf = ByteArray(8 * 1024)
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            String(buf, 0, n, Charsets.UTF_8)
        }
        return m3uProblem(head)
    }

    /** What's wrong with the start of a downloaded playlist (null when it looks like one). */
    fun m3uProblem(head: String): String? {
        val t = head.trimStart('﻿', ' ', '\n', '\r', '\t')
        return when {
            t.isEmpty() -> "The playlist link worked but sent nothing back – check it with your provider"
            t.startsWith("#EXTM3U") || t.contains("#EXTINF") -> null
            t.startsWith("<") -> "That link opens a web page, not a playlist – check the link"
            else -> "That link isn't a playlist – check the link"
        }
    }

    /** A plain reason for a failure to reach the server. */
    fun reason(e: Throwable, xtream: Boolean): String {
        val code = Regex("HTTP (\\d{3})").find(e.message ?: "")?.groupValues?.get(1)?.toIntOrNull()
        val msg = e.message.orEmpty()
        return when {
            "Login failed" in msg -> "Wrong username or password"
            msg.startsWith("Account status is") -> "Your provider says: ${msg.removePrefix("Account status is").trim().trim('"')} – check with them"
            "didn't reply like an Xtream" in msg -> "That server answered, but not like an IPTV login – check the address (and the port, e.g. :8080)"
            e is UnknownHostException -> "Can't find that server – check the address"
            e is MalformedURLException || e is IllegalArgumentException -> "That address isn't quite right – check it"
            e is ConnectException -> "That server isn't answering – check the address and port (e.g. :8080)"
            e is SocketTimeoutException -> "That server took too long to answer – check the address, or try again in a minute"
            e is SSLException -> "Couldn't connect securely – try http:// instead of https://"
            code == 401 || code == 403 -> if (xtream) "Wrong username or password" else "The provider refused this link – check the username and password in it"
            code == 404 -> "Nothing at that address – check it"
            code != null && code >= 500 -> "The provider's server has a problem right now (error $code) – try again later"
            e is IOException -> "Couldn't connect: ${e.message ?: "unknown problem"}"
            else -> "Couldn't check it: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
