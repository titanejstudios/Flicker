package com.titanejstudios.tuner.integrations

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * IMDb ratings, through OMDb (omdbapi.com – IMDb has no public API of its own). Needs a free
 * OMDb key (1,000 lookups a day); Flicker remembers each rating for months.
 */
object Omdb {
    /** The day's lookups are used up. */
    class LimitReached : java.io.IOException("OMDb's daily limit is reached")

    /**
     * IMDb's rating for [imdbId] ("7.3"), or null if it hasn't got one. Blocking. Throws if OMDb
     * couldn't be asked ([LimitReached] when the day's lookups are used up).
     */
    fun imdbRating(apiKey: String, imdbId: String): Double? {
        val url = "https://www.omdbapi.com/?i=" + URLEncoder.encode(imdbId, "UTF-8") + "&apikey=" + URLEncoder.encode(apiKey.trim(), "UTF-8")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
        }
        try {
            val code = c.responseCode
            if (code != 200) {
                val said = runCatching { c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
                if (limitReached(said)) throw LimitReached()
                throw java.io.IOException("OMDb said $code")
            }
            val o = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            if (!o.optString("Response").equals("True", ignoreCase = true)) {
                if (limitReached(o.optString("Error"))) throw LimitReached()
                return null
            }
            return o.optString("imdbRating").toDoubleOrNull()
        } finally {
            c.disconnect()
        }
    }

    /** OMDb answers "Request limit reached!" once the day's lookups are used up. */
    internal fun limitReached(said: String): Boolean = said.contains("limit reached", ignoreCase = true)
}
