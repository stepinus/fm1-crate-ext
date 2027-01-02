@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import fm1.core.PerformAction
import fm1.core.PerformModel
import fm1.core.PerformSegment
import fm1.core.PerformTile
import fm1.core.PerformanceScene
import fm1.core.PerformanceScenes
import fm1.core.SceneApplyPlan
import kotlinx.coroutines.delay

/**
 * Stage 8 (beta.15, experimental): the full-screen «Сцена» (Perform).
 *
 * Dark, high-contrast, one hand: current track/model large, 4 buffer segments, the honest status
 * (link, transport, firmware, lag/missed, no CLOCK), tiles at least 64 dp tall — ASSIST ▶/■,
 * STOP (soft), UNDO, ПАНИКА, FM-1 PLAY/STOP, «Играть луп / Стоп». Landscape uses two columns.
 * The system bars are hidden while the screen is open (swipe reveals them, Back returns to My FM1).
 * Every press gives haptic feedback; the screen stays on while the screen/assist/loop is active.
 * Everything shown is computed by the pure [PerformModel]; the model is only chosen by hand.
 */
private val StageBg = Color(0xFF080A0D)
private val StageCard = Color(0xFF12161C)
private val StageLine = Color(0xFF2A313B)
private val StageText = Color(0xFFF2F5F9)
private val StageMute = Color(0xFF9AA5B4)
private val StageOk = Color(0xFF35D07F)
private val StageWarn = Color(0xFFFFC857)
private val StageDanger = Color(0xFFE5484D)
private val StageBlue = Color(0xFF3B82F6)
private val StageQueue = Color(0xFF9B6BFF)

private fun tapHaptic(view: View) {
    val c = when {
        Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
        Build.VERSION.SDK_INT >= 27 -> HapticFeedbackConstants.VIRTUAL_KEY
        else -> HapticFeedbackConstants.LONG_PRESS
    }
    view.performHapticFeedback(c)
}

private fun segmentColor(seg: PerformSegment): Color = when (seg) {
    PerformSegment.PLAYING -> StageOk
    PerformSegment.STAGED -> StageBlue
    PerformSegment.QUEUED -> StageQueue
    PerformSegment.EMPTY -> StageLine
}

