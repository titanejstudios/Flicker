package com.titanejstudios.tuner.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.EnumProgress
import org.cef.CefApp
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.callback.CefCallback
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefFocusHandler
import org.cef.handler.CefFocusHandlerAdapter
import org.cef.handler.CefKeyboardHandler
import org.cef.handler.CefKeyboardHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import org.json.JSONObject
import java.io.File
import javax.swing.SwingUtilities

/**
 * A small web browser (Chromium) inside Flicker, only for YouTube's own embedded player – VLC can't
 * play YouTube, and YouTube asks apps to use its player. It's about 100 MB, so it isn't in the
 * installer: it's fetched the first time a YouTube video's played, and kept in .tuner/browser.
 */
object YouTubeBrowser {
    sealed class State {
        object Off : State()
        /** Downloading ([percent] 0–100, or null while unpacking and starting). */
        class Getting(val percent: Int?) : State()
        object Ready : State()
        class Failed(val why: String) : State()
    }

    var state by mutableStateOf<State>(State.Off)
        private set

    private val home get() = File(System.getProperty("user.home"), ".tuner")
    private var app: CefApp? = null
    /** Checking the browser: write down more of what it does (.tuner/browser.log). */
    internal var checking = false

    /** Gets the browser ready (downloading it if need be). Safe to call again; after a failure it tries again. */
    fun prepare() {
        if (state is State.Getting || state is State.Ready) return
        state = State.Getting(null)
        Thread({
            val r = runCatching {
                val b = CefAppBuilder()
                b.setInstallDir(File(home, "browser"))
                b.setProgressHandler { step, percent ->
                    val p = if (step == EnumProgress.DOWNLOADING && percent >= 0f) percent.toInt() else null
                    SwingUtilities.invokeLater { if (state is State.Getting) state = State.Getting(p) }
                }
                b.cefSettings.windowless_rendering_enabled = false
                b.cefSettings.root_cache_path = File(home, "browser-data").absolutePath
                b.cefSettings.cache_path = File(home, "browser-data").absolutePath
                b.cefSettings.locale = "en-GB"
                // (No "welcome to Chromium" window: hidden inside another app, it left the browser waiting for ever.)
                b.addJcefArgs("--no-first-run")
                b.addJcefArgs("--autoplay-policy=no-user-gesture-required")
                // The Steam Deck: no "unlock your wallet" question, and the same kind of window as Flicker's.
                if (PcSystem.isLinux) b.addJcefArgs("--password-store=basic", "--ozone-platform=x11")
                if (checking) b.cefSettings.log_severity = org.cef.CefSettings.LogSeverity.LOGSEVERITY_INFO
                b.cefSettings.log_file = File(home, "browser.log").absolutePath
                app = b.build()
            }
            r.onFailure { AppLog.warn("YouTube's player couldn't start", it) }
            SwingUtilities.invokeLater {
                state = r.fold({ State.Ready }, { State.Failed(if (it is java.io.IOException) "Couldn't download YouTube's player – check the internet connection" else "YouTube's player couldn't start on this computer") })
            }
        }, "youtube-browser").apply { isDaemon = true }.start()
    }

    internal fun client(): CefClient = (app ?: throw IllegalStateException("The browser isn't ready")).createClient()
}

