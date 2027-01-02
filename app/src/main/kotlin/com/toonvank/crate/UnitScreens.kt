@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fm1.core.BackupMeta
import fm1.core.Bootloader
import fm1.core.DeviceMatcher
import fm1.core.DeviceTransport
import fm1.core.HUB_URL
import fm1.core.Probe
import fm1.core.Recovery
import fm1.core.UpdateReason
import java.util.Locale

@Composable
private fun Action(icon: ImageVector, title: String, sub: String, enabled: Boolean = true, onClick: () -> Unit) =
    Surface(onClick, Modifier.fillMaxWidth(), enabled = enabled, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .38f))
            Column { Text(title, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

/** Back arrow + title of a My FM1 / Settings sub-section. */
@Composable
private fun SubHeader(title: String, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        trailing()
    }
}

@Composable
private fun Segments(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, label) in options) FilterChip(selected = selected == id, onClick = { onPick(id) }, label = { Text(label) })
    }
}

@Composable
fun MyFm1Screen(vm: CrateViewModel) {
    when (vm.myFm1Section) {
        MyFm1Section.HOME -> MyFm1Home(vm)
        MyFm1Section.SAMPLES -> MyFm1Samples(vm)
        MyFm1Section.MODES -> MyFm1Modes(vm)
        MyFm1Section.BACKUPS -> MyFm1Backups(vm)
    }
}

