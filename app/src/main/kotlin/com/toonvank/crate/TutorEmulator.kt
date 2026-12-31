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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.CatalogEntry
import fm1.core.Fm1Firmware
import fm1.core.Tutor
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
import kotlin.math.sqrt

/**
 * The tutor as the real thing: the firmware runs full-screen on the phone's emulator, the whole
 * screen dims a little with a soft spotlight window around the control of the step, and a
 * transparent annotation (no card, no Material container) sits beside it with a thin amber leader
 * line and arrowhead pointing at the control. Nothing on the overlay swallows touches across the
 * screen: every tap outside the tiny ghost text controls goes straight to the FM-1 underneath,
 * so the owner can use the emulator freely.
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
    val firmware = remember(course.firmware) { Tutor.firmwareOfFirmware(course.firmware) }
    // LOOM-8 auto-run must enter the step's page first (real menu-guard prologue); x0x keeps its actions-only run.
    val autoOps = remember(step, firmware) {
        if (firmware == Fm1Firmware.LOOM8) TutorPipeline.autoOps(step, firmware) else TutorPipeline.ops(step)
    }
    // Watches the owner's own gestures against this step's expected ops, in order.
    val matcher = remember(idx, ops) { TutorMatcher(ops) }

    // "Выполнить за меня": the step's actions are applied to the virtual instrument.
    LaunchedEffect(emu, idx, runKey) {
        val x = emu ?: return@LaunchedEffect
        if (runKey <= 0 || autoOps.isEmpty()) return@LaunchedEffect
        delay(500)
        running = true
        applied = TutorPipeline.narrate(autoOps)
        try {
            for (op in autoOps) {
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
                    if (e?.sha256 != null) GhostButton("Запустить снова", { run++ }, enabled = true, accent = true, underlined = true, fontSize = 12.sp)
                }
                // Small bezel around the virtual FM-1's LCD, the same as on the Try it screen.
                EmuBezel(corner = 14.dp, accent = TutorAmber)
            }
        }
        for ((name, encoder) in TutorPipeline.KNOBS) face[name]?.let { r ->
            TutorKnob(emu, name, encoder, r, active = highlight == name, onTurn = onUserTurn)
        }
        for ((name, id) in TutorPipeline.BUTTON_IDS) face[name]?.let { r ->
            TutorPad(emu, name, id, leds[id], r, active = highlight == name, onPress = onUserPress)
        }
        face["KEY"]?.let { r -> TutorKeys(emu, leds, r, active = highlight == "KEY", onPress = onUserPress) }

        // ---- dim + spotlight: everything darkens except a soft window around the target ----
        // Canvas only draws: it never registers pointer input, so taps still land on the FM-1.
        val pulse by rememberInfiniteTransition(label = "tutor-halo").animateFloat(
            initialValue = .45f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
        )
        val padPx = with(density) { 12.dp.toPx() }
        val halos = remember(anchors, wPx, hPx, padPx) { anchors.mapNotNull { TutorOverlay.halo(it, wPx, hPx, padPx) } }
        val margin = with(density) { 16.dp.toPx() }
        val gap = with(density) { 18.dp.toPx() }
        val noteW = min(wPx - 2 * margin, with(density) { 340.dp.toPx() })
        val maxNoteH = hPx * 0.42f
        var noteSize by remember { mutableStateOf(IntSize.Zero) }
        val noteH = if (noteSize.height > 0) noteSize.height.toFloat().coerceAtMost(maxNoteH) else with(density) { 200.dp.toPx() }
        val callout = remember(anchor, wPx, hPx, noteW, noteH, margin, gap) {
            TutorOverlay.callout(anchor, wPx, hPx, noteW, noteH, margin, gap)
        }
        val segment = remember(callout, anchor) { anchor?.let { TutorOverlay.connector(callout, it) } }

        Canvas(Modifier.fillMaxSize()) {
            val hole = CornerRadius(18.dp.toPx())
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                for (h in halos) addRoundRect(RoundRect(Rect(h.left, h.top, h.right, h.bottom), hole))
            }
            drawPath(path, Color.Black.copy(alpha = TutorDimAlpha))
        }

        // ---- thin amber halo around the window + leader line with an arrowhead to the control ----
        Canvas(Modifier.fillMaxSize()) {
            val cr = CornerRadius(18.dp.toPx())
            for (h in halos) {
                drawRoundRect(TutorAmber.copy(alpha = .08f * pulse), Offset(h.left, h.top), Size(h.width, h.height), cr)
                drawRoundRect(TutorAmber.copy(alpha = .55f + .35f * pulse), Offset(h.left, h.top), Size(h.width, h.height), cr, style = Stroke(1.5.dp.toPx()))
            }
            segment?.let { s ->
                val dx = s.toX - s.fromX
                val dy = s.toY - s.fromY
                val len = sqrt(dx * dx + dy * dy)
                if (len > 1f) {
                    val bend = min(24.dp.toPx(), len * .14f)
                    val cx = (s.fromX + s.toX) / 2f - dy / len * bend
                    val cy = (s.fromY + s.toY) / 2f + dx / len * bend
                    val curve = Path().apply {
                        moveTo(s.fromX, s.fromY)
                        quadraticBezierTo(cx, cy, s.toX, s.toY)
                    }
                    drawPath(curve, TutorAmber.copy(alpha = .88f), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
                    // Arrowhead along the end tangent of the curve.
                    val ex = s.toX - cx
                    val ey = s.toY - cy
                    val el = sqrt(ex * ex + ey * ey).coerceAtLeast(1f)
                    val ux = ex / el
                    val uy = ey / el
                    val head = 9.dp.toPx()
                    val half = 4.dp.toPx()
                    val bx = s.toX - ux * head
                    val by = s.toY - uy * head
                    val arrow = Path().apply {
                        moveTo(s.toX, s.toY)
                        lineTo(bx - uy * half, by + ux * half)
                        lineTo(bx + uy * half, by - ux * half)
                        close()
                    }
                    drawPath(arrow, TutorAmber)
                    drawCircle(TutorAmber.copy(alpha = .9f), radius = 2.5.dp.toPx(), center = Offset(s.fromX, s.fromY))
                }
            }
        }

        // ---- thin housing rim around the whole screen: the phone reads as the FM-1 case ----
        // Draw-only: it never takes pointer input. Square corners; the display's own rounding shapes it.
        EmuBezel(modifier = Modifier.fillMaxSize(), corner = 0.dp, accent = TutorAmber, rim = 3.dp, shade = 8.dp)

        // ---- top bar: ghost icons and plain text, a hairline progress rule ----
        Row(
            Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            GhostIcon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", vm::back)
            Spacer(Modifier.weight(1f))
            if (vm.tutorLoading) Text("ОБНОВЛЯЮ…", style = EyebrowStyle.copy(color = TutorInk.copy(alpha = .7f)))
            Text(
                "${(idx + 1).toString().padStart(2, '0')} / ${steps.size}",
                style = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 1.2.sp, color = TutorInk, shadow = tutorShadow),
            )
            GhostIcon(Icons.Rounded.RestartAlt, "Start over", { vm.tutorRestart() })
            // The goal switcher loads the bundled lesson for LIVE / PRODUCTION / OTHER without leaving the FM-1.
            var goalMenu by remember { mutableStateOf(false) }
            Box {
                GhostButton("${vm.tutorGoal.title} ▾", { goalMenu = true }, accent = true, fontSize = 11.sp)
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
        Canvas(Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(top = 42.dp, start = 18.dp, end = 18.dp).height(2.dp)) {
            val track = 1.dp.toPx().coerceAtMost(size.height)
            drawLine(TutorInk.copy(alpha = .18f), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = track)
            val frac = ((idx + 1).toFloat() / steps.size).coerceIn(0f, 1f)
            drawLine(TutorAmber, Offset(0f, size.height / 2f), Offset(size.width * frac, size.height / 2f), strokeWidth = 1.5.dp.toPx().coerceAtMost(size.height), cap = StrokeCap.Round)
        }

        // ---- annotation: transparent text block beside the anchor, never over it ----
        val uri = LocalUriHandler.current
        val statusLine = when {
            credited -> if (last) "Готово ✓" else "Шаг выполнен ✓"
            running -> "Играет на FM-1…"
            applied != null -> applied.orEmpty()
            ops.isNotEmpty() && step.autoCredit -> "Сделай сам или жми «Выполнить за меня»"
            ops.isNotEmpty() -> "Сделай сам или жми «Выполнить за меня»"
            else -> "Сделай это на FM-1 и нажми «Далее»"
        }
        Box(
            Modifier.offset { IntOffset(callout.left.roundToInt(), callout.top.roundToInt()) }
                .width(with(density) { callout.width.toDp() })
                .onSizeChanged { noteSize = it }
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = with(density) { maxNoteH.toDp() })
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(moduleTitle.uppercase(), style = EyebrowStyle, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (highlight != null) {
                        Text(
                            if (highlight == "KEY") "КЛАВИШИ 1–16" else highlight,
                            style = EyebrowStyle.copy(color = TutorInk.copy(alpha = .85f)),
                            maxLines = 1,
                        )
                    }
                }
                if (step.title.isNotBlank()) {
                    Text(step.title, style = TitleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(step.text, style = BodyStyle)
                if (!step.expect.isNullOrBlank()) {
                    Text("✓ ${step.expect}", style = MetaStyle)
                }
                if (!step.humanHint.isNullOrBlank()) {
                    Text("· ${step.humanHint}", style = MetaStyle)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (running) CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp, color = TutorAmber)
                    else if (credited) Icon(Icons.Rounded.Check, null, Modifier.size(12.dp), tint = TutorAmber)
                    else Icon(Icons.Rounded.TouchApp, null, Modifier.size(12.dp), tint = TutorAmber)
                    Text(statusLine, style = DemoStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                step.source?.takeIf { it.startsWith("https://") }?.let { src ->
                    GhostButton(TutorOverlay.MANUAL_LABEL, { runCatching { uri.openUri(src) } }, accent = true, fontSize = 11.sp, modifier = Modifier.align(Alignment.End).offset(x = 6.dp))
                }
                if (ops.isNotEmpty()) {
                    GhostButton(
                        "▶ ВЫПОЛНИТЬ ЗА МЕНЯ",
                        { if (emu != null && !running) runKey++ },
                        enabled = emu != null && !running,
                        accent = true,
                        underlined = true,
                        fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.End),
                    )
                }
                GhostButton(
                    "ТУТОР НА FM-1 · АППАРАТНЫЙ",
                    { vm.useTutorPhysical(true) },
                    accent = true,
                    underlined = true,
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.End),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    GhostButton(
                        "← НАЗАД",
                        { vm.tutorMove(-1) },
                        enabled = idx > 0,
                        fontSize = 12.sp,
                    )
                    GhostButton(
                        if (last) "ЗАНОВО ↺" else "ДАЛЕЕ →",
                        { if (last) vm.tutorRestart() else vm.tutorMove(1) },
                        accent = true,
                        underlined = true,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

private val TutorInk = Color(0xFFFFFBEF)
private val TutorAmber = Color(0xFFFFB454)
/** Darker dim (0.60) so the light annotation stays readable over the bright FM-1 face. */
private val TutorDimAlpha = TutorOverlay.DIM_ALPHA

