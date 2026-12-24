package com.titanejstudios.tuner.data

import android.content.Context
import java.io.File

/**
 * Extra clues for crashes like "thread constructor failed": how many threads Flicker has, how much
 * of its address space is used (on 32-bit there's only about 3 GB, and running out stops new
 * threads starting), how much memory pictures take.
 * Read every few seconds with the heartbeat; written to the problem log only when something climbs.
 */
object MemoryWatch {
    /** Flicker runs as a 64-bit app (false on boxes that run apps as 32-bit, whatever their processor). */
    val is64: Boolean = runCatching { android.os.Build.VERSION.SDK_INT < 23 || android.os.Process.is64Bit() }.getOrDefault(true)

    @Volatile private var lastThreadsLogged = 0
    @Volatile private var lastVmLogged = 0L
    @Volatile private var lastFreedAt = -FREE_AGAIN_MS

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
            "pictures ${imagesMb(context)} MB" + copiesAlive().let { if (it > 1) " · $it copies of Flicker" else "" }

    private val copies = java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<Any>>()

    /** Flicker's main part has started: remembered (weakly), to see whether a closed one is still here. */
    fun noteCopy(copy: Any) {
        copies.removeAll { it.get() == null }
        copies += java.lang.ref.WeakReference(copy)
    }

    /** How many are in memory: 1 is normal (a closed one counts until Android next tidies up). */
    fun copiesAlive(): Int = copies.count { it.get() != null }

    /** Memory Flicker's own code is using, out of the most Android allows it (384 MB on a Fire TV Stick). */
    fun heapTight(usedBytes: Long, maxBytes: Long): Boolean = maxBytes > 0 && usedBytes >= maxBytes / 100 * HEAP_TIGHT_PERCENT

    fun heapTight(): Boolean = Runtime.getRuntime().let { heapTight(it.totalMemory() - it.freeMemory(), it.maxMemory()) }

    @Volatile private var lastEasedAt = -FREE_AGAIN_MS

    /**
     * Close to that limit: clears what can be cleared (at most every 2 minutes). Address space,
     * watched by [check], is a different limit – this one closed Flicker mid-film with room to
     * spare on the other (Sentry FLICKER-N).
     */
    fun easeHeap(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(this) {
            if (!heapTight() || now - lastEasedAt < FREE_AGAIN_MS) return
            lastEasedAt = now
        }
        val rt = Runtime.getRuntime()
        AppLog.warn("Flicker is close to its memory limit: ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} of ${rt.maxMemory() / 1_048_576} MB (${summary(context)})")
        freeRoom(context)
    }

    /** With each heartbeat: logs when threads or address space keep climbing. */
    fun check(context: Context, s: Snapshot = snapshot()) {
        easeHeap(context)
        noteUsers(s)
        val now = android.os.SystemClock.elapsedRealtime()
        if (threadsClimbing(s.threads, lastThreadsLogged)) {
            lastThreadsLogged = s.threads
            AppLog.warn("Flicker has ${s.threads} threads (${summary(context, s)}). Most common: " + groupNames(threadNames()).take(10).joinToString(", "))
        }
        // Room was given back: measure the next climb from here. Without this, one busy spell meant
        // the clean-up never ran again, and Flicker closed when it filled up later (Sentry FLICKER-H).
        lastVmLogged = climbFrom(s.vmSizeMb, lastVmLogged)
        if (shouldFreeRoom(is64, s.vmSizeMb, lastVmLogged, now - lastFreedAt, roomMb(System.getProperty("os.arch"), s.vmSizeMb))) {
            lastVmLogged = s.vmSizeMb
            lastFreedAt = now
            AppLog.warn("Flicker is running short of room: ${summary(context, s)} (32-bit apps get about 3–4 GB). Biggest users: " +
                runCatching { biggestMaps(java.io.File("/proc/self/maps").readLines()).take(10).joinToString(", ") }.getOrDefault("?"))
            freeRoom(context)
        }
    }

    @Volatile private var usersAt = -USERS_EVERY_MS

    /**
     * For crash reports: what's taking up a 32-bit Flicker's room, once more than half is used (read
     * every few minutes at most: the list is long). "" when there's plenty.
     */
    @Volatile var biggestUsers: String = ""; private set

    fun noteUsers(s: Snapshot) {
        if (is64 || s.vmSizeMb < roomMb(System.getProperty("os.arch"), s.vmSizeMb) / 2) return
        val now = android.os.SystemClock.elapsedRealtime()
        // (Nearly full: every time it's asked.)
        val nearly = s.vmSizeMb >= roomMb(System.getProperty("os.arch"), s.vmSizeMb) - NEARLY_FULL_MB
        if (now - usersAt < if (nearly) FREE_GAP_MS else USERS_EVERY_MS) return
        usersAt = now
        biggestUsers = runCatching {
            "${s.vmSizeMb} MB, ${s.threads} threads: " + biggestMaps(java.io.File("/proc/self/maps").readLines()).take(14).joinToString(", ") +
                ". Threads: " + groupNames(threadNames()).take(8).joinToString(", ")
        }.getOrDefault("")
    }

