package com.titanejstudios.tuner.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.data.SeriesItem
import com.titanejstudios.tuner.data.SmartCategories
import com.titanejstudios.tuner.data.TitleFacts
import com.titanejstudios.tuner.data.VodItem
import com.titanejstudios.tuner.integrations.Tmdb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// Films & TV on Windows, like the TV: Flicker's own categories, ratings, More like this, the cast
// and actors' pages.

/** An actor's page: [films] and [shows] (with yours where you have them), null while looking. */
class PcActor(
    val name: String,
    val photo: String?,
    val films: List<Pair<Tmdb.Part, VodItem?>>?,
    val shows: List<Pair<Tmdb.Part, SeriesItem?>>?,
)

/** TMDB titles matched to yours by name (and year, where both say), the ones you have first. */
fun <T> matchParts(parts: List<Tmdb.Part>, yours: List<T>, nameOf: (T) -> String): List<Pair<Tmdb.Part, T?>> {
    val by = HashMap<String, MutableList<Pair<T, String?>>>()
    for (x in yours) {
        val (t, y) = SmartCategories.parse(nameOf(x))
        by.getOrPut(SmartCategories.norm(t)) { ArrayList() } += x to y
    }
    return parts.map { p ->
        val copies = by[SmartCategories.norm(p.title)].orEmpty()
        p to (copies.firstOrNull { (_, y) -> y == null || p.year == null || y == p.year }?.first)
    }.sortedBy { if (it.second != null) 0 else 1 }
}

/**
 * TMDB details (genres, language, votes, score, year) for each film and series, for Flicker's own
 * categories and Highest rated. Looked up 2 at a time in the background and kept in
 * ~/.tuner/title_facts.tsv (the same lines as the TV's file).
 */
class PcTitleFacts(dir: File, private val scope: CoroutineScope) {
    private val file = File(dir, "title_facts.tsv")
    private val facts = ConcurrentHashMap<String, TitleFacts>()
    private val none: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val queued: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var loaded = false

    /** Goes up as details arrive (to re-sort the categories now and then). */
    var version by mutableStateOf(0)
        private set
    /** (looked up, of) while it's working. */
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    fun byKey(key: String): TitleFacts? = facts[key]

    /** IMDb ratings came in from the TVs: posters and Highest rated update. */
    fun ratingsArrived() {
        version += 25
    }
    fun get(name: String, isSeries: Boolean): TitleFacts? = facts[SmartCategories.key(name, isSeries)]

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching { if (file.exists()) file.forEachLine { parse(it) } }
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

    private fun line(key: String, f: TitleFacts?): String =
        if (f == null) "$key\t-\n" else "$key\t${f.genres.joinToString(",")}|${f.lang ?: ""}|${f.votes}|${f.score}|${f.year ?: ""}\n"

    /** Looks up any of [names] not known yet. Safe to call often. */
    fun start(names: List<String>, isSeries: Boolean) {
        val key = Keys.TMDB_KEY.ifBlank { return }
        scope.launch(Dispatchers.IO) {
            load()
            val todo = names.map { it to SmartCategories.key(it, isSeries) }
                .filter { (_, k) -> !facts.containsKey(k) && k !in none && queued.add(k) }
                .distinctBy { it.second }
            if (todo.isEmpty()) return@launch
            withContext(Dispatchers.Main) { version++ }
            val gate = Semaphore(2)
            var done = 0
            val batch = StringBuffer()
            todo.chunked(40).forEach { chunk ->
                val jobs = chunk.map { (name, k) ->
                    scope.launch(Dispatchers.IO) {
                        gate.withPermit {
                            val f = runCatching { Tmdb.facts(key, name, isSeries) }.getOrNull()
                            if (f != null) facts[k] = f else none += k
                            batch.append(line(k, f))
                        }
                    }
                }
                jobs.forEach { it.join() }
                done += chunk.size
                runCatching { file.appendText(batch.toString()) }
                batch.setLength(0)
                withContext(Dispatchers.Main) {
                    progress = done to todo.size
                    version++
                }
            }
            withContext(Dispatchers.Main) {
                progress = null
                version++
            }
        }
    }
}

