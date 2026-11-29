package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Typing from the phone remote: words typed on the phone go into whichever "type something" box is
 * open on the TV (quicker than the TV's on-screen keyboard).
 */
object RemoteTyping {
    /** Boxes open now (normally 0 or 1). */
    @Volatile private var open = 0
    val boxOpen: Boolean get() = open > 0
    /** The latest words from the phone, numbered so the same words twice still arrive. */
    var incoming by mutableStateOf<Pair<Int, String>?>(null); private set
    private var count = 0

    fun send(text: String) {
        incoming = ++count to text
    }

    internal fun opened() { open++ }
    internal fun closed() { open = (open - 1).coerceAtLeast(0) }
}

/** A small "type something" box (the TV's on-screen keyboard opens). */
@Composable
fun TextInputDialog(
    title: String,
    initial: String = "",
    hint: String? = null,
    label: String = "Name",
    password: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    /** Suggestions for what's typed so far (shown as buttons under the box), or null for none. */
    suggest: (suspend (String) -> List<String>)? = null,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    // Words typed on the phone remote land here.
    androidx.compose.runtime.DisposableEffect(Unit) {
        val seen = RemoteTyping.incoming?.first
        RemoteTyping.opened()
        lastSeenTyping = seen
        onDispose { RemoteTyping.closed() }
    }
    val fromPhone = RemoteTyping.incoming
    LaunchedEffect(fromPhone) {
        if (fromPhone != null && fromPhone.first != lastSeenTyping) {
            lastSeenTyping = fromPhone.first
            text = fromPhone.second
        }
    }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focus.requestFocus() }
    }
    // With the on-screen keyboard up there's only the top half of the screen: a smaller box, at the
    // top, that scrolls – so the typing box is never squashed out of sight (it was on Google TV).
    val keyboardUp = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    ModalLayer(onDismiss) {
        Column(
            Modifier.align(if (keyboardUp) androidx.compose.ui.Alignment.TopCenter else androidx.compose.ui.Alignment.Center)
                .padding(top = if (keyboardUp) 12.dp else 0.dp)
                .fillMaxWidth(0.94f).widthIn(max = 620.dp).background(TunerColors.Panel, RoundedCornerShape(16.dp))
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(if (keyboardUp) 16.dp else 24.dp)
        ) {
            Text(title, color = TunerColors.TextPrimary, fontSize = if (keyboardUp) 18.sp else 24.sp, fontWeight = FontWeight.Bold)
            if (!keyboardUp) hint?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = TunerColors.TextSecondary, fontSize = 14.sp)
            }
            Spacer(Modifier.height(if (keyboardUp) 8.dp else 14.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, keyboardType = keyboard),
                keyboardActions = KeyboardActions(onDone = {
                    onDone(text.trim())
                    onDismiss()
                }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            if (suggest != null) {
                var options by remember { mutableStateOf<List<String>>(emptyList()) }
                LaunchedEffect(text) {
                    if (text.trim().length < 2) {
                        options = emptyList()
                        return@LaunchedEffect
                    }
                    delay(300)
                    options = suggest(text.trim())
                }
                if (options.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(options.size, key = { "sg" + options[it] }) { i ->
                            PillButton("🔍 " + options[i], {
                                onDone(options[i])
                                onDismiss()
                            }, compact = true)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(if (suggest != null) "Search" else "Save", {
                    onDone(text.trim())
                    onDismiss()
                })
                PillButton("Cancel", onDismiss)
            }
        }
    }
}

/** The phone's typing already taken by a box (so opening a new box doesn't fill it with old words). */
private var lastSeenTyping: Int? = null
