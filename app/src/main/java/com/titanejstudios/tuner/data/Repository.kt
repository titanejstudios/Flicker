package com.titanejstudios.tuner.data

import android.content.Context
import java.io.IOException

/** Downloads playlists and guides into the database. Shared by the app and the overnight refresh. */
class Repository(private val context: Context, private val store: Store) {
    private val db = Database.get(context)

    class Refreshed(val channels: List<Channel>, val epgError: String?)

    /**
     * Downloads one playlist + its guide and saves both. If the channel list fails, the guide is
     * still updated for the channels saved last time (it's a separate download, and often works
     * when the list doesn't); then the channel error is thrown.
     */
    fun refreshSource(src: Source, run: GuideWork.Run): Refreshed {
        // This guide's already in (the job was stopped and started again, or the app just did it):
        // only what's left of the extra guides.
        if (System.currentTimeMillis() - store.lastGuide(src.id) < GuideWork.CARRY_ON_MS) {
            val saved = db.loadChannels(listOf(src.id))
            if (saved.isNotEmpty()) return Refreshed(saved, if (store.extraFinished(src.id)) null else refreshGuide(src, saved, null, run))
        }
        val (list, playlistEpg) = try {
            refreshChannels(src)
        } catch (e: Exception) {
            val saved = runCatching { db.loadChannels(listOf(src.id)) }.getOrDefault(emptyList())
            if (saved.isNotEmpty()) {
                AppLog.warn("Couldn't update ${src.name}'s channels (${e.message ?: e.javaClass.simpleName}) – updating the TV guide for the saved ones")
                refreshGuide(src, saved, null, run)
            }
            throw e
        }
        return Refreshed(list, refreshGuide(src, list, playlistEpg, run))
    }

    /** Step 1 (quick): download and save the channel list. Returns the channels and any guide URL in the playlist. */
    fun refreshChannels(src: Source): Pair<List<Channel>, String?> {
        val bytes = Http.received.get()
        channelStage = "downloading"
        val (list, playlistEpg) = try {
            Http.labelled("channels") { loadChannels(src) }
        } catch (e: Exception) {
            channelStage = null
            throw e
        }
        if (list.isEmpty()) {
            channelStage = null
            throw IOException("the playlist has no channels")
        }
        channelStage = "saving"
        // Downloaded: the rest is saving (so a stuck update shows which part it got to).
        AppLog.info("Channel list downloaded from ${src.name}: ${list.size} channels, " + String.format(java.util.Locale.UK, "%.1f MB", (Http.received.get() - bytes) / 1_000_000.0) + " – saving")
        try {
            db.replaceChannels(src.id, list)
        } finally {
            channelStage = null
        }
        store.setLastChannels(src.id, System.currentTimeMillis())
        return list to playlistEpg
    }

    /**
     * Step 2 (slow): download and save the TV guide. Returns an error message, or null if it worked.
     * Only one runs at a time; throws [GuideWork.Stopped] if it has to stop part-way (see there).
     */
    fun refreshGuide(src: Source, list: List<Channel>, playlistEpg: String?, run: GuideWork.Run): String? {
        val before = store.lastGuide(src.id)
        return GuideWork.alone(asked = !run.auto) {
            val last = store.lastGuide(src.id)
            // Another update did it while this one waited, or an earlier one has only the extra guides left.
            val mainDone = run.auto && (last != before ||
                (!store.extraFinished(src.id) && System.currentTimeMillis() - last < GuideWork.ROUND_MS))
            try {
                updateGuide(src, list, playlistEpg, run, mainDone)
            } catch (e: GuideWork.Stopped) {
                AppLog.info("TV guide update for ${src.name} ${e.message} – it carries on later")
                throw e
            }
        }
    }

