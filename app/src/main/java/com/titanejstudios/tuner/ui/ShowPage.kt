package com.titanejstudios.tuner.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.data.EpMark
import com.titanejstudios.tuner.data.ShowCopies
import com.titanejstudios.tuner.data.tidyEpisodeTitle
import com.titanejstudios.tuner.episodePlace
import com.titanejstudios.tuner.playShowEpisode
import com.titanejstudios.tuner.showMarks

/** What the show pages (your provider's, Plex's, Silo's) have in common: every copy, your place, and what's next. */
internal class ShowPage(val copies: ShowCopies?, val marks: Map<Int, EpMark>, val next: ShowCopies.Next?) {
    /** The first episode, for ⏮ From the very start: null when the main button plays exactly that. */
    fun veryFirst(): Int? {
        val keys = copies?.keys.orEmpty()
        val first = keys.firstOrNull { ShowCopies.seasonOf(it) > 0 } ?: keys.firstOrNull()
        return first.takeUnless { next != null && next.key == it && next.positionMs == 0L }
    }
}

/** [own]: this page's own episodes, until everywhere's are in ([isMine] says they're for this show; [reload] gets them again). */
@Composable
internal fun rememberShowPage(vm: TunerViewModel, own: ShowCopies?, isMine: (ShowCopies) -> Boolean, reload: () -> Unit): ShowPage {
    val all = vm.showCopies?.takeIf(isMine)
    // An info card for another show was open over this page: back to this one's.
    LaunchedEffect(vm.filmInfoOpen, all == null) {
        kotlinx.coroutines.delay(500)
        if (!vm.filmInfoOpen && vm.showCopies?.takeIf(isMine) == null) reload()
    }
    val copies = all?.takeIf { it.keys.isNotEmpty() && (own == null || it.keys.size >= own.keys.size) } ?: own
    return remember(copies?.keys, copies, vm.resume, vm.showSeen, vm.media.resume, vm.plexPrivate, vm.activeProfile.id) {
        val marks = copies?.let { vm.showMarks(it) }.orEmpty()
        ShowPage(copies, marks, copies?.next(marks))
    }
}

/** ▶ Resume or ▶ Play next, a way back to the very start, and how far through you are. */
@Composable
internal fun ShowProgressBar(vm: TunerViewModel, page: ShowPage, mainFocus: FocusRequester) {
    val c = page.copies ?: return
    val real = remember(c) { c.keys.filter { ShowCopies.seasonOf(it) > 0 }.ifEmpty { c.keys } }
    val next = page.next
    SeriesProgress(
        watched = real.count { page.marks[it]?.done == true }, total = real.size,
        mainLabel = next?.label, onMain = next?.let { n -> { vm.playShowEpisode(n.key, fromStart = n.positionMs == 0L) } },
        onFromStart = page.veryFirst()?.let { k -> { vm.playShowEpisode(k, fromStart = true) } },
        from = next?.let { vm.episodePlace(c, it.key) }, mainFocus = mainFocus,
    )
}

/** An episode in a plain row; [here] false: it's not in this page's place, so it says where it is. */
@Composable
internal fun ShowEpisodeRow(vm: TunerViewModel, page: ShowPage, key: Int, here: Boolean, memoryKey: String, onLongClick: (() -> Unit)? = null) {
    val c = page.copies ?: return
    val mark = page.marks[key]
    val where = if (here) null else vm.episodePlace(c, key)
    FocusSurface(
        memoryKey = memoryKey,
        onClick = { vm.playShowEpisode(key, fromStart = mark?.done == true) },
        onLongClick = onLongClick,
        modifier = Modifier.fillMaxWidth(),
    ) { focused ->
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (mark?.done == true) "✓ " else if ((mark?.positionMs ?: 0L) > 0) "▶ " else "") + "${ShowCopies.episodeOf(key)}. ${tidyEpisodeTitle(c.titleOf(key), c.title, ShowCopies.episodeOf(key))}",
                color = if (focused) Color.White else TunerColors.TextPrimary, fontSize = 17.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (where != null) Text("on $where", color = TunerColors.Accent, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
            else c.servers.firstNotNullOfOrNull { c.onServer(it.serverId, key) }?.durationMs?.takeIf { it > 0 }?.let { Text(minutesText(it), color = TunerColors.TextSecondary, fontSize = 15.sp) }
        }
    }
}

/** A season's episodes that this page's place doesn't have ([have]), from the places that do. */
internal fun LazyListScope.otherEpisodes(vm: TunerViewModel, page: ShowPage, season: Int, have: Set<Int>) {
    for (key in page.copies?.keys.orEmpty()) if (ShowCopies.seasonOf(key) == season && key !in have) {
        item(key = "other$key") { ShowEpisodeRow(vm, page, key, here = false, memoryKey = "other|$key") }
    }
}
