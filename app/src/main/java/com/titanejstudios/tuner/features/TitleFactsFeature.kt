package com.titanejstudios.tuner.features

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.titanejstudios.tuner.data.AppLog
import com.titanejstudios.tuner.data.SmartCategories
import com.titanejstudios.tuner.data.TitleFacts
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * TMDB's facts (genres, language, votes, year) for every film and series your provider has, for
 * Flicker's own categories. Looked up once each in the background – gently, a few at a time – and
 * saved, so only new titles are looked up after the first time. Also which titles are Christmas
 * and Halloween ones (refreshed weekly).
 */
class TitleFactsFeature(dir: File, private val scope: CoroutineScope) {
    private companion object {
        const val NATIVE_LIMIT_MB = 300L
    }

    private val file = File(dir, "title_facts.tsv")
    private val seasonFile = File(dir, "title_seasons.tsv")

    /** key → facts; a key with no facts is "TMDB has nothing" (not looked up again). */
    private val facts = ConcurrentHashMap<String, TitleFacts>()
    private val none: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val loadLock = Mutex()
    @Volatile private var loaded = false

    /** Goes up as facts arrive (in batches), so the categories are worked out again. */
    var version by mutableStateOf(0); private set

    /** While looking titles up: (done, of). Null otherwise. */
    var progress by mutableStateOf<Pair<Int, Int>?>(null); private set

    var christmas by mutableStateOf<Set<String>>(emptySet()); private set
    var halloween by mutableStateOf<Set<String>>(emptySet()); private set

    /** Told when new facts are saved (to let your other devices know). */
    var onChanged: (() -> Unit)? = null

    /** True while something's playing: lookups wait, so they never compete with the player. */
    var pauseWhile: () -> Boolean = { false }

    private val queue = LinkedHashMap<String, Pair<String, Boolean>>()
    private var job: Job? = null
    private var seasonJob: Job? = null

    fun get(name: String, isSeries: Boolean): TitleFacts? = facts[SmartCategories.key(name, isSeries)]

    fun getKey(key: String): TitleFacts? = facts[key]

