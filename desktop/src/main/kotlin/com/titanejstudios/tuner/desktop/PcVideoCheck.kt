package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.AppLog
import java.io.File
import javax.swing.SwingUtilities

/**
 * "Flicker --check-video <address or file>": plays it in a plain window for a few seconds, says
 * whether a picture came through, saves that picture, and closes. The GitHub build uses it to make
 * sure the VLC inside the Steam Deck version really plays; it also helps when a computer won't.
 */
object PcVideoCheck {
    fun run(what: String): Int {
        val url = if ("://" in what) what else File(what).absoluteFile.toURI().toString()
        val player = Player()
        player.warmUp()
        if (!waitFor(60) { onSwing { player.ready } }) return result(1, "the video player didn't start")
        val component = onSwing { player.component } ?: return result(1, "no VLC engine was found")
        onSwing {
            javax.swing.JFrame("Flicker video check").apply {
                contentPane.add(component)
                setSize(960, 540)
                isVisible = true
            }
        }
        onSwing { player.play(url) }
        val moving = waitFor(30) { player.hasPlayed && player.pictureSince(1L) }
        Thread.sleep(3_000)
        val info = onSwing { player.streamInfo() }.joinToString(" · ")
        val picture = runCatching { component.mediaPlayer().snapshots().get() }.getOrNull()
        if (picture != null) javax.imageio.ImageIO.write(picture, "png", File(AppLog.file.parentFile, "video-check.png"))
        // Shut VLC down before closing: left running, it can crash as the program goes.
        onSwing { player.stop() }
        onSwing { player.release() }
        return if (!moving) result(1, "nothing played. $info")
        else if (picture == null || !hasDetail(picture)) result(1, "it played, but without a picture. $info")
        else result(0, info)
    }

    /** More than one flat colour. */
    fun hasDetail(p: java.awt.image.BufferedImage): Boolean {
        val seen = HashSet<Int>()
        for (y in 0 until p.height step maxOf(1, p.height / 20)) for (x in 0 until p.width step maxOf(1, p.width / 20)) seen += p.getRGB(x, y)
        return seen.size > 8
    }

    private fun result(code: Int, text: String): Int {
        val line = (if (code == 0) "Video check: OK – " else "Video check: FAILED – ") + text
        AppLog.info(line)
        println(line)
        return code
    }

    private fun <T> onSwing(block: () -> T): T {
        var r: Result<T>? = null
        SwingUtilities.invokeAndWait { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    private fun waitFor(seconds: Int, done: () -> Boolean): Boolean {
        repeat(seconds * 5) {
            if (done()) return true
            Thread.sleep(200)
        }
        return false
    }
}
