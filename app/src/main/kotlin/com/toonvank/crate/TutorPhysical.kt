@file:OptIn(ExperimentalLayoutApi::class)

package com.toonvank.crate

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fm1.core.CatalogEntry
import fm1.core.Fm1Capabilities
import fm1.core.Fm1Firmware
import fm1.core.Fm1Target
import fm1.core.Fm1Transport
import fm1.core.LinkLost
import fm1.core.Loom8Fm1Transport
import fm1.core.Loom8ScreenReader
import fm1.core.Loom8ScreenState
import fm1.core.MidiByteLink
import fm1.core.PhysicalFm1Transport
import fm1.core.SysexLink
import fm1.core.Tutor
import fm1.core.TutorCourse
import fm1.core.TutorOp
import fm1.core.TutorPipeline
import fm1.core.TutorRunner
import fm1.core.TutorStep
import kotlinx.coroutines.launch

/**
 * [Fm1Transport] over the running emulator ([EmuSession]): every op is accepted, the same calls
 * the overlay's touch controls make (`key`/`turn`, ids as in [TutorPipeline]).
 */
class EmuFm1Transport(private val x: EmuSession) : Fm1Transport {
    override val target: Fm1Target get() = Fm1Target.EMULATOR
    override val capabilities: Fm1Capabilities = Fm1Capabilities(
        buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true,
    )