    /** Reads what's been looked up before (once). */
    suspend fun load() {
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            withContext(Dispatchers.IO) {
                runCatching {
                    if (file.exists()) file.forEachLine { line -> parse(line) }
                    // Once (6.35.1): films matched to the wrong year (a remake given the original's
                    // details) are dropped, to be looked up again with the year-aware search.
                    val fixed = File(file.parentFile, "title_facts.v2")
                    if (!fixed.exists()) {
                        val wrong = facts.entries.filter { (k, f) -> wrongYear(k, f) }.map { it.key }
                        wrong.forEach { facts.remove(it) }
                        if (wrong.isNotEmpty()) rewrite()
                        fixed.writeText("1")
                        if (wrong.isNotEmpty()) AppLog.info("Film facts: ${wrong.size} matched to the wrong year – looking them up again")
                    }
                    if (seasonFile.exists()) {
                        val lines = seasonFile.readLines()
                        christmas = lines.firstOrNull { it.startsWith("christmas\t") }?.split('\t')?.drop(2)?.toSet().orEmpty()
                        halloween = lines.firstOrNull { it.startsWith("halloween\t") }?.split('\t')?.drop(2)?.toSet().orEmpty()
                    }
                }.onFailure { AppLog.warn("Couldn't read the saved film facts", it) }
            }
            if (file.exists()) changedAt = file.lastModified()
            loaded = true
            refreshExport()
            version++
        }
    }

    private fun parse(line: String) {
        val tab = line.indexOf('\t')
        if (tab <= 0) return
        val key = line.substring(0, tab)
        val rest = line.substring(tab + 1)
        if (rest == "-") {
            none += key
            return
        }
        val p = rest.split('|')
        if (p.size < 5) return
        facts[key] = TitleFacts(
            genres = p[0].split(',').filter { it.isNotBlank() },
            lang = p[1].ifBlank { null },
            votes = p[2].toIntOrNull() ?: 0,
            score = p[3].toDoubleOrNull() ?: 0.0,
            year = p[4].toIntOrNull(),
        )
    }

    /** "m:oldboy|2013" given a film from 2003: the name says one year, TMDB's match another. */
    private fun wrongYear(key: String, f: TitleFacts): Boolean {
        val want = key.substringAfterLast('|', "").toIntOrNull() ?: return false
        val got = f.year ?: return false
        return kotlin.math.abs(want - got) > 1
    }

    /** The file written out afresh from what's known (one line per title). */
    private fun rewrite() {
        val sb = StringBuilder()
        for ((k, f) in facts) sb.append(line(k, f))
        for (k in none) if (!facts.containsKey(k)) sb.append(line(k, null))
        file.writeText(sb.toString())
    }

    // ---- Shared between your devices (LinkSync.FACTS): one device's lookups save the others doing them ----

    /** When facts last arrived here (looked up or from another device). */
    @Volatile var changedAt = 0L; private set
    private val seenAt: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** The file's lines, read in the background after each change (asked for on the main thread). */
    @Volatile private var exportCache: String? = null

    /** Everything known, as the file's lines (null if not read yet or too big to send). */
    fun export(): String? = exportCache

    private fun refreshExport() {
        scope.launch(Dispatchers.IO) {
            exportCache = if (!file.exists() || file.length() > 4_000_000) null else runCatching { file.readText() }.getOrNull()
        }
    }

    /** Another device's facts: the titles not known here are added. True if any were. */
    fun importFrom(text: String, at: Long): Boolean {
        if (!loaded || at <= 0L || !seenAt.add(at)) return false
        val before = facts.size + none.size
        val add = StringBuilder()
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            val l = text.substring(start, end)
            start = end + 1
            val tab = l.indexOf('\t')
            if (tab <= 0) continue
            val k = l.substring(0, tab)
            if (facts.containsKey(k) || k in none) continue
            parse(l)
            add.append(l).append('\n')
            synchronized(queue) { queue.remove(k) }
        }
        if (add.isEmpty()) return false
        runCatching { file.appendText(add.toString()) }
        refreshExport()
        AppLog.info("Film facts from another device: ${facts.size + none.size - before} titles")
        version++
        return true
    }

    private fun line(key: String, f: TitleFacts?): String =
        if (f == null) "$key\t-\n"
        else "$key\t${f.genres.joinToString(",")}|${f.lang ?: ""}|${f.votes}|${f.score}|${f.year ?: ""}\n"

    /**
     * Looks up any of [names] not known yet ([names] newest first, so recent films sort first).
     * Safe to call often: titles already known or queued are skipped.
     */
    fun start(apiKey: String?, names: List<String>, isSeries: Boolean) {
        if (apiKey.isNullOrBlank()) return
        scope.launch {
            load()
            refreshSeasons(apiKey)
            val added = withContext(Dispatchers.Default) {
                var n = 0
                synchronized(queue) {
                    for (name in names) {
                        val k = SmartCategories.key(name, isSeries)
                        if (k.startsWith("m:|") || k.startsWith("s:|")) continue
                        if (facts.containsKey(k) || k in none || queue.containsKey(k)) continue
                        queue[k] = name to isSeries
                        n++
                    }
                }
                n
            }
            if (added > 0 && job?.isActive != true) job = scope.launch(Dispatchers.Default) { run(apiKey) }
        }
    }

    private suspend fun run(apiKey: String) {
        val done = AtomicInteger(0)
        var failures = 0
        var batch = StringBuilder()
        var sinceBump = 0
        while (true) {
            while (pauseWhile()) delay(5_000)
            // Safety brake: native memory (outside Flicker's own heap) is what ran 32-bit TVs out of
            // room. Over the limit, ask Android to tidy up and wait; if it stays high, stop for now
            // (the rest is looked up next time Films & TV opens). Never runFinalization(): it waits
            // for every clean-up to finish, which froze the TV when it ran on the main thread (FLICKER-K).
            if (nativeMb() > NATIVE_LIMIT_MB) {
                System.gc()
                delay(5_000)
                if (nativeMb() > NATIVE_LIMIT_MB) {
                    delay(20_000)
                    if (nativeMb() > NATIVE_LIMIT_MB) {
                        AppLog.warn("Film facts: paused – memory is high (${nativeMb()} MB native); the rest next time")
                        synchronized(queue) { queue.clear() }
                        break
                    }
                }
            }
            val chunk = synchronized(queue) {
                val c = queue.entries.take(2).map { it.key to it.value }
                c.forEach { queue.remove(it.first) }
                c
            }
            if (chunk.isEmpty()) break
            val total = done.get() + chunk.size + synchronized(queue) { queue.size }
            progress = done.get() to total
            val results = chunk.map { (k, v) ->
                scope.async(Dispatchers.IO) { k to runCatching { Tmdb.facts(apiKey, v.first, v.second) } }
            }.awaitAll()
            for ((k, r) in results) {
                r.onSuccess { f ->
                    failures = 0
                    if (f != null) facts[k] = f else none += k
                    batch.append(line(k, f))
                    done.incrementAndGet()
                }.onFailure {
                    failures++
                    done.incrementAndGet()
                }
            }
            sinceBump += chunk.size
            // Saved every 200 or so; the categories worked out again every 1,000 (it's not free on a TV).
            if (batch.length > 0 && sinceBump % 200 < chunk.size) {
                save(batch)
                batch = StringBuilder()
            }
            if (sinceBump >= 1000) {
                sinceBump = 0
                version++
            }
            // TMDB can't be reached (offline, or the key's wrong): try again another time.
            if (failures >= 12) {
                AppLog.warn("Film facts: TMDB isn't answering – stopping for now")
                synchronized(queue) { queue.clear() }
                break
            }
            delay(250)
        }
        save(batch)
        version++
        progress = null
    }

    private fun nativeMb(): Long = runCatching { android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576 }.getOrDefault(0L)

    private suspend fun save(batch: StringBuilder) {
        if (batch.isEmpty()) return
        val text = batch.toString()
        changedAt = System.currentTimeMillis()
        onChanged?.invoke()
        withContext(Dispatchers.IO) { runCatching { file.appendText(text) }.onFailure { AppLog.warn("Couldn't save film facts", it) } }
        refreshExport()
    }

    /** Christmas and Halloween titles from TMDB's keywords (keyed without the year), once a week. */
    private fun refreshSeasons(apiKey: String) {
        if (seasonJob?.isActive == true) return
        if (seasonFile.exists() && System.currentTimeMillis() - seasonFile.lastModified() < 7 * 86_400_000L) return
        seasonJob = scope.launch(Dispatchers.IO) {
            runCatching {
                fun keys(word: String): Set<String> {
                    val id = Tmdb.keywordId(apiKey, word) ?: return emptySet()
                    return (Tmdb.withKeyword(apiKey, id, false).map { SmartCategories.key(it.first, null, false) } +
                        Tmdb.withKeyword(apiKey, id, true, pages = 5).map { SmartCategories.key(it.first, null, true) }).toSet()
                }
                val x = keys("christmas")
                val h = keys("halloween")
                if (x.isNotEmpty() || h.isNotEmpty()) {
                    christmas = x
                    halloween = h
                    seasonFile.writeText("christmas\t\t" + x.joinToString("\t") + "\nhalloween\t\t" + h.joinToString("\t") + "\n")
                    version++
                }
            }.onFailure { AppLog.warn("Couldn't fetch Christmas/Halloween titles", it) }
        }
    }
}