/** A round headshot (or initials). */
@Composable
private fun Headshot(name: String, photo: String?, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(PanelLight), contentAlignment = Alignment.Center) {
        val w = name.split(' ').filter { it.isNotBlank() }
        Text((w.firstOrNull()?.take(1).orEmpty() + (if (w.size > 1) w.last().take(1) else "")).uppercase(), color = Soft, fontSize = (size.value / 3.4f).sp, fontWeight = FontWeight.SemiBold)
        if (photo != null) NetImage(photo, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/**
 * Under a film's or series' details: More like this (the ones in your library first) and the
 * cast with their photos – click someone for what else they've been in.
 */
@Composable
fun TmdbExtras(app: AppState, info: Tmdb.Info, isSeries: Boolean, onOpenFilm: (VodItem) -> Unit) {
    var like by remember(info.id) { mutableStateOf<List<Pair<Tmdb.Part, Any?>>>(emptyList()) }
    LaunchedEffect(info.id) {
        if (info.id == 0L || Keys.TMDB_KEY.isBlank()) return@LaunchedEffect
        val parts = withContext(Dispatchers.IO) { runCatching { Tmdb.recommendations(Keys.TMDB_KEY, info.id, isSeries) }.getOrDefault(emptyList()) }
        like = withContext(Dispatchers.Default) {
            if (isSeries) matchParts(parts, app.series.orEmpty()) { it.name } else matchParts(parts, app.movies.orEmpty()) { it.name }
        }
    }
    SiloRequest(app, info, isSeries)
    if (like.isNotEmpty()) {
        Text("More like this", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(like.size) { i ->
                val (p, own) = like[i]
                val mine = own ?: app.siloCopy(p.title, p.year, isSeries)
                PosterTile(p.title, p.poster, if (mine != null) "In library" else p.year, width = 110.dp) {
                    when (mine) {
                        is VodItem -> onOpenFilm(mine)
                        is SeriesItem -> app.showSeries(mine)
                        is com.titanejstudios.tuner.integrations.MediaServer.Item -> app.openSilo(mine)
                        else -> app.say("${p.title} isn't in your library")
                    }
                }
            }
        }
    }
    if (info.castIds.isNotEmpty()) {
        Text("Cast", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(info.castIds.size) { i ->
                val (id, name) = info.castIds[i]
                val photo = info.castPhotos[id]
                Column(
                    Modifier.width(84.dp).clip(RoundedCornerShape(10.dp)).clickable { app.openActor(id, name, photo, info.id.takeIf { it != 0L }?.let { it to isSeries }) }.padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Headshot(name, photo, 64.dp)
                    Spacer(Modifier.height(4.dp))
                    Text(name, color = Soft, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** ＋ Request (and Play, once it's there) for your Silo server; nothing without one that takes requests. */
@Composable
private fun SiloRequest(app: AppState, info: Tmdb.Info, isSeries: Boolean) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember(info.id) { mutableStateOf<Pair<com.titanejstudios.tuner.integrations.MediaServer.Server, com.titanejstudios.tuner.integrations.SiloApi.RequestInfo>?>(null) }
    var choosing by remember(info.id) { mutableStateOf(false) }
    var chosen by remember(info.id) { mutableStateOf<Set<Int>>(emptySet()) }
    var busy by remember(info.id) { mutableStateOf(false) }
    suspend fun load() {
        state = if (info.id == 0L || app.kids) null
        else withContext(Dispatchers.IO) { app.media.requestInfo(app.mediaServers, info.id, isSeries) }
    }
    LaunchedEffect(info.id) { load() }
    val (s, r) = state ?: return
    fun send(seasons: List<Int>) {
        if (busy) return
        busy = true
        choosing = false
        scope.launch {
            val sent = withContext(Dispatchers.IO) { runCatching { app.media.silo.request(s, r, seasons) } }
            busy = false
            app.say(sent.fold({ "Requested ${r.title}" }, { "Couldn't request ${r.title}: ${com.titanejstudios.tuner.integrations.SiloApi.reason(it)}" }))
            load()
        }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        r.contentId?.takeIf { !isSeries }?.let { id ->
            item {
                Pill("▶ Play on Silo") {
                    scope.launch {
                        val film = withContext(Dispatchers.IO) { runCatching { app.media.silo.itemById(s, id) }.getOrNull() }
                        if (film != null) app.playMedia(film) else app.say("Couldn't open ${r.title} on ${s.name}")
                    }
                }
            }
        }
        if (r.shown) item {
            Pill((if (r.requestable) "＋ " else "✓ ") + r.label, selected = !r.requestable) {
                when {
                    !r.requestable -> app.say(r.label)
                    r.choices.size > 1 -> {
                        chosen = r.choices.filter { it.aired }.ifEmpty { r.choices }.map { it.number }.toSet()
                        choosing = !choosing
                    }
                    else -> send(r.choices.map { it.number })
                }
            }
        }
    }
    if (choosing) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Pill(if (chosen.size == 1) "Request 1 season" else "Request ${chosen.size} seasons") { if (chosen.isNotEmpty()) send(chosen.sorted()) } }
        items(r.choices.size) { i ->
            val c = r.choices[i]
            val on = c.number in chosen
            Pill((if (on) "✓ " else "") + c.name, selected = on) { chosen = if (on) chosen - c.number else chosen + c.number }
        }
    }
}

/** An actor's page: their films and series, the ones in your library first. */
@Composable
fun ActorPage(app: AppState, a: PcActor) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable { app.actor = null }, contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth(0.82f).fillMaxHeight(0.86f).clip(RoundedCornerShape(16.dp)).background(Panel).clickable(enabled = false) {}
                .verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Headshot(a.name, a.photo, 88.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            a.films == null -> "Finding what else they've been in…"
                            a.films.isEmpty() && a.shows.isNullOrEmpty() -> "Nothing else found"
                            else -> "Also in – what's in your library first"
                        },
                        color = Soft, fontSize = 14.sp,
                    )
                }
                Pill("Close") { app.actor = null }
            }
            a.films?.takeIf { it.isNotEmpty() }?.let { films ->
                Text("Films", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(films.size) { i ->
                        val (p, mine) = films[i]
                        val silo = if (mine == null) app.siloCopy(p.title, p.year, false) else null
                        PosterTile(p.title, p.poster, if (mine != null || silo != null) "In library" else p.year, width = 120.dp) {
                            if (silo != null) {
                                app.actor = null
                                app.openSilo(silo)
                            } else if (mine != null) {
                                app.actor = null
                                app.showFilm(mine)
                            } else app.say("${p.title} isn't in your films")
                        }
                    }
                }
            }
            a.shows?.takeIf { it.isNotEmpty() }?.let { shows ->
                Text("Series", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shows.size) { i ->
                        val (p, mine) = shows[i]
                        val silo = if (mine == null) app.siloCopy(p.title, p.year, true) else null
                        PosterTile(p.title, p.poster, if (mine != null || silo != null) "In library" else p.year, width = 120.dp) {
                            if (silo != null) {
                                app.actor = null
                                app.openSilo(silo)
                            } else if (mine != null) {
                                app.actor = null
                                app.showSeries(mine)
                            } else app.say("${p.title} isn't in your series")
                        }
                    }
                }
            }
            Text("From TMDB", color = Soft, fontSize = 11.sp)
        }
    }
}