    private const val USERS_EVERY_MS = 5 * 60_000L

    /** Worth a line in the log: a lot of threads (80 on), and 20 more than when it was last logged. */
    fun threadsClimbing(threads: Int, lastLogged: Int): Boolean = threads >= 80 && threads >= lastLogged + 20

    /** Things that can let go of room when it's short (hidden players, the YouTube page…). */
    val onShortOfRoom = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Room is short: drop the picture cache and anything else that can be rebuilt later. */
    fun freeRoom(context: Context) {
        runCatching { coil.Coil.imageLoader(context).memoryCache?.clear() }
        onShortOfRoom.forEach { runCatching { it() } }
        System.gc()
        AppLog.info("Freed what could be freed (pictures" + (if (onShortOfRoom.isNotEmpty()) ", hidden players" else "") + ")")
    }

    /**
     * What's using Flicker's room, from Android's memory map: each library, file or kind of memory
     * with its total, biggest first ("libchrome.so 180 MB", "[anon:dalvik-main space] 512 MB").
     */
    fun biggestMaps(lines: List<String>): List<String> {
        val sizes = HashMap<String, Long>()
        for (line in lines) {
            val parts = line.trim().split(Regex("\\s+"), limit = 6)
            if (parts.isEmpty()) continue
            val range = parts[0].split('-')
            if (range.size != 2) continue
            val start = range[0].toLongOrNull(16) ?: continue
            val end = range[1].toLongOrNull(16) ?: continue
            val raw = parts.getOrNull(5)?.trim().orEmpty()
            val name = when {
                raw.isEmpty() -> "[unnamed]"
                raw.startsWith("/") -> raw.substringAfterLast('/')
                raw.startsWith("[anon:") -> raw.replace(Regex("\\d+"), "#")
                else -> raw
            }
            sizes[name] = (sizes[name] ?: 0L) + (end - start)
        }
        return sizes.entries.sortedByDescending { it.value }.map { "${it.key} ${it.value / 1_048_576} MB" }
    }

    /** On 32-bit, over 2.5 GB of the ~3 GB, and 200 MB more than last logged. */
    fun addressSpaceShort(is64: Boolean, vmMb: Long, lastLogged: Long): Boolean =
        !is64 && vmMb >= 2_560 && vmMb >= lastLogged + 200

    /** Where the next climb is measured from: the last clean-up, or lower if room was given back since. */
    fun climbFrom(vmMb: Long, lastLogged: Long): Long = if (vmMb in 1 until lastLogged) vmMb else lastLogged

    /**
     * All the room a 32-bit app gets: about 4 GB when the box's own system is 64-bit ("armv8l"),
     * about 3 GB when it isn't. Already using more than 3 GB means it must be 4.
     */
    fun roomMb(arch: String?, vmMb: Long): Long =
        if (vmMb > 3_072 || arch.orEmpty().let { "v8" in it || "64" in it }) 4_096 else 3_072

    /**
     * Time for a clean-up: room use has climbed since the last one (at least 30 seconds apart),
     * or it's nearly full – then every 2 minutes until it isn't, even if it's not climbing.
     */
    fun shouldFreeRoom(is64: Boolean, vmMb: Long, lastLogged: Long, sinceLastMs: Long, roomMb: Long): Boolean = when {
        is64 -> false
        addressSpaceShort(is64, vmMb, lastLogged) -> sinceLastMs >= FREE_GAP_MS
        else -> vmMb >= roomMb - NEARLY_FULL_MB && sinceLastMs >= FREE_AGAIN_MS
    }

    private const val HEAP_TIGHT_PERCENT = 85
    private const val FREE_GAP_MS = 30_000L
    private const val FREE_AGAIN_MS = 120_000L
    private const val NEARLY_FULL_MB = 300L

    /** Every thread's name (Java's and the TV's own, from /proc). */
    private fun threadNames(): List<String> = runCatching {
        File("/proc/self/task").listFiles().orEmpty().mapNotNull { runCatching { File(it, "comm").readText().trim() }.getOrNull() }
    }.getOrDefault(emptyList())

    /** "DefaultDispatch ×42", busiest first; numbers in names are merged ("pool-3-thread-7" → "pool-#-thread-#"). */
    fun groupNames(names: List<String>): List<String> =
        names.groupingBy { it.replace(Regex("\\d+"), "#") }.eachCount()
            .entries.sortedByDescending { it.value }.map { "${it.key} ×${it.value}" }
}
