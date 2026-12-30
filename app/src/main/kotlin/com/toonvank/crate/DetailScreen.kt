@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fm1.core.CatalogEntry
import fm1.core.HUB_SOURCE_ID
import fm1.core.sortDate

@Composable
private fun Label(icon: ImageVector, text: String) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(text) }

@Composable
fun DetailScreen(vm: CrateViewModel, id: String) {
    val opened = vm.entry(id)
    val c = LocalContext.current
    if (opened == null) {
        Column(Modifier.systemBarsPadding()) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Empty(Icons.Rounded.Inventory2, "No longer on the hub", "This firmware was taken off the list.")
        }
        return
    }
    // Every version/source of this firmware; the hub's record (when there is one) owns notes and favourites.
    val offers = vm.offers(id).ifEmpty { listOf(opened) }
    val canon: CatalogEntry = offers.firstOrNull { it.sourceId == HUB_SOURCE_ID } ?: offers.first()
    var chosenId by remember(id, offers) { mutableStateOf(id.takeIf { o -> offers.any { it.id == o } } ?: opened.id) }
    val e = offers.firstOrNull { it.id == chosenId } ?: opened
    val versions = remember(offers) {
        offers.sortedWith(compareByDescending<CatalogEntry> { it.sortDate }.thenBy { if (it.sourceId == HUB_SOURCE_ID) 0 else 1 })
    }
    val m = vm.lib.mark(canon.id)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        Box {
            Cover(e, Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp)))
            FilledTonalIconButton(vm::back, Modifier.statusBarsPadding().padding(12.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            FilledTonalIconToggleButton(m.fav, { vm.toggleFav(canon.id) }, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) {
                Icon(if (m.fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favourite")
            }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(14.dp)) {
            Column {
                Text(e.name, style = MaterialTheme.typography.headlineLarge)
                Text("by ${e.author} · ${kindName(e)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            vm.badge(e)?.let { b ->
                Text("Version ${version(e.version) ?: "?"} from ${vm.sourceName(e.sourceId)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
            }
            if (e.installable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val on = vm.onUnit
                val sameFirmware = on != null && (on.entryId == canon.id || offers.any { it.id == on.entryId })
                Button({ vm.install(e) }, Modifier.weight(1f).height(56.dp)) {
                    Label(Icons.Rounded.Usb, if (sameFirmware && on?.sha256?.isNotEmpty() == true && on.sha256 != e.sha256) "Update" else "Install")
                }
                if (Emulator.available) FilledTonalButton({ vm.preview(e) }, Modifier.weight(1f).height(56.dp)) {
                    val p = vm.downloads[e.id]
                    if (p != null) { CircularWavyProgressIndicator({ p }, Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)); Text("Try it") } else Label(Icons.Rounded.PlayArrow, "Try it")
                }
            } else Button({ c.web(e.makerPage) }, Modifier.fillMaxWidth().height(56.dp)) { Label(Icons.AutoMirrored.Rounded.OpenInNew, "Install from the maker's page") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleButton(m.wish, { vm.toggleWish(canon.id) }, Modifier.weight(1f)) { Label(if (m.wish) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "Wishlist") }
                if (e.installable) ToggleButton(m.queue != null, { vm.toggleQueue(e) }, Modifier.weight(1f)) { Label(if (m.queue != null) Icons.AutoMirrored.Rounded.PlaylistAddCheck else Icons.AutoMirrored.Rounded.PlaylistAdd, "Download") }
            }
            if (versions.size > 1) {
                Section("Versions", "${versions.size} versions from ${versions.map { it.sourceId }.distinct().size} sources")
                for (o in versions) {
                    val on = o.id == e.id
                    Surface(
                        { chosenId = o.id }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(if (on) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null)
                            Column(Modifier.weight(1f)) {
                                val label = listOfNotNull(version(o.version) ?: "unknown version", vm.badge(o) ?: "Hub").joinToString(" · ")
                                Text(label, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    listOfNotNull(vm.sourceName(o.sourceId), o.sortDate.takeIf { it.isNotEmpty() }?.let { "dated $it" }, o.sha256?.take(8)?.let { "#$it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (o.id == canon.id) Tag("on the hub")
                        }
                    }
                }
            }
            if (e.chip == "old") Panel(color = MaterialTheme.colorScheme.errorContainer) {
                Text("Does not save on newer FM-1s: it only knows the flash chip of units sold before autumn 2026." + if (vm.newChip == null) " Tell Crate which one you have in Settings." else "")
            }
            Text(e.what, style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                version(e.version)?.let { Tag(it) }
                vm.badge(e)?.let { Tag(it) }
                if (e.beta) Tag("beta")
                ago(e.published ?: e.date)?.let { Tag("updated $it") }
                Tag("${short(e.installs)} installs")
                if (e.installs7 > 0) Tag("↑ ${short(e.installs7)} this week")
                e.stars?.let { Tag("★ ${short(it)}") }
                e.license?.let { Tag(it) }
                if (e.builtFromSource) Tag("built from source")
                if (e.usbKeyboard) Tag("can act as a USB keyboard")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val links = listOf("Editor" to e.editor, "Video" to e.video, "Cheat sheet" to e.cheat, "Website" to e.site, "Source" to e.repo?.let { "https://github.com/$it" }, "Release" to e.release, "Report a bug" to e.talk)
                for ((n, u) in links) if (u != null) AssistChip({ c.web(u) }, { Text(n) })
            }
            Panel {
                Text("Your verdict", style = MaterialTheme.typography.titleMedium)
                Stars(m.rating) { vm.rate(canon.id, it) }
                HubRating(vm, e)
                if (m.queue != null) {
                    val canonTags = vm.lib.mark(canon.id).tags
                    var editTags by remember(canon.id) { mutableStateOf(false) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (t in canonTags) Tag(t)
                        AssistChip({ editTags = true }, { Text(if (canonTags.isEmpty()) "Add tags" else "Edit tags") }, leadingIcon = { Icon(Icons.Rounded.Label, null, Modifier.size(18.dp)) })
                    }
                    if (editTags) TagEditorDialog(vm, vm.entry(canon.id) ?: canon, { editTags = false })
                }
                var note by remember(canon.id, m.note) { mutableStateOf(m.note) }
                OutlinedTextField(
                    note, { note = it.take(2000) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), placeholder = { Text("Notes, favourite patches, what to try next") },
                    trailingIcon = { if (note.trim() != m.note) IconButton({ vm.note(canon.id, note) }) { Icon(Icons.Rounded.Check, "Save note") } },
                )
                val runs = vm.lib.history.filter { it.entryId == canon.id || it.entryId == e.id }
                if (runs.isEmpty()) FilterChip(m.tried, { vm.toggleTried(canon.id) }, { Text(if (m.tried) "Tried" else "Mark as tried") }, leadingIcon = { if (m.tried) Icon(Icons.Rounded.Check, null) })
                else Text("Installed ${runs.size}×, last ${date(runs.last().at)}${version(runs.last().version)?.let { " ($it)" } ?: ""}", style = MaterialTheme.typography.bodySmall)
            }
            val more = remember(canon.id, vm.catalog) { vm.catalog?.fm1?.filter { it.author == canon.author && it.id != canon.id } ?: emptyList() }
            if (more.isNotEmpty()) {
                Section("More by ${canon.author}")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(more, { it.id }) { FirmwareCard(vm, it, Modifier.width(150.dp)) } }
            }
        }
    }
}