private val tutorShadow = Shadow(Color.Black.copy(alpha = .96f), Offset(0f, 2f), blurRadius = 10f)
private val EyebrowStyle = TextStyle(
    fontFamily = Onest, fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp,
    letterSpacing = 1.6.sp, color = TutorAmber, shadow = tutorShadow,
)
private val TitleStyle = TextStyle(
    fontFamily = Unbounded, fontWeight = FontWeight.Bold, fontSize = 19.sp,
    lineHeight = 24.sp, letterSpacing = (-0.2).sp, color = TutorInk, shadow = tutorShadow,
)
private val BodyStyle = TextStyle(
    fontFamily = Onest, fontWeight = FontWeight.Normal, fontSize = 14.sp,
    lineHeight = 19.5.sp, color = TutorInk, shadow = tutorShadow,
)
private val MetaStyle = TextStyle(
    fontFamily = Onest, fontWeight = FontWeight.Medium, fontSize = 11.sp,
    lineHeight = 15.sp, color = TutorInk.copy(alpha = .85f), shadow = tutorShadow,
)
private val DemoStyle = TextStyle(
    fontFamily = Onest, fontWeight = FontWeight.SemiBold, fontSize = 11.sp,
    lineHeight = 15.sp, letterSpacing = 0.3.sp, color = TutorAmber.copy(alpha = .95f), shadow = tutorShadow,
)

