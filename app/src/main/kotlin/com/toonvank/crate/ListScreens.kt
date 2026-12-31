@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.toonvank.crate

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import fm1.core.CatalogEntry
import fm1.core.UpdateReason
import fm1.core.shareText

@Composable
fun Title(text: String, sub: String, action: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.headlineLarge)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }

@Composable
fun Line(vm: CrateViewModel, e: CatalogEntry, sub: String, modifier: Modifier = Modifier, tags: List<String> = emptyList(), end: @Composable RowScope.() -> Unit = {}) =
    Surface({ vm.open(Screen.Detail(e.id)) }, modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Cover(e, Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)))
            Column(Modifier.weight(1f)) {
                Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tags.isNotEmpty()) FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) { for (t in tags.take(4)) Tag(t); if (tags.size > 4) Tag("+${tags.size - 4}") }
            }
            end()
        }
    }

@Composable
private fun libraryStatus(vm: CrateViewModel, e: CatalogEntry): String {
    val pending = vm.updates.firstOrNull { UpdateReason.QUEUE in it.reasons && it.currentId == e.id }
    val target = vm.queueUpdating[e.id]
    val targetProgress = target?.let { vm.downloads[it.id] }
    return targetProgress?.let { "Updating to ${version(target?.version)}… ${(it * 100).toInt()}%" }
        ?: target?.let { "Updating to ${version(it.version)}…" }
        ?: vm.downloads[e.id]?.let { "Downloading ${(it * 100).toInt()}%" }
        ?: vm.queueUpdated[e.id]?.let { "Updated $it" }
        ?: pending?.let { "Update ${version(it.entry.version)} available" }
        ?: if (e.sha256 in vm.stored) "Ready offline" else "Downloads when you install"
}

