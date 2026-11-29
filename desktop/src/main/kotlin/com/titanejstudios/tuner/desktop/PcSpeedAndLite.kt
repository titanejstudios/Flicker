package com.titanejstudios.tuner.desktop

/**
 * How fast Flicker is on this PC: opening (to the first window), and changing channel (to the
 * first picture). The last 20 of each are kept; Settings › This PC shows the typical time, and
 * anything slow goes in the problem log.
 */
object PcSpeed {
    const val START = "start"
    const val ZAP = "zap"
    private val LABELS = linkedMapOf(START to "Opening", ZAP to "Changing channel")
    private val SLOW = mapOf(START to 8_000L, ZAP to 6_000L)

    /** When the program started (set first thing in main). */
    @Volatile var appStartedAt = 0L
    private val started = HashMap<String, Long>()
    private val recent = HashMap<String, MutableList<Long>>()
    @Volatile private var config: Config? = null

    fun init(c: Config) {
        config = c
        synchronized(recent) {
            for (k in LABELS.keys) recent[k] = c.speedOf(k).toMutableList()
        }
    }

    fun begin(kind: String) = synchronized(started) { started[kind] = System.currentTimeMillis() }

    fun end(kind: String) {
        val t0 = synchronized(started) { started.remove(kind) } ?: return
        record(kind, System.currentTimeMillis() - t0)
    }

    fun sinceStart(kind: String) {
        if (appStartedAt == 0L) return
        synchronized(started) {
            if (started.containsKey("done_$kind")) return
            started["done_$kind"] = 1L
        }
        record(kind, System.currentTimeMillis() - appStartedAt)
    }

    private fun record(kind: String, ms: Long) {
        if (ms < 0 || ms > 10 * 60_000L) return
        val list = synchronized(recent) {
            val l = recent.getOrPut(kind) { ArrayList() }
            l += ms
            while (l.size > 20) l.removeAt(0)
            l.toList()
        }
        config?.setSpeedOf(kind, list)
        if (ms > (SLOW[kind] ?: Long.MAX_VALUE)) com.titanejstudios.tuner.data.AppLog.info("Slow: ${LABELS[kind] ?: kind} took ${seconds(ms)}")
    }

    fun median(values: List<Long>): Long {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun seconds(ms: Long): String = String.format(java.util.Locale.UK, "%.1f s", ms / 1000.0)

    fun summary(): String = synchronized(recent) {
        LABELS.mapNotNull { (k, label) -> recent[k]?.takeIf { it.isNotEmpty() }?.let { "$label ${seconds(median(it))}" } }
    }.joinToString(" · ").ifEmpty { "Nothing measured yet" }
}

/**
 * Lite mode on the PC: for older laptops short of memory. Fewer pictures kept in memory, and no
 * moving preview when you hover over a channel (that plays a second stream). "Auto" turns it on
 * with under 6 GB of memory; Flicker suggests it once when it opens if that's the case and it's off.
 */
object PcLite {
    /** The PC's memory in GB (0 if Java can't tell). */
    val memoryGb: Double by lazy {
        runCatching {
            val os = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
            os.totalMemorySize / 1_073_741_824.0
        }.getOrDefault(0.0)
    }

    fun lowMemory(gb: Double = memoryGb): Boolean = gb in 0.1..5.9

    /** On: chosen, or automatic on a PC short of memory. */
    fun on(choice: String): Boolean = when (choice) {
        "on" -> true
        "off" -> false
        else -> lowMemory()
    }

    fun label(choice: String): String = when (choice) {
        "on" -> "On"
        "off" -> "Off"
        else -> if (lowMemory()) "Auto (on)" else "Auto (off)"
    } + if (memoryGb > 0) " · this PC has ${"%.0f".format(memoryGb)} GB" else ""
}
