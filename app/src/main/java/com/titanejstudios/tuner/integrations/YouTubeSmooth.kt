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

    /**
     * The page script: with [h264Only], VP9/AV1/VP8 count as unsupported; with [maxHeight] > 0,
     * anything taller than that does too (YouTube then picks a smaller picture).
     */
    internal fun script(h264Only: Boolean, maxHeight: Int): String = """
(function(){
  var bad = ${if (h264Only) "/av01|vp0?9|vp8/i" else "null"};
  var maxH = $maxHeight;
  function tooBig(t){ if (!maxH) return false; var m = /height=(\d+)/.exec(t||''); return !!m && parseInt(m[1],10) > maxH; }
  function no(t){ return (bad && bad.test(t||'')) || tooBig(t); }
  try {
    if (window.MediaSource && MediaSource.isTypeSupported) {
      var ms = MediaSource.isTypeSupported.bind(MediaSource);
      MediaSource.isTypeSupported = function(t){ return no(t) ? false : ms(t); };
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
        var big = maxH && v && v.height > maxH;
        return (no(t) || big) ? Promise.resolve({supported:false, smooth:false, powerEfficient:false}) : di(c);
      };
    }
  } catch(e) {}
})();
"""

    private var logged = false

    /**
     * For a player about to load: H.264 on sticks short of power (Lite mode), and the picture
     * capped at [quality] ("1080", "720"; "auto" = no cap). Does nothing when neither applies.
     */
    fun forPlayer(view: View, quality: String): Boolean {
        val h264 = com.titanejstudios.tuner.data.Lite.on
        val cap = quality.toIntOrNull() ?: 0
        if (!h264 && cap == 0) return false
        return apply(view, h264, cap)
    }

    /** Adds the script to every web page inside [view] (call before anything loads). False if this TV's WebView can't. */
    fun apply(view: View, h264Only: Boolean = true, maxHeight: Int = 0): Boolean {
        val pages = ArrayList<WebView>()
        collect(view, pages)
        if (pages.isEmpty()) return false
        val ok = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        val code = script(h264Only, maxHeight)
        if (ok) pages.forEach { w -> runCatching { WebViewCompat.addDocumentStartJavaScript(w, code, ORIGINS) } }
        if (!logged) {
            logged = true
            AppLog.info(
                if (ok) "YouTube: " + listOfNotNull(if (h264Only) "smoother playback on (H.264, up to 1080p)" else null, if (maxHeight > 0) "picture up to ${maxHeight}p" else null).joinToString(", ")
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