/** The My FM1 tab: the device card (connected FM-1, LOOM-8 only) and the hub tiles. */
@Composable
private fun MyFm1Home(vm: CrateViewModel) {
    val c = LocalContext.current
    val caps = vm.deviceCaps
    val fw = caps.firmware
    val p = vm.probe
    val r = vm.onUnit
    val e = vm.entry(r?.entryId)
    val left = vm.installer.interrupted()
    var preview by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.openFile(u, preview) }
    RecordingsSheet(vm)
    MbootSheet(vm)
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        Title("My FM1", when {
            vm.probing -> "Looking…"
            caps.connected -> caps.statusLine
            else -> "Не подключён"
        }) {
            FilledTonalIconButton(vm::check, enabled = !vm.probing) { if (vm.probing) LoadingIndicator(Modifier.size(24.dp)) else Icon(Icons.Rounded.Refresh, "Check again") }
        }
        if (vm.queueUpdating.isNotEmpty()) BusyLine("Updating preloaded library firmwares…")
        else if (vm.checkingUpdates) BusyLine("Checking for new versions…")

        // Device card: only LOOM-8, no firmware/profile switcher.
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val dot = when {
                    caps.connected && fw.supported -> MaterialTheme.colorScheme.primary
                    caps.connected -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.outline
                }
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(50)).background(dot))
                Column(Modifier.weight(1f)) {
                    Text("FM-1 · LOOM-8", style = MaterialTheme.typography.titleLarge)
                    Text(caps.statusLine, style = MaterialTheme.typography.titleSmall, color = if (caps.connected && fw.supported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Транспорт: ${if (caps.connected) caps.transport.label else "нет"}" +
                            (if (caps.connected && fw.version != null) " · прошивка ${fw.version}" else ""),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (caps.connected) OutlinedButton({ vm.assistant.disconnectDevice() }) { Text("Disconnect") }
                else Button({ vm.assistant.connectDevice() }) { Text("Connect") }
            }
            Text(
                "Работает только с FM-1 на LOOM-8. Offline-подготовка (генерация сэмплов, черновик банка/кита, пресеты) доступна без FM-1; запись банка/кита, .loom8, экран — только USB + LOOM-8.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            caps.reason?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            caps.usbReason?.takeIf { it != caps.reason && caps.connected && fw.supported }?.let {
                Text("$it: запись банка/кита, .loom8 и экран отключены — доступны LCP, ноты, паттерны.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            if (e != null && p is Probe.Running) {
                Text("On it now: ${r?.name} ${version(r?.version)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton({ vm.open(Screen.Detail(e.id)) }) { Text("Details") }
            }
        }

        Section("Разделы")
        Action(Icons.Rounded.Theaters, "Сцена", "Live-assist: большие тайлы · STOP и паника · экран не гаснет") { vm.openPerform() }
        Action(Icons.Rounded.GraphicEq, "Сэмплы", "Банк LOOM-8 · staged inbox · лаборатория") { vm.myFm1Section = MyFm1Section.SAMPLES }
        Action(Icons.Rounded.Cast, "Режимы взаимодействия", "Подключение USB/BLE · зеркало экрана · ассистент") { vm.myFm1Section = MyFm1Section.MODES }
        Action(Icons.Rounded.Backup, "Бэкапы", if (vm.backups.isEmpty()) "Снимки прошивки · GitHub Gist · локальный JSON" else "${vm.backups.size} на телефоне · GitHub Gist · JSON") { vm.myFm1Section = MyFm1Section.BACKUPS }

        if (vm.romBusy) Panel(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(vm.romStatus ?: "Working…", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            val frac = vm.romProgress
            if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth()) else LoadingIndicator(Modifier.size(32.dp))
            Text("Keep the FM-1 switched on and the cable connected.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        if (left != null && p !is Probe.Running) Panel(color = MaterialTheme.colorScheme.errorContainer) {
            Text("${left.title} was not finished", style = MaterialTheme.typography.titleLarge)
            Text("Leave the FM-1 switched on and connected, then finish the install.")
            Button(vm.installer::resume) { Text("Finish the install") }
        }
        if (p !is Probe.Running) Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            for (l in Recovery.forProbe(p, false, left != null)) Text(l, style = MaterialTheme.typography.bodyMedium)
            TextButton({ c.web("$HUB_URL/tools/rescue/") }) { Text("Rescue guide") }
        }
        if (vm.updates.isNotEmpty()) {
            Section("New versions", "From your favourites, wishlist, library and what is on your FM-1")
            for (u in vm.updates) {
                val why = u.reasons.joinToString(" · ") { r ->
                    when (r) {
                        UpdateReason.INSTALLED -> "installed"
                        UpdateReason.FAVOURITE -> "favourite"
                        UpdateReason.WISH -> "wishlist"
                        UpdateReason.QUEUE -> "library"
                    }
                }
                val sub = listOfNotNull("${u.from ?: "?"} → ${u.entry.version ?: "?"}", vm.badge(u.entry) ?: "Hub", why.ifEmpty { null }).joinToString(" · ")
                Line(vm, u.entry, sub) {
                    val pr = vm.downloads[u.entry.id]
                    if (pr != null) CircularWavyProgressIndicator({ pr }, Modifier.size(24.dp))
                    else Button({ vm.updateNow(u) }) { Text("Update") }
                }
            }
        }
        Section("Прошивка")
        if (vm.recordings.isNotEmpty()) Action(Icons.Rounded.GraphicEq, "Recordings", "${vm.recordings.size} from your previews, to play and share") { vm.showRecordings = true }
        Action(Icons.Rounded.Save, "Make backup", if (vm.romBusy) "Working…" else "Full 1 MiB image of the connected FM-1 (USB)", enabled = !vm.romBusy && !vm.installer.busy && caps.connected && caps.transport == DeviceTransport.USB) { vm.makeBackup() }
        if (!caps.connected || caps.transport != DeviceTransport.USB) Text("Бэкап и прошивка: ${if (!caps.connected) DeviceMatcher.NOT_CONNECTED else DeviceMatcher.NEED_USB}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        Action(Icons.Rounded.Memory, "Write / Update m-flasher", mbootStatus(vm), enabled = !vm.romBusy && !vm.installer.busy && caps.connected && caps.transport == DeviceTransport.USB) { vm.openMboot() }
        Action(Icons.Rounded.Restore, "Back to the official V15", "M-VAVE's own file, checked byte for byte (USB)", enabled = caps.connected && caps.transport == DeviceTransport.USB) { vm.installer.prepareStock() }
        Action(Icons.Rounded.UploadFile, "Install a .fwsc file", "Your own build, or one that is not on the hub") { preview = false; pick.launch(arrayOf("*/*")) }
        if (Emulator.available) Action(Icons.Rounded.PlayArrow, "Try a .fwsc file", "Runs on this phone, without an FM-1") { preview = true; pick.launch(arrayOf("*/*")) }
    }
}

@Composable
private fun MyFm1Samples(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val caps = vm.deviceCaps
    var inboxOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 12.dp)) {
        SubHeader("Сэмплы", { vm.myFm1Section = MyFm1Section.HOME })
        Segments(listOf("bank" to "Банк сэмплов", "lab" to "Генерация"), if (vm.samplesLab) "lab" else "bank") { vm.samplesLab = it == "lab" }
        if (!caps.canWriteBank) Text(
            "Запись на FM-1 недоступна: ${caps.usbReason ?: DeviceMatcher.NEED_LOOM8}. Офлайн-подготовка (генерация, черновик банка/кита) работает.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 2.dp),
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ inboxOpen = !inboxOpen }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                Text("Staged inbox" + if (st.staged.isNotEmpty()) " (${st.staged.size})" else "", style = MaterialTheme.typography.labelLarge)
            }
            Text(
                if (st.draft != null) "Черновик банка в памяти${if (st.draft?.changed == true) " · есть изменения" else ""}" else "Черновик банка не загружен",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (inboxOpen) SamplesPanel(vm, st)
        Box(Modifier.weight(1f)) {
            if (vm.samplesLab) ModelsScreen(vm, embedded = true) else SamplesScreen(vm, embedded = true)
        }
    }
}

