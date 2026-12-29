package com.titanejstudios.tuner.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.titanejstudios.tuner.data.AppLog
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.EnumProgress
import org.cef.CefApp
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefKeyboardHandler
import org.cef.handler.CefKeyboardHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.misc.BoolRef
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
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

    /**
     * Linux: the browser draws into Flicker's window rather than having one of its own inside it
     * (Chromium's threads and Java's get stuck waiting for each other there).
     */
    internal val offScreen = PcSystem.isLinux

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
                b.cefSettings.windowless_rendering_enabled = offScreen
                b.cefSettings.root_cache_path = File(home, "browser-data").absolutePath
                b.cefSettings.cache_path = File(home, "browser-data").absolutePath
                b.cefSettings.locale = "en-GB"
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
    /** Only pages that know this can talk to Flicker. */
    private val secret = java.util.UUID.randomUUID().toString()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        createContext("/$secret/") { x -> runCatching { answer(x) }; x.close() }
        executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "youtube-page").apply { isDaemon = true } }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}/$secret/"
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
        // The keys go to the web page: Esc and F11 still have to work.
        client.addKeyboardHandler(object : CefKeyboardHandlerAdapter() {
            override fun onPreKeyEvent(browser: CefBrowser?, e: CefKeyboardHandler.CefKeyEvent?, shortcut: BoolRef?): Boolean {
                if (e == null || e.type != CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_RAWKEYDOWN) return false
                when (e.windows_key_code) {
                    27 -> SwingUtilities.invokeLater { onEscape() }
                    122 -> SwingUtilities.invokeLater { onFull(true) }
                    else -> return false
                }
                return true
            }
        })
    }

    /** Plays a YouTube video from [from] seconds. */
    fun play(id: String, from: Float) = load("play?id=${id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}&from=${from.toInt()}")

    /** For checking the browser itself: a plain video file. */
    fun playFile(url: String) = load("file?src=" + java.net.URLEncoder.encode(url, "UTF-8"))

    private fun load(what: String) {
        now++
        position = 0f
        length = 0f
        ended = false
        error = null
        val url = "$base$what&n=$now"
        val b = browser
        if (b != null) return b.loadURL(url)
        // (Off screen, Chromium draws 30 pictures a second unless told.)
        val smooth = org.cef.CefBrowserSettings().apply { windowless_frame_rate = 60 }
        browser = client.createBrowser(url, YouTubeBrowser.offScreen, false, null, smooth).also {
            panel.add(it.uiComponent, java.awt.BorderLayout.CENTER)
            panel.revalidate()
        }
    }

    private fun js(code: String) = runCatching { browser?.let { it.executeJavaScript(code, it.url, 0) } }

    fun leaveFull() = js("if(document.fullscreenElement)document.exitFullscreen()")

    fun close() {
        browser?.close(true)
        browser = null
        panel.removeAll()
        client.dispose()
        server.stop(0)
    }

    private fun answer(x: HttpExchange) {
        val path = x.requestURI.path.substringAfterLast('/')
        val q = x.requestURI.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val body = when (path) {
            "play" -> youTubePage(q["id"].orEmpty(), q["from"]?.toIntOrNull() ?: 0, q["n"]?.toIntOrNull() ?: 0)
            "file" -> filePage(q["src"].orEmpty(), q["n"]?.toIntOrNull() ?: 0)
            "state" -> {
                val o = JSONObject(x.requestBody.readNBytes(2_000).toString(Charsets.UTF_8))
                SwingUtilities.invokeLater { heard(o) }
                ""
            }
            else -> {
                x.sendResponseHeaders(404, -1)
                return
            }
        }.toByteArray()
        x.responseHeaders["Content-Type"] = "text/html; charset=utf-8"
        // YouTube wants to know who's asking (error 153 without it).
        x.responseHeaders["Referrer-Policy"] = "strict-origin-when-cross-origin"
        x.sendResponseHeaders(200, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) x.responseBody.write(body)
    }

    private fun heard(o: JSONObject) {
        if (o.optInt("n") != now) return
        o.optDouble("t").takeIf { !it.isNaN() }?.let { position = it.toFloat() }
        o.optDouble("d").takeIf { !it.isNaN() && it > 0 }?.let { length = it.toFloat() }
        if (o.optBoolean("end")) ended = true else if (o.optBoolean("playing")) ended = false
        if (o.has("error")) error = o.optInt("error")
    }

    companion object {
        private const val HEAD = "<!doctype html><meta charset=utf-8><style>html,body,#p,video{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style>"
        private fun say(n: Int) = "function say(o){o.n=$n;fetch('state',{method:'POST',body:JSON.stringify(o)}).catch(()=>{})}"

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

        private fun filePage(src: String, n: Int): String {
            val s = JSONObject.quote(src)
            return """$HEAD<video id=v autoplay></video><script>${say(n)}
var v=document.getElementById('v');v.onerror=()=>say({error:v.error?v.error.code:-2});v.src=$s;
setInterval(()=>say({t:v.currentTime,d:v.duration||0,playing:!v.paused,end:v.ended}),500)</script>"""
        }

        /** Why it won't play, in words. */
        fun reason(error: Int): String = when (error) {
            100 -> "This video has been removed or made private."
            101, 150 -> "Its owner only allows it to be watched on YouTube itself."
            -1 -> "Couldn't reach YouTube – check the internet connection."
            else -> "YouTube wouldn't play it inside Flicker."
        }

        /** "Flicker --check-browser <video file's address or a YouTube id>": does the built-in browser really play? */
        fun check(what: String): Int {
            fun <T> onSwing(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }
            fun result(code: Int, text: String): Int { val l = "Browser check: " + (if (code == 0) "OK – " else "FAILED – ") + text; AppLog.info(l); println(l); return code }
            YouTubeBrowser.checking = true
            onSwing { YouTubeBrowser.prepare() }
            for (i in 0 until 600) { if (onSwing { YouTubeBrowser.state !is YouTubeBrowser.State.Getting }) break; Thread.sleep(500) }
            (YouTubeBrowser.state as? YouTubeBrowser.State.Failed)?.let { return result(1, it.why) }
            val p = onSwing {
                YouTubePcPlayer({}, {}).also { p ->
                    javax.swing.JFrame("Flicker browser check").apply { contentPane.add(p.panel); setSize(960, 540); isVisible = true }
                    if ("://" in what) p.playFile(what) else p.play(what, 0f)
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
