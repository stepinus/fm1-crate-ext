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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fm1.core.BackupMeta
import fm1.core.HUB_URL
import fm1.core.Probe
import fm1.core.Recovery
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
        Title("My FM-1", status) {
            FilledTonalIconButton(vm::check, enabled = !vm.probing) { if (vm.probing) LoadingIndicator(Modifier.size(24.dp)) else Icon(Icons.Rounded.Refresh, "Check again") }
        }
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
        if (vm.romBusy) Panel(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(vm.romStatus ?: "Working…", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            val frac = vm.romProgress
            if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth())
            else LoadingIndicator(Modifier.size(32.dp))
            Text("Keep the FM-1 switched on and the cable connected.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        if (vm.updates.isNotEmpty()) {
            Section("New versions")
            for (u in vm.updates) Line(vm, u.entry, "${u.from ?: "?"} → ${u.entry.version}") { Button({ vm.install(u.entry) }) { Text("Update") } }
        }
        Section("More")
        if (vm.recordings.isNotEmpty()) Action(Icons.Rounded.GraphicEq, "Recordings", "${vm.recordings.size} from your previews, to play and share") { vm.showRecordings = true }
        Action(Icons.Rounded.Save, "Make backup", if (vm.romBusy) "Working…" else "Full 1 MiB image of the connected FM-1", enabled = !vm.romBusy && !vm.installer.busy) { vm.makeBackup() }
        Action(Icons.Rounded.FolderOpen, "My backups", if (vm.backups.isEmpty()) "Saved images of your FM-1" else "${vm.backups.size} saved on this phone", enabled = !vm.romBusy) { vm.showBackups = true }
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
        SourcesPanel(vm)
        Panel {
            Text("Sync between devices", style = MaterialTheme.typography.titleLarge)
            Text("Wishlist, queue, ratings, notes and history are kept in one file you own. Put it in Drive, Nextcloud or a Syncthing folder, then open the same file on your other devices.", style = MaterialTheme.typography.bodyMedium)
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
            Toggle("New versions", "A daily check for your favourites and what is on your FM-1", vm.alerts, vm::alerts)
            if (Emulator.available) Toggle("Previews at full clock speed", "240 MHz like the real chip. Off runs at half that: easier on the battery", vm.fullSpeed, vm::speed)
        }
        Panel {
            val mb = remember(vm.stored) { vm.storedBytes / 1_000_000f }
            Text("On this phone", style = MaterialTheme.typography.titleMedium)
            Text("${vm.stored.size} firmwares, %.1f MB".format(mb))
            OutlinedButton(vm::clearPackages) { Text("Remove all but the queue") }
        }
        Panel {
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("FM-1 Crate ${BuildConfig.VERSION_NAME} · GPL-3.0. Not affiliated with M-VAVE. You install firmware at your own risk. Texts and pictures belong to each firmware's maker.", style = MaterialTheme.typography.bodySmall)
            val credits = listOf(
                "Firmware list: The Firmware Hub – thefirmwarehub.com" to HUB_URL,
                "More sources: Awesome FM-1 (MIT), Mutant Cloud, M-VAVE Open" to "https://github.com/ekim-pl/awesome-fm1",
                "List licence: CC BY 4.0, filtered and sorted by this app" to "https://creativecommons.org/licenses/by/4.0/",
                "Install protocol: FM-1 Conduit (GPL-3.0)" to "https://github.com/shatteredeagle/fm1-conduit",
                "ROM flash protocol: FM-1 Flasher by ekim (MIT) and M-Flasher by Julius Vitkauskas (MIT)" to "https://github.com/ekim-pl/android-fm1-flasher",
                "Previews: fm1-emu by Joakim Eriksson (MIT)" to "https://github.com/joakimeriksson/fm1-emu",
            )
            for ((n, u) in credits) TextButton({ c.web(u) }, contentPadding = PaddingValues(0.dp)) { Text(n) }
        }
    }
}