/** One YouTube video in the browser: where it's got to, and what can be done with it. (Made and used on Swing's thread.) */
class YouTubePcPlayer(
    private val onFull: (Boolean) -> Unit,
    private val onEscape: () -> Unit,
    private val onF11: () -> Unit,
) {
    var position by mutableStateOf(0f)
        private set
    var length by mutableStateOf(0f)
        private set
    var ended by mutableStateOf(false)
        private set
    /** YouTube's error number (101 and 150: the owner doesn't allow other apps), or null. */
    var error by mutableStateOf<Int?>(null)
        private set

    /** What's being played: reports from the page before are ignored. */
    private var now = 0
    private val client: CefClient = YouTubeBrowser.client()
    private var browser: CefBrowser? = null
    /** What goes on screen. */
    val panel = javax.swing.JPanel(java.awt.BorderLayout()).apply { background = java.awt.Color.BLACK }

    init {
        // YouTube's own full-screen button.
        client.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onFullscreenModeChange(browser: CefBrowser?, fullscreen: Boolean) = SwingUtilities.invokeLater { onFull(fullscreen) }
        })
        // Links out of the player open in your usual browser.
        client.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(browser: CefBrowser?, frame: CefFrame?, url: String?, name: String?): Boolean {
                if (url != null && url.startsWith("https://")) SwingUtilities.invokeLater { openInBrowser(url) }
                return true
            }
        })
        // Linux: Flicker keeps the keyboard, even once the video's been clicked – keys that go to the
        // browser there never arrive (Esc couldn't leave full screen) – and works the video itself.
        // Windows: see WindowsKeys.
        if (PcSystem.isLinux) client.addFocusHandler(object : CefFocusHandlerAdapter() {
            override fun onSetFocus(browser: CefBrowser?, source: CefFocusHandler.FocusSource?): Boolean = true

            override fun onGotFocus(browser: CefBrowser?) {
                browser?.setFocus(false)
                SwingUtilities.invokeLater {
                    val w = SwingUtilities.getWindowAncestor(panel) ?: return@invokeLater
                    val to = w.mostRecentFocusOwner ?: w
                    java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().clearGlobalFocusOwner()
                    w.requestFocus()
                    to.requestFocus()
                }
            }
        })
        // Any keys the web page does get: Esc and F11 still have to work.
        client.addKeyboardHandler(object : CefKeyboardHandlerAdapter() {
            override fun onPreKeyEvent(browser: CefBrowser?, e: CefKeyboardHandler.CefKeyEvent?, shortcut: BoolRef?): Boolean {
                if (e == null || e.type != CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_RAWKEYDOWN) return false
                when (e.windows_key_code) {
                    27 -> SwingUtilities.invokeLater { onEscape() }
                    122 -> SwingUtilities.invokeLater { onF11() }
                    else -> return false
                }
                return true
            }
        })
        // Flicker's own page (SITE) comes from Flicker, not the internet. Nothing else can read or answer it.
        client.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun getResourceRequestHandler(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, isNavigation: Boolean, isDownload: Boolean, initiator: String?, noDefault: BoolRef?,
            ): CefResourceRequestHandler? {
                val url = request?.url ?: return null
                if (!url.startsWith(SITE)) return null
                return object : CefResourceRequestHandlerAdapter() {
                    override fun getResourceHandler(browser: CefBrowser?, frame: CefFrame?, request: CefRequest?): CefResourceHandler = Reply(answer(url))
                }
            }
        })
    }

    /** What Flicker sends back to its own page. */
    private class Reply(private val what: Pair<String, ByteArray>?) : CefResourceHandlerAdapter() {
        private var sent = 0
        override fun processRequest(request: CefRequest?, callback: CefCallback?): Boolean {
            callback?.Continue()
            return true
        }

        override fun getResponseHeaders(response: CefResponse, length: IntRef, redirect: StringRef?) {
            response.status = if (what == null) 404 else 200
            response.mimeType = what?.first ?: "text/plain"
            // YouTube wants to know who's asking (error 153 without it).
            response.setHeaderByName("Referrer-Policy", "strict-origin-when-cross-origin", true)
            length.set(what?.second?.size ?: 0)
        }

        override fun readResponse(out: ByteArray, max: Int, read: IntRef, callback: CefCallback?): Boolean {
            val all = what?.second ?: ByteArray(0)
            val n = minOf(max, all.size - sent)
            if (n <= 0) {
                read.set(0)
                return false
            }
            all.copyInto(out, 0, sent, sent + n)
            sent += n
            read.set(n)
            return true
        }
    }

    /** Plays a YouTube video from [from] seconds. */
    fun play(id: String, from: Float) =
        if (clip != null) load("file?") else load("play?id=${id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}&from=${from.toInt()}")

    /** For checking the browser itself: this video file is played instead of YouTube's. */
    var clip: File? = System.getenv("FLICKER_CHECK_CLIP")?.let { File(it) }?.takeIf { it.isFile }

    private fun load(what: String) {
        now++
        position = 0f
        length = 0f
        ended = false
        error = null
        val url = "$SITE$what&n=$now"
        val b = browser
        if (b != null) return b.loadURL(url)
        browser = client.createBrowser(url, false, false).also {
            panel.add(it.uiComponent, java.awt.BorderLayout.CENTER)
            panel.revalidate()
        }
    }

    private fun js(code: String) = runCatching { browser?.let { it.executeJavaScript(code, it.url, 0) } }

    /** Space, ← and → when Flicker has the keyboard. */
    fun togglePause() = js("if(window.P){P.getPlayerState()==1?P.pauseVideo():P.playVideo()}else if(window.v){v.paused?v.play():v.pause()}")
    fun skip(seconds: Int) = js("if(window.P)P.seekTo(Math.max(0,P.getCurrentTime()+($seconds)),true);else if(window.v)v.currentTime+=($seconds)")

    fun leaveFull() = js("if(document.fullscreenElement)document.exitFullscreen()")

    /** Windows: once the video's been clicked, neither Flicker nor the browser hears Esc or F11, so they're watched for. */
    private val keys = if (PcSystem.isLinux) null else WindowsKeys(mapOf(0x1B to onEscape, 0x7A to onF11))

    fun close() {
        keys?.stop()
        browser?.close(true)
        browser = null
        panel.removeAll()
        client.dispose()
    }

    /** One of the page's requests: (kind, contents), or null when there's no such thing. */
    private fun answer(url: String): Pair<String, ByteArray>? {
        val path = url.removePrefix(SITE).substringBefore('?')
        val q = url.substringAfter('?', "").split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val n = q["n"]?.toIntOrNull() ?: 0
        return when (path) {
            "play" -> "text/html" to youTubePage(q["id"].orEmpty(), q["from"]?.toIntOrNull() ?: 0, n).toByteArray()
            "file" -> "text/html" to filePage(n).toByteArray()
            "clip" -> clip?.let { "video/webm" to it.readBytes() }
            "state" -> {
                val o = runCatching { JSONObject(q["o"].orEmpty()) }.getOrNull() ?: return null
                SwingUtilities.invokeLater { heard(o) }
                "text/plain" to "ok".toByteArray()
            }
            else -> null
        }
    }

    private fun heard(o: JSONObject) {
        if (o.optInt("n") != now) return
        o.optDouble("t").takeIf { !it.isNaN() }?.let { position = it.toFloat() }
        o.optDouble("d").takeIf { !it.isNaN() && it > 0 }?.let { length = it.toFloat() }
        if (o.optBoolean("end")) ended = true else if (o.optBoolean("playing")) ended = false
        if (o.has("error")) error = o.optInt("error")
    }

    companion object {
        /** How Flicker introduces itself to YouTube: as YouTube asks of apps, its name as a web address (it isn't a real site). */
        const val SITE = "https://com.titanejstudios.flicker/"

        private const val HEAD = "<!doctype html><meta charset=utf-8><style>html,body,#p,video{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style>"
        private fun say(n: Int) = "function say(o){o.n=$n;fetch('state?o='+encodeURIComponent(JSON.stringify(o)),{cache:'no-store'}).catch(()=>{})}"

        /** YouTube's embedded player, telling Flicker where it's got to every second. */
        internal fun youTubePage(id: String, from: Int, n: Int): String {
            val safe = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(20)
            return """$HEAD<div id=p></div><script>${say(n)}
var P;function onYouTubeIframeAPIReady(){P=new YT.Player('p',{width:'100%',height:'100%',videoId:'$safe',
playerVars:{autoplay:1,start:$from,rel:0,playsinline:1,origin:location.origin},events:{
onReady:e=>{e.target.playVideo();setInterval(()=>say({t:P.getCurrentTime(),d:P.getDuration(),playing:P.getPlayerState()==1}),1000)},
onStateChange:e=>{if(e.data==0)say({t:P.getDuration(),d:P.getDuration(),end:true})},onError:e=>say({error:e.data})}})}
</script><script src="https://www.youtube.com/iframe_api" onerror="say({error:-1})"></script>"""
        }

        private fun filePage(n: Int): String =
            """$HEAD<video id=v autoplay></video><script>${say(n)}
var v=document.getElementById('v');v.onerror=()=>say({error:v.error?v.error.code:-2});v.src='clip';
setInterval(()=>say({t:v.currentTime,d:v.duration||0,playing:!v.paused,end:v.ended}),500)</script>"""

        /** Why it won't play, in words. */
        fun reason(error: Int): String = when (error) {
            100 -> "This video has been removed or made private."
            101, 150 -> "Its owner only allows it to be watched on YouTube itself."
            -1 -> "Couldn't reach YouTube – check the internet connection."
            else -> "YouTube wouldn't play it inside Flicker."
        }

        /** "Flicker --check-browser <a .webm file or a YouTube id>": does the built-in browser really play? */
        fun check(what: String): Int {
            fun <T> onSwing(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }
            fun result(code: Int, text: String): Int { val l = "Browser check: " + (if (code == 0) "OK – " else "FAILED – ") + text; AppLog.info(l); println(l); return code }
            YouTubeBrowser.checking = true
            onSwing { YouTubeBrowser.prepare() }
            for (i in 0 until 600) { if (onSwing { YouTubeBrowser.state !is YouTubeBrowser.State.Getting }) break; Thread.sleep(500) }
            (YouTubeBrowser.state as? YouTubeBrowser.State.Failed)?.let { return result(1, it.why) }
            val p = onSwing {
                YouTubePcPlayer({}, {}, {}).also { p ->
                    javax.swing.JFrame("Flicker browser check").apply { contentPane.add(p.panel); setSize(960, 540); isVisible = true }
                    File(what).takeIf { it.isFile }?.let { p.clip = it }
                    p.play(what, 0f)
                }
            }
            for (i in 0 until 90) { if (onSwing { p.position > 3f || p.error != null }) break; Thread.sleep(500) }
            val (at, err) = onSwing { p.position to p.error }
            Thread.sleep(3_000)
            onSwing { p.close() }
            return if (at > 3f) result(0, "played to $at s") else result(1, "got to $at s, error $err")
        }
    }
}