    private fun updateGuide(src: Source, list: List<Channel>, playlistEpg: String?, run: GuideWork.Run, mainDone: Boolean): String? {
        run.check(extra = false)
        val epgUrl = when (src) {
            is Source.M3u -> src.epgUrl?.takeIf { it.isNotBlank() } ?: playlistEpg
            is Source.Xtream -> src.epgUrl?.takeIf { it.isNotBlank() } ?: XtreamClient.epgUrl(src)
        }
        var epgError: String? = null
        if (epgUrl != null && !mainDone) {
            val started = System.currentTimeMillis()
            val bytes = Http.received.get()
            AppLog.info("TV guide update started for ${src.name}")
            freshStartOnce()
            try {
                loadEpg(src.id, epgUrl, list, run)
                val secs = (System.currentTimeMillis() - started) / 1000
                AppLog.info("TV guide updated for ${src.name} in ${secs}s (" + String.format(java.util.Locale.UK, "%.1f MB", (Http.received.get() - bytes) / 1_000_000.0) + ")")
            } catch (e: GuideWork.Stopped) {
                throw e
            } catch (e: Exception) {
                epgError = e.message ?: e.javaClass.simpleName
            }
        }
        val t = System.currentTimeMillis()
        // Only a guide that actually downloaded counts as fresh: a failed one (no internet yet after
        // the TV woke, the provider timing out) is tried again rather than left for a day.
        // Noted before the extra guides, so if those are stopped this part isn't downloaded again.
        if (epgError == null) {
            if (!mainDone) {
                store.setLastGuide(src.id, t)
                store.setLastRefresh(src.id, t)
                store.startExtraRound(src.id, t)
            }
        } else AppLog.warn("TV guide download failed for ${src.name}: $epgError – " +
            if (Http.isOffline(epgError)) "no internet at the moment, will try again as soon as it's back" else "will try again")
        // Your provider's guide keeps failing: the extra ones still only need reading once a day.
        if (epgError != null && (!run.auto || t - store.extraRoundAt(src.id) > GuideWork.ROUND_MS)) store.startExtraRound(src.id, t)
        // Backup guide (remove with the module): free sources fill channels and gaps your provider's guide leaves.
        try {
            fillFromBackupGuide(src, list, run)
        } catch (e: GuideWork.Stopped) {
            store.setLastRefresh(src.id, System.currentTimeMillis()) // show what it did add
            throw e
        } catch (e: Exception) {
            AppLog.warn("Backup guide failed for ${src.name}", e)
        }
        store.setLastRefresh(src.id, System.currentTimeMillis())
        return epgError
    }

    /**
     * Once, after the update that fixed the guide swap: clears the saved programmes, which had built
     * up while the guide couldn't update. The update about to run fills it again.
     */
    private fun freshStartOnce() {
        val p = context.getSharedPreferences("guide_fixes", Context.MODE_PRIVATE)
        if (p.getBoolean("fresh_start_6106", false)) return
        p.edit().putBoolean("fresh_start_6106", true).apply()
        runCatching { db.clearProgrammes() }
            .onSuccess { AppLog.info("TV guide: cleared $it old programmes for a fresh start") }
            .onFailure { AppLog.warn("TV guide: couldn't clear the old programmes", it) }
    }

