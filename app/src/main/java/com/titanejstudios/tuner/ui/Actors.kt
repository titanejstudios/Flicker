package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.titanejstudios.tuner.ActorPage
import com.titanejstudios.tuner.LikePick
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.closeActor
import com.titanejstudios.tuner.pickFromActor
import kotlinx.coroutines.delay

/** Their initials, for when TMDB has no photo. */
internal fun initialsOf(name: String): String {
    val w = name.split(' ').filter { it.isNotBlank() }
    return (w.firstOrNull()?.take(1).orEmpty() + (if (w.size > 1) w.last().take(1) else "")).uppercase()
}

/** A round headshot (or initials), [size] across. */
@Composable
private fun Headshot(name: String, photo: String?, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(TunerColors.PanelLight), contentAlignment = Alignment.Center) {
        Text(initialsOf(name), color = TunerColors.TextSecondary, fontSize = (size.value / 3.4f).sp, fontWeight = FontWeight.SemiBold)
        if (photo != null) AsyncImage(model = photo, contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** One of the info card's cast: headshot and name; OK for what else they've been in. */
@Composable
fun ActorFace(name: String, photo: String?, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = Modifier.width(88.dp)) { _ ->
        Column(Modifier.fillMaxWidth().padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Headshot(name, photo, 72.dp)
            Spacer(Modifier.height(4.dp))
            Text(name, color = Color(0xFFD5DCF2), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, lineHeight = 14.sp)
        }
    }
}

/** An actor's page: their films and series, the ones you can watch first. OK on one opens its info card. */
@Composable
fun ActorDialog(vm: TunerViewModel, page: ActorPage) {
    val close = remember { FocusRequester() }
    LaunchedEffect(page.id) {
        delay(60)
        runCatching { close.requestFocus() }
    }
    ModalLayer(onDismiss = { vm.closeActor() }) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 900.dp).fillMaxHeight(0.94f).wrapContentHeight(Alignment.CenterVertically)
                .clip(RoundedCornerShape(16.dp)).background(TunerColors.Panel)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Headshot(page.name, page.photo, 96.dp)
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(page.name, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            page.failed -> "Couldn't reach TMDB – try again in a moment"
                            page.films == null -> "Finding what else they've been in…"
                            page.films.isEmpty() && page.shows.isNullOrEmpty() -> "Nothing else found"
                            else -> "Also in – ▶ YOURS first"
                        },
                        color = TunerColors.TextSecondary, fontSize = 15.sp,
                    )
                }
                PillButton("Close", { vm.closeActor() }, Modifier.focusRequester(close))
            }
            page.films?.takeIf { it.isNotEmpty() }?.let { CreditRow("Films", it) { p -> vm.pickFromActor(p) } }
            page.shows?.takeIf { it.isNotEmpty() }?.let { CreditRow("Series", it) { p -> vm.pickFromActor(p) } }
            Spacer(Modifier.height(10.dp))
            Text("From TMDB", color = TunerColors.TextSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CreditRow(title: String, picks: List<LikePick>, onPick: (LikePick) -> Unit) {
    Spacer(Modifier.height(16.dp))
    Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(picks.size) { i -> LikeTile(picks[i]) { onPick(picks[i]) } }
    }
}
