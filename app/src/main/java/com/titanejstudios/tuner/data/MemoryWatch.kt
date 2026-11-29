package com.titanejstudios.tuner.data

import android.content.Context
import java.io.File

/**
 * Extra clues for crashes like "thread constructor failed": how many threads Flicker has, how much
 * of its address space is used (on 32-bit there's only about 3 GB, and running out stops new
 * threads starting), how much memory pictures take, and whether live subtitles are on.
 * Read every few seconds with the heartbeat; written to the problem log only when something climbs.
 */
object MemoryWatch {
    /** Flicker runs as a 64-bit app (false on boxes that run apps as 32-bit, whatever their processor). */
    val is64: Boolean = runCatching { android.os.Build.VERSION.SDK_INT < 23 || android.os.Process.is64Bit() }.getOrDefault(true)

    @Volatile private var lastThreadsLogged = 0
    @Volatile private var lastVmLogged = 0L
    @Volatile private var lastLogAt = 0L

    class Snapshot(val threads: Int, val vmSizeMb: Long, val rssMb: Long)

    fun snapshot(): Snapshot {
        val status = runCatching { parseStatus(File("/proc/self/status").readText()) }.getOrDefault(emptyMap())
        return Snapshot(
            threads = status["Threads"]?.toIntOrNull() ?: 0,
            vmSizeMb = kbToMb(status["VmSize"]),
            rssMb = kbToMb(status["VmRSS"]),
        )
    }

    /** "Name:\tvalue kB" lines → name to value (the number only). */
    fun parseStatus(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val i = line.indexOf(':')
        if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim().substringBefore(' ').trim()
    }.toMap()

    private fun kbToMb(v: String?): Long = (v?.toLongOrNull() ?: 0L) / 1024

    /** Memory taken by pictures kept for quick display, in MB. */
    fun imagesMb(context: Context): Long =
        runCatching { (coil.Coil.imageLoader(context).memoryCache?.size ?: 0) / 1_048_576L }.getOrDefault(0L)

    /** The extra part of the heartbeat's memory line. */
    fun summary(context: Context, s: Snapshot = snapshot()): String =
        "${if (is64) 64 else 32}-bit · ${s.threads} threads · ${s.vmSizeMb} MB address space · " +
            "pictures ${imagesMb(context)} MB · live subtitles " +
            when {
                com.titanejstudios.tuner.subtitles.LiveSubtitles.listening -> "listening"
                com.titanejstudios.tuner.subtitles.LiveSubtitles.on -> "on"
                else -> "off"
            }

    /** With each heartbeat: logs when threads or address space keep climbing. */
    fun check(context: Context, s: Snapshot = snapshot()) {
        val now = System.currentTimeMillis()
        if (threadsClimbing(s.threads, lastThreadsLogged)) {
            lastThreadsLogged = s.threads
            lastLogAt = now
            AppLog.warn("Flicker has ${s.threads} threads (${summary(context, s)}). Most common: " + groupNames(threadNames()).take(8).joinToString(", "))
        }
        if (addressSpaceShort(is64, s.vmSizeMb, lastVmLogged)) {
            lastVmLogged = s.vmSizeMb
            lastLogAt = now
            AppLog.warn("Flicker is running short of room: ${summary(context, s)} (32-bit apps get about 3 GB)")
        }
    }

    /** Worth a line in the log: a lot of threads, and 40 more than when it was last logged. */
    fun threadsClimbing(threads: Int, lastLogged: Int): Boolean = threads >= 150 && threads >= lastLogged + 40

    /** On 32-bit, over 2.5 GB of the ~3 GB, and 200 MB more than last logged. */
    fun addressSpaceShort(is64: Boolean, vmMb: Long, lastLogged: Long): Boolean =
        !is64 && vmMb >= 2_560 && vmMb >= lastLogged + 200

    /** Every thread's name (Java's and the TV's own, from /proc). */
    private fun threadNames(): List<String> = runCatching {
        File("/proc/self/task").listFiles().orEmpty().mapNotNull { runCatching { File(it, "comm").readText().trim() }.getOrNull() }
    }.getOrDefault(emptyList())

    /** "DefaultDispatch ×42", busiest first; numbers in names are merged ("pool-3-thread-7" → "pool-#-thread-#"). */
    fun groupNames(names: List<String>): List<String> =
        names.groupingBy { it.replace(Regex("\\d+"), "#") }.eachCount()
            .entries.sortedByDescending { it.value }.map { "${it.key} ×${it.value}" }
}
