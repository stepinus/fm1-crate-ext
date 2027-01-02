@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fm1.core.BackupMeta
import fm1.core.BootFlash
import fm1.core.Bootloader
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

@Composable
fun UnitScreen(vm: CrateViewModel) {
    val c = LocalContext.current
    val p = vm.probe
    val r = vm.onUnit
    val e = vm.entry(r?.entryId)
    val left = vm.installer.interrupted()
    var preview by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.openFile(u, preview) }
    val status = when {
        vm.probing -> "Looking…"
        p is Probe.Running -> "Connected"
        p is Probe.InUpdateMode -> "Waiting for firmware"
        p is Probe.Silent -> "Connected, but not answering"
        else -> "Not connected"
    }
    RecordingsSheet(vm)
    BackupsSheet(vm)
    MbootSheet(vm)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
        Title("My FM-1", status) {
            FilledTonalIconButton(vm::check, enabled = !vm.probing) { if (vm.probing) LoadingIndicator(Modifier.size(24.dp)) else Icon(Icons.Rounded.Refresh, "Check again") }
        }
        if (vm.queueUpdating.isNotEmpty()) BusyLine("Updating preloaded library firmwares…")
        else if (vm.checkingUpdates) BusyLine("Checking for new versions…")
        if (left != null && p !is Probe.Running) Panel(color = MaterialTheme.colorScheme.errorContainer) {
            Text("${left.title} was not finished", style = MaterialTheme.typography.titleLarge)
            Text("Leave the FM-1 switched on and connected, then finish the install.")
            Button(vm.installer::resume) { Text("Finish the install") }
        }
        if (r != null) Panel {
            if (e != null) Cover(e, Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(24.dp)))
            Text(if (p is Probe.Running) "On it now" else "Last known", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(r.name, style = MaterialTheme.typography.headlineMedium)
            Text(listOfNotNull(version(r.version), "since ${date(r.at)}", r.product).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (e != null) {
                Stars(vm.lib.mark(e.id).rating) { vm.rate(e.id, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ vm.open(Screen.Detail(e.id)) }) { Text("Details") }
                    if (e.editor != null) FilledTonalButton({ c.web(e.editor) }) { Text("Editor") }
                }
            }
        }
        if (p !is Probe.Running) Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            for (l in Recovery.forProbe(p, false, left != null)) Text(l, style = MaterialTheme.typography.bodyMedium)
            TextButton({ c.web("$HUB_URL/tools/rescue/") }) { Text("Rescue guide") }
        }
        if (TUTOR_ENABLED) TutorHardwarePanel(vm, e)
        if (vm.romBusy) Panel(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(vm.romStatus ?: "Working…", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            val frac = vm.romProgress
            if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth())
            else LoadingIndicator(Modifier.size(32.dp))
            Text("Keep the FM-1 switched on and the cable connected.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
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
                    val p = vm.downloads[u.entry.id]
                    if (p != null) CircularWavyProgressIndicator({ p }, Modifier.size(24.dp))
                    else Button({ vm.updateNow(u) }) { Text("Update") }
                }
            }
        }
        Section("More")
        if (vm.recordings.isNotEmpty()) Action(Icons.Rounded.GraphicEq, "Recordings", "${vm.recordings.size} from your previews, to play and share") { vm.showRecordings = true }
        Action(Icons.Rounded.Save, "Make backup", if (vm.romBusy) "Working…" else "Full 1 MiB image of the connected FM-1", enabled = !vm.romBusy && !vm.installer.busy) { vm.makeBackup() }
        Action(Icons.Rounded.FolderOpen, "My backups", if (vm.backups.isEmpty()) "Saved images of your FM-1" else "${vm.backups.size} saved on this phone", enabled = !vm.romBusy) { vm.showBackups = true }
        Action(Icons.Rounded.Memory, "Write / Update m-flasher", mbootStatus(vm), enabled = !vm.romBusy && !vm.installer.busy) { vm.openMboot() }
        Action(Icons.Rounded.Restore, "Back to the official V15", "M-VAVE's own file, checked byte for byte") { vm.installer.prepareStock() }
        Action(Icons.Rounded.UploadFile, "Install a .fwsc file", "Your own build, or one that is not on the hub") { preview = false; pick.launch(arrayOf("*/*")) }
        if (Emulator.available) Action(Icons.Rounded.PlayArrow, "Try a .fwsc file", "Runs on this phone, without an FM-1") { preview = true; pick.launch(arrayOf("*/*")) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupsSheet(vm: CrateViewModel) {
    if (!vm.showBackups) return
    var confirm by remember { mutableStateOf<BackupMeta?>(null) }
    ModalBottomSheet(onDismissRequest = { vm.showBackups = false; confirm = null }) {
        Text("My backups", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.headlineSmall)
        if (vm.backups.isEmpty()) {
            Text("No backups yet. Make a backup of your FM-1 first.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(vm.backups, key = { it.id }) { b ->
                    ListItem(
                        headlineContent = { Text(b.firmwareName.ifBlank { b.product.ifBlank { "FM-1 firmware" } }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${dateTime(b.createdAt)} · %.1f MB".format(Locale.US, b.size / 1e6f)) },
                        colors = ListItemDefaults.colors(Color.Transparent),
                        modifier = Modifier.clickable(enabled = !vm.romBusy) { confirm = b },
                    )
                }
            }
        }
    }
    confirm?.let { b ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Restore this firmware?") },
            text = {
                Text("The firmware on the connected FM-1 will be overwritten with “${b.firmwareName}” from ${dateTime(b.createdAt)}. This only works on the same FM-1 that made the backup. A fresh backup of the current flash is saved first.")
            },
            confirmButton = { TextButton({ confirm = null; vm.showBackups = false; vm.restoreBackup(b) }) { Text("Restore") } },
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
private fun BackupPanel(vm: CrateViewModel) {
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

@Composable
fun SettingsScreen(vm: CrateViewModel) {
    val c = LocalContext.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { if (it != null) vm.connectSync(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) vm.connectSync(it) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).systemBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }
        HubPanel(vm)
        BackupPanel(vm)
        SourcesPanel(vm)
        if (TUTOR_ENABLED) TutorSettingsPanel(vm)
        AssistantSettingsPanel(vm)
        Panel {
            Text("Sync between devices", style = MaterialTheme.typography.titleLarge)
            Text("Wishlist, library, ratings, notes and history are kept in one file you own. Put it in Drive, Nextcloud or a Syncthing folder, then open the same file on your other devices.", style = MaterialTheme.typography.bodyMedium)
            if (vm.syncOn) {
                Text(vm.syncState ?: "Syncing…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(vm::syncNow, enabled = !vm.syncing) { Text("Sync now") }; OutlinedButton(vm::disconnectSync) { Text("Stop syncing") } }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ create.launch("fm1-crate.json") }) { Text("Create the file") }; OutlinedButton({ open.launch(arrayOf("*/*")) }) { Text("Open it") } }
        }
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
        Panel {
            val mb = remember(vm.stored) { vm.storedBytes / 1_000_000f }
            Text("On this phone", style = MaterialTheme.typography.titleMedium)
            Text("${vm.stored.size} firmwares, %.1f MB".format(mb))
            OutlinedButton(vm::clearPackages) { Text("Remove all but the library") }
        }
        Panel {
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("fm1-assistant ${BuildConfig.VERSION_NAME} · GPL-3.0. Not affiliated with M-VAVE. You install firmware at your own risk. Texts and pictures belong to each firmware's maker.", style = MaterialTheme.typography.bodySmall)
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
}