/** The library: firmwares kept on the phone, as even List rows or horizontal Covers. Hold a List row's handle to move it. */
@Composable
fun LibraryScreen(vm: CrateViewModel) {
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val q = vm.queue
    val allTags = vm.lib.allTags()
    var tag by remember { mutableStateOf<String?>(null) }
    val activeTag = tag?.let { t -> allTags.firstOrNull { it.equals(t, true) } }
    val shown = if (activeTag == null) q else q.filter { e -> vm.lib.mark(e.id).tags.any { it.equals(activeTag, true) } }
    val qIds = remember(q) { q.map { it.id }.toSet() }
    var drag by remember { mutableStateOf<String?>(null) }
    var dy by remember { mutableFloatStateOf(0f) }
    var editing by remember { mutableStateOf<CatalogEntry?>(null) }
    var removing by remember { mutableStateOf<CatalogEntry?>(null) }
    /** The dragged row went over another one: take its place, and stay under the finger. */
    fun over(id: String) {
        val rows = list.layoutInfo.visibleItemsInfo
        val me = rows.firstOrNull { it.key == id } ?: return
        val mid = (me.offset + dy + me.size / 2).toInt()
        val other = rows.firstOrNull { it.key != id && it.key is String && it.key in qIds && mid in it.offset..(it.offset + it.size) } ?: return
        val to = vm.queue.indexOfFirst { it.id == other.key }
        if (to >= 0) { dy += me.offset - other.offset; vm.move(id, to) }
    }
    val covers = vm.libraryView == LibraryView.COVERS
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Title(
                "Library",
                if (q.isEmpty()) "Download firmwares to keep them offline"
                else "${q.size} in library · ${q.count { it.sha256 in vm.stored }} ready offline",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (vm.backupState is BackupState.Connected) IconButton({ vm.backupNow() }, enabled = !vm.backupBusy) {
                        if (vm.backupBusy) LoadingIndicator(Modifier.size(24.dp)) else Icon(Icons.Rounded.CloudUpload, "Back up to GitHub")
                    }
                    FilterChip(!covers, { vm.useLibraryView(LibraryView.LIST) }, { Text("List") }, leadingIcon = { Icon(Icons.Rounded.ViewList, null, Modifier.size(18.dp)) })
                    FilterChip(covers, { vm.useLibraryView(LibraryView.COVERS) }, { Text("Covers") }, leadingIcon = { Icon(Icons.Rounded.GridView, null, Modifier.size(18.dp)) })
                }
            }
            if (vm.queueUpdating.isNotEmpty()) BusyLine("Updating preloaded library…", Modifier.padding(vertical = 4.dp))
        }
        if (q.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    val wishes = vm.lib.ids { it.wish }.count { vm.entry(it)?.installable == true }
                    Empty(
                        Icons.Rounded.Inventory2, "Nothing in your library", "Firmwares you download are kept on this phone, so you can install them anywhere.",
                        if (wishes > 0) "Download my wishlist ($wishes)" else "Find some",
                    ) { if (wishes > 0) vm.queueWishes() else vm.tab = Tab.DISCOVER }
                }
            }
        } else {
            if (allTags.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                LazyRow(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "all") { FilterChip(activeTag == null, { tag = null }, { Text("All") }) }
                    items(allTags, key = { it }) { t ->
                        val on = activeTag.equals(t, true)
                        FilterChip(on, { tag = if (on) null else t }, { Text(t) })
                    }
                }
            }
            if (shown.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Empty(Icons.Rounded.FilterAltOff, "No firmwares with this tag", "Try another tag or show the whole library.", "Show all") { tag = null }
                    }
                }
            } else if (covers) {
                LazyRow(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(shown, key = { it.id }) { e ->
                        LibraryCover(vm, e, libraryStatus(vm, e), { editing = e }, { removing = e })
                    }
                }
            } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(), list,
                        PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(shown, key = { _, e -> e.id }) { _, e ->
                            val i = vm.queue.indexOfFirst { it.id == e.id }
                            val target = vm.queueUpdating[e.id]
                            val targetProgress = target?.let { vm.downloads[it.id] }
                            val state = libraryStatus(vm, e)
                            Line(
                                vm, e, listOfNotNull(version(e.version), state).joinToString(" · "),
                                (if (drag == e.id) Modifier.zIndex(1f).offset { IntOffset(0, dy.toInt()) } else Modifier.animateItem()).semantics {
                                    customActions = listOf(CustomAccessibilityAction("Move up") { vm.move(e.id, i - 1); true }, CustomAccessibilityAction("Move down") { vm.move(e.id, i + 1); true })
                                },
                                tags = vm.lib.mark(e.id).tags,
                            ) {
                                if (target != null) {
                                    if (targetProgress != null) CircularWavyProgressIndicator({ targetProgress }, Modifier.size(20.dp))
                                    else LoadingIndicator(Modifier.size(16.dp))
                                }
                                IconButton({ vm.install(e) }, Modifier.size(36.dp)) { Icon(Icons.Rounded.Usb, "Install ${e.name}", Modifier.size(22.dp)) }
                                IconButton({ editing = e }, Modifier.size(36.dp)) { Icon(Icons.Rounded.Label, "Edit tags for ${e.name}", Modifier.size(22.dp)) }
                                IconButton({ removing = e }, Modifier.size(36.dp)) { Icon(Icons.Rounded.Close, "Remove ${e.name} from library", Modifier.size(22.dp)) }
                                Icon(Icons.Rounded.DragHandle, "Hold to move", Modifier.size(32.dp).padding(6.dp).pointerInput(e.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { drag = e.id; dy = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                        onDragEnd = { drag = null }, onDragCancel = { drag = null },
                                    ) { change, d -> change.consume(); if (drag == e.id) { dy += d.y; over(e.id) } }
                                })
                            }
                        }
                    }
                }
            }
        }
    editing?.let { e -> TagEditorDialog(vm, e, { editing = null }) }
    removing?.let { e -> RemoveFromLibraryDialog(e, { removing = null }) { vm.removeFromLibrary(e); removing = null } }
}

