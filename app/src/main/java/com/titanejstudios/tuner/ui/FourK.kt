package com.titanejstudios.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.checkFourKChannels
import com.titanejstudios.tuner.fourKChannels
import com.titanejstudios.tuner.fourKLeft
import com.titanejstudios.tuner.streamBusy
import com.titanejstudios.tuner.stopFourKCheck

/** Above the 4K channel list: the check buttons (or how it's getting on), and what the badges mean. */
@Composable
fun FourKCheckBar(vm: TunerViewModel) {
    val total = remember(vm.channels, vm.channelQuality) { vm.fourKChannels().size }
    val left = remember(vm.channels, vm.channelQuality) { vm.fourKLeft() }
    // (Read each time: something may have started or stopped playing.)
    val busy = vm.fourKScan == null && vm.streamBusy()
    FourKCheckBar(vm.fourKScan, left, total, { vm.checkFourKChannels(onlyLeft = it) }, { vm.stopFourKCheck() }, busy)
}

@Composable
internal fun FourKCheckBar(
    scan: String?,
    left: Int,
    total: Int,
    onCheck: (onlyLeft: Boolean) -> Unit,
    onStop: () -> Unit,
    /** Something's playing or recording here: checking would need its stream. */
    busy: Boolean = false,
) {
    // Some are done and some aren't: offer just the rest first.
    val some = left in 1 until total
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // One button that changes its words, so the highlight stays on it when a check starts or ends.
            PillButton(
                when {
                    scan != null -> "■ Stop checking"
                    busy -> "⏸ Stop what's playing to check"
                    some -> "🔍 Check the $left left"
                    else -> "🔍 Check all 4K channels"
                },
                { if (scan != null) onStop() else onCheck(some) },
                compact = true,
            )
            if (scan != null) Text(scan, color = Color.White, fontSize = 14.sp, maxLines = 2)
            else if (some && !busy) PillButton("Check all again", { onCheck(false) }, compact = true)
        }
        if (scan == null) Text(
            "✓ Real 4K · ✗ not really 4K · ? not checked yet. Checking opens each channel for a few seconds, " +
                "while nothing's playing or recording here. Watching a channel checks it too.",
            color = TunerColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
