package com.titanejstudios.tuner.integrations

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * YouTube subtitles really off (or on). Telling YouTube's player "don't switch subtitles on" isn't
 * enough: it remembers on the box that subtitles were once turned on, and some videos switch them
 * on themselves. So when they're off, a small script inside YouTube's page:
 *  - forgets YouTube's remembered "subtitles on",
 *  - switches the player's subtitles off (several times while the video starts, as YouTube can turn
 *    them back on late), and hides any that still appear;
 * and the CC button changes them straight away, without reloading the video.
 */
object YouTubeCaptions {
    private val ORIGINS = setOf("https://www.youtube.com", "https://youtube.com", "https://www.youtube-nocookie.com", "https://m.youtube.com")

    /** Runs in YouTube's page from the very start; [on] is how it starts, a message can change it. */
    fun pageScript(on: Boolean): String = """
        (function(){
          if (!/(^|\.)youtube(-nocookie)?\.com$/.test(location.hostname) || window.__flickerCC) return;
          window.__flickerCC = true;
          var on = $on;
          function forget(){ try { for (var i = localStorage.length - 1; i >= 0; i--) { var k = localStorage.key(i);
            if (k && (k.indexOf('sticky-caption') >= 0 || k.indexOf('subtitlesModuleData') >= 0)) localStorage.removeItem(k); } } catch (e) {} }
          function look(){ var d = document.documentElement; if (!d) return; if (on) d.classList.remove('flicker-nocc'); else d.classList.add('flicker-nocc'); }
          function player(){ var p = document.getElementById('movie_player'); if (!p) return;
            try { if (on) { if (p.loadModule) p.loadModule('captions'); }
                  else { if (p.unloadModule) { p.unloadModule('captions'); p.unloadModule('cc'); } } } catch (e) {} }
          function css(){ var s = document.createElement('style');
            s.textContent = 'html.flicker-nocc .ytp-caption-window-container, html.flicker-nocc .caption-window { display: none !important; }';
            (document.head || document.documentElement).appendChild(s); look(); }
          if (!on) forget();
          if (document.documentElement) css(); else document.addEventListener('DOMContentLoaded', css);
          var n = 0, t = setInterval(function(){ player(); look(); if (++n >= 20) clearInterval(t); }, 1000);
          window.addEventListener('message', function(e){ var d = e.data;
            if (d && typeof d === 'object' && 'flickerCC' in d) { on = !!d.flickerCC; if (!on) forget(); look(); player(); } });
        })();
    """.trimIndent()

    /**
     * Adds [pageScript] to every web page inside [view] before anything loads (YouTube's page is
     * inside the player as a frame). False if this TV's web viewer can't, then the caller adds it another way.
     */
    fun apply(view: View, on: Boolean): Boolean {
        val pages = ArrayList<WebView>()
        collect(view, pages)
        if (pages.isEmpty()) return false
        val ok = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        if (ok) pages.forEach { w -> runCatching { WebViewCompat.addDocumentStartJavaScript(w, pageScript(on), ORIGINS) } }
        return ok
    }

    /** The CC button while a video plays (the player Flicker builds around YouTube's page). */
    fun switchInPlayer(view: View, on: Boolean) {
        val pages = ArrayList<WebView>()
        collect(view, pages)
        val js = "(function(){var f=document.querySelectorAll('iframe');for(var i=0;i<f.length;i++){try{f[i].contentWindow.postMessage({flickerCC:$on},'*');}catch(e){}}" +
            "try{if(typeof player!=='undefined'&&player){if($on){player.loadModule('captions');}else{player.unloadModule('captions');}}}catch(e){}})()"
        pages.forEach { runCatching { it.evaluateJavascript(js, null) } }
    }

    /** The CC button while a video plays (YouTube's own page, shown directly). */
    fun switchInPage(page: WebView, on: Boolean) {
        runCatching { page.evaluateJavascript("window.postMessage({flickerCC:$on},'*')", null) }
    }

    private fun collect(v: View, out: MutableList<WebView>) {
        if (v is WebView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
    }
}
