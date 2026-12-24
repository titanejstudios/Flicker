package com.titanejstudios.tuner.data

import android.content.Context
import com.titanejstudios.tuner.BuildConfig

/**
 * Crash reports sent to sentry.io (Settings › Help › Send crash reports), so a crash on any box
 * reaches Mark straight away instead of waiting for someone to read the problem log.
 *
 * Off unless a key is built in (SENTRY_DSN). Everything sent goes through [scrub] first:
 * playlist links, usernames, passwords, tokens and keys are taken out, and the channel list is
 * never sent. Each report carries the device, Android version, Flicker version, 32/64-bit, memory,
 * what was playing and the last lines of the problem log (scrubbed).
 */
object CrashReports {
    private const val PREFS = "crash_reports"

    /** A key is built into this copy of Flicker. */
    val available: Boolean get() = BuildConfig.SENTRY_DSN.isNotBlank()

    @Volatile var started = false; private set

    fun wanted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)

    /** In Application.onCreate, after the problem log. */
    fun init(context: Context) {
        if (!available) return
        if (!wanted(context)) {
            AppLog.info("Crash reports: off (Settings › Help)")
            return
        }
        start(context.applicationContext)
    }

    fun setWanted(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        if (on && !started && available) start(context.applicationContext)
        if (!on && started) {
            runCatching { io.sentry.Sentry.close() }
            started = false
        }
    }

    private fun start(context: Context) {
        runCatching {
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
            val tv = context.packageManager.hasSystemFeature("android.software.leanback")
            io.sentry.android.core.SentryAndroid.init(context) { o ->
                o.dsn = BuildConfig.SENTRY_DSN
                o.release = "flicker@$version"
                o.environment = if (tv) "tv" else "phone"
                o.isSendDefaultPii = false
                o.isEnableUserInteractionBreadcrumbs = false
                o.isEnableNdk = true
                o.isAnrEnabled = true
                o.maxBreadcrumbs = 40
                o.beforeBreadcrumb = io.sentry.SentryOptions.BeforeBreadcrumbCallback { b, _ ->
                    b.message = scrub(b.message)
                    b.data.keys.toList().forEach { k -> b.data[k]?.let { v -> b.setData(k, scrubbed(v.toString())) } }
                    b
                }
                o.beforeSend = io.sentry.SentryOptions.BeforeSendCallback { event, hint ->
                    event.exceptions?.forEach { it.value = scrub(it.value) }
                    event.message?.let { m ->
                        m.formatted = scrub(m.formatted)
                        m.message = scrub(m.message)
                    }
                    event.breadcrumbs?.forEach { it.message = scrub(it.message) }
                    event.request = null
                    runCatching {
                        hint.addAttachment(io.sentry.Attachment(scrubbed(AppLog.readInOrder(80)).toByteArray(), "problem-log.txt", "text/plain"))
                    }
                    event
                }
            }
            io.sentry.Sentry.configureScope { s ->
                s.setTag("bits", if (MemoryWatch.is64) "64" else "32")
                s.setTag("lite", Lite.on.toString())
                s.setTag("device", Lite.deviceName.ifBlank { android.os.Build.MODEL })
            }
            started = true
            AppLog.info("Crash reports: on")
        }.onFailure { AppLog.warn("Crash reports couldn't start", it) }
    }

    /** With each heartbeat: what's happening now, so a crash report (even from the TV's own code) says. */
    fun update(doing: String, memory: String) {
        if (!started) return
        runCatching {
            io.sentry.Sentry.configureScope { s ->
                s.setTag("doing", scrubbed(doing).take(190))
                s.setExtra("memory", scrubbed(memory))
                MemoryWatch.biggestUsers.takeIf { it.isNotEmpty() }?.let { s.setExtra("biggest users", scrubbed(it)) }
                s.setTag("lite", Lite.on.toString()) // can be changed in Settings
            }
        }
    }

    /**
     * A closing Flicker couldn't report itself (the TV ran out of memory, Android stopped it, or –
     * on older Fire TV – anything), found when it next opens. Crashes in the TV's own code and
     * freezes are already reported by Sentry itself, so they're skipped here.
     */
    fun reportExit(summary: String, details: String?, kind: String) {
        if (!started) return
        runCatching {
            val e = io.sentry.SentryEvent()
            e.level = io.sentry.SentryLevel.ERROR
            e.message = io.sentry.protocol.Message().apply { formatted = scrub(summary + (details?.let { "\n$it" } ?: "")) }
            e.fingerprints = listOf("exit", kind)
            e.setTag("closed", kind)
            io.sentry.Sentry.captureEvent(e)
        }
    }

    /** A problem Flicker caught and carried on from, worth knowing about (not used for everyday ones). */
    fun reportProblem(message: String, error: Throwable?) {
        if (!started) return
        runCatching {
            if (error != null) io.sentry.Sentry.captureException(error) { it.setExtra("what", scrubbed(message)) }
            else io.sentry.Sentry.captureMessage(scrubbed(message), io.sentry.SentryLevel.WARNING)
        }
    }

    /** Takes out links (playlists carry usernames and passwords), keys, tokens and e-mail addresses. */
    fun scrub(text: String?): String? = Scrub.text(text)

    fun scrubbed(text: String): String = scrub(text) ?: ""
}