@Composable
fun PerformScreen(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val caps = vm.deviceCaps
    val view = LocalView.current
    val ctx = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    // Stage 9 (beta.16, experimental): 8 scene slots — save, apply (plan → confirm while assist is on), delete, SAF JSON.
    val scenesExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.assistant.exportPerformanceScenesToUri(uri)
    }
    val scenesImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.assistant.importPerformanceScenesFromUri(uri)
    }
    var sceneSlot by remember { mutableStateOf<Int?>(null) }
    var sceneSaveDialog by remember { mutableStateOf(false) }
    var sceneDeleteDialog by remember { mutableStateOf<Int?>(null) }
    val currentScene = vm.assistant.currentPerformanceScene()

    BackHandler { vm.back() }

    // Full-immersion while the stage screen is open; Back (or the exit button) leaves it and bars return.
    DisposableEffect(Unit) {
        val win = (ctx as? Activity)?.window
        val ctrl = win?.let { WindowCompat.getInsetsController(it, view) }
        ctrl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            runCatching { ctrl?.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }

    val pv = PerformModel.view(
        status = st.liveAssist,
        trk = st.liveAssistTrk,
        connected = caps.connected,
        transportLabel = caps.transport.label,
        firmwareLabel = caps.firmware.title,
        loopSending = st.midiLoopSending,
        hasLoop = st.midiLoopCurrent != null,
        busy = st.liveAssistBusy,
        lastClockAt = st.liveAssistClockAt,
        nowMs = now,
        performVisible = true,
        prefKeepOn = vm.performKeepScreenOn,
    )

    // Keep the screen on while the stage screen is visible or the assist/loop is active.
    DisposableEffect(pv.keepScreenOn) {
        view.keepScreenOn = pv.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(st.liveAssist.on, st.liveAssistClockAt) {
        while (true) { now = System.currentTimeMillis(); delay(500) }
    }

    val onAction: (PerformAction) -> Unit = { action ->
        tapHaptic(view)
        when (action) {
            PerformAction.ASSIST -> if (!st.liveAssist.on) vm.assistant.startLiveAssist() else vm.assistant.stopLiveAssist()
            PerformAction.STOP -> vm.assistant.stopLiveAssist()
            PerformAction.UNDO -> vm.assistant.undoLiveAssistPhrases(0)
            PerformAction.PANIC -> vm.assistant.panicAll()
            PerformAction.FM_PLAY -> vm.assistant.performFmPlay()
            PerformAction.FM_STOP -> vm.assistant.performFmStop()
            PerformAction.LOOP_TOGGLE -> if (st.midiLoopSending) vm.assistant.stopMidiLoopOnFm1() else vm.assistant.playMidiLoopOnFm1()
        }
    }

    Surface(Modifier.fillMaxSize(), color = StageBg) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Top bar
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(PerformModel.TITLE, color = StageText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (st.liveAssist.on) "LIVE" else "OFF",
                    color = if (st.liveAssist.on) StageOk else StageMute,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(if (st.liveAssist.on) StageOk.copy(alpha = .18f) else StageLine, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { tapHaptic(view); vm.back() }) { Text("Выйти", color = StageText) }
            }

            val info: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Track + model large
                    Column(Modifier.fillMaxWidth().background(StageCard, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text("${pv.trackLabel} · ${pv.modelLabel}", color = StageText, fontSize = if (landscape) 26.sp else 30.sp, fontWeight = FontWeight.Bold)
                        val mode = st.liveAssist.mode.ifBlank { "continuation" }
                        Text(
                            "ручной выбор модели · ${st.liveAssistBars} такта · $mode · ${st.liveAssistBpm} BPM" +
                                (st.midiLoopCurrent?.let { " · луп: ${it.name.take(24)}" } ?: " · луп не выбран"),
                            color = StageMute, fontSize = 12.sp,
                        )
                    }

                    // 4 buffer segments
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pv.segments.forEachIndexed { i, seg ->
                            Column(
                                Modifier.weight(1f).heightIn(min = 56.dp)
                                    .background(segmentColor(seg).copy(alpha = if (seg == PerformSegment.EMPTY) 1f else .9f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text("${i + 1}", color = if (seg == PerformSegment.EMPTY) StageMute else StageBg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(seg.label, color = if (seg == PerformSegment.EMPTY) StageMute else StageBg, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            }
                        }
                    }

                    // Status
                    Column(Modifier.fillMaxWidth().background(StageCard, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(pv.statusLine, color = if (caps.connected) StageText else StageWarn, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(pv.transportLine, color = StageText, fontSize = 14.sp)
                        Text(pv.bufferLine, color = StageMute, fontSize = 12.sp)
                        if (pv.lag) Text("Модель не успевает: FM-1 доигрывает последнюю фразу", color = StageWarn, fontSize = 12.sp)
                        pv.linkNotice?.let { Text(it, color = StageWarn, fontSize = 12.sp) }
                        st.performMessage?.let { Text(it, color = StageBlue, fontSize = 12.sp) }
                        st.liveAssistError?.let { Text(it, color = StageDanger, fontSize = 12.sp) }
                    }
                }
            }

            val tiles: @Composable () -> Unit = {
                PerformTiles(pv.tiles, onAction)
            }

            val scenes: @Composable () -> Unit = {
                PerformScenesPanel(
                    scenes = st.performanceScenes,
                    active = st.performanceSceneActive,
                    current = currentScene,
                    pending = st.performanceScenePending,
                    selected = sceneSlot,
                    message = st.performanceSceneMessage,
                    error = st.performanceSceneError,
                    onSelect = { tapHaptic(view); sceneSlot = it },
                    onSaveRequest = { slot -> tapHaptic(view); sceneSlot = slot; sceneSaveDialog = true },
                    onApply = { slot -> tapHaptic(view); vm.assistant.requestApplyPerformanceScene(slot) },
                    onDelete = { slot -> tapHaptic(view); sceneDeleteDialog = slot },
                    onConfirmPending = { tapHaptic(view); vm.assistant.confirmApplyPerformanceScene() },
                    onCancelPending = { tapHaptic(view); vm.assistant.cancelApplyPerformanceScene() },
                    onExport = { tapHaptic(view); scenesExport.launch("fm1-scenes.json") },
                    onImport = { tapHaptic(view); scenesImport.launch(arrayOf("application/json", "*/*")) },
                )
            }

            if (landscape) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        info()
                        scenes()
                    }
                    Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(8.dp)) { tiles() }
                }
            } else {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    info()
                    tiles()
                    scenes()
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { tapHaptic(view); vm.updatePerformKeepScreenOn(!vm.performKeepScreenOn) }) {
                    Text("Экран не гаснет: ${if (vm.performKeepScreenOn) "вкл" else "выкл"}", color = StageMute, fontSize = 11.sp)
                }
                Text("Крупные тайлы · паника всегда под рукой", color = StageMute, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
            }
        }
    }

    if (sceneSaveDialog) {
        var slot by remember(sceneSaveDialog) { mutableStateOf((sceneSlot ?: 0).coerceIn(0, PerformanceScenes.MAX_SLOTS - 1)) }
        var sceneName by remember(sceneSaveDialog) { mutableStateOf(st.performanceScenes.getOrNull(slot)?.name ?: "") }
        AlertDialog(
            onDismissRequest = { sceneSaveDialog = false },
            title = { Text("Сохранить сцену в слот", color = StageText) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Слот", color = StageMute, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in 0 until PerformanceScenes.MAX_SLOTS) {
                            Surface(
                                onClick = { tapHaptic(view); slot = i; sceneName = st.performanceScenes.getOrNull(i)?.name ?: "" },
                                shape = RoundedCornerShape(10.dp),
                                color = if (slot == i) StageBlue else StageLine,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { Box(contentAlignment = Alignment.Center) { Text("${i + 1}", color = StageText, fontSize = 14.sp, fontWeight = FontWeight.Bold) } }
                        }
                    }
                    OutlinedTextField(
                        value = sceneName,
                        onValueChange = { sceneName = it.take(60) },
                        label = { Text("Название (пусто = «Сцена ${slot + 1}»)") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = StageText, unfocusedTextColor = StageText,
                            focusedBorderColor = StageBlue, unfocusedBorderColor = StageLine,
                            focusedLabelColor = StageMute, unfocusedLabelColor = StageMute,
                            cursorColor = StageBlue,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Сохраняется текущая настройка: ${currentScene.summary()}", color = StageMute, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    tapHaptic(view)
                    vm.assistant.savePerformanceScene(slot, sceneName)
                    sceneSlot = slot
                    sceneSaveDialog = false
                }) { Text("Сохранить", color = StageOk) }
            },
            dismissButton = { TextButton(onClick = { tapHaptic(view); sceneSaveDialog = false }) { Text("Отмена", color = StageMute) } },
            containerColor = StageCard,
        )
    }

    sceneDeleteDialog?.let { slot ->
        AlertDialog(
            onDismissRequest = { sceneDeleteDialog = null },
            title = { Text("Удалить сцену?", color = StageText) },
            text = {
                val sc = st.performanceScenes.getOrNull(slot)
                Text("Слот ${slot + 1}: ${sc?.displayName(slot) ?: "пусто"}. Другие слоты не меняются.", color = StageMute)
            },
            confirmButton = {
                TextButton(onClick = {
                    tapHaptic(view)
                    vm.assistant.deletePerformanceScene(slot)
                    sceneDeleteDialog = null
                    if (sceneSlot == slot) sceneSlot = null
                }) { Text("Удалить", color = StageDanger) }
            },
            dismissButton = { TextButton(onClick = { tapHaptic(view); sceneDeleteDialog = null }) { Text("Отмена", color = StageMute) } },
            containerColor = StageCard,
        )
    }
}