/**
 * The only button style of the tutor overlay: a plain ghost text control with no fill, no
 * elevation and no Material container. Only its own text block reacts to touches; an optional
 * hairline underline marks the primary action.
 */
@Composable
private fun GhostButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = false,
    underlined: Boolean = false,
    fontSize: TextUnit = 13.sp,
    desc: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val base = if (accent) TutorAmber else TutorInk
    val color = base.copy(alpha = if (!enabled) .28f else if (pressed) .55f else 1f)
    Box(
        modifier
            .semantics {
                if (desc != null) contentDescription = desc
                role = Role.Button
            }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(IntrinsicSize.Min),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                label,
                style = TextStyle(
                    color = color, fontFamily = Onest, fontWeight = FontWeight.SemiBold,
                    fontSize = fontSize, letterSpacing = 1.1.sp, lineHeight = fontSize * 1.35f,
                    shadow = tutorShadow,
                ),
                maxLines = 1,
            )
            if (underlined) {
                Spacer(Modifier.height(2.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(color.copy(alpha = .75f)))
            }
        }
    }
}

/** A plain ghost icon control: just the glyph, no circle and no surface behind it. */
@Composable
private fun GhostIcon(icon: ImageVector, desc: String, onClick: () -> Unit, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier.size(40.dp)
            .semantics { contentDescription = desc; role = Role.Button }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null, Modifier.size(22.dp),
            tint = TutorInk.copy(alpha = if (!enabled) .28f else if (pressed) .55f else .9f),
        )
    }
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