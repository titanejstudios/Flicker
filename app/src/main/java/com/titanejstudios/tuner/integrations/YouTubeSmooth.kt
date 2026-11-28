package com.titanejstudios.tuner.integrations

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.titanejstudios.tuner.data.AppLog

/**
 * Smooth YouTube on sticks short of power (Lite mode). YouTube's web player picks VP9 or AV1,
 * which older sticks decode badly inside a web page, so it stutters where the YouTube app (which
 * uses the stick's own decoder) doesn't. This tells YouTube's pages those formats aren't
 * available, so it sends H.264 (up to 1080p) – which every stick decodes in hardware.
 */
object YouTubeSmooth {

    private val ORIGINS = setOf("https://www.youtube.com", "https://www.youtube-nocookie.com")

    internal const val SCRIPT = """
(function(){
  var bad = /av01|vp0?9|vp8/i;
  try {
    if (window.MediaSource && MediaSource.isTypeSupported) {
      var ms = MediaSource.isTypeSupported.bind(MediaSource);
      MediaSource.isTypeSupported = function(t){ return bad.test(t||'') ? false : ms(t); };
    }
  } catch(e) {}
  try {
    var cp = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function(t){ return bad.test(t||'') ? '' : cp.call(this, t); };
  } catch(e) {}
  try {
    var mc = navigator.mediaCapabilities;
    if (mc && mc.decodingInfo) {
      var di = mc.decodingInfo.bind(mc);
      mc.decodingInfo = function(c){
        var t = (c && ((c.video && c.video.contentType) || (c.audio && c.audio.contentType))) || '';
        return bad.test(t) ? Promise.resolve({supported:false, smooth:false, powerEfficient:false}) : di(c);
      };
    }
  } catch(e) {}
})();
"""

    private var logged = false

    /** Adds the script to every web page inside [view] (call before anything loads). False if this TV's WebView can't. */
    fun apply(view: View): Boolean {
        val pages = ArrayList<WebView>()
        collect(view, pages)
        if (pages.isEmpty()) return false
        val ok = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        if (ok) pages.forEach { w -> runCatching { WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, ORIGINS) } }
        if (!logged) {
            logged = true
            AppLog.info(if (ok) "YouTube: smoother playback on (H.264, up to 1080p)" else "YouTube: this TV's web viewer is too old for smoother playback")
        }
        return ok
    }

    private fun collect(v: View, out: MutableList<WebView>) {
        if (v is WebView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
    }
}