    override suspend fun press(id: Int, down: Boolean): Boolean {
        x.key(id, down)
        return true
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean {
        x.turn(encoder, clicks)
        return true
    }
}

/**
 * [Fm1Transport] over the USB-MIDI link to a real FM-1, for the firmware chosen in Tutor settings:
 * - [Fm1Firmware.X0X]: class-compliant USB-MIDI, accepts real-time Start/Stop and notes on each
 *   part's channel, nothing else (buttons/encoders are reported unsupported, never faked);
 * - [Fm1Firmware.LOOM8]: official LOOM-8 v0.46, answers the platform `LC` remote for buttons,
 *   keys, encoder turns and MASTER and speaks its screen text over `SR` — see
 *   [Loom8Fm1Transport] and [Loom8ScreenReader].
 */
class PhysicalMidiTransport(
    private val link: SysexLink,
    channel: Int = 1,
    val firmware: Fm1Firmware = Fm1Firmware.X0X,
) : Fm1Transport {
    private val bytes = MidiByteLink { b -> link.send(b) }
    // SHRUB (MIDI-only profile) uses plain raw MIDI like x0x: notes, CC, clock/start/stop, no LC/SR.
    private val x0x = if (firmware != Fm1Firmware.LOOM8) PhysicalFm1Transport(bytes, channel = channel) else null
    private val loom = if (firmware == Fm1Firmware.LOOM8) Loom8Fm1Transport(bytes) else null

    override val target: Fm1Target get() = x0x?.target ?: Fm1Target.PHYSICAL
    override val capabilities: Fm1Capabilities get() = loom?.capabilities ?: x0x!!.capabilities
    val playing: Boolean get() = x0x?.playing ?: false

    override suspend fun press(id: Int, down: Boolean): Boolean = try {
        loom?.press(id, down) ?: x0x!!.press(id, down)
    } catch (e: LinkLost) {
        false
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean = try {
        loom?.turn(encoder, clicks) ?: x0x!!.turn(encoder, clicks)
    } catch (e: LinkLost) {
        false
    }

    /** LOOM-8 only: sets MASTER (0..4096), or gives it back to the pot with 4097+. */
    suspend fun master(value: Int): Boolean = try {
        loom?.master(value) ?: false
    } catch (e: LinkLost) {
        false
    }

    /** LOOM-8 only: reads the device's text state over SR (HELLO + WHERE); null for x0x or silence. */
    suspend fun screenState(timeoutMs: Long = 600): Loom8ScreenState? = try {
        if (loom != null) Loom8ScreenReader(link).screen(timeoutMs) else null
    } catch (e: LinkLost) {
        null
    }

    /** LOOM-8 only: releases held remote buttons/keys and gives MASTER back to the pot. */
    suspend fun releaseAll() {
        runCatching { loom?.releaseAll() }
    }

    override suspend fun close() {
        runCatching { loom?.releaseAll() }
        runCatching { link.close() }
    }
}

/** Label of a firmware chip in the tutor hardware selector. */
fun tutorFirmwareChipLabel(fw: Fm1Firmware): String = if (fw == Fm1Firmware.LOOM8) "LOOM-8 v0.46" else "x0x"

/** Firmware selector chips shared by the Settings panel, the Tutor screen and the physical stage. */
@Composable
fun TutorFirmwareSelector(vm: CrateViewModel, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Прошивка FM-1:", style = MaterialTheme.typography.labelMedium)
        Fm1Firmware.entries.forEach { fw ->
            FilterChip(
                selected = vm.tutorPhysicalFirmware == fw,
                onClick = { vm.useTutorPhysicalFirmware(fw) },
                label = { Text(tutorFirmwareChipLabel(fw)) },
            )
        }
    }
}

/** Firmware status + selector: detected firmware/version, or the explicit default/hint when detection failed. */
@Composable
fun TutorFirmwareDetectionLine(vm: CrateViewModel, modifier: Modifier = Modifier) {
    val selected = vm.tutorPhysicalFirmware
    val detected = vm.tutorPhysicalDetected
    val text = when {
        detected != null -> detected.describe(selected)
        vm.tutorPhysicalTransport != null -> "Подключён ${selected.title}: прошивка не определена, выбран сохранённый вариант"
        vm.usbFm1Name != null -> "FM-1 на USB: ${vm.usbFm1Name}. Прошивка определится при подключении (LOOM-8 SR HELLO или USB-имя)."
        else -> "FM-1 не подключён. Выбран ${selected.title}; при подключении прошивка определится автоматически."
    }
    Text(
        text, modifier,
        style = MaterialTheme.typography.bodySmall,
        color = if (detected?.firmware != null && detected.firmware != selected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

/** The physical-FM-1 switch shown in Tutor settings and Settings. */
@Composable
fun TutorPhysicalPanel(vm: CrateViewModel) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Физический FM-1", style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Switch(checked = vm.tutorPhysical, onCheckedChange = vm::useTutorPhysical)
            Text(
                if (vm.tutorPhysical) "Tutor играет на реальном FM-1 (USB-MIDI)"
                else if (vm.usbFm1Name != null) "FM-1 на USB: ${vm.usbFm1Name} — включи, чтобы учиться на устройстве"
                else "Tutor играет на эмуляторе",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (vm.tutorPhysical) {
            TutorFirmwareSelector(vm)
            TutorFirmwareDetectionLine(vm)
            vm.tutorPhysicalStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ vm.connectPhysicalTutor() }, enabled = vm.tutorPhysicalTransport == null) {
                    Text(if (vm.usbFm1Name != null) "Подключить FM-1 (${vm.usbFm1Name})" else "Подключить")
                }
                if (vm.tutorPhysicalTransport != null) OutlinedButton({ vm.disconnectPhysicalTutor() }) { Text("Отключить") }
            }
            Text(
                if (vm.tutorPhysicalFirmware == Fm1Firmware.LOOM8)
                    "LOOM-8 v0.46 принимает по USB-MIDI удалённые кнопки, клавиши, повороты энкодеров и MASTER (SysEx LC), " +
                        "а состояние экрана читает текстом через screen-reader (SR). «Выполнить за меня» реально переходит " +
                        "в меню шага и выполняет действия на устройстве; прошивку ставить не нужно — только официальная LOOM-8 v0.46."
                else
                    "По USB-MIDI прошивка x0x принимает только ноты (клавиши 14–40 → MIDI 53–79 на канале 303A), Start/Stop (PLAY) и часы. " +
                        "Кнопки меню и энкодеры она по MIDI не принимает, поэтому переход в меню шага и повороты ручек в физическом режиме " +
                        "показываются как подсказка «сделай на устройстве».",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Prominent hardware-tutor entry for the Tutor screen and "My FM-1": shows the attached FM-1 and
 * the detected firmware/version, and one tap starts the physical stage ([TutorPhysicalStage]).
 */
@Composable
fun TutorHardwarePanel(vm: CrateViewModel, e: CatalogEntry?) {
    val connected = vm.tutorPhysicalTransport != null
    val device = vm.tutorPhysicalDevice ?: vm.usbFm1Name
    val fw = vm.tutorPhysicalFirmware
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.School, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Тутор на FM-1 · аппаратный", style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        connected -> "Подключён: $device · ${fw.title}"
                        device != null -> "FM-1 на USB: $device · нажми кнопку — прошивка определится сама"
                        else -> "FM-1 не подключён: подключи по USB-MIDI и включи"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (connected) TutorFirmwareDetectionLine(vm)
        TutorFirmwareSelector(vm)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                {
                    if (e != null && Tutor.supports(e)) vm.startPhysicalTutor(e)
                    else if (vm.tutorEntry != null) vm.startPhysicalTutor(vm.tutorEntry)
                    else vm.connectPhysicalTutor()
                },
                enabled = (e == null || Tutor.supports(e) || connected) && !(e == null && vm.tutorEntry == null && connected),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Cable, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                val canOpen = (e != null && Tutor.supports(e)) || vm.tutorEntry != null
                Text(
                    when {
                        connected && canOpen -> "Открыть тутор на FM-1"
                        connected -> "FM-1 подключён"
                        else -> "Тутор на FM-1"
                    }
                )
            }
            if (connected) OutlinedButton({ vm.disconnectPhysicalTutor() }) { Text("Отключить") }
            else if (device != null || vm.usbFm1Name != null) OutlinedButton({ vm.connectPhysicalTutor() }) { Text("Подключить") }
        }
        Text(
            "Аппаратный тутор ведёт урок на реальном FM-1 по USB-MIDI. Официальная LOOM-8 v0.46 (LED/SR) " +
                "поддерживает удалённые кнопки и экран; x0x — только ноты и PLAY/Stop. Прошивка определяется " +
                "автоматически по SR HELLO или USB-имени, выбор ниже можно поправить вручную. Эмулятор при этом не ломается — переключение обратно в настройках Tutor.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What the owner must do by hand for the ops the physical unit ignored. */
fun physicalManualHint(
    step: TutorStep,
    skipped: List<TutorOp>,
    firmware: Fm1Firmware = Fm1Firmware.X0X,
): String? {
    if (skipped.isEmpty()) return null
    val parts = ArrayList<String>()
    if (skipped.any { it is TutorOp.Press && it.id in 0..13 }) {
        val nav = (TutorPipeline.resetOps() + TutorPipeline.prologue(step, firmware).drop(TutorPipeline.RESET_ROUTE.size))
            .filterIsInstance<TutorOp.Press>().map { it.label }
        parts += "меню: ${nav.joinToString(" → ")}"
    }
    val buttons = skipped.filterIsInstance<TutorOp.Press>().filter { it.id in 0..13 && it.label !in TutorPipeline.MENUS }.map { it.label }.distinct()
    if (buttons.isNotEmpty()) parts += "нажми на устройстве: ${buttons.joinToString(", ")}"
    val knobs = skipped.filterIsInstance<TutorOp.Turn>().map { "${it.label} ${if (it.clicks >= 0) "+" else ""}${it.clicks}" }.distinct()
    if (knobs.isNotEmpty()) parts += "поверни на устройстве: ${knobs.joinToString(", ")}"
    val keys = skipped.filterIsInstance<TutorOp.Press>().filter { it.id in 14..40 }.map { it.label }.distinct()
    if (keys.isNotEmpty()) parts += "клавиши: ${keys.joinToString(", ")}"
    return if (parts.isEmpty()) null else "Сделай на FM-1 вручную — ${parts.joinToString(" · ")}"
}

/**
 * Tutor on a real, physical FM-1: same lesson and steps, but played over USB-MIDI through
 * [Fm1Transport] instead of the emulator. Every "Выполнить за меня" first runs
 * [TutorPipeline.prologue] (reset to HOME + route to the step's menu) and then the step's actions.
 * Because the x0x firmware has no MIDI navigation or CC, the prologue and button/knob ops are
 * reported skipped and the owner gets exact manual instructions; notes and PLAY/Stop really are
 * sent to the device. There is no reverse channel (x0x sends no button/knob events), so manual
 * steps are credited by pressing Next, not by gesture detection.
 */
@Composable
fun TutorPhysicalStage(vm: CrateViewModel, e: CatalogEntry?, course: TutorCourse) {
    val steps = remember(course) { course.steps }
    if (steps.isEmpty()) return
    val idx = vm.tutorIndex.coerceIn(0, steps.lastIndex)
    val step = steps[idx]
    val last = idx == steps.lastIndex
    val transport = vm.tutorPhysicalTransport
    val firmware = transport?.capabilities?.firmware ?: vm.tutorPhysicalFirmware
    val menu = TutorPipeline.targetMenu(step, firmware)
    val prologue = remember(step, firmware) { TutorPipeline.prologue(step, firmware) }
    val autoOps = remember(step, firmware) { TutorPipeline.autoOps(step, firmware) }

    var running by remember(idx) { mutableStateOf(false) }
    var applied by remember(idx) { mutableStateOf<String?>(null) }
    var hint by remember(idx) { mutableStateOf<String?>(null) }
    var runKey by remember(idx) { mutableIntStateOf(0) }
    var screenText by remember(idx) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(transport, idx, runKey) {
        val t = transport ?: return@LaunchedEffect
        if (runKey <= 0) return@LaunchedEffect
        running = true; applied = null; hint = null; screenText = null
        try {
            val result = TutorRunner(t).run(autoOps)
            applied = if (result.played.isEmpty()) "По MIDI ничего не отправлено"
            else "Отправлено на FM-1: ${TutorPipeline.describe(result.played)}"
            hint = physicalManualHint(step, result.skipped, firmware)
        } catch (e: LinkLost) {
            vm.disconnectPhysicalTutor()
        } finally {
            running = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).systemBarsPadding().padding(horizontal = 14.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(Tutor.physicalLabel(firmware), style = MaterialTheme.typography.titleLarge)
                if (e != null) Text(e.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text("${idx + 1} / ${steps.size}", Modifier.padding(horizontal = 9.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium)
            }
            IconButton({ vm.tutorRestart() }) { Icon(Icons.Rounded.RestartAlt, "Start over") }
        }

        Panel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(if (transport != null) Icons.Rounded.Cable else Icons.Rounded.LinkOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text(vm.tutorPhysicalStatus ?: if (transport != null) "FM-1 подключён" else "FM-1 не подключён", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            TutorFirmwareDetectionLine(vm)
            if (transport == null || vm.tutorPhysicalDetected?.firmware == null) TutorFirmwareSelector(vm)
            Text("Шаг идёт в меню: $menu", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                "Перед действиями шага движок всегда сбрасывает устройство в HOME и ведёт в это меню" +
                    (if (menu == "HOME") " (${TutorPipeline.RESET_ROUTE.joinToString(" → ")})." else " (${(TutorPipeline.resetOps() + prologue.drop(TutorPipeline.RESET_ROUTE.size)).filterIsInstance<TutorOp.Press>().joinToString(" → ") { it.label }}).") +
                    " Так шаг начинается с нужного экрана, даже если ты ушёл в другое меню или открыт список/вопрос.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (transport == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({ vm.connectPhysicalTutor() }) { Text("Подключить FM-1") }
                    Text("или переключись на эмулятор в настройках Tutor", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (firmware == Fm1Firmware.LOOM8 && transport is PhysicalMidiTransport) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton({ scope.launch { screenText = transport.screenState()?.raw ?: "LOOM-8 не ответила текстом (SR)" } }, enabled = !running) { Text("Прочитать экран (SR)") }
                    if (screenText != null) Text(screenText.orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                }
            }
        }

        Panel(Modifier.fillMaxWidth()) {
            Text(step.module.ifBlank { course.title }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            if (step.title.isNotBlank()) Text(step.title, style = MaterialTheme.typography.titleMedium)
            Text(step.text, style = MaterialTheme.typography.bodyMedium)
            if (!step.expect.isNullOrBlank()) Text("Ожидаем: ${step.expect}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!step.humanHint.isNullOrBlank()) Text("Подсказка: ${step.humanHint}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            step.source?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1) }
            if (TutorPipeline.ops(step).isNotEmpty()) {
                Text("Действия шага: ${TutorPipeline.describe(TutorPipeline.ops(step))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (running) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                Text(
                    when {
                        running -> "Отправляю на FM-1…"
                        applied != null -> applied.orEmpty()
                        autoOps.isNotEmpty() -> "Сделай сам на FM-1 или «Выполнить за меня»"
                        else -> "Прочитай и нажми Next"
                    },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                )
            }
            if (autoOps.isNotEmpty()) {
                FilledTonalButton(
                    { if (transport != null && !running) runKey++ },
                    enabled = transport != null && !running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.TouchApp, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Выполнить за меня")
                }
            }
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }

        Panel(Modifier.fillMaxWidth()) {
            Text(
                if (firmware == Fm1Firmware.LOOM8)
                    "LOOM-8 v0.46 отвечает на удалённые кнопки, клавиши и энкодеры по SysEx LC, поэтому авто-режим реально переходит в меню шага и нажимает кнопки/клавиши на устройстве. Текстовое состояние экрана можно прочитать через SR; ручной шаг по-прежнему засчитывается кнопкой Next."
                else
                    "Обратной связи по кнопкам нет: x0x не отправляет нажатия кнопок и повороты ручек по MIDI, поэтому ручной шаг засчитывается кнопкой Next, а не автоматически.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ vm.tutorMove(-1) }, enabled = idx > 0, modifier = Modifier.weight(1f)) { Text("Back") }
            Button({ if (last) vm.tutorRestart() else vm.tutorMove(1) }, modifier = Modifier.weight(2f)) { Text(if (last) "Finish · start over" else "Next") }
        }

        Text("Цель обучения", style = MaterialTheme.typography.titleSmall)
        TutorGoalPicker(vm.tutorGoal, { vm.chooseTutorGoal(it) })
    }
}