    /** Downloads the guide file, logging how it's going every minute. */
    private fun downloadGuide(url: String, file: java.io.File, name: String, run: GuideWork.Run) {
        val started = System.currentTimeMillis()
        var nextLog = started + 60_000L
        var got = 0L
        Http.labelled("guide") { Http.openFinal(url, gunzip = false).first }.use { input ->
            file.outputStream().buffered(256 * 1024).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    run.check(extra = false)
                    got += n
                    val t = System.currentTimeMillis()
                    GuideProgress.text = "%.1f MB downloaded".format(java.util.Locale.UK, got / 1_000_000.0)
                    if (t >= nextLog) {
                        nextLog = t + 60_000L
                        AppLog.info("TV guide for $name: %.1f MB downloaded so far (%d min)".format(java.util.Locale.UK, got / 1_000_000.0, (t - started) / 60_000))
                    }
                }
            }
        }
        AppLog.info("TV guide for $name: downloaded %.1f MB in %d s".format(java.util.Locale.UK, got / 1_000_000.0, (System.currentTimeMillis() - started) / 1000))
    }

    /** How far ahead the guide is saved: a week, so it only needs fetching once a day (or less). */
    private val guideDays = guideDaysFor(MemoryWatch.is64, Lite.on)

    /** Which of your channels each guide id and name belongs to. */
    private fun matchers(list: List<Channel>): Pair<HashMap<String, MutableList<String>>, HashMap<String, MutableList<String>>> {
        val overrides = store.epgOverrides
        val byId = HashMap<String, MutableList<String>>()
        val byName = HashMap<String, MutableList<String>>()
        for (c in list) {
            val manual = overrides[c.id]
            if (manual != null) byId.getOrPut(manual.lowercase()) { ArrayList() }.add(c.id)
            else {
                c.epgId?.let { byId.getOrPut(it.lowercase()) { ArrayList() }.add(c.id) }
                byName.getOrPut(XmltvParser.normalise(c.name)) { ArrayList() }.add(c.id)
            }
        }
        return byId to byName
    }

    /** Backup guide (remove with the module): fills gaps from free guide sources when it's turned on. */
    private fun fillFromBackupGuide(src: Source, list: List<Channel>, run: GuideWork.Run) {
        if (store.extraFinished(src.id)) return
        if (!com.titanejstudios.backupguide.BackupGuide.enabled(context)) {
            store.finishExtraRound(src.id)
            return
        }
        run.check(extra = true)
        val now = System.currentTimeMillis()
        val from = now - 3 * 3600_000L
        val to = now + guideDays * 86_400_000L
        val channels = list.map { com.titanejstudios.backupguide.BackupGuideCore.Channel(it.id, it.epgId, it.name, it.group) }
        // Saved a couple of thousand at a time (short writes, little held in memory).
        val batch = ArrayList<Pair<String, Programme>>(2000)
        fun flush() {
            if (batch.isEmpty()) return
            db.addProgrammes(src.id) { add -> for ((id, p) in batch) add(id, p) }
            batch.clear()
        }
        val n = com.titanejstudios.backupguide.BackupGuide.fill(
            context, channels, from, to,
            open = { url -> Http.open(url.trim()) },
            covered = { id -> db.intervals(src.id, id, from, to) },
            add = { id, p ->
                batch += id to Programme(p.start, p.stop, p.title, p.desc, p.category, p.image, null)
                if (batch.size >= 2000) flush()
            },
            log = { AppLog.info(it) },
            skip = store.extraDone(src.id),
            check = { run.check(extra = true) },
            isStop = { it is GuideWork.Stopped },
            onSourceDone = { key ->
                flush()
                store.addExtraDone(src.id, key)
            },
        )
        flush()
        store.finishExtraRound(src.id)
        AppLog.info("Backup guide: $n programmes added for ${src.name}")
    }

    private fun loadChannels(src: Source): Pair<List<Channel>, String?> = when (src) {
        is Source.M3u -> {
            val r = Http.open(src.playlistUrl.trim()).use { M3uParser.parse(it, src.id) }
            r.channels to r.epgUrl
        }
        is Source.Xtream -> XtreamClient.load(src) to null
    }

    private fun loadEpg(sourceId: String, url: String, list: List<Channel>, run: GuideWork.Run) {
        val overrides = store.epgOverrides
        val byId = HashMap<String, MutableList<String>>()
        val byName = HashMap<String, MutableList<String>>()
        val catchupFrom = HashMap<String, Long>()
        val now = System.currentTimeMillis()
        for (c in list) {
            val manual = overrides[c.id]
            if (manual != null) {
                // A guide match picked by hand wins over tvg-id and name matching.
                byId.getOrPut(manual.lowercase()) { ArrayList() }.add(c.id)
            } else {
                c.epgId?.let { byId.getOrPut(it.lowercase()) { ArrayList() }.add(c.id) }
                byName.getOrPut(XmltvParser.normalise(c.name)) { ArrayList() }.add(c.id)
            }
            if (c.hasCatchup) catchupFrom[c.id] = now - c.catchupDays.coerceAtMost(7) * 86_400_000L
        }
        val missingLogo = list.filter { it.logo.isNullOrBlank() }.map { it.id }.toHashSet()
        val guideLogos = HashMap<String, String>()
        // First the whole file (nothing waits on Flicker's database meanwhile), then it's read in.
        val file = java.io.File(context.cacheDir, "guide-download.tmp")
        val name = store.sources.firstOrNull { it.id == sourceId }?.name ?: "the playlist"
        try {
            downloadGuide(url.trim(), file, name, run)
            val started = System.currentTimeMillis()
            var saved = 0L
            var nextLog = started + 60_000L
            GuideProgress.text = "reading it in"
            run.pauseWhileWatching()
            var stopped: GuideWork.Stopped? = null
            // Between batches, with the database free for the rest of Flicker.
            val pause = {
                try {
                    run.pauseWhileWatching()
                } catch (e: GuideWork.Stopped) {
                    stopped = e
                    throw e
                }
            }
            Http.openFile(file).use { input ->
                db.replaceEpg(sourceId, pause) { addProgramme, addXmlChannel ->
                    XmltvParser.parse(
                        input, byId, byName,
                        from = now - 3 * 3600_000L,
                        to = now + guideDays * 86_400_000L,
                        catchupFrom = catchupFrom,
                        onChannel = addXmlChannel,
                        onChannelLogo = { ids, logo -> for (id in ids) if (id in missingLogo) guideLogos.putIfAbsent(id, logo) },
                        onProgramme = { ch, p ->
                            addProgramme(ch, p)
                            saved++
                            if (saved % 500 == 0L) {
                                try {
                                    run.check(extra = false)
                                } catch (e: GuideWork.Stopped) {
                                    stopped = e
                                    throw e
                                }
                            }
                            if (saved % 2_000 == 0L) {
                                GuideProgress.text = "%,d programmes saved".format(java.util.Locale.UK, saved)
                                val t = System.currentTimeMillis()
                                if (t >= nextLog) {
                                    nextLog = t + 60_000L
                                    AppLog.info("TV guide for $name: %,d programmes saved so far (%d min)".format(java.util.Locale.UK, saved, (t - started) / 60_000))
                                }
                            }
                        },
                    )
                    // The parser keeps what it's read when a file breaks off. Stopping isn't that:
                    // half a guide must not replace the whole one.
                    stopped?.let { throw it }
                }
            }
            AppLog.info("TV guide for $name: %,d programmes saved in %d s ($guideDays days ahead)".format(java.util.Locale.UK, saved, (System.currentTimeMillis() - started) / 1000))
        } finally {
            file.delete()
            GuideProgress.text = null
        }
        // Channels with no logo in the playlist borrow the guide's.
        if (guideLogos.isNotEmpty()) db.fillMissingLogos(sourceId, guideLogos)
    }
}

/** How a TV guide update is going ("38.2 MB downloaded"), shown under "Updating the TV guide…". */
object GuideProgress {
    @Volatile var text: String? = null
}

/**
 * Days of guide saved: a week normally; 3 on boxes that run apps as 32-bit or in Lite mode, where a
 * week of a big provider's guide is too much work and memory.
 */
fun guideDaysFor(is64: Boolean, lite: Boolean): Int = if (!is64 || lite) 3 else 7

/** Where a channel update has got to: "downloading", "saving", or null (for the 5-minute message). */
@Volatile var channelStage: String? = null
