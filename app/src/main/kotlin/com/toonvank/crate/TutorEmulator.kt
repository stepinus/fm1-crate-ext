package com.toonvank.crate

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.CatalogEntry
import fm1.core.TutorCourse
import fm1.core.TutorOp
import fm1.core.TutorOverlay
import fm1.core.TutorPipeline
import fm1.core.TutorRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The tutor as the real thing: the firmware runs full-screen on the phone's emulator, the lesson
 * steps are applied to it through the emulator's own key/turn API (the same calls a finger makes),
 * and a floating annotation card points at the control each step is about.
 */
@Composable
fun TutorStage(vm: CrateViewModel, e: CatalogEntry?, course: TutorCourse) {
    val steps = remember(course) { course.modules.flatMap { m -> m.steps.map { m.title to it } } }
    if (steps.isEmpty()) return
    val idx = vm.tutorIndex.coerceIn(0, steps.lastIndex)
    val (moduleTitle, step) = steps[idx]
    val last = idx == steps.lastIndex

    var emu by remember { mutableStateOf<EmuSession?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableIntStateOf(0) }
    var leds by remember { mutableStateOf(FloatArray(41)) }
    var replay by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf<String?>(null) }

    // Boot the firmware in the emulator, the same way the Try it screen does.
    LaunchedEffect(run, e?.sha256, vm.fullSpeed) {
        emu = null; error = null
        val entry = e ?: return@LaunchedEffect
        val sha = entry.sha256 ?: return@LaunchedEffect
        if (!Emulator.available) { error = "The emulator is not on this phone (64-bit only)"; return@LaunchedEffect }
        val file = vm.packages.fileFor(sha)
        var bytes: ByteArray? = null
        for (attempt in 0 until 40) {
            bytes = withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
            if (bytes != null) break
            if (attempt == 1) vm.fetch(entry)
            delay(500)
        }
        if (bytes == null) { error = "The firmware is not downloaded yet"; return@LaunchedEffect }
        val made = withContext(NonCancellable + Dispatchers.Default) { runCatching { EmuSession(bytes, vm.newChip == true, if (vm.fullSpeed) 240 else 120) } }
        val x = made.getOrElse { error = it.message ?: "This firmware does not run here"; return@LaunchedEffect }
        try {
            if (isActive) emu = x
            while (true) { delay(500); x.failed?.let { error = it } }
        } finally { emu = null; x.close() }
    }
    LifecycleResumeEffect(emu) { emu?.paused = false; onPauseOrDispose { emu?.paused = true } }

    // Poll the emulator's LED brightness for the pads and keys.
    LaunchedEffect(emu) {
        val x = emu ?: return@LaunchedEffect
        while (true) { val b = FloatArray(41); x.leds(b); if (!b.contentEquals(leds)) leds = b; delay(50) }
    }

    // The step's pipeline: every action from the lesson is applied to the virtual instrument.
    val ops = remember(step) { TutorPipeline.ops(step) }
    LaunchedEffect(emu, idx, replay) {
        val x = emu ?: return@LaunchedEffect
        if (ops.isEmpty()) { applied = null; return@LaunchedEffect }
        // Let the firmware boot before the first action.
        delay(700)
        running = true
        applied = TutorPipeline.describe(ops)
        try {
            for (op in ops) {
                when (op) {
                    is TutorOp.Press -> { x.key(op.id, true); delay(op.holdMs.toLong()); x.key(op.id, false) }
                    is TutorOp.Turn -> x.turn(op.encoder, op.clicks)
                }
                delay(op.gapMs.toLong())
            }
        } finally { running = false }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        val face = remember(wPx, hPx) { TutorOverlay.faceLayout(wPx, hPx) }
        val highlight = step.highlight?.let { runCatching { fm1.core.Tutor.normalizeControl(it) }.getOrNull() ?: it }?.uppercase()
        val anchor = remember(highlight, wPx, hPx) { TutorOverlay.anchor(highlight, wPx, hPx) }
        val c = MaterialTheme.colorScheme

        // ---- the FM-1 face: LCD, knobs, pads, keyboard ----
        face["LCD"]?.let { r ->
            Box(Modifier.place(r).clip(RoundedCornerShape(14.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
                val x = emu
                if (x != null) Lcd(x) else if (error == null) CircularProgressIndicator(Modifier.size(36.dp), color = c.primary, strokeWidth = 3.dp)
                if (error != null) Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("FM-1", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(error ?: "", color = Color.White.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall, maxLines = 3)
                    if (e?.sha256 != null) FilledTonalButton({ run++ }) { Text("Start again") }
                }
            }
        }
        for ((name, encoder) in TutorPipeline.KNOBS) face[name]?.let { r ->
            TutorKnob(emu, name, encoder, r, active = highlight == name)
        }
        for ((name, id) in TutorPipeline.BUTTON_IDS) face[name]?.let { r ->
            TutorPad(emu, name, id, leds[id], r, active = highlight == name)
        }
        face["KEY"]?.let { r -> TutorKeys(emu, leds, r, active = highlight == "KEY") }

        // ---- highlight ring around the control the step is about ----
        val pulse by rememberInfiniteTransition(label = "tutor-halo").animateFloat(
            initialValue = .55f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
        )
        val padPx = with(density) { 10.dp.toPx() }
        val halo = remember(anchor, wPx, hPx, padPx) { TutorOverlay.halo(anchor, wPx, hPx, padPx) }
        if (halo != null) Canvas(Modifier.fillMaxSize()) {
            val cr = CornerRadius(18.dp.toPx())
            drawRoundRect(c.primary.copy(alpha = .14f * pulse), Offset(halo.left, halo.top), Size(halo.width, halo.height), cr)
            drawRoundRect(c.primary.copy(alpha = pulse), Offset(halo.left, halo.top), Size(halo.width, halo.height), cr, style = Stroke(3.dp.toPx()))
        }

        // ---- top bar: back, lesson, progress, restart ----
        Box(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(c.surface.copy(alpha = .82f)).statusBarsPadding().consumeTouches()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(course.title.ifBlank { e?.name ?: "Tutor" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(moduleTitle, style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("${idx + 1} / ${steps.size}", style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant)
                IconButton({ replay++ }, enabled = emu != null && ops.isNotEmpty()) { Icon(Icons.Rounded.Replay, if (running) "Playing…" else "Play this step again") }
                IconButton({ vm.tutorRestart() }) { Icon(Icons.Rounded.RestartAlt, "Start over") }
                if (e != null) IconButton({ vm.generateTutor(e, force = true) }, enabled = !vm.tutorLoading) { Icon(Icons.Rounded.AutoAwesome, "Regenerate lesson") }
            }
        }
        if (vm.tutorLoading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp))

        // ---- annotation card, placed next to the anchor ----
        val margin = with(density) { 14.dp.toPx() }
        val gap = with(density) { 18.dp.toPx() }
        val cardW = wPx - 2 * margin
        val cardH = (hPx * 0.30f).coerceIn(with(density) { 196.dp.toPx() }, with(density) { 290.dp.toPx() })
        val card = remember(anchor, wPx, hPx, cardW, cardH) { TutorOverlay.callout(anchor, wPx, hPx, cardW, cardH, margin, gap) }
        Surface(
            Modifier.place(card).consumeTouches(),
            shape = RoundedCornerShape(20.dp),
            color = c.surface.copy(alpha = .96f),
            contentColor = c.onSurface,
            border = androidx.compose.foundation.BorderStroke(1.dp, c.outlineVariant),
            tonalElevation = 6.dp,
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(moduleTitle, style = MaterialTheme.typography.labelLarge, color = c.primary, modifier = Modifier.weight(1f))
                        if (highlight != null) {
                            Surface(shape = RoundedCornerShape(8.dp), color = c.primaryContainer, contentColor = c.onPrimaryContainer) {
                                Text(highlight, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Text(step.text, style = MaterialTheme.typography.bodyMedium)
                    if (!step.expect.isNullOrBlank()) {
                        Text("Expect: ${step.expect}", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    }
                    step.source?.takeIf { it.isNotBlank() }?.let { src ->
                        Text(src, style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val pipelineLine = applied ?: if (ops.isNotEmpty()) TutorPipeline.describe(ops) else null
                if (pipelineLine != null || running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (running) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.TouchApp, null, Modifier.size(14.dp), tint = c.primary)
                        Text(pipelineLine ?: "Playing on the FM-1…", style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton({ vm.tutorMove(-1) }, enabled = idx > 0, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) { Text("Back", maxLines = 1) }
                    Button(
                        { if (last) vm.tutorRestart() else vm.tutorMove(1) },
                        modifier = Modifier.weight(2f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) { Text(if (last) "Finish · start over" else "Next", maxLines = 1) }
                }
            }
        }
    }
}

/** Places a box exactly at a rect in screen pixels (the rects come from [TutorOverlay.faceLayout]). */
@Composable
private fun Modifier.place(rect: TutorRect): Modifier {
    val d = LocalDensity.current
    return this.offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
        .size(with(d) { rect.width.toDp() }, with(d) { rect.height.toDp() })
}

/** Swallows touches so a tap on the overlay does not press the FM-1 controls underneath. */
@Composable
private fun Modifier.consumeTouches(): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent()
            ev.changes.forEach { it.consume() }
        }
    }
}

@Composable
private fun TutorKnob(x: EmuSession?, name: String, encoder: Int, rect: TutorRect, active: Boolean) {
    val c = MaterialTheme.colorScheme
    var turned by remember { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    Box(Modifier.place(rect).semantics { contentDescription = "Knob $name" }.pointerInput(x) {
        if (x == null) return@pointerInput
        var rest = 0f
        val step = 9.dp.toPx()
        detectDragGestures { change, d ->
            change.consume()
            rest += if (abs(d.x) > abs(d.y)) d.x else -d.y
            val n = (rest / step).toInt()
            if (n != 0) { rest -= n * step; turned += n; x.turn(encoder, n); haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
        }
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f * 0.72f
            drawCircle(if (active) c.primaryContainer else c.surfaceContainerHighest, radius = r)
            drawCircle(if (active) c.primary else c.outlineVariant, radius = r, style = Stroke(if (active) 4.dp.toPx() else 2.dp.toPx()))
            val a = Math.toRadians(turned * 15.0 - 90)
            fun at(f: Float) = center + Offset((cos(a) * r * f).toFloat(), (sin(a) * r * f).toFloat())
            drawLine(c.primary, at(.35f), at(.82f), 3.5.dp.toPx(), StrokeCap.Round)
        }
        Text(name, Modifier.align(Alignment.BottomCenter), style = MaterialTheme.typography.labelSmall, color = if (active) c.onPrimaryContainer else c.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun TutorPad(x: EmuSession?, name: String, id: Int, led: Float, rect: TutorRect, active: Boolean) {
    val c = MaterialTheme.colorScheme
    var down by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (down) 8.dp else 14.dp)
    val color = if (down) c.primary else lerp(c.surfaceContainerHigh, c.primaryContainer, led.coerceIn(0f, 1f))
    Box(
        Modifier.place(rect).clip(shape).background(color)
            .then(if (active) Modifier.border(3.dp, c.primary, shape) else Modifier)
            .semantics { contentDescription = name }
            .pointerInput(x) {
                if (x == null) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown().consume()
                    down = true; x.key(id, true)
                    try { waitForUpOrCancellation() } finally { down = false; x.key(id, false) }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(name, style = MaterialTheme.typography.labelSmall, color = if (down) c.onPrimary else c.onSurface, maxLines = 1) }
}

private val TUTOR_WHITES = (0..26).filter { (it + 5) % 12 !in setOf(1, 3, 6, 8, 10) }

private fun tutorKeyAt(p: Offset, w: Float, h: Float): Int? {
    if (p.y < 0 || p.y > h || p.x < 0) return null
    val kw = w / TUTOR_WHITES.size
    if (p.y < h * .6f) for (k in 0..26) if (k !in TUTOR_WHITES && abs(p.x - TUTOR_WHITES.count { it < k } * kw) < kw * .36f) return k
    return TUTOR_WHITES.getOrNull((p.x / kw).toInt())
}

/** The 27 keys of the FM-1, F3 to G5, matching [fm1.core.TutorNote]. */
@Composable
private fun TutorKeys(x: EmuSession?, leds: FloatArray, rect: TutorRect, active: Boolean) {
    var held by remember { mutableStateOf(emptySet<Int>()) }
    val c = MaterialTheme.colorScheme
    fun hold(now: Set<Int>) {
        if (x == null) return
        (held - now).forEach { x.key(14 + it, false) }
        (now - held).forEach { x.key(14 + it, true) }
        held = now
    }
    Box(Modifier.place(rect).semantics { contentDescription = "Keyboard, F3 to G5" }.pointerInput(x) {
        if (x == null) return@pointerInput
        try {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    hold(ev.changes.filter { it.pressed }.mapNotNull { tutorKeyAt(it.position, size.width.toFloat(), size.height.toFloat()) }.toSet())
                    ev.changes.forEach { it.consume() }
                }
            }
        } finally { hold(emptySet()) }
    }) {
        if (active) Box(Modifier.fillMaxSize().border(3.dp, c.primary, RoundedCornerShape(10.dp)))
        Canvas(Modifier.fillMaxSize()) {
            val kw = size.width / TUTOR_WHITES.size
            val r = CornerRadius(6.dp.toPx())
            fun color(k: Int, base: Color) = if (k in held) c.primary else lerp(base, c.primary, leds[14 + k].coerceIn(0f, 1f) * .7f)
            TUTOR_WHITES.forEachIndexed { i, k -> drawRoundRect(color(k, Color(0xFFECE9E2)), Offset(i * kw + 1.5f, 0f), Size(kw - 3f, size.height), r) }
            for (k in 0..26) if (k !in TUTOR_WHITES) drawRoundRect(color(k, Color(0xFF26272B)), Offset(TUTOR_WHITES.count { it < k } * kw - kw * .33f, 0f), Size(kw * .66f, size.height * .6f), r)
        }
    }
}