package com.titanejstudios.tuner.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titanejstudios.tuner.R
import com.titanejstudios.tuner.TunerViewModel
import kotlinx.coroutines.delay

// The start-up splash: the logo switches on like an old telly, a glint runs across it, "Flicker"
// flickers in, and a real progress bar shows how far the channels and TV guide have got. When a
// profile was picked first, it greets them instead ("Hi Mark") with the guide's progress and a tip.

private val SplashGlow = Color(0xFF4D9BFF)
private val BarFrom = Color(0xFF1F7BFF)
private val BarTo = Color(0xFF6FB2FF)
private val Soft = Color(0xFFAAB6DA)
private val Done = Color(0xFF7BEBB8)

private val tips = listOf(
    "Hold OK on a programme in the guide to set a reminder or record it.",
    "Press up on Home for search – it finds channels, programmes, films and series.",
    "Films & TV sorts your films into Flicker's own categories – try Highest rated.",
    "On a match in All fixtures, press OK to see every channel showing it.",
    "Hold OK on a channel to add it to your favourites.",
)

/** Animations off in Android's settings (Remove animations): everything in its place, no movement. */
@Composable
private fun motionOff(): Boolean {
    val cr = LocalContext.current.contentResolver
    return remember { runCatching { android.provider.Settings.Global.getFloat(cr, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
}

/** Where start-up has got to: 0 channels, 1 TV guide, 2 Home, 3 channel logos, 4 all ready. */
private fun stageOf(vm: TunerViewModel): Int {
    val step = vm.startupStep.orEmpty()
    return when {
        vm.readyForUse -> 4
        !vm.initialLoadDone -> 0
        step.startsWith("Loading the TV guide") -> 1
        step.startsWith("Getting Home") -> 2
        else -> 3
    }
}

/** How long the full bar shows before Home (it used to vanish part-way, at about 71%). */
internal const val SPLASH_FINISH_MS = 650L

/** How full the bar is, [creep] (0 to 1) of the way through [stage]. */
internal fun splashTarget(stage: Int, creep: Float): Float = when (stage) {
    0 -> 0.04f + 0.32f * creep
    1 -> 0.38f + 0.34f * creep
    2 -> 0.74f + 0.12f * creep
    3 -> 0.88f + 0.1f * creep
    else -> 1f
}

/** A bar that keeps creeping through each stage (never stuck, never past it), eased; full once everything's ready. */
@Composable
private fun rememberProgress(stage: Int, still: Boolean): Float {
    var creep by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(stage) {
        creep = 0f
        while (true) {
            delay(200)
            creep += (1f - creep) * 0.035f
        }
    }
    val shown by animateFloatAsState(splashTarget(stage, creep), tween(if (still) 0 else if (stage == 4) 350 else 450), label = "progress")
    return shown
}

/** The download's own words ("38.2 MB downloaded"), refreshed every second. */
@Composable
private fun rememberDetail(vm: TunerViewModel): String? {
    val d by produceState<String?>(null) {
        while (true) {
            value = com.titanejstudios.tuner.data.GuideProgress.text
                ?: com.titanejstudios.tuner.data.channelStage?.let { if (it == "saving") "Saving your channels…" else "Downloading your channels…" }
            delay(1_000)
        }
    }
    return d ?: vm.status?.substringAfter(" · ", "")?.substringBefore(" (")?.ifBlank { null }
}

/** [greet]: after a profile was picked, "Hi Mark" (else the logo switching on). */
@Composable
fun FlickerSplash(vm: TunerViewModel, greet: Boolean = true) {
    val still = motionOff()
    val stage = stageOf(vm)
    val progress = rememberProgress(stage, still)
    val detail = rememberDetail(vm).takeIf { stage < 4 }
    // A profile was picked to get here: greet them.
    val who = if (greet && vm.profiles.size > 1) vm.activeProfile else null
    val glowPulse = rememberInfiniteTransition(label = "glow")
    val glow by glowPulse.animateFloat(0.35f, 0.6f, infiniteRepeatable(tween(1_500), RepeatMode.Reverse), label = "g")
    BoxWithConstraints(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0xFF142C72), Color(0xFF0A1030), Color(0xFF04071A)), radius = 1500f),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val narrow = maxWidth < 600.dp
        // A TV is only about 540 dp tall: everything smaller so it all fits with room to spare.
        val short = maxHeight < 640.dp
        // Faint scan lines, like an old set.
        Box(
            Modifier.fillMaxSize().drawBehind {
                var y = 0f
                val step = 4.dp.toPx()
                while (y < size.height) {
                    drawRect(Color(0x08FFFFFF), topLeft = androidx.compose.ui.geometry.Offset(0f, y), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
                    y += step
                }
            },
        )
        if (who != null) ProfileLoading(vm, who, progress, stage, detail, glow, still, narrow, short)
        else StartUp(progress, stage, detail, glow, still, narrow, short)
    }
}

@Composable
private fun StartUp(progress: Float, stage: Int, detail: String?, glow: Float, still: Boolean, narrow: Boolean, short: Boolean) {
    val logo = if (short) 120.dp else if (narrow) 136.dp else 180.dp
    // The set switching on: a bright line that springs open, once.
    val on = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) { if (!still) on.animateTo(1f, tween(1_100, easing = FastOutSlowInEasing)) }
    val t = on.value
    // "Flicker" flickers in as the picture settles.
    val word = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (still) return@LaunchedEffect
        delay(700)
        word.animateTo(1f, keyframes { durationMillis = 700; 0f at 0; 1f at 90; 0.25f at 160; 1f at 260; 0.5f at 360; 1f at 480 })
    }
    val sweep = rememberInfiniteTransition(label = "sweep")
    val glint by sweep.animateFloat(-0.6f, 1.6f, infiniteRepeatable(tween(2_400, delayMillis = 1_400, easing = LinearEasing)), label = "x")
    Column(Modifier.padding(bottom = if (short) 30.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 12.dp else if (narrow) 18.dp else 22.dp)) {
        // The glow spills past the logo without taking up room (it pushed everything off the bottom).
        Box(Modifier.size(logo), contentAlignment = Alignment.Center) {
            Box(Modifier.requiredSize(logo * 1.75f).alpha(glow * t).background(Brush.radialGradient(listOf(SplashGlow.copy(alpha = 0.45f), Color.Transparent)), CircleShape))
            Box(
                Modifier.size(logo).graphicsLayer {
                    val open = (t / 0.55f).coerceIn(0f, 1f)
                    val spread = ((t - 0.25f) / 0.75f).coerceIn(0f, 1f)
                    scaleX = 1.4f - 0.4f * spread
                    scaleY = 0.012f + 0.988f * spread
                    alpha = open
                }.clip(RoundedCornerShape(logo * 0.22f)),
            ) {
                Image(painterResource(R.drawable.logo_icon), contentDescription = "Flicker", modifier = Modifier.fillMaxSize())
                // Brightness of a tube warming up, fading as it settles.
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = (1f - t) * 0.85f)))
                if (!still) Box(
                    Modifier.fillMaxHeight().width(logo * 0.33f).offset(x = logo * glint)
                        .graphicsLayer { rotationZ = 18f }
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x8CFFFFFF), Color.Transparent))),
                )
            }
        }
        Text("Flicker", color = Color.White, fontSize = if (short) 46.sp else if (narrow) 48.sp else 64.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.alpha(word.value))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp)) {
            Bar(progress, if (narrow) 280.dp else 420.dp, 6.dp, still)
            Steps(stage, narrow)
            Text(
                detail ?: when (stage) {
                    0 -> "Getting your channels…"
                    1 -> "Getting the TV guide…"
                    2 -> "Getting Home ready…"
                    4 -> "Ready"
                    else -> "Nearly there…"
                },
                color = Soft, fontSize = if (narrow) 14.sp else 15.sp, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp),
            )
        }
    }
    Box(Modifier.fillMaxSize().padding(bottom = if (short) 12.dp else 26.dp), contentAlignment = Alignment.BottomCenter) {
        Text("Titan EJ Studios", color = Color(0xFF8FA3D4), fontSize = 12.sp)
    }
}

