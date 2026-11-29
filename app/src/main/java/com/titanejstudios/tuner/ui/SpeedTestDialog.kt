package com.titanejstudios.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.TunerViewModel
import kotlinx.coroutines.delay

/** Settings › Quick settings › Speed test (also in the player's options). */
@Composable
fun SpeedTestDialog(vm: TunerViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (vm.speedResults.isEmpty() && vm.speedRunning == null) vm.runSpeedTest()
        delay(100)
        runCatching { focus.requestFocus() }
    }
    ModalLayer({ vm.speedTestOpen = false }) {
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 760.dp).background(TunerColors.Panel, RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("⚡ Speed test", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "Your internet, your TV provider and Plex. Uses about 100–200 MB. Anything playing stops for the provider test (unless your account has a stream to spare) and starts again after.",
                color = TunerColors.TextSecondary, fontSize = 13.sp,
            )
            Spacer(Modifier.height(4.dp))
            Results(vm.speedResults)
            vm.speedWithoutVpn?.let {
                Text("Without the VPN", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                Results(it)
            }
            vm.speedRunning?.let { Text("⟳  $it", color = TunerColors.Gold, fontSize = 15.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                PillButton(if (vm.speedRunning != null) "Testing…" else "↻ Test again", { vm.runSpeedTest() }, Modifier.focusRequester(focus))
                if (vm.vpn.connected || vm.speedWithoutVpn != null) PillButton("Compare without the VPN", { vm.runSpeedTest(noVpn = true) })
                PillButton("Close", { vm.speedTestOpen = false })
            }
            val history = vm.speedHistory
            if (history.size > 1) {
                Text("Earlier tests", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                history.drop(1).forEach { Text(it, color = TunerColors.TextSecondary, fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun Results(lines: List<TunerViewModel.SpeedLine>) {
    for (l in lines) Row(Modifier.fillMaxWidth()) {
        Text(l.label, color = TunerColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.width(120.dp))
        Text(l.value, color = if (l.warn) TunerColors.Gold else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
        Text(l.verdict, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}