/** Notices these keys (Windows' key codes) being pressed while one of Flicker's windows is in front, whatever in it has the keyboard. */
private class WindowsKeys(what: Map<Int, () -> Unit>) {
    private val user32 = runCatching { com.sun.jna.NativeLibrary.getInstance("user32") }.getOrNull()
    private val me = ProcessHandle.current().pid().toInt()

    private fun inFront(u: com.sun.jna.NativeLibrary): Boolean {
        val w = u.getFunction("GetForegroundWindow").invokePointer(emptyArray()) ?: return false
        val pid = com.sun.jna.ptr.IntByReference()
        u.getFunction("GetWindowThreadProcessId").invokeInt(arrayOf(w, pid))
        return pid.value == me
    }

    /** Pressed since last asked. */
    private fun pressed(u: com.sun.jna.NativeLibrary, key: Int): Boolean = u.getFunction("GetAsyncKeyState").invokeInt(arrayOf(key)) and 1 != 0

    private val timer = javax.swing.Timer(50) {
        val u = user32 ?: return@Timer
        // (Asked about every time, so a press made in another program isn't left over for here.)
        val now = what.keys.filter { pressed(u, it) }
        if (now.isNotEmpty() && inFront(u)) now.forEach { what[it]?.invoke() }
    }.apply { start() }

    fun stop() = timer.stop()
}