/** How a category's posters are ordered. */
enum class PcSort(val label: String) { Usual("Usual order"), Az("A–Z"), Year("Newest first"), Rated("Highest rated") }

/** [items] in the order picked: Highest rated by TMDB's score, weighted towards well-known titles. */
fun <T> pcSorted(items: List<T>, sort: PcSort, isSeries: Boolean, facts: PcTitleFacts, nameOf: (T) -> String, providerRating: (T) -> Double): List<T> {
    if (sort == PcSort.Usual) return items
    val keyed = items.map { x ->
        val name = nameOf(x)
        val (t, y) = SmartCategories.parse(name)
        val f = facts.get(name, isSeries)
        Triple(x, t.lowercase(), when (sort) {
            PcSort.Rated -> SmartCategories.wellKnown(PcRatings.imdb(name, isSeries) ?: f?.score?.takeIf { it > 0 } ?: providerRating(x), f?.votes)
            PcSort.Year -> (y?.toIntOrNull() ?: f?.year ?: 0).toDouble()
            else -> 0.0
        })
    }
    return when (sort) {
        PcSort.Az -> keyed.sortedBy { it.second }
        else -> keyed.sortedByDescending { it.third }
    }.map { it.first }
}

/** A poster's caption: the IMDb rating from your TVs, else TMDB's score (or your provider's rating). */
fun pcRating(facts: PcTitleFacts, name: String, isSeries: Boolean, provider: String?): String? =
    PcRatings.imdb(name, isSeries)?.let { String.format(java.util.Locale.UK, "IMDb %.1f", it) } ?: facts.get(name, isSeries)?.score?.takeIf { it > 0 }?.let { String.format(java.util.Locale.UK, "★ %.1f", it) } ?: provider?.let { "★ $it" }

/** Netflix's UK Top 10 matched to your titles, in chart order: (rank, yours). */
fun <T> pcTop10(chart: List<com.titanejstudios.tuner.integrations.NetflixTop10.Entry>, yours: List<T>, nameOf: (T) -> String): List<Pair<Int, T>> {
    val by = HashMap<String, T>()
    for (x in yours) by.putIfAbsent(SmartCategories.norm(SmartCategories.parse(nameOf(x)).first), x)
    return chart.mapNotNull { e ->
        by[SmartCategories.norm(com.titanejstudios.tuner.integrations.NetflixTop10.tidyTitle(e.title))]?.let { e.rank to it }
    }
}