@Composable
private fun MyFm1Modes(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    var mode by remember { mutableStateOf("connect") }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 12.dp)) {
        SubHeader("Режимы взаимодействия", { vm.myFm1Section = MyFm1Section.HOME })
        Segments(listOf("connect" to "Подключение", "screen" to "Экран", "assistant" to "Ассистент"), mode) { mode = it }
        when (mode) {
            "screen" -> Box(Modifier.weight(1f)) { ScreenScreen(vm, embedded = true) }
            "assistant" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                val caps = vm.deviceCaps
                Text(
                    "Ассистент управляет FM-1 через тот же connect. Доступные функции: " +
                        (if (caps.canUseAssistantOnDevice) "устройство подключено (${caps.transport.label})" else "нет подключённого FM-1 с LOOM-8") +
                        ". По BLE работают LCP, ноты, CC, паттерны; банк, киты, .loom8 и экран — только USB.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DeviceChip(vm, st.device)
                Button({ vm.goTab(Tab.ASSISTANT) }, modifier = Modifier.fillMaxWidth()) { Text("Открыть чат Assistant") }
            }
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                DeviceChip(vm, st.device)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Автоподключение по USB", style = MaterialTheme.typography.titleSmall)
                        Text("Когда FM-1 подключён кабелем и пришёл USB attach — подключиться автоматически (по умолчанию выкл).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = vm.autoReconnectUsb, onCheckedChange = { vm.updateAutoReconnectUsb(it) })
                }
                BleMidiSection(vm, st)
                // Stage 4: SHRUB is an explicit MIDI profile — chosen here or by the port name that
                // announces itself as SHRUB. A LOOM-8 is never switched to SHRUB automatically.
                Panel {
                    Text("MIDI-профиль устройства", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (st.device.isShrub) {
                            "Активен профиль SHRUB: drums/bass/chords идут по каналам IN/DRUM/BASS, CC — по Appendix C. " +
                                "LOOM-8-инструменты (LCP, банк, restore) на SHRUB недоступны."
                        } else {
                            "Профиль SHRUB включается явно (кнопка ниже) или портом с именем SHRUB. LOOM-8 сам на SHRUB не переключается."
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "SHRUB: пресет 1 КБ, сэмпл-плеера нет, пользовательского SysEx нет — только MIDI (CC/NRPN/PC/clock/ноты).",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.assistant.setFirmware(fm1.core.Fm1Firmware.SHRUB) },
                            enabled = st.device.connected && !st.device.isShrub,
                        ) { Text("Профиль SHRUB") }
                        OutlinedButton(
                            onClick = { vm.assistant.setFirmware(fm1.core.Fm1Firmware.LOOM8) },
                            enabled = !st.device.isX0x && st.device.firmware == fm1.core.Fm1Firmware.SHRUB.id,
                        ) { Text("Вернуть LOOM-8") }
                    }
                }
                Text(
                    "USB: подключение кнопкой Connect выше (USB-MIDI). BLE: кнопка «Найти FM-1 по Bluetooth». По BLE — LCP, ноты, CC, паттерны; restore .loom8, банк сэмплов, киты и прошивка — только USB.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MyFm1Backups(vm: CrateViewModel) {
    val caps = vm.deviceCaps
    var confirm by remember { mutableStateOf<BackupMeta?>(null) }
    val canBackup = caps.connected && caps.transport == DeviceTransport.USB
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        SubHeader("Бэкапы", { vm.myFm1Section = MyFm1Section.HOME })
        if (vm.romBusy) Panel(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(vm.romStatus ?: "Working…", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            val frac = vm.romProgress
            if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth()) else LoadingIndicator(Modifier.size(32.dp))
            Text("Keep the FM-1 switched on and the cable connected.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        Panel {
            Text("Снимок прошивки FM-1", style = MaterialTheme.typography.titleMedium)
            Text("Full 1 MiB image of the connected FM-1 over USB. Restore works only on the same FM-1 that made the backup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(vm::makeBackup, enabled = canBackup && !vm.romBusy && !vm.installer.busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.romBusy) "Working…" else "Make backup")
            }
            if (!canBackup) Text(
                "Make backup: ${if (!caps.connected) DeviceMatcher.NOT_CONNECTED else DeviceMatcher.NEED_USB}",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
            )
        }
        Section("My backups", if (vm.backups.isEmpty()) "No backups yet. Make a backup of your FM-1 first." else "${vm.backups.size} saved on this phone")
        if (vm.backups.isNotEmpty()) Panel {
            for (b in vm.backups) {
                ListItem(
                    headlineContent = { Text(b.firmwareName.ifBlank { b.product.ifBlank { "FM-1 firmware" } }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${dateTime(b.createdAt)} · %.1f MB".format(Locale.US, b.size / 1e6f)) },
                    colors = ListItemDefaults.colors(MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.clickable(enabled = canBackup && !vm.romBusy) { confirm = b },
                )
            }
            if (!canBackup) Text(
                "Restore: ${if (!caps.connected) DeviceMatcher.NOT_CONNECTED else DeviceMatcher.NEED_USB}",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
            )
        }
        BackupPanel(vm)
        if (vm.recordings.isNotEmpty()) Action(Icons.Rounded.GraphicEq, "Recordings", "${vm.recordings.size} from your previews, to play and share") { vm.showRecordings = true }
    }
    confirm?.let { b ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Restore this firmware?") },
            text = {
                Text("The firmware on the connected FM-1 will be overwritten with “${b.firmwareName}” from ${dateTime(b.createdAt)}. This only works on the same FM-1 that made the backup. A fresh backup of the current flash is saved first.")
            },
            confirmButton = { TextButton({ confirm = null; vm.restoreBackup(b) }) { Text("Restore") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
        )
    }
}

private fun mbootStatus(vm: CrateViewModel): String {
    val t = vm.mbootTarget
    val i = vm.mbootInstalled
    return when {
        t == null -> "Install or update m-bootloader (m-flasher) over USB ROM mode"
        i == null && vm.mbootChecked -> "Missing — install m-flasher v${t.version}"
        i != null && Bootloader.compareVersions(i.version, t.version) == 0 -> "Up to date — v${t.version}"
        i != null && Bootloader.compareVersions(i.version, t.version) < 0 -> "v${i.shortVersion} → v${t.version} available"
        i != null -> "Installed v${i.shortVersion} (offered v${t.version})"
        t.offline -> "Offline — bundled v${t.version}"
        else -> "Install or update m-bootloader (v${t.version})"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MbootSheet(vm: CrateViewModel) {
    if (!vm.showMboot) return
    val t = vm.mbootTarget
    val i = vm.mbootInstalled
    ModalBottomSheet(onDismissRequest = vm::closeMboot) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp), Arrangement.spacedBy(10.dp)) {
            Text("m-flasher (m-bootloader)", style = MaterialTheme.typography.headlineSmall)
            Text("m-flasher is the small bootloader by Julius Vitkauskas that adds USB ROM mode to the FM-1. It stays on the unit until an official M-VAVE update or Back to the official V15 replaces it.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (t == null) {
                LoadingIndicator(Modifier.size(28.dp))
                Text("Looking up the latest release…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Latest offered: v${t.version}", style = MaterialTheme.typography.titleMedium)
                Text(t.source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                t.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            Text(
                if (!vm.mbootChecked) "Installed: not checked yet"
                else "Installed: ${bootLabel(i)}" + (if (i != null) " (${i.version})" else ""),
                style = MaterialTheme.typography.titleSmall,
            )
            Text("Writing reads the whole 1 MiB flash, saves a backup on this phone, then writes only the boot area [0x000000, 0x004000) with readback verification. Firmware, settings and factory data are not touched. If it ever fails, the unit can only be recovered from a computer with M-Flasher or a USB_KEY dongle.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (vm.romBusy) {
                Text(vm.romStatus ?: "Working…", style = MaterialTheme.typography.titleSmall)
                val frac = vm.romProgress
                if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth()) else LoadingIndicator(Modifier.size(28.dp))
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(vm::checkMboot, enabled = !vm.installer.busy) { Text(if (vm.mbootChecked) "Check again" else "Check installed version") }
                }
            }
        }
    }
    vm.mbootPending?.let { pending ->
        AlertDialog(
            onDismissRequest = vm::cancelMbootConfirm,
            title = { Text(if (pending.installed == null) "Install m-flasher v${pending.target.version}?" else "Update m-flasher?") },
            text = {
                Text("Installed: ${bootLabel(pending.installed)} → Target: m-flasher v${pending.target.version} (${pending.target.source}).\n\n" +
                    "A full 1 MiB backup of the current flash is saved on this phone first. Only the boot area [0x000000, 0x004000) is written; firmware, settings and factory data are not touched.\n\n" +
                    "Official M-VAVE updates and Back to the official V15 replace m-flasher again.")
            },
            confirmButton = { TextButton({ vm.confirmMboot() }) { Text(if (pending.installed == null) "Write" else "Update") } },
            dismissButton = { TextButton(vm::cancelMbootConfirm) { Text("Cancel") } },
        )
    }
}

/** Bluetooth MIDI: scanning and connecting an FM-1 over BLE (moved here from the Assistant tab). */
@Composable
private fun BleMidiSection(vm: CrateViewModel, st: AssistantUiState) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        vm.assistant.onBlePermissionsResult(grants)
    }
    DisposableEffect(Unit) { onDispose { vm.assistant.stopBleScan() } }
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Bluetooth MIDI", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (st.bleScanning) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Поиск FM-1…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedButton({
                        val missing = vm.assistant.bleRequiredPermissions()
                            .filter { ctx.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
                        if (missing.isEmpty()) vm.assistant.startBleScan() else launcher.launch(missing.toTypedArray())
                    }) { Text("Найти FM-1 по Bluetooth") }
                }
            }
            Text(
                "По BLE: LCP, ноты, CC, паттерны. Restore .loom8, банк сэмплов, киты и прошивка — только по USB.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            st.bleSaved?.takeIf { saved -> st.bleDevices.none { it.address == saved.address } }?.let { t ->
                OutlinedButton(
                    { vm.assistant.connectBle(t.address, t.name) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Подключить снова ${t.name}") }
            }
            for (d in st.bleDevices) {
                OutlinedButton(
                    { vm.assistant.connectBle(d.address, d.name) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Подключить ${d.name}") }
            }
            st.bleMessage?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            st.bleError?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall) }
        Switch(on, set)
    }

/** The firmware lists this app reads, one switch each, and where a GitHub repository can be added. */
@Composable
private fun SourcesPanel(vm: CrateViewModel) {
    var repo by remember { mutableStateOf("") }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Sources", style = MaterialTheme.typography.titleLarge)
                Text("Firmware lists this app reads. Each keeps its own offline copy.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalButton(vm::refreshAll, enabled = !vm.refreshing) {
                if (vm.refreshing) LoadingIndicator(Modifier.size(20.dp)) else Icon(Icons.Rounded.Refresh, null)
                Spacer(Modifier.width(6.dp)); Text("Refresh")
            }
        }
        for (s in vm.sourceInfos) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = MaterialTheme.typography.titleMedium)
                    val whenRead = s.lastFetched?.let { "read ${date(it)}" } ?: "never read"
                    val status = listOfNotNull(
                        "${s.count} firmwares".takeIf { s.count > 0 }, whenRead,
                        s.error?.takeIf { s.enabled }?.let { "last try failed: $it" },
                    ).joinToString(" · ")
                    Text(status, style = MaterialTheme.typography.bodySmall, color = if (s.error != null && s.enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!s.builtin) IconButton({ vm.removeSource(s.id) }) { Icon(Icons.Rounded.Close, "Remove ${s.name}") }
                if (vm.refreshing && (vm.refreshingSource == s.id || (vm.refreshingSource == null && s.enabled))) LoadingIndicator(Modifier.size(16.dp))
                Switch(s.enabled, { vm.setSourceEnabled(s.id, it) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(repo, { repo = it.take(120) }, Modifier.weight(1f), singleLine = true, shape = CircleShape, placeholder = { Text("owner/repo on GitHub") })
            FilledIconButton({ if (vm.addGithubSource(repo)) repo = "" else vm.message = "That is not a GitHub repository" }, enabled = repo.isNotBlank()) { Icon(Icons.Rounded.Add, "Add GitHub repository") }
        }
        Text("A GitHub repository is read from its releases: every .fwsc file with a published SHA-256 digest.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** GitHub Gist backup with a PAT kept in the Keystore, plus a local export/import file. */
@Composable
fun BackupPanel(vm: CrateViewModel) {
    val c = LocalContext.current
    val state = vm.backupState
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u -> if (u != null) vm.exportBackup(u) }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.importBackup(u) }
    Panel {
        Text("Backup to GitHub", style = MaterialTheme.typography.titleLarge)
        Text("Keeps your library, wishlist, ratings, notes, tags, history and app settings in a secret Gist of your own GitHub account. After a reinstall, connect with the same token to get them back; firmware files are downloaded again when the library needs them.",
            style = MaterialTheme.typography.bodyMedium)
        when (state) {
            is BackupState.Disconnected -> {
                var pat by remember { mutableStateOf("") }
                Text("fm1-assistant cannot sign in to GitHub directly, so paste a personal access token (PAT). Use a classic token with only the gist scope. Fine-grained tokens do not support Gists.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("A secret gist is not private: anyone who has its link can read it. The token is stored encrypted on this phone and can be revoked on GitHub at any time.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton({ c.web("https://github.com/settings/tokens/new?scopes=gist&description=FM-1+Crate") }, contentPadding = PaddingValues(0.dp)) {
                    Text("Create a classic token with the gist scope")
                }
                OutlinedTextField(pat, { pat = it.trim().take(200) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Personal access token") }, shape = RoundedCornerShape(20.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Button({
                    val token = pat
                    pat = ""
                    vm.connectBackup(token)
                }, enabled = pat.isNotBlank() && !vm.backupBusy) {
                    if (vm.backupBusy) LoadingIndicator(Modifier.size(18.dp)) else Text("Connect")
                }
            }
            is BackupState.Connected -> {
                Text("Connected as ${state.login}", style = MaterialTheme.typography.titleMedium)
                state.gistId?.let { Text("Gist ${it.take(8)}… · secret (anyone with the link can read it)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(state.lastBackupAt?.let { "Last backup ${dateTime(it)}" } ?: "No backup written from this phone yet",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                state.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(vm::backupNow, enabled = !vm.backupBusy) { Text("Back up now") }
                    OutlinedButton(vm::restoreFromGithub, enabled = !vm.backupBusy) { Text("Restore") }
                }
                OutlinedButton(vm::disconnectBackup, enabled = !vm.backupBusy) { Text("Disconnect") }
            }
        }
        if (vm.backupBusy) BusyLine("Talking to GitHub…")
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Local file", style = MaterialTheme.typography.titleMedium)
        Text("Export the same backup to a .json file, or import one and merge it into this phone. Useful without GitHub.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ export.launch("fm1-crate-backup.json") }, enabled = !vm.backupBusy) {
                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Export a file")
            }
            OutlinedButton({ importFile.launch(arrayOf("application/json", "*/*")) }, enabled = !vm.backupBusy) { Text("Import a file") }
        }
    }
    vm.backupChoice?.let { remote ->
        val s = remote.summary()
        AlertDialog(
            onDismissRequest = vm::dismissBackupChoice,
            title = { Text("A backup exists on GitHub") },
            text = {
                Text("GitHub holds ${s.cells} marked firmwares, ${s.queue} in the library and ${s.history} installs (saved ${dateTime(s.updatedAt)}).\n\n" +
                    "Merge keeps changes from both sides, newest wins. Replace overwrites the library and settings on this phone with the GitHub backup.\n\n" +
                    "Your downloaded firmware files are not deleted; missing ones are fetched again when needed.")
            },
            confirmButton = { TextButton({ vm.chooseBackupMode(BackupMode.MERGE) }) { Text("Merge") } },
            dismissButton = {
                Row {
                    TextButton({ vm.chooseBackupMode(BackupMode.REPLACE) }) { Text("Replace", color = MaterialTheme.colorScheme.error) }
                    TextButton(vm::dismissBackupChoice) { Text("Cancel") }
                }
            },
        )
    }
}

private fun themeLabel(m: ThemeMode) = when (m) {
    ThemeMode.DARK -> "Тёмная (по умолчанию)"
    ThemeMode.LIGHT -> "Светлая"
    ThemeMode.SYSTEM -> "Системная"
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) =
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

/** Settings: a grouped list of sections that open their own sub-screens (no long scroll). */
@Composable
fun SettingsScreen(vm: CrateViewModel) {
    when (vm.settingsSection) {
        SettingsSection.LIST -> SettingsList(vm)
        else -> SettingsDetail(vm)
    }
}

@Composable
private fun SettingsList(vm: CrateViewModel) {
    val caps = vm.deviceCaps
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp))
        Text("Разделы открываются отдельными подэкранами.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("Устройство", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        SettingsRow(Icons.Rounded.Piano, "Устройство и прошивка", "${if (caps.connected) caps.statusLine else "не подключён"} · чип, m-flasher, V15", ) { vm.settingsSection = SettingsSection.DEVICE }

        Text("Ассистент и модели", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        SettingsRow(Icons.Rounded.ChatBubble, "Ассистент, модели и Stable Audio 3", vm.assistantModel.ifBlank { "модель не задана" }) { vm.settingsSection = SettingsSection.ASSISTANT }

        Text("Внешний вид", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        SettingsRow(Icons.Rounded.Palette, "Тема", themeLabel(vm.themeMode) + if (vm.materialYou) " · Material You" else " · Material You выкл") { vm.settingsSection = SettingsSection.APPEARANCE }

        Text("Хранилище и данные", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        SettingsRow(Icons.Rounded.Storage, "Хранилище", "${vm.stored.size} прошивок · %.1f МБ".format(vm.storedBytes / 1_000_000f)) { vm.settingsSection = SettingsSection.STORAGE }
        SettingsRow(Icons.Rounded.Backup, "Бэкапы", if (vm.backups.isEmpty()) "нет снимков на телефоне" else "${vm.backups.size} на телефоне · GitHub · JSON") {
            vm.myFm1Section = MyFm1Section.BACKUPS
            vm.goTab(Tab.MY_FM1)
        }
        SettingsRow(Icons.Rounded.Sync, "Синхронизация", if (vm.syncOn) "включена · ${vm.syncState ?: "syncing"}" else "выключена · общий файл") { vm.settingsSection = SettingsSection.SYNC }
        SettingsRow(Icons.Rounded.Cloud, "Источники", "${vm.sourceInfos.count { it.enabled }} из ${vm.sourceInfos.size} включено") { vm.settingsSection = SettingsSection.SOURCES }

        Text("О приложении", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        SettingsRow(Icons.Rounded.Info, "О приложении", "fm1-assistant ${BuildConfig.VERSION_NAME} · GPL-3.0") { vm.settingsSection = SettingsSection.ABOUT }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsDetail(vm: CrateViewModel) {
    val c = LocalContext.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { if (it != null) vm.connectSync(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) vm.connectSync(it) }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        val title = when (vm.settingsSection) {
            SettingsSection.DEVICE -> "Устройство"
            SettingsSection.ASSISTANT -> "Ассистент и модели"
            SettingsSection.APPEARANCE -> "Внешний вид"
            SettingsSection.STORAGE -> "Хранилище"
            SettingsSection.SOURCES -> "Источники"
            SettingsSection.SYNC -> "Синхронизация"
            SettingsSection.ABOUT -> "О приложении"
            SettingsSection.LIST -> "Settings"
        }
        SubHeader(title, { vm.settingsSection = SettingsSection.LIST })
        when (vm.settingsSection) {
            SettingsSection.DEVICE -> {
                val caps = vm.deviceCaps
                val e = vm.entry(vm.onUnit?.entryId)
                Panel {
                    Text("Подключённый FM-1", style = MaterialTheme.typography.titleMedium)
                    Text(caps.statusLine, style = MaterialTheme.typography.titleSmall, color = if (caps.connected && caps.firmware.supported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Транспорт: ${if (caps.connected) caps.transport.label else "нет"} · поддерживается только LOOM-8", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    caps.reason?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                }
                if (TUTOR_ENABLED) TutorHardwarePanel(vm, e)
                Panel {
                    Text("Which FM-1 do you have?", style = MaterialTheme.typography.titleLarge)
                    Text("FM-1s sold since autumn 2026 have another flash chip. Older firmwares do not save on it, and Crate then refuses to install them. M-Flasher on a computer shows the chip: 0xB36014 is the newer one.", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for ((v, n) in listOf(null to "Not sure", false to "First", true to "Newer")) FilterChip(vm.newChip == v, { vm.chip(v) }, { Text(n) }) }
                }
                Panel {
                    Toggle("Skip the official V15 step", "Write custom firmware directly when m-bootloader (m-flasher) is installed. Keeps the bootloader; without it leave this off (two writes via official V15 are safer).", vm.skipViaStock, vm::skipViaStock)
                    if (vm.mbootPresent) Text("m-bootloader is installed on your FM-1: the official V15 step is skipped automatically while it stays in place.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Panel {
                    Toggle("New versions", "A daily check for your favourites and what is on your FM-1", vm.alerts, vm::alerts)
                    if (Emulator.available) Toggle("Previews at full clock speed", "240 MHz like the real chip. Off runs at half that: easier on the battery", vm.fullSpeed, vm::speed)
                }
            }
            SettingsSection.ASSISTANT -> {
                AssistantSettingsPanel(vm)
                if (TUTOR_ENABLED) TutorSettingsPanel(vm)
            }
            SettingsSection.APPEARANCE -> {
                Panel {
                    Text("Тема", style = MaterialTheme.typography.titleLarge)
                    Text("Тёмная — по умолчанию. Светлая и Системная — на выбор.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in ThemeMode.entries) FilterChip(vm.themeMode == m, { vm.chooseTheme(m) }, { Text(themeLabel(m)) })
                    }
                }
                Panel {
                    Toggle("Material You", "Цвета из обоев телефона (Android 12+). По умолчанию выключено, чтобы тёмная палитра не заменялась системной.", vm.materialYou, vm::toggleMaterialYou)
                    if (android.os.Build.VERSION.SDK_INT < 31) Text("На этой версии Android Material You недоступен — используется палитра приложения.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SettingsSection.STORAGE -> Panel {
                val mb = remember(vm.stored) { vm.storedBytes / 1_000_000f }
                Text("On this phone", style = MaterialTheme.typography.titleMedium)
                Text("${vm.stored.size} firmwares, %.1f MB".format(mb))
                OutlinedButton(vm::clearPackages) { Text("Remove all but the library") }
            }
            SettingsSection.SOURCES -> SourcesPanel(vm)
            SettingsSection.SYNC -> Panel {
                Text("Sync between devices", style = MaterialTheme.typography.titleLarge)
                Text("Wishlist, library, ratings, notes and history are kept in one file you own. Put it in Drive, Nextcloud or a Syncthing folder, then open the same file on your other devices.", style = MaterialTheme.typography.bodyMedium)
                if (vm.syncOn) {
                    Text(vm.syncState ?: "Syncing…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(vm::syncNow, enabled = !vm.syncing) { Text("Sync now") }; OutlinedButton(vm::disconnectSync) { Text("Stop syncing") } }
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ create.launch("fm1-crate.json") }) { Text("Create the file") }; OutlinedButton({ open.launch(arrayOf("*/*")) }) { Text("Open it") } }
            }
            SettingsSection.ABOUT -> {
                Panel {
                    Text("About", style = MaterialTheme.typography.titleMedium)
                    Text("fm1-assistant ${BuildConfig.VERSION_NAME} · GPL-3.0. Not affiliated with M-VAVE. You install firmware at your own risk. Texts and pictures belong to each firmware's maker.", style = MaterialTheme.typography.bodySmall)
                }
                Panel {
                    val credits = listOf(
                        "Firmware list: The Firmware Hub – thefirmwarehub.com" to HUB_URL,
                        "More sources: Awesome FM-1 (MIT), Mutant Cloud, M-VAVE Open" to "https://github.com/ekim-pl/awesome-fm1",
                        "List licence: CC BY 4.0, filtered and sorted by this app" to "https://creativecommons.org/licenses/by/4.0/",
                        "Install protocol: FM-1 Conduit (GPL-3.0)" to "https://github.com/shatteredeagle/fm1-conduit",
                        "ROM flash protocol: FM-1 Flasher by ekim (MIT) and M-Flasher by Julius Vitkauskas (MIT)" to "https://github.com/ekim-pl/android-fm1-flasher",
                        "m-bootloader (m-flasher): Julius Vitkauskas (MIT)" to "https://github.com/jvitkauskas/m-bootloader",
                        "Previews: fm1-emu by Joakim Eriksson (MIT)" to "https://github.com/joakimeriksson/fm1-emu",
                    )
                    for ((n, u) in credits) TextButton({ c.web(u) }, contentPadding = PaddingValues(0.dp)) { Text(n) }
                }
            }
            SettingsSection.LIST -> {}
        }
    }
}