/** Stage 9: 8 large scene tiles (≥56 dp) with name + short summary, active/modified tag and big buttons. */
@Composable
private fun PerformScenesPanel(
    scenes: List<PerformanceScene?>,
    active: Int?,
    current: PerformanceScene,
    pending: SceneApplyPlan?,
    selected: Int?,
    message: String?,
    error: String?,
    onSelect: (Int) -> Unit,
    onSaveRequest: (Int) -> Unit,
    onApply: (Int) -> Unit,
    onDelete: (Int) -> Unit,
    onConfirmPending: () -> Unit,
    onCancelPending: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(StageCard, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Сцены", color = StageText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("8 слотов · JSON", color = StageMute, fontSize = 11.sp, modifier = Modifier.weight(1f))
            StageSmallButton("Экспорт", StageLine, onExport)
            StageSmallButton("Импорт", StageLine, onImport)
        }
        for (chunk in (0 until PerformanceScenes.MAX_SLOTS).chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in chunk) {
                    val scene = scenes.getOrNull(i)
                    val isSelected = selected == i
                    val isActive = active == i
                    val matches = scene != null && PerformanceScenes.matches(scene, current)
                    val changed = scene != null && isActive && !matches
                    val tag = when {
                        scene == null -> ""
                        changed -> "изменена"
                        isActive && matches -> "активна"
                        matches -> "= текущая"
                        else -> ""
                    }
                    val bg = when {
                        isSelected -> StageBlue.copy(alpha = .38f)
                        changed -> StageWarn.copy(alpha = .22f)
                        isActive -> StageOk.copy(alpha = .20f)
                        else -> StageLine.copy(alpha = .35f)
                    }
                    val tagColor = when {
                        changed -> StageWarn
                        isActive -> StageOk
                        else -> StageBlue
                    }
                    Surface(
                        onClick = { onSelect(i) },
                        shape = RoundedCornerShape(14.dp),
                        color = bg,
                        tonalElevation = 0.dp,
                        modifier = Modifier.weight(1f).heightIn(min = 60.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${i + 1}", color = StageMute, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    scene?.displayName(i) ?: "пусто",
                                    color = if (scene == null) StageMute else StageText,
                                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (tag.isNotEmpty()) {
                                    Text(
                                        tag, color = tagColor, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.background(tagColor.copy(alpha = .18f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            Text(
                                scene?.summary() ?: "нажми «Сохранить в слот…»",
                                color = if (scene == null) StageMute else StageMute,
                                fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (chunk.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        val selScene = selected?.let { scenes.getOrNull(it) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StageSmallButton("Сохранить в слот…", StageLine, { onSaveRequest(selected ?: 0) }, Modifier.weight(1f))
            StageSmallButton(
                "Применить", if (selScene != null) StageOk.copy(alpha = .85f) else StageLine.copy(alpha = .45f),
                { selected?.let(onApply) }, Modifier.weight(1f), enabled = selScene != null,
            )
            StageSmallButton(
                "Удалить", if (selScene != null) StageDanger.copy(alpha = .85f) else StageLine.copy(alpha = .45f),
                { selected?.let(onDelete) }, Modifier.weight(1f), enabled = selScene != null,
            )
        }
        if (pending != null) {
            Column(
                Modifier.fillMaxWidth().background(StageWarn.copy(alpha = .14f), RoundedCornerShape(12.dp)).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("План применения сцены", color = StageWarn, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(pending.summary, color = StageText, fontSize = 12.sp)
                pending.notice?.let { Text(it, color = StageWarn, fontSize = 11.sp) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StageSmallButton("Подтвердить", StageOk, onConfirmPending, Modifier.weight(1f))
                    StageSmallButton("Отмена", StageLine, onCancelPending, Modifier.weight(1f))
                }
            }
        }
        message?.let { Text(it, color = StageBlue, fontSize = 11.sp) }
        error?.let { Text(it, color = StageDanger, fontSize = 11.sp) }
    }
}

@Composable
private fun StageSmallButton(
    label: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = if (enabled) color else StageLine.copy(alpha = .4f),
        tonalElevation = 0.dp,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Box(Modifier.padding(horizontal = 6.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                label, color = if (enabled) StageText else StageMute,
                fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PerformTiles(tiles: List<PerformTile>, onAction: (PerformAction) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (chunk in tiles.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in chunk) {
                    val bg = when {
                        !t.enabled -> StageLine.copy(alpha = .45f)
                        t.danger -> StageDanger
                        t.active -> StageOk
                        else -> StageCard
                    }
                    val fg = when {
                        !t.enabled -> StageMute
                        t.danger || t.active -> StageBg
                        else -> StageText
                    }
                    Surface(
                        onClick = { onAction(t.action) },
                        enabled = t.enabled,
                        modifier = Modifier.weight(1f).heightIn(min = 68.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = bg,
                        tonalElevation = 0.dp,
                    ) {
                        Box(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(
                                t.label,
                                color = fg,
                                fontSize = if (t.action == PerformAction.ASSIST || t.action == PerformAction.PANIC) 20.sp else 17.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                if (chunk.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}