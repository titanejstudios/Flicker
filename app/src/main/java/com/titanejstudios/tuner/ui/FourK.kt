package com.titanejstudios.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.checkFourKChannels
import com.titanejstudios.tuner.stopFourKCheck

/** Above the 4K channel list: what the badges mean, and "Check all 4K channels" (or its progress). */
@Composable
fun FourKCheckBar(vm: TunerViewModel) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val scan = vm.fourKScan
            if (scan == null) PillButton("🔍 Check all 4K channels", { vm.checkFourKChannels() }, compact = true)
            else PillButton("■ Stop checking", { vm.stopFourKCheck() }, compact = true)
            Text(
                scan ?: "✓ Real 4K · ✗ not really 4K · ? not checked yet – watching a channel checks it too",
                color = if (scan != null) Color.White else TunerColors.TextSecondary,
                fontSize = 14.sp,
                maxLines = 2,
            )
        }
        if (vm.fourKScan == null) Text(
            "Checking opens each channel for a few seconds, one at a time, while nothing's playing or recording here.",
            color = TunerColors.TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
