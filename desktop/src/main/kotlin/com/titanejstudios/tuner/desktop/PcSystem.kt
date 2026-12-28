package com.titanejstudios.tuner.desktop

import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.titanejstudios.tuner.data.AppLog
import java.io.File

/**
 * What kind of computer this is, and the few things Windows and Linux (the Steam Deck) do
 * differently: opening links and folders, starting at sign-in, and finding VLC's engine.
 */
object PcSystem {
    val isLinux: Boolean = isLinux(System.getProperty("os.name"))

    fun isLinux(osName: String?): Boolean = osName.orEmpty().startsWith("Linux", ignoreCase = true)

    /** Valve's Steam Deck: "Jupiter" (LCD) or "Galileo" (OLED). */
    val isSteamDeck: Boolean by lazy {
        isLinux && isSteamDeck(
            runCatching { File("/sys/devices/virtual/dmi/id/board_vendor").readText() }.getOrNull(),
            runCatching { File("/sys/devices/virtual/dmi/id/product_name").readText() }.getOrNull(),
        )
    }

    fun isSteamDeck(vendor: String?, product: String?): Boolean =
        vendor.orEmpty().trim().equals("Valve", ignoreCase = true) && product.orEmpty().trim().lowercase() in setOf("jupiter", "galileo")

    /** "Windows", "Steam Deck" or "Linux", for the wording on screen. */
    val name: String get() = label(isLinux, isSteamDeck)

    fun label(linux: Boolean, deck: Boolean): String = if (!linux) "Windows" else if (deck) "Steam Deck" else "Linux"

    /** The .AppImage file Flicker was opened from (Linux), or null. */
    val appImage: File? get() = System.getenv("APPIMAGE")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    /** The tray works here (without one, closing the window has to close Flicker, or it couldn't be opened again). */
    val hasTray: Boolean by lazy { runCatching { java.awt.SystemTray.isSupported() }.getOrDefault(false) }

    /** Opens a web page, folder or file in whatever this computer uses for it. */
    fun open(what: String): Boolean = runCatching {
        if (isLinux) start("xdg-open", what)
        else if (what.startsWith("http")) java.awt.Desktop.getDesktop().browse(java.net.URI(what))
        else java.awt.Desktop.getDesktop().open(File(what))
    }.onFailure { AppLog.warn("Couldn't open it", it) }.isSuccess

    /** Starts another program and leaves it to get on with it. */
    fun start(vararg command: String) {
        ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    }

    // ---------------- Starting at sign-in (Linux) ----------------

    private val autostart get() = File(System.getProperty("user.home"), ".config/autostart/flicker.desktop")

    fun autostartText(program: String): String = listOf(
        "[Desktop Entry]", "Type=Application", "Name=Flicker",
        // Quoted as the desktop-entry rules ask, so a folder with a space in its name works.
        "Exec=\"" + program.replace("\\", "\\\\\\\\").replace("\"", "\\\\\"").replace("$", "\\\\$").replace("`", "\\\\`").replace("%", "%%") + "\" --tray",
        "Terminal=false", "",
    ).joinToString("\n")

    fun setAutostart(on: Boolean): Boolean = runCatching {
        if (on) {
            val program = appImage ?: return false
            autostart.parentFile.mkdirs()
            autostart.writeText(autostartText(program.absolutePath))
        } else if (autostart.exists()) check(autostart.delete())
        true
    }.onFailure { AppLog.warn("Couldn't change starting at sign-in", it) }.getOrDefault(false)

    // ---------------- VLC's engine (Linux) ----------------

    /** Kept for as long as Flicker's open: Java would otherwise unload them once nothing here pointed at them. */
    private val kept = ArrayList<NativeLibrary>()

    /** Loads the VLC that comes inside Flicker, in [dir]. False when it isn't there or won't load. */
    fun loadBundledVlc(dir: File): Boolean {
        if (!File(dir, "libvlc.so.5").exists()) return false
        return runCatching {
            // The graphics card's video helpers have to match this computer's drivers, so its own
            // are used. Ours only fill in for ones it hasn't got (VLC won't load without them).
            for (lib in listOf("libva.so.2", "libva-drm.so.2", "libva-x11.so.2", "libvdpau.so.1")) {
                if (runCatching { kept += NativeLibrary.getInstance(lib) }.isSuccess) continue
                val ours = File(dir, "fallback/$lib")
                if (ours.exists()) runCatching { kept += NativeLibrary.getInstance(ours.absolutePath) }
                    .onFailure { AppLog.warn("Couldn't load $lib", it) }
            }
            // Where VLC looks for its plugins (read when the engine starts).
            Function.getFunction("c", "setenv").invokeInt(arrayOf("VLC_PLUGIN_PATH", File(dir, "plugins").absolutePath, 1))
            for (lib in listOf("vlccore", "vlc")) {
                NativeLibrary.addSearchPath(lib, dir.absolutePath)
                kept += NativeLibrary.getInstance(lib)
            }
            AppLog.info("Using the VLC engine in ${dir.absolutePath}")
            true
        }.onFailure { AppLog.warn("Couldn't load the built-in VLC engine", it) }.getOrDefault(false)
    }

    /**
     * Java writes a file's address as "file:/home/…"; on Linux VLC takes that for a name in the
     * current folder, so it's written out in full ("file:///home/…").
     */
    fun mediaAddress(url: String, linux: Boolean = isLinux): String =
        if (linux && url.startsWith("file:/") && !url.startsWith("file://")) "file://" + url.removePrefix("file:") else url
}
