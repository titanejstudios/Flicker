package com.titanejstudios.tuner.ui

import androidx.compose.runtime.Composable
import com.titanejstudios.tuner.TunerViewModel

// Boxes that ask something, where Back means "no". Picking an answer gives only that answer: they used
// to close first, which said "no", and the answer picked then had nothing left to answer.

/** On a grown-up's device: a child is asking for more TV, or has done a chore. [onAnswer]: the minutes (0 = no). */
@Composable
internal fun TimeRequestBox(r: TunerViewModel.TimeRequest, needsPin: Boolean, onAnswer: (Int) -> Unit) {
    val pin = if (needsPin) " · you'll need the PIN" else ""
    if (r.chore != null) MenuDialog(
        title = "⭐ ${r.kidName} says they've done: ${r.chore}",
        subtitle = "From ${r.from} · worth ${r.choreMinutes} minutes$pin",
        items = listOf(
            MenuItem("✓ Yes – give the minutes") { onAnswer(r.choreMinutes.coerceAtLeast(1)) },
            MenuItem("Not yet") { onAnswer(0) },
        ),
        onDismiss = { onAnswer(0) },
        closeOnPick = false,
    ) else MenuDialog(
        title = "📱 ${r.kidName} is asking for more TV",
        subtitle = "From ${r.from}$pin",
        items = listOf(
            MenuItem("+15 minutes") { onAnswer(15) },
            MenuItem("+30 minutes") { onAnswer(30) },
            MenuItem("+1 hour") { onAnswer(60) },
            MenuItem("Not now") { onAnswer(0) },
        ),
        onDismiss = { onAnswer(0) },
        closeOnPick = false,
    )
}

/** A film in a series just ended: the next one. */
@Composable
internal fun NextInSeriesBox(name: String, onPlay: () -> Unit, onNo: () -> Unit) = MenuDialog(
    title = "Next in the series",
    subtitle = name,
    items = listOf(MenuItem("▶ Play it now", onClick = onPlay), MenuItem("Not now", onClick = onNo)),
    onDismiss = onNo,
    closeOnPick = false,
)

/** Playlists on your other devices, on a device without one. */
@Composable
internal fun PlaylistFoundBox(names: List<String>, email: String?, onImport: () -> Unit, onNo: () -> Unit) {
    val one = names.size == 1
    MenuDialog(
        title = "📺 Playlist found",
        subtitle = "Your Google account" + (email?.let { " ($it)" } ?: "") + " has " + (if (one) "a playlist" else "${names.size} playlists") +
            " from your other devices: " + names.joinToString() + ". Import " + (if (one) "it" else "them") + "?",
        items = listOf(
            MenuItem("✓ Import", "your channels, favourites and guide settings come across", onImport),
            MenuItem("Not now", "add a playlist yourself instead", onNo),
        ),
        onDismiss = onNo,
        closeOnPick = false,
    )
}

/** The VPN from another device in the house: use it here too? */
@Composable
internal fun VpnFoundBox(from: String, onUse: () -> Unit, onNo: () -> Unit) = MenuDialog(
    title = "🔒 Use the VPN from $from?",
    subtitle = "$from has a VPN set up in Flicker. Use the same servers and settings here? It won't switch on until you turn it on in Settings › VPN.",
    items = listOf(
        MenuItem("✓ Use it here", "the same servers, chosen server and kill switch", onUse),
        MenuItem("No thanks", "asked again only if it changes on $from", onNo),
    ),
    onDismiss = onNo,
    closeOnPick = false,
)
