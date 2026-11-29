package com.titanejstudios.tuner.integrations

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.titanejstudios.tuner.data.AppLog

/**
 * Smooth YouTube on sticks short of power (Lite mode, or a stick known to struggle). YouTube's web player picks VP9 or AV1,
 * which older sticks decode badly inside a web page, so it stutters where the YouTube app (which
 * uses the stick's own decoder) doesn't. This tells YouTube's pages those formats aren't
 * available, so it sends H.264 (up to 1080p) – which every stick decodes in hardware.
 */
object YouTubeSmooth {

    private val ORIGINS = setOf("https://www.youtube.com", "https://www.youtube-nocookie.com")

    /**
     * The page script: with [h264Only], VP9/AV1/VP8 count as unsupported; with [maxHeight] > 0,
     * anything taller than that does too; with [maxFps] > 0, anything smoother (60 fps) too.
     * YouTube then picks what's left: H.264 at a size and frame rate the stick copes with.
     */
    internal fun script(h264Only: Boolean, maxHeight: Int, maxFps: Int = 0): String = """
(function(){
  if (window.__flickerSmooth) return; window.__flickerSmooth = 1;
  var bad = ${if (h264Only) "/av01|vp0?9|vp8/i" else "null"};
  var maxH = $maxHeight, maxF = $maxFps;
  function num(re, t){ var m = re.exec(t||''); return m ? parseFloat(m[1]) : 0; }
  function no(t){
    return (bad && bad.test(t||'')) || (maxH && num(/height=(\d+)/, t) > maxH) || (maxF && num(/framerate=([\d.]+)/, t) > maxF + 1);
  }
  try {
    if (window.MediaSource && MediaSource.isTypeSupported) {
      var ms = MediaSource.isTypeSupported.bind(MediaSource);
      MediaSource.isTypeSupported = function(t){ return no(t) ? false : ms(t); };
    }
  } catch(e) {}
  try {
    if (window.ManagedMediaSource && ManagedMediaSource.isTypeSupported) {
      var mms = ManagedMediaSource.isTypeSupported.bind(ManagedMediaSource);
      ManagedMediaSource.isTypeSupported = function(t){ return no(t) ? false : mms(t); };
    }
  } catch(e) {}
  try {
    var cp = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function(t){ return no(t) ? '' : cp.call(this, t); };
  } catch(e) {}
  try {
    var mc = navigator.mediaCapabilities;
    if (mc && mc.decodingInfo) {
      var di = mc.decodingInfo.bind(mc);
      mc.decodingInfo = function(c){
        var v = c && c.video;
        var t = (v && v.contentType) || (c && c.audio && c.audio.contentType) || '';
        var big = v && ((maxH && v.height > maxH) || (maxF && v.framerate > maxF + 1));
        return (no(t) || big) ? Promise.resolve({supported:false, smooth:false, powerEfficient:false}) : di(c);
      };
    }
  } catch(e) {}
})();
"""

    /** This stick needs help with YouTube: Lite mode, or it's one known to be short of power. */
    val needed: Boolean
        get() = com.titanejstudios.tuner.data.Lite.on || com.titanejstudios.tuner.data.Lite.lowMemoryDevice ||
            com.titanejstudios.tuner.data.Lite.weakModel(com.titanejstudios.tuner.data.Lite.deviceName)

    /**
     * What to ask YouTube for: H.264 at up to 720p and 30 fps on sticks that need help ("auto"),
     * otherwise only the cap chosen in Quality. Null = leave YouTube to choose.
     */
    fun scriptFor(quality: String): String? {
        val cap = quality.toIntOrNull() ?: 0
        return when {
            needed -> script(true, if (cap > 0) cap else 720, 30)
            cap > 0 -> script(false, cap)
            else -> null
        }
    }

    /** Whether this TV's web viewer can add the script to YouTube's player inside Flicker's page. */
    val canAddToFrames: Boolean
        get() = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)

    /**
     * For older web viewers: Flicker fetches YouTube's embed page itself and puts the script at the
     * top, so it runs before YouTube's player. Only for the page itself (not videos or pictures).
     */
    fun intercept(request: android.webkit.WebResourceRequest, script: String): android.webkit.WebResourceResponse? {
        val url = request.url ?: return null
        if (request.method != "GET" || url.host?.endsWith("youtube.com") != true || url.path?.startsWith("/embed/") != true) return null
        return runCatching {
            val c = (java.net.URL(url.toString()).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                request.requestHeaders?.forEach { (k, v) -> setRequestProperty(k, v) }
                android.webkit.CookieManager.getInstance().getCookie(url.toString())?.let { setRequestProperty("Cookie", it) }
            }
            c.headerFields["Set-Cookie"]?.forEach { android.webkit.CookieManager.getInstance().setCookie(url.toString(), it) }
            val html = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            val tag = "<script>$script</script>"
            val i = html.indexOf("<head>", ignoreCase = true)
            val out = if (i >= 0) html.substring(0, i + 6) + tag + html.substring(i + 6) else tag + html
            if (!logged) {
                logged = true
                AppLog.info("YouTube: smoother playback on (added to the page)")
            }
            android.webkit.WebResourceResponse("text/html", "utf-8", c.responseCode, c.responseMessage ?: "OK", mapOf("Cache-Control" to "no-cache"), out.byteInputStream())
        }.onFailure { AppLog.warn("YouTube: couldn't prepare the page", it) }.getOrNull()
    }

    private var logged = false

    /**
     * For a player about to load: H.264 on sticks short of power (Lite mode), and the picture
     * capped at [quality] ("1080", "720"; "auto" = no cap). Does nothing when neither applies.
     */
    fun forPlayer(view: View, quality: String): Boolean {
        val code = scriptFor(quality) ?: return false
        return apply(view, code, needed, quality.toIntOrNull() ?: if (needed) 720 else 0)
    }

    /** Adds the script to every web page inside [view] (call before anything loads). False if this TV's WebView can't. */
    fun apply(view: View, code: String, h264Only: Boolean, maxHeight: Int): Boolean {
        val pages = ArrayList<WebView>()
        collect(view, pages)
        if (pages.isEmpty()) return false
        val ok = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        if (ok) pages.forEach { w -> runCatching { WebViewCompat.addDocumentStartJavaScript(w, code, ORIGINS) } }
        if (!logged) {
            logged = true
            AppLog.info(
                if (ok) "YouTube: " + listOfNotNull(if (h264Only) "smoother playback on (H.264, 30 fps)" else null, if (maxHeight > 0) "picture up to ${maxHeight}p" else null).joinToString(", ")
                else "YouTube: this TV's web viewer is too old for smoother playback or a quality choice"
            )
        }
        return ok
    }

    private fun collect(v: View, out: MutableList<WebView>) {
        if (v is WebView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
    }
}
