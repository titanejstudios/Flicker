package com.titanejstudios.tuner.desktop

import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.Scrub
import java.io.File

/**
 * The PC version's crash reports (sentry.io), like the TV's: only with a key built in, and while
 * Settings › Problem log › Send crash reports is on. Links, passwords, tokens and keys are taken
 * out of everything sent, and the channel list is never sent.
 */
object PcCrashReports {
    val available: Boolean get() = Keys.SENTRY_DSN.isNotBlank()
    private val offFile: File get() = File(AppLog.file.parentFile, "no-crash-reports")
    @Volatile var started = false; private set

    val wanted: Boolean get() = !offFile.exists()

    /** In main(), after Flicker's own crash handler (Sentry's runs first, then hands over to it). */
    fun init() {
        if (!available) return
        if (!wanted) {
            AppLog.info("Crash reports: off")
            return
        }
        start()
    }

    fun setWanted(on: Boolean) {
        runCatching { if (on) offFile.delete() else offFile.writeText("off") }
        if (on && !started && available) start()
        if (!on && started) {
            runCatching { io.sentry.Sentry.close() }
            started = false
        }
    }

    private fun start() {
        runCatching {
            io.sentry.Sentry.init { o ->
                o.dsn = Keys.SENTRY_DSN
                o.release = "flicker-pc@${Keys.VERSION}"
                o.environment = "pc"
                o.isSendDefaultPii = false
                o.maxBreadcrumbs = 40
                o.beforeBreadcrumb = io.sentry.SentryOptions.BeforeBreadcrumbCallback { b, _ ->
                    b.message = Scrub.text(b.message)
                    b
                }
                o.beforeSend = io.sentry.SentryOptions.BeforeSendCallback { event, hint ->
                    event.exceptions?.forEach { it.value = Scrub.text(it.value) }
                    event.message?.let { m ->
                        m.formatted = Scrub.text(m.formatted)
                        m.message = Scrub.text(m.message)
                    }
                    event.request = null
                    // The user's Windows name is in file paths: shown as "~".
                    event.serverName = null
                    runCatching {
                        val log = AppLog.file.readLines().takeLast(80).joinToString("\n")
                            .replace(System.getProperty("user.home"), "~")
                        hint.addAttachment(io.sentry.Attachment((Scrub.text(log) ?: "").toByteArray(), "problem-log.txt", "text/plain"))
                    }
                    event
                }
            }
            io.sentry.Sentry.configureScope { s ->
                s.setTag("os", System.getProperty("os.name") ?: "?")
                s.setTag("java", System.getProperty("java.version") ?: "?")
            }
            started = true
            AppLog.info("Crash reports: on")
        }.onFailure { AppLog.warn("Crash reports couldn't start", it) }
    }

    /** A problem Flicker caught and carried on from (shown at the top of the window). */
    fun reportProblem(error: Throwable) {
        if (started) runCatching { io.sentry.Sentry.captureException(error) }
    }
}
