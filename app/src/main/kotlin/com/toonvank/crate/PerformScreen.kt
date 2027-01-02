@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import fm1.core.PerformAction
import fm1.core.PerformModel
import fm1.core.PerformSegment
import fm1.core.PerformTile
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

            if (landscape) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { info() }
                    Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(8.dp)) { tiles() }
                }
            } else {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    info()
                    tiles()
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