/** One library firmware as a full-height card: the cover on top, then everything about it below. */
@Composable
private fun LibraryCover(vm: CrateViewModel, e: CatalogEntry, state: String, onEditTags: () -> Unit, onRemove: () -> Unit) {
    val tags = vm.lib.mark(e.id).tags
    val target = vm.queueUpdating[e.id]
    val targetProgress = target?.let { vm.downloads[it.id] }
    val c = MaterialTheme.colorScheme
    val badge = vm.badge(e)
    BoxWithConstraints(Modifier.width(280.dp).fillMaxHeight()) {
        val limit = maxHeight * 0.45f
        val coverHeight = minOf(maxWidth, limit).coerceAtLeast(minOf(200.dp, limit))
        Surface({ vm.open(Screen.Detail(e.id)) }, Modifier.fillMaxSize(), shape = RoundedCornerShape(36.dp), color = c.surfaceContainer) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(coverHeight)) {
                    Cover(e, Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)), contentScale = ContentScale.Fit)
                    vm.downloads[e.id]?.let { p -> CircularWavyProgressIndicator({ p }, Modifier.align(Alignment.Center)) }
                }
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), Arrangement.spacedBy(6.dp)) {
                    Text(e.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("by ${e.author}" + (version(e.version)?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelMedium, color = c.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (badge != null) Tag(badge)
                    Text(e.what, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 12, overflow = TextOverflow.Ellipsis)
                    Text("Tags", style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                    if (tags.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (t in tags.take(8)) Tag(t)
                            if (tags.size > 8) Tag("+${tags.size - 8}")
                        }
                    } else {
                        AssistChip(onEditTags, { Text("Add tags", style = MaterialTheme.typography.labelMedium) },
                            Modifier.height(32.dp), leadingIcon = { Icon(Icons.Rounded.Label, null, Modifier.size(16.dp)) })
                    }
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        when {
                            target != null && targetProgress != null -> CircularWavyProgressIndicator({ targetProgress }, Modifier.size(18.dp))
                            target != null || vm.downloads[e.id] != null -> LoadingIndicator(Modifier.size(14.dp))
                        }
                        Text(state, style = MaterialTheme.typography.labelMedium, color = if (e.sha256 in vm.stored) c.primary else c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        FilledTonalButton({ vm.install(e) }, Modifier.weight(1f).height(44.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Icon(Icons.Rounded.Usb, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Install", maxLines = 1)
                        }
                        IconButton(onEditTags, Modifier.size(42.dp)) { Icon(Icons.Rounded.Label, "Edit tags for ${e.name}", Modifier.size(22.dp)) }
                        IconButton(onRemove, Modifier.size(42.dp)) { Icon(Icons.Rounded.Close, "Remove ${e.name} from library", Modifier.size(22.dp)) }
                    }
                }
            }
        }
    }
}

/** Edit the user's own tags for a firmware in the library, with the tags already in use as suggestions. */
@Composable
fun TagEditorDialog(vm: CrateViewModel, e: CatalogEntry, onClose: () -> Unit) {
    val id = e.id
    var text by remember(id) { mutableStateOf(vm.lib.mark(id).tags.joinToString(", ")) }
    val suggestions = vm.lib.allTags()
    fun parsed(): List<String> = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    fun toggle(t: String) {
        val cur = parsed()
        val hit = cur.any { it.equals(t, true) }
        val next = if (hit) cur.filterNot { it.equals(t, true) } else cur + t
        text = next.joinToString(", ")
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Tags for ${e.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Separate tags with commas. Up to ${fm1.core.Library.MAX_TAGS}, at most ${fm1.core.Library.MAX_TAG_LENGTH} characters each.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(text, { text = it.take(320) }, Modifier.fillMaxWidth(), placeholder = { Text("good 303, live, watch_later") }, shape = RoundedCornerShape(16.dp))
                if (suggestions.isNotEmpty()) {
                    val keys = parsed().map { it.lowercase() }.toSet()
                    Text("Your tags", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (t in suggestions) FilterChip(t.lowercase() in keys, { toggle(t) }, { Text(t) })
                    }
                }
            }
        },
        confirmButton = { TextButton({ vm.setTags(id, parsed()); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun RemoveFromLibraryDialog(e: CatalogEntry, onClose: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Remove from library?") },
        text = { Text("“${e.name}” will be removed from your library and its tags deleted. Its downloaded file is deleted from this phone too.") },
        confirmButton = { TextButton(onRemove) { Text("Remove") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

private enum class Shelf(val label: String) { WISH("Wishlist"), FAV("Favourites"), TRIED("Tried"), HISTORY("History") }

private val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

@Composable
fun ShelfScreen(vm: CrateViewModel) {
    var s by remember { mutableStateOf(Shelf.WISH) }
    val context = LocalContext.current
    val ids = when (s) {
        Shelf.WISH -> vm.lib.ids { it.wish }
        Shelf.FAV -> vm.lib.ids { it.fav }
        Shelf.TRIED -> vm.lib.ids { it.tried }
        Shelf.HISTORY -> emptyList()
    }
    val list = ids.mapNotNull { vm.entry(it) }.sortedWith(compareByDescending<CatalogEntry> { vm.lib.mark(it.id).rating }.thenBy { it.name.lowercase() })
    LazyVerticalGrid(
        GridCells.Adaptive(156.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = full, key = "title") {
            Title("Collection", "${vm.lib.ids { it.tried }.size} tried of ${vm.byId.size}") {
                if (vm.syncOn) IconButton(vm::syncNow) { if (vm.syncing) LoadingIndicator(Modifier.size(28.dp)) else Icon(Icons.Rounded.CloudDone, "Sync now") }
                else IconButton({ vm.open(Screen.Settings) }) { Icon(Icons.Rounded.CloudOff, "Set up sync") }
            }
        }
        item(span = full, key = "tabs") { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(Shelf.entries) { t -> FilterChip(s == t, { s = t }, { Text(t.label) }) } } }
        if (s == Shelf.HISTORY) {
            items(vm.lib.history.asReversed(), span = { GridItemSpan(maxLineSpan) }) { r ->
                val e = vm.entry(r.entryId)
                if (e != null) Line(vm, e, listOfNotNull(date(r.at), version(r.version)).joinToString(" · "))
                else ListItem({ Text(r.name) }, supportingContent = { Text(date(r.at)) }, leadingContent = { Icon(Icons.Rounded.Piano, null) })
            }
            if (vm.lib.history.isEmpty()) item(span = full) { Empty(Icons.Rounded.History, "No installs yet", "Everything you put on your FM-1 is kept here.") }
            return@LazyVerticalGrid
        }
        if (s == Shelf.WISH && list.isNotEmpty()) item(span = full, key = "wish-actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(vm::queueWishes) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null); Spacer(Modifier.width(8.dp)); Text("Download all") }
                FilledTonalButton({ context.share(shareText(list)) }) { Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(8.dp)); Text("Share") }
            }
        }
        items(list, key = { it.id }) { e -> val m = vm.lib.mark(e.id); FirmwareCard(vm, e, Modifier.animateItem(), if (m.rating > 0) "★".repeat(m.rating) else m.note.ifEmpty { null }) }
        if (list.isEmpty()) item(span = full) {
            when (s) {
                Shelf.WISH -> Empty(Icons.Rounded.BookmarkBorder, "Your wishlist is empty", "Hold any firmware to keep it here.", "Dig for some") { vm.open(Screen.Dig) }
                Shelf.FAV -> Empty(Icons.Rounded.FavoriteBorder, "No favourites yet", "Tap the heart on a firmware you love. You hear about its new versions.")
                else -> Empty(Icons.Rounded.CheckCircleOutline, "Nothing tried yet", "What you install or rate is kept here.")
            }
        }
    }
}