@Composable
private fun ProfileLoading(vm: TunerViewModel, p: com.titanejstudios.tuner.data.Profile, progress: Float, stage: Int, detail: String?, glow: Float, still: Boolean, narrow: Boolean, short: Boolean) {
    val pop = remember { Animatable(if (still) 1f else 0.85f) }
    LaunchedEffect(p.id) { if (!still) pop.animateTo(1f, tween(500, easing = FastOutSlowInEasing)) }
    var tip by remember { mutableIntStateOf(tips.indices.random()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(6_000)
            tip = (tip + 1) % tips.size
        }
    }
    val barWidth = if (narrow) 300.dp else 640.dp
    Box(Modifier.fillMaxSize().padding(top = 28.dp, start = 40.dp), contentAlignment = Alignment.TopStart) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.logo_icon), contentDescription = null, modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
            Text("Flicker", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
    val avatar = if (short) 96.dp else if (narrow) 110.dp else 132.dp
    Column(Modifier.padding(top = if (short) 40.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 14.dp else if (narrow) 20.dp else 26.dp)) {
        Box(Modifier.size(avatar).graphicsLayer { scaleX = pop.value; scaleY = pop.value }, contentAlignment = Alignment.Center) {
            Box(Modifier.requiredSize(avatar * 1.6f).alpha(glow).background(Brush.radialGradient(listOf(SplashGlow.copy(alpha = 0.45f), Color.Transparent)), CircleShape))
            ProfileAvatar(p, avatar, vm.profiles.indexOf(p))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Hi ${p.name}", color = Color.White, fontSize = if (short) 36.sp else if (narrow) 36.sp else 46.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            Text("Getting your TV guide ready – it only takes a moment", color = Soft, fontSize = if (narrow) 15.sp else 19.sp, textAlign = TextAlign.Center)
        }
        Column(Modifier.width(barWidth), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("TV guide", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                // (The percentage is under the bar; on a phone there's only room for it here.)
                Text(detail ?: if (narrow) "${(progress * 100).toInt()}%" else "", color = Soft, fontSize = 15.sp)
            }
            Bar(progress, barWidth, 12.dp, still)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    listOf("Channels", "Programmes", "Home").mapIndexed { i, s -> if (stage > i) "✓ $s" else if (stage == i) "⟳ $s" else s }.joinToString("  ·  "),
                    color = Done, fontSize = 15.sp,
                )
                if (!narrow) Text("${(progress * 100).toInt()}%", color = Soft, fontSize = 15.sp)
            }
        }
        Row(
            Modifier.widthIn(max = barWidth).clip(RoundedCornerShape(14.dp)).background(Color(0xD9141C45)).padding(horizontal = 22.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("TIP", color = TunerColors.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(tips[tip], color = Color(0xFFD5DCF2), fontSize = 16.sp)
        }
    }
}

