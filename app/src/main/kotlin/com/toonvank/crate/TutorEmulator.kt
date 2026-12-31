package com.toonvank.crate

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import fm1.core.TutorGoal
import fm1.core.TutorMatcher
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
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The tutor as the real thing: the firmware runs full-screen on the phone's emulator and the lesson
 * sits on top as small translucent annotations next to the control of the step. Nothing on the
 * overlay swallows touches across the screen: every tap outside the tiny controls goes straight to
 * the FM-1 underneath, so the owner can play the emulator freely.
 *
 * Each step offers two ways through: the owner does the action by hand and taps Next (or the
 * gesture itself is detected and credits the step automatically), or taps "Выполнить за меня" to
 * let the step pipeline perform it on the virtual instrument. Automatic moves go straight to the
 * emulator and are never reported as the owner's own input.
 */
@Composable
fun TutorStage(vm: CrateViewModel, e: CatalogEntry?, course: TutorCourse) {
    val steps = remember(course) { course.steps }
    if (steps.isEmpty()) return
    val idx = vm.tutorIndex.coerceIn(0, steps.lastIndex)
    val step = steps[idx]
    val moduleTitle = step.module.ifBlank { course.title.ifBlank { e?.name ?: "Tutor" } }
    val last = idx == steps.lastIndex

    var emu by remember { mutableStateOf<EmuSession?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableIntStateOf(0) }
    var leds by remember { mutableStateOf(FloatArray(41)) }
    var running by remember(idx) { mutableStateOf(false) }
    var applied by remember(idx) { mutableStateOf<String?>(null) }
    /** Incremented by "Выполнить за меня"; 0 means the step was not auto-played. */
    var runKey by remember(idx) { mutableIntStateOf(0) }
    /** True once the owner's own gestures matched the step (or the last step was completed). */
    var credited by remember(idx) { mutableStateOf(false) }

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

    val ops = remember(step) { TutorPipeline.ops(step) }
    // Watches the owner's own gestures against this step's expected ops, in order.
    val matcher = remember(idx, ops) { TutorMatcher(ops) }

    // "Выполнить за меня": the step's actions are applied to the virtual instrument.
    LaunchedEffect(emu, idx, runKey) {
        val x = emu ?: return@LaunchedEffect
        if (runKey <= 0 || ops.isEmpty()) return@LaunchedEffect
        delay(500)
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

    /** A press the owner made on a pad or key (never a pipeline press). Credits the step if it matches. */
    val onUserPress: (Int) -> Unit = { id ->
        if (step.autoCredit && ops.isNotEmpty() && !running && !credited && matcher.onPress(id)) {
            credited = true
            if (!last) vm.tutorMove(1)
        }
    }
    /** A knob drag the owner made (never a pipeline turn). Credits the step if it matches. */
    val onUserTurn: (Int, Int) -> Unit = { encoder, clicks ->
        if (step.autoCredit && ops.isNotEmpty() && !running && !credited && matcher.onTurn(encoder, clicks)) {
            credited = true
            if (!last) vm.tutorMove(1)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        val face = remember(wPx, hPx) { TutorOverlay.faceLayout(wPx, hPx) }
        val targetNames = remember(step) { step.targets.ifEmpty { listOfNotNull(step.highlight) } }
        val anchors = remember(targetNames, wPx, hPx) { targetNames.mapNotNull { TutorOverlay.anchor(it, wPx, hPx) } }
        val highlight = remember(targetNames) {
            targetNames.firstOrNull()?.let { runCatching { fm1.core.Tutor.normalizeControl(it) }.getOrNull() ?: it }?.uppercase()
        }
        val anchor = anchors.firstOrNull()
        val c = MaterialTheme.colorScheme

        // ---- the FM-1 face: LCD, knobs, pads, keyboard (all touches go straight to the emulator) ----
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
            TutorKnob(emu, name, encoder, r, active = highlight == name, onTurn = onUserTurn)
        }
        for ((name, id) in TutorPipeline.BUTTON_IDS) face[name]?.let { r ->
            TutorPad(emu, name, id, leds[id], r, active = highlight == name, onPress = onUserPress)
        }
        face["KEY"]?.let { r -> TutorKeys(emu, leds, r, active = highlight == "KEY", onPress = onUserPress) }

        // ---- highlight ring around the control the step is about (drawing only, never eats touches) ----
        val pulse by rememberInfiniteTransition(label = "tutor-halo").animateFloat(
            initialValue = .55f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
        )
        val padPx = with(density) { 10.dp.toPx() }
        val halos = remember(anchors, wPx, hPx, padPx) { anchors.mapNotNull { TutorOverlay.halo(it, wPx, hPx, padPx) } }
        if (halos.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
            val cr = CornerRadius(18.dp.toPx())
            for (h in halos) {
                drawRoundRect(c.primary.copy(alpha = .12f * pulse), Offset(h.left, h.top), Size(h.width, h.height), cr)
                drawRoundRect(c.primary.copy(alpha = pulse), Offset(h.left, h.top), Size(h.width, h.height), cr, style = Stroke(3.dp.toPx()))
            }
        }

        // ---- small translucent chips: back, progress, restart, regenerate (each one only) ----
        Row(
            Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RoundIcon(vm::back, "Back") { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", Modifier.size(18.dp)) }
            Spacer(Modifier.weight(1f))
            if (vm.tutorLoading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Surface(shape = RoundedCornerShape(50), color = c.surface.copy(alpha = .72f), contentColor = c.onSurface) {
                Text("${idx + 1} / ${steps.size}", Modifier.padding(horizontal = 8.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium)
            }
            RoundIcon({ vm.tutorRestart() }, "Start over") { Icon(Icons.Rounded.RestartAlt, "Start over", Modifier.size(18.dp)) }
            // The goal switcher loads the bundled lesson for LIVE / PRODUCTION / OTHER without leaving the FM-1.
            var goalMenu by remember { mutableStateOf(false) }
            Box {
                Surface(
                    Modifier.clickable { goalMenu = true },
                    shape = RoundedCornerShape(50),
                    color = c.primary.copy(alpha = .80f),
                    contentColor = c.onPrimary,
                ) {
                    Text(vm.tutorGoal.title, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
                DropdownMenu(expanded = goalMenu, onDismissRequest = { goalMenu = false }) {
                    for (g in TutorGoal.entries) {
                        DropdownMenuItem(
                            text = { Text(if (g == vm.tutorGoal) "${g.title} ✓" else g.title) },
                            onClick = { goalMenu = false; vm.chooseTutorGoal(g) },
                        )
                    }
                }
            }
        }
        if (vm.tutorLoading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(top = 46.dp))

        // ---- tiny label chip right next to the control of the step ----
        val margin = with(density) { 10.dp.toPx() }
        val gap = with(density) { 7.dp.toPx() }
        val tagW = with(density) { 150.dp.toPx() }
        val tagH = with(density) { 28.dp.toPx() }
        val tag = remember(highlight, anchor, wPx, hPx, tagW, tagH, margin, gap) {
            if (highlight == null) null else TutorOverlay.tag(anchor, wPx, hPx, tagW, tagH, margin, gap)
        }
        if (tag != null && highlight != null) {
            Surface(
                Modifier.place(tag),
                shape = RoundedCornerShape(50),
                color = c.primary.copy(alpha = .88f),
                contentColor = c.onPrimary,
            ) {
                Box(Modifier.fillMaxSize().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(if (highlight == "KEY") "Клавиши 1–16" else highlight, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // ---- compact translucent annotation card placed beside the anchor, never over it ----
        val cardW = min(wPx - 2 * margin, with(density) { 360.dp.toPx() })
        val cardH = (hPx * 0.26f).coerceIn(with(density) { 158.dp.toPx() }, with(density) { 236.dp.toPx() })
        // Leave room for the label chip between the anchor and the card.
        val cardGap = if (tag != null) gap * 2 + tagH else gap * 2
        val card = remember(anchor, wPx, hPx, cardW, cardH, margin, cardGap) {
            TutorOverlay.callout(anchor, wPx, hPx, cardW, cardH, margin, cardGap)
        }
        Surface(
            Modifier.place(card),
            shape = RoundedCornerShape(16.dp),
            color = c.surface.copy(alpha = .86f),
            contentColor = c.onSurface,
            border = BorderStroke(1.dp, c.primary.copy(alpha = .40f)),
            shadowElevation = 2.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(moduleTitle, style = MaterialTheme.typography.labelMedium, color = c.primary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (highlight != null) {
                            Surface(shape = RoundedCornerShape(8.dp), color = c.primaryContainer, contentColor = c.onPrimaryContainer) {
                                Text(highlight, Modifier.padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    if (step.title.isNotBlank()) {
                        Text(step.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text(step.text, style = MaterialTheme.typography.bodySmall)
                    if (!step.expect.isNullOrBlank()) {
                        Text("Ожидаем: ${step.expect}", style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                    }
                    if (!step.humanHint.isNullOrBlank()) {
                        Text("Подсказка: ${step.humanHint}", style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                    }
                    step.source?.takeIf { it.isNotBlank() }?.let { src ->
                        Text(src, style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val pipelineLine = when {
                    credited -> if (last) "Готово ✓" else "Шаг выполнен ✓"
                    running -> "Играет на FM-1…"
                    applied != null -> applied
                    ops.isNotEmpty() && step.autoCredit -> "Сделай сам или «Выполнить за меня» · ${TutorPipeline.describe(ops)}"
                    ops.isNotEmpty() -> "Сделай по шагам · ${TutorPipeline.describe(ops)}"
                    else -> "Сделай это на FM-1 и нажми Next"
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (running) CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 2.dp)
                    else if (credited) Icon(Icons.Rounded.Check, null, Modifier.size(12.dp), tint = c.primary)
                    else Icon(Icons.Rounded.TouchApp, null, Modifier.size(12.dp), tint = c.primary)
                    Text(pipelineLine.orEmpty(), style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (ops.isNotEmpty()) {
                    FilledTonalButton(
                        { if (emu != null && !running) runKey++ },
                        enabled = emu != null && !running,
                        modifier = Modifier.fillMaxWidth().height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Rounded.TouchApp, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Выполнить за меня", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        { vm.tutorMove(-1) },
                        enabled = idx > 0,
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) { Text("Back", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                    Button(
                        { if (last) vm.tutorRestart() else vm.tutorMove(1) },
                        modifier = Modifier.weight(2f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) { Text(if (last) "Finish · start over" else "Next", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                }
            }
        }
    }
}

/** A small round translucent icon button: only its own circle reacts to touches. */
@Composable
private fun RoundIcon(onClick: () -> Unit, desc: String, enabled: Boolean = true, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = c.surface.copy(alpha = .72f),
        contentColor = if (enabled) c.onSurface else c.onSurface.copy(alpha = .35f),
        modifier = Modifier.size(34.dp).semantics { contentDescription = desc },
    ) { Box(contentAlignment = Alignment.Center) { content() } }
}

/** Places a box exactly at a rect in screen pixels (the rects come from [TutorOverlay.faceLayout]). */
@Composable
private fun Modifier.place(rect: TutorRect): Modifier {
    val d = LocalDensity.current
    return this.offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
        .size(with(d) { rect.width.toDp() }, with(d) { rect.height.toDp() })
}

@Composable
private fun TutorKnob(x: EmuSession?, name: String, encoder: Int, rect: TutorRect, active: Boolean, onTurn: (Int, Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    var turned by remember { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    val reportTurn by rememberUpdatedState(onTurn)
    Box(Modifier.place(rect).semantics { contentDescription = "Knob $name" }.pointerInput(x) {
        if (x == null) return@pointerInput
        var rest = 0f
        val step = 9.dp.toPx()
        detectDragGestures { change, d ->
            change.consume()
            rest += if (abs(d.x) > abs(d.y)) d.x else -d.y
            val n = (rest / step).toInt()
            if (n != 0) {
                rest -= n * step
                turned += n
                x.turn(encoder, n)
                reportTurn(encoder, n)
                haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            }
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
private fun TutorPad(x: EmuSession?, name: String, id: Int, led: Float, rect: TutorRect, active: Boolean, onPress: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    var down by remember { mutableStateOf(false) }
    val reportPress by rememberUpdatedState(onPress)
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
                    down = true; x.key(id, true); reportPress(id)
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
private fun TutorKeys(x: EmuSession?, leds: FloatArray, rect: TutorRect, active: Boolean, onPress: (Int) -> Unit) {
    var held by remember { mutableStateOf(emptySet<Int>()) }
    val c = MaterialTheme.colorScheme
    val reportPress by rememberUpdatedState(onPress)
    fun hold(now: Set<Int>) {
        if (x == null) return
        (held - now).forEach { x.key(14 + it, false) }
        (now - held).forEach { x.key(14 + it, true); reportPress(14 + it) }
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