/** The progress bar, with a soft shine running along it. */
@Composable
private fun Bar(progress: Float, width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp, still: Boolean) {
    val shine = rememberInfiniteTransition(label = "shine")
    val x by shine.animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "s")
    Box(Modifier.width(width).height(height).clip(RoundedCornerShape(height / 2)).background(Color(0x24FFFFFF))) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.02f, 1f)).clip(RoundedCornerShape(height / 2))
                .background(Brush.horizontalGradient(listOf(BarFrom, BarTo))),
        ) {
            if (!still) Box(
                Modifier.fillMaxHeight().width(width * 0.12f).offset(x = width * progress * x)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x73FFFFFF), Color.Transparent))),
            )
        }
    }
}

/** ✓ Channels · ⟳ TV guide · Home ready, as chips. */
@Composable
private fun Steps(stage: Int, narrow: Boolean) {
    val names = listOf("Channels", "TV guide", "Home")
    Row(horizontalArrangement = Arrangement.spacedBy(if (narrow) 8.dp else 10.dp)) {
        names.forEachIndexed { i, n ->
            val done = stage > i
            val now = stage == i || (i == 2 && stage == 3)
            Text(
                (if (done) "✓ " else if (now) "⟳ " else "") + n,
                color = if (done) Done else if (now) Color.White else Color(0xFFC4CEEA),
                fontSize = if (narrow) 14.sp else 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(
                    if (done) Color(0x293DDC97) else if (now) Color(0x401F7BFF) else Color(0x14FFFFFF),
                ).padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}
