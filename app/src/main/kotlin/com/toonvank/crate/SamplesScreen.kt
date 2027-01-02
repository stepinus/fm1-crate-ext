@file:OptIn(ExperimentalMaterial3Api::class)

package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fm1.core.Bank
import fm1.core.BankDraftSlot
import fm1.core.DeviceMatcher
import fm1.core.BankDraftUi
import fm1.core.BankPackPolicy
import fm1.core.KitKeyChoice
import fm1.core.KitLayout
import fm1.core.KitMaker
import fm1.core.PackPolicy
import fm1.core.TinyGrooveCatalog
import fm1.core.TinyGrooveManifest
import fm1.core.TinyGroovePromptParser
import fm1.core.Waveform
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/** Global NEW-slot quality options (same values as the official samples page select). */
private val DEFAULT_RATE_OPTIONS: List<Pair<Int, String>> = listOf(
    0 to "Auto",
    32000 to "32000 Гц",
    22050 to "22050 Гц",
    16000 to "16000 Гц",
    11025 to "11025 Гц",
)

private fun defaultRateLabel(rate: Int?): String = DEFAULT_RATE_OPTIONS.firstOrNull { it.first == (rate ?: 0) }?.second ?: "Auto"

/** Official tinygroove demo pad layout: 4 rows x 4 pads. */
private val PACK_LAYOUT: List<String> = listOf(
    "crash", "ride", "tambourine", "cowbell",
    "tom", "conga", "bongo", "clave",
    "hat_closed", "hat_open", "shaker", "rim",
    "kick", "clap", "snare", "snap",
)

private fun nicePad(cat: String): String = when (cat) {
    "hat_closed" -> "closed hat"
    "hat_open" -> "open hat"
    else -> cat
}

private fun padIcon(cat: String): ImageVector = when (cat) {
    "crash", "ride" -> Icons.Rounded.Album
    "tambourine", "shaker" -> Icons.Rounded.Waves
    "hat_closed", "hat_open" -> Icons.Rounded.GraphicEq
    "kick" -> Icons.Rounded.VolumeUp
    "snare", "clap" -> Icons.Rounded.Bolt
    "rim", "snap" -> Icons.Rounded.RadioButtonChecked
    else -> Icons.Rounded.MusicNote
}

private fun buildPackTags(genre: String?, source: String?, prompt: String): List<String> {
    val tags = ArrayList<String>()
    if (!genre.isNullOrBlank()) tags += "genre:$genre"
    if (!source.isNullOrBlank()) tags += "source:$source"
    for (t in TinyGroovePromptParser.tagsIn(prompt)) if (t !in tags) tags += t
    return tags.take(4)
}

private fun policyLabel(p: PackPolicy): String = when (p) {
    PackPolicy.APPEND -> "Дописать в конец"
    PackPolicy.REPLACE_SELECTED -> "Заменить выбранные ячейки"
    PackPolicy.REPLACE_ALL -> "Заменить весь банк этим паком"
}

private fun slotFactsLine(s: BankDraftSlot, chosenRate: Int = 0): String {
    // Facts reflect the CURRENT draft slot: for KEPT patched bars/rate/loop/cuts are live;
    // for NEW duration is the source duration (srcFrames/srcRate) and KB is the final size
    // after resampling to the draft/chosen rate.
    val f = BankDraftUi.slotFacts(s, chosenRate)
    val bpm = f.bpm?.let { " · $it BPM" } ?: ""
    val line = String.format(Locale.US, "%.2f с · %.1f кГц · %d КБ%s", f.seconds, f.rateHz / 1000.0, f.bytes / 1024, bpm)
    return if (s.kind == BankDraftSlot.Kind.KEPT) line
    else line + (s.file?.let { " · $it" } ?: " · файл не найден")
}

/**
 * Вкладка Samples: редактор банка сэмплов FM-1 (LOOM-8, 32 user-слота + factory/wavetable) и
 * генератор tinygroove с накапливающимся паком. Всё редактирование идёт в черновике (draft),
 * запись на FM-1 — только через план и явное подтверждение (общий [fm1.core.BankPlanStore]).
 */
@Composable
fun SamplesScreen(vm: CrateViewModel, embedded: Boolean = false) {
    val st by vm.assistant.state.collectAsState()
    val caps = vm.deviceCaps
    val scroll = rememberScrollState()

    // ---- generator controls (kept in this screen; pack list and draft live in the manager) ----
    var genre by remember { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf("") }
    var seedText by remember { mutableStateOf(Random.nextInt(1, 999_999).toString()) }
    var decay by remember { mutableStateOf(0.5f) }
    var brightness by remember { mutableStateOf(0.5f) }
    var pitch by remember { mutableStateOf(0.5f) }
    var selectedPad by remember { mutableStateOf("kick") }
    var localError by remember { mutableStateOf<String?>(null) }
    val genres = remember { TinyGrooveCatalog.TAGS.filter { it.startsWith("genre:") }.map { it.removePrefix("genre:") } }
    val sources = remember { TinyGrooveCatalog.TAGS.filter { it.startsWith("source:") }.map { it.removePrefix("source:") } }

    // ---- dialogs / SAF ----
    var replaceFor by remember { mutableStateOf<Int?>(null) }
    var pendingReplace by remember { mutableStateOf<Int?>(null) }
    var pendingFactory by remember { mutableStateOf(false) }
    var confirmReplaceAll by remember { mutableStateOf(false) }
    val pickWav = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val idx = pendingReplace
        pendingReplace = null
        if (uri != null && idx != null) vm.assistant.draftReplaceFromUri(idx, uri, allowFactory = pendingFactory)
    }
    val pickAddSamples = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.assistant.draftAddFromUris(uris)
    }
    val pickAddWavetables = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.assistant.draftAddWavetablesFromUris(uris)
    }

    val launched = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!launched.value) { launched.value = true; vm.assistant.refreshStaged() } }

    val draft = st.draft
    val sum = st.draftSummary
    // «Make a kit»: read kitdata.json + KIT_NAMES once the bank draft is here (state lives in the manager).
    LaunchedEffect(draft != null) {
        if (draft != null && st.kitLayout == null && !st.kitBusy) vm.assistant.kitRefresh()
    }
    val okPads = st.packPads.filter { it.ok && it.file != null }
    val packBytes = okPads.sumOf { it.sizeBytes }

    Column(
        Modifier.fillMaxSize().then(if (embedded) Modifier else Modifier.systemBarsPadding()).verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (!embedded) {
            Text("Samples", style = MaterialTheme.typography.titleLarge)
            Text(
                "Банк сэмплов FM-1 (LOOM-8): 32 user-слота + factory/wavetable · tinygroove TG-16 локально на телефоне",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!caps.canWriteBank) Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Запись на FM-1 недоступна: ${caps.usbReason ?: DeviceMatcher.NEED_LOOM8}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text("Офлайн-подготовка работает: генерация, черновик банка и кита, пресеты.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }

        // ---- device + read bank ----
        Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val dot = if (st.device.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dot))
                    Text(
                        if (st.device.connected) "FM-1 подключён${if (st.device.name.isNotBlank()) " · ${st.device.name}" else ""}"
                        else "FM-1 не подключён: банк читается и пишется только по USB",
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                    )
                }
                Button(
                    onClick = { vm.assistant.readBank() },
                    enabled = caps.canWriteBank && !st.bankLoading && !(st.bankUpload?.active ?: false),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (st.bankLoading) "Чтение банка…" else "Прочитать банк") }
                if (!caps.canWriteBank) Text(
                    caps.usbReason ?: DeviceMatcher.NEED_LOOM8,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                )
                st.bankMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                st.bankError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                st.bankUpload?.let { u -> BankUploadProgress(u) }
            }
        }

        // ---- draft summary + diff ----
        if (draft == null) {
            Text(
                "Прочитай банк с FM-1, чтобы редактировать слоты, либо сгенерируй пак tinygroove ниже и примени его к банку.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Surface(Modifier.fillMaxWidth().padding(top = 8.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Черновик банка", style = MaterialTheme.typography.titleSmall)
                    if (sum != null) {
                        Text(BankDraftUi.summaryLine(sum), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                        Text(
                            when {
                                sum.tooLong != null -> "✗ Не помещается в банк: ${sum.tooLong}"
                                sum.changed -> "Есть изменения — можно записать на FM-1 (${sum.diff.added.size} доб., ${sum.diff.replaced.size} замен, ${sum.diff.removed.size} удал., ${sum.diff.moved.size} перем., ${sum.diff.changed.size} изм.)"
                                else -> "Совпадает с банком на FM-1 — изменений нет"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (sum.tooLong != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (sum.tooLong == null && sum.changed) {
                            val d = sum.diff
                            for (a in d.added) Text("+ добавится: user-слот ${a.name} (${a.file})", style = MaterialTheme.typography.labelSmall)
                            for (r in d.replaced) Text("~ заменится: ${r.oldName} → ${r.newName}${if (r.wasFactory) " (factory-слот теряется)" else ""}", style = MaterialTheme.typography.labelSmall)
                            for (r in d.removed) Text("− удалится: ${r.name}${if (r.factory) " (factory)" else ""}", style = MaterialTheme.typography.labelSmall)
                            for (m in d.moved) Text("↕ переместится: ${m.name} (${m.from + 1} → ${m.to + 1})", style = MaterialTheme.typography.labelSmall)
                            for (c in d.changed) Text("✎ изменится: ${c.name} — ${c.fields.joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                        }
                        for (w in sum.warnings) Text("⚠ $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    } else {
                        Text("Пересчёт черновика…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 2.dp))
                    }
                    // ---- global quality default for NEW slots (official page select) ----
                    var rateMenu by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Качество новых слотов:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Box {
                            OutlinedButton(onClick = { rateMenu = true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)) {
                                Text(defaultRateLabel(draft.defaultRate), style = MaterialTheme.typography.labelMedium)
                            }
                            DropdownMenu(expanded = rateMenu, onDismissRequest = { rateMenu = false }) {
                                for ((r, lbl) in DEFAULT_RATE_OPTIONS) {
                                    DropdownMenuItem(
                                        text = { Text(lbl, style = MaterialTheme.typography.labelMedium) },
                                        onClick = { rateMenu = false; vm.assistant.draftSetDefaultRate(r) },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        "Дефолт для всех NEW-слотов (импорт, пэды пака); per-slot quality в редакторе слота переопределяет.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            st.draftError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
            st.draftNotice?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }

            // ---- add sources: samples (WAV/AIFF, multiple), wavetables, factory set, breaks, discard ----
            Surface(Modifier.fillMaxWidth().padding(top = 8.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Добавить в банк", style = MaterialTheme.typography.titleSmall)
                    val hasFactory = vm.assistant.draftHasFactory()
                    val hasBreaks = vm.assistant.draftHasBreaks()
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { pickAddSamples.launch(arrayOf("audio/*", "*/*")) }, modifier = Modifier.weight(1f)) {
                            Text("Добавить сэмплы", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(onClick = { pickAddWavetables.launch(arrayOf("audio/*", "*/*")) }, modifier = Modifier.weight(1f)) {
                            Text("Добавить wavetables", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.assistant.draftToggleFactory() }, modifier = Modifier.weight(1f)) {
                            Text(if (hasFactory) "Убрать Drums and instruments" else "Добавить Drums and instruments", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(onClick = { vm.assistant.draftToggleBreaks() }, modifier = Modifier.weight(1f)) {
                            Text(if (hasBreaks) "Убрать Breaks" else "Добавить Breaks", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { vm.assistant.draftDiscard() }, enabled = !st.bankLoading) {
                            Text(if (st.bankLoading) "Перечитывание банка…" else "Сбросить изменения (перечитать с FM-1)", style = MaterialTheme.typography.labelMedium)
                        }
                        Text("Сброс перечитывает банк с FM-1; без подключения — возврат к последнему прочитанному снимку", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // ---- staged inbox (queue available to the draft / assistant tools) ----
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Очередь staged (${st.staged.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.assistant.refreshStaged() }, enabled = !st.stagedLoading, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                            Text(if (st.stagedLoading) "…" else "Обновить", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (st.staged.isEmpty()) {
                        Text("Пусто: «Добавить сэмплы» или «Добавить wavetables» импортируют файлы сюда и сразу добавят их в черновик слотов.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        for (f in st.staged) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.file, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, maxLines = 1)
                                    Text(
                                        f.error ?: "${f.frames ?: 0} кадр. · ${f.rate ?: 0} Гц · ${f.channels ?: 0} кан. · ${f.bits ?: 0} бит · ${f.sizeBytes / 1024} КБ",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (f.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    )
                                }
                                IconButton({ vm.assistant.deleteStaged(f.file) }, Modifier.size(30.dp)) { Icon(Icons.Rounded.Delete, "Удалить", modifier = Modifier.size(16.dp)) }
                            }
                        }
                    }
                }
            }
        }

        // ---- slots list ----
        if (draft != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) {
                Text("Слоты банка (${draft.slots.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (st.draftMarked.isNotEmpty()) {
                    OutlinedButton(onClick = { vm.assistant.draftClearMarks() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text("Снять отметки (${st.draftMarked.size})", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            var ownNo = 0
            for (i in draft.slots.indices) {
                val s = draft.slots[i]
                val label = BankDraftUi.slotLabel(s, ownNo)
                if (s.isOwn) ownNo++
                val marked = i in st.draftMarked
                val playing = st.draftPlaying == i
                val sel = st.draftSelected == i
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable { vm.assistant.draftSelect(if (sel) null else i) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = if (sel) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Checkbox(checked = marked, onCheckedChange = { vm.assistant.draftToggleMark(i) })
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        label, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                                        color = if (s.isFactory || s.isWavetable) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                    )
                                    Text(s.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                Text(slotFactsLine(s, draft.defaultRate ?: sum?.chosenRate ?: 0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            IconButton({ vm.assistant.playDraftSlot(i) }, Modifier.size(34.dp)) {
                                Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Стоп" else "Играть")
                            }
                            IconButton({ vm.assistant.draftMove(i, -1) }, Modifier.size(30.dp), enabled = i > 0) { Icon(Icons.Rounded.ArrowUpward, "Вверх") }
                            IconButton({ vm.assistant.draftMove(i, +1) }, Modifier.size(30.dp), enabled = i < draft.slots.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Вниз") }
                            IconButton({ replaceFor = i }, Modifier.size(30.dp)) { Icon(Icons.Rounded.SwapHoriz, "Replace") }
                            IconButton({ vm.assistant.draftRemove(i) }, Modifier.size(30.dp)) { Icon(Icons.Rounded.Delete, "Remove") }
                        }
                    }
                }
            }

            // ---- expandable field editor for the selected slot ----
            val selIdx = st.draftSelected
            val selSlot = selIdx?.let { draft.slots.getOrNull(it) }
            if (selIdx != null && selSlot != null) {
                var eName by remember(selSlot) { mutableStateOf(selSlot.name) }
                var eRoot by remember(selSlot) { mutableStateOf(selSlot.root.toString()) }
                var rootSet by remember(selSlot) { mutableStateOf(false) }
                var eBars by remember(selSlot) { mutableStateOf(selSlot.bars.toString()) }
                var eLoopStart by remember(selSlot) { mutableStateOf(selSlot.loop?.getOrNull(0)?.toString() ?: "") }
                var eLoopEnd by remember(selSlot) { mutableStateOf(selSlot.loop?.getOrNull(1)?.toString() ?: "") }
                var eCuts by remember(selSlot) { mutableStateOf(selSlot.cuts?.joinToString(",") ?: "") }
                var eRate by remember(selSlot) { mutableStateOf(selSlot.rate ?: 0) }
                var eErr by remember(selSlot) { mutableStateOf<String?>(null) }
                var dragLoop by remember(selSlot) { mutableStateOf<IntArray?>(null) }
                var dragCuts by remember(selSlot) { mutableStateOf<IntArray?>(null) }
                val wt = selSlot.isWavetable
                val framesHint = (selSlot.srcFrames ?: selSlot.original?.n?.toLong() ?: selSlot.raw?.n?.toLong()).let { if (it != null && it > 0) "0..$it" else "сэмплы" }
                val cutFrames = Waveform.cutFrames(selSlot, draft.defaultRate, sum?.chosenRate ?: 0)
                LaunchedEffect(selIdx, selSlot.identity, selSlot.kind, selSlot.file, selSlot.rate, selSlot.srcRate, selSlot.original?.n, selSlot.raw?.n) {
                    vm.assistant.loadDraftWave(selIdx)
                }

                Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Редактор слота: ${BankDraftUi.slotLabel(selSlot, draft.slots.take(selIdx).count { it.isOwn })} · ${selSlot.name}" +
                                if (wt) " · wavetable: можно менять только имя" else "",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        OutlinedTextField(
                            eName, { if (it.length <= Bank.NAME_MAX) eName = it },
                            Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                            label = { Text("Имя (макс. ${Bank.NAME_MAX} символов)") },
                            supportingText = { Text("${eName.length}/${Bank.NAME_MAX}") },
                        )
                        if (!wt) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    eRoot, { eRoot = it.filter { c -> c.isDigit() }.take(3); rootSet = true },
                                    Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                                    label = { Text("Root (0..127)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                                OutlinedTextField(
                                    eBars, { eBars = it.filter { c -> c.isDigit() }.take(2) },
                                    Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                                    label = { Text("Bars (0..${Bank.BARS_MAX})") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                            }
                            Text("Quality (rate)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                                val rates = listOf(0 to "auto", 32000 to "32k", 22050 to "22k", 16000 to "16k", 11025 to "11k")
                                for ((r, lbl) in rates) {
                                    val on = eRate == r
                                    FilterChip(selected = on, onClick = { eRate = r }, label = { Text(lbl, style = MaterialTheme.typography.labelSmall) })
                                }
                            }
                            if (selSlot.kind == BankDraftSlot.Kind.NEW)
                                Text(
                                    "auto = 22050→16000→11025 Гц (первое, во что сэмпл влезает по размеру) или глобальный дефолт: ${defaultRateLabel(draft.defaultRate)}; 32k выбирается вручную",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            // ---- visual waveform editor: loop start/end + slice points ----
                            val wave = st.draftWave
                            val peakColor = MaterialTheme.colorScheme.primary
                            val loopColor = MaterialTheme.colorScheme.tertiary
                            val cutColor = MaterialTheme.colorScheme.error
                            val waveBg = MaterialTheme.colorScheme.surfaceContainerLowest
                            Text("Волна / loop / срезы", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (wave == null) {
                                Text("Загрузка волны сэмпла…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text(
                                    "Тяни линии loop (L — начало, конец) и маркеры срезов (C); тап по волне добавляет точку среза. Кадров: ${wave.frames} · срезов: ${selSlot.cuts?.size ?: 0}",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Canvas(
                                    Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(8.dp)).background(waveBg)
                                        .pointerInput(selIdx, selSlot.identity, selSlot.rate, selSlot.file, selSlot.loop?.contentHashCode(), selSlot.cuts?.contentHashCode(), wave.frames, cutFrames, draft.defaultRate) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                val width = size.width.toFloat().coerceAtLeast(1f)
                                                val x0 = down.position.x
                                                val lp = dragLoop ?: selSlot.loop?.takeIf { it.size == 2 }
                                                val cuts0 = dragCuts ?: selSlot.cuts ?: intArrayOf(0)
                                                val touch = 24.dp.toPx()
                                                var bestDist = Float.MAX_VALUE
                                                var hitType = 0 // 1 loop start, 2 loop end, 3 cut
                                                var hitIdx = -1
                                                if (lp != null && wave.frames > 0) {
                                                    val d0 = abs(x0 - Waveform.frameToX(lp[0], wave.frames, width))
                                                    val d1 = abs(x0 - Waveform.frameToX(lp[1], wave.frames, width))
                                                    if (d0 <= touch && d0 < bestDist) { bestDist = d0; hitType = 1; hitIdx = 0 }
                                                    if (d1 <= touch && d1 < bestDist) { bestDist = d1; hitType = 2; hitIdx = 1 }
                                                }
                                                for (k in 1 until cuts0.size) {
                                                    val d = abs(x0 - Waveform.cutToX(cuts0[k], width))
                                                    if (d <= touch && d < bestDist) { bestDist = d; hitType = 3; hitIdx = k }
                                                }
                                                var moved = false
                                                var lastX = x0
                                                if (hitType != 0) {
                                                    drag(down.id) { change ->
                                                        moved = true
                                                        lastX = change.position.x.coerceIn(0f, width)
                                                        when (hitType) {
                                                            1, 2 -> {
                                                                val frame = Waveform.xToFrame(lastX, width, wave.frames)
                                                                val nl = Waveform.moveLoop(lp, hitType - 1, frame, wave.frames)
                                                                if (nl != null) dragLoop = nl
                                                            }
                                                            else -> {
                                                                val frac = Waveform.xToCut(lastX, width)
                                                                val nc = Waveform.moveCut(cuts0, hitIdx, frac.toDouble(), cutFrames)
                                                                if (nc != null) dragCuts = nc
                                                            }
                                                        }
                                                        change.consume()
                                                    }
                                                    if (moved) {
                                                        when (hitType) {
                                                            1, 2 -> vm.assistant.draftMoveLoopEdge(
                                                                selIdx, hitType - 1, Waveform.xToFrame(lastX, width, wave.frames)
                                                            )
                                                            else -> vm.assistant.draftMoveCut(selIdx, hitIdx, Waveform.xToCut(lastX, width))
                                                        }
                                                    }
                                                } else {
                                                    drag(down.id) { change ->
                                                        if (abs(change.position.x - x0) > 12.dp.toPx()) moved = true
                                                        lastX = change.position.x
                                                        change.consume()
                                                    }
                                                    if (!moved) vm.assistant.draftAddCut(selIdx, Waveform.xToCut(lastX, width))
                                                }
                                                dragLoop = null
                                                dragCuts = null
                                            }
                                        }
                                ) {
                                    val w = size.width
                                    val h = size.height
                                    val peaks = wave.peaks
                                    if (peaks.isNotEmpty() && w > 0f) {
                                        val bw = w / peaks.size
                                        for (i in peaks.indices) {
                                            val ph = (peaks[i] * h).coerceAtLeast(1.dp.toPx())
                                            drawRect(peakColor, Offset(i * bw, (h - ph) / 2f), Size(bw.coerceAtLeast(1f), ph))
                                        }
                                    }
                                    val lp = dragLoop ?: selSlot.loop?.takeIf { it.size == 2 }
                                    if (lp != null && wave.frames > 0) {
                                        val xs = Waveform.frameToX(lp[0], wave.frames, w)
                                        val xe = Waveform.frameToX(lp[1], wave.frames, w)
                                        drawRect(loopColor.copy(alpha = 0.14f), Offset(xs, 0f), Size((xe - xs).coerceAtLeast(0f), h))
                                        drawLine(loopColor, Offset(xs, 0f), Offset(xs, h), 2.dp.toPx())
                                        drawLine(loopColor, Offset(xe, 0f), Offset(xe, h), 2.dp.toPx())
                                        drawCircle(loopColor, 4.dp.toPx(), Offset(xs, 8.dp.toPx()))
                                        drawCircle(loopColor, 4.dp.toPx(), Offset(xe, 8.dp.toPx()))
                                    }
                                    val cs = dragCuts ?: selSlot.cuts
                                    if (cs != null) {
                                        for ((k, f) in cs.withIndex()) {
                                            val x = Waveform.cutToX(f, w)
                                            if (k == 0) {
                                                drawLine(cutColor, Offset(0f, 0f), Offset(0f, h), 1.5.dp.toPx())
                                                continue
                                            }
                                            drawLine(cutColor, Offset(x, 0f), Offset(x, h), 2.dp.toPx(), cap = StrokeCap.Round)
                                            drawCircle(cutColor, 4.dp.toPx(), Offset(x, 8.dp.toPx()))
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val lastCut = selSlot.cuts?.lastOrNull() ?: 0
                                    OutlinedButton(onClick = {
                                        vm.assistant.draftAddCut(selIdx, lastCut + (65536 - lastCut) / 2)
                                    }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Добавить срез", style = MaterialTheme.typography.labelSmall) }
                                    OutlinedButton(onClick = {
                                        val cs = selSlot.cuts
                                        if (cs != null && cs.size >= 2) vm.assistant.draftRemoveCut(selIdx, cs.size - 1)
                                    }, enabled = (selSlot.cuts?.size ?: 0) >= 2, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Удалить срез", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                            Text("Loop / bars", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    eLoopStart, { eLoopStart = it.filter { c -> c.isDigit() }.take(9) },
                                    Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                                    label = { Text("Loop старт ($framesHint)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                                OutlinedTextField(
                                    eLoopEnd, { eLoopEnd = it.filter { c -> c.isDigit() }.take(9) },
                                    Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                                    label = { Text("Loop конец") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = {
                                    val n = selSlot.srcFrames ?: selSlot.original?.n?.toLong() ?: 0L
                                    if (n > 0) { eLoopStart = "0"; eLoopEnd = n.toString() }
                                }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Loop = весь сэмпл", style = MaterialTheme.typography.labelSmall) }
                                OutlinedButton(onClick = { eLoopStart = ""; eLoopEnd = "" }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Без loop", style = MaterialTheme.typography.labelSmall) }
                            }
                            OutlinedTextField(
                                eCuts, { eCuts = it.filter { c -> c.isDigit() || c == ',' }.take(120) },
                                Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                                label = { Text("Slices / cuts (точки через запятую, 2..${Bank.CUT_MAX}, первая 0)") },
                                supportingText = { Text("пусто = без нарезки; пример: 0,12000,25000") },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Ровные срезы:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                for (n in listOf(4, 8, 16)) {
                                    OutlinedButton(
                                        onClick = { vm.assistant.draftEvenCuts(selIdx, n) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) { Text("$n", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                        eErr?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = {
                                val rootV = if (wt) null else eRoot.trim().toIntOrNull()
                                val barsV = if (wt) null else eBars.trim().toIntOrNull()
                                val ls = eLoopStart.trim()
                                val le = eLoopEnd.trim()
                                val loopArr: IntArray? = if (wt) null else when {
                                    ls.isEmpty() && le.isEmpty() -> IntArray(0)
                                    else -> intArrayOf(ls.toIntOrNull() ?: -1, le.toIntOrNull() ?: -1)
                                }
                                val cutsArr: IntArray? = if (wt) null else if (eCuts.isBlank()) IntArray(0) else eCuts.split(',').map { p -> p.trim().toIntOrNull() ?: -1 }.toIntArray()
                                when {
                                    !wt && rootV == null -> eErr = "Root должен быть числом 0..127"
                                    !wt && barsV == null -> eErr = "Bars должно быть числом 0..${Bank.BARS_MAX}"
                                    loopArr != null && loopArr.size == 2 && (loopArr[0] < 0 || loopArr[1] < 0) -> eErr = "Loop: оба поля должны быть числами в сэмплах"
                                    cutsArr != null && cutsArr.any { it < 0 } -> eErr = "Slices: все точки должны быть числами"
                                    else -> {
                                        eErr = null
                                        vm.assistant.draftPatch(
                                            selIdx,
                                            name = if (eName != selSlot.name) eName else null,
                                            root = if (rootSet) rootV else null, bars = barsV, rate = if (wt) null else eRate,
                                            loop = loopArr, cuts = cutsArr,
                                        )
                                    }
                                }
                            }) { Text("Применить поля") }
                            OutlinedButton(onClick = { vm.assistant.draftSelect(null) }) { Text("Скрыть") }
                        }
                        Text(
                            "Правки идут только в черновик: банк на FM-1 не меняется до «Записать на FM-1» и подтверждения.",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // ---- tinygroove generator ----
        Text("Генератор tinygroove (16 пэдов → пак → банк)", style = MaterialTheme.typography.titleSmall)
        // Model status + download (same on-demand model as Settings → Assistant)
        Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val dot = if (st.modelReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dot))
                    Text(
                        if (st.modelReady) "Модель tinygroove готова (${TinyGrooveManifest.SIZE_LABEL}, офлайн)"
                        else "Модель tinygroove не скачана (${TinyGrooveManifest.SIZE_LABEL})",
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                    )
                    if (st.modelReady) {
                        OutlinedButton(onClick = { vm.assistant.checkModel() }, enabled = !st.modelBusy) { Text("Проверить модель") }
                    } else {
                        Button(onClick = { vm.assistant.downloadModel() }, enabled = !st.modelBusy) {
                            Text(if (st.modelBusy) "Загрузка…" else "Скачать tinygroove")
                        }
                        if (st.modelBusy) OutlinedButton(onClick = { vm.assistant.cancelModelDownload() }) { Text("Отмена") }
                    }
                }
                if (st.modelBusy || st.modelMessage != null || st.modelError != null) {
                    Text(
                        st.modelError ?: st.modelMessage ?: "Загрузка…",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (st.modelError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 4x4 pad grid (newest pad of each category)
        for (row in PACK_LAYOUT.chunked(4)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (cat in row) {
                    val pad = st.packPads.lastOrNull { it.category == cat }
                    val isSel = selectedPad == cat
                    val busy = st.packBusy && st.packCurrent == cat
                    val playing = st.packPlaying == cat
                    Surface(
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp).clickable { selectedPad = cat },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = if (isSel) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                    ) {
                        Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                val led = when {
                                    busy -> MaterialTheme.colorScheme.tertiary
                                    pad?.ok == true -> MaterialTheme.colorScheme.primary
                                    pad?.ok == false -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.outline
                                }
                                Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(led))
                                Icon(padIcon(cat), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(nicePad(cat), style = MaterialTheme.typography.labelSmall, maxLines = 1, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            Text(
                                when {
                                    busy -> "…"
                                    pad == null -> "—"
                                    pad.ok -> "OK"
                                    else -> "ошибка"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (pad?.ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            OutlinedButton(
                                onClick = { vm.assistant.playPackPad(cat) },
                                enabled = pad?.ok == true,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp),
                            ) {
                                Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Стоп" else "Играть", Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            Text("Выбран: ${nicePad(selectedPad)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = {
                    val seed = seedText.trim().toLongOrNull()
                    if (seed == null) localError = "Seed должен быть целым числом (например 12345)"
                    else {
                        localError = null
                        vm.assistant.generatePack(seed, listOf(selectedPad), buildPackTags(genre, source, prompt), decay, brightness, pitch)
                    }
                },
                enabled = !st.packBusy,
            ) { Text("Перегенерировать пэд") }
        }
        localError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }

        PickRow("Жанр (genre)", "любой жанр", genres, genre) { genre = it }
        PickRow("Источник (source / machine)", "любой источник", sources, source) { source = it }
        OutlinedTextField(
            prompt, { prompt = it },
            Modifier.fillMaxWidth().padding(top = 4.dp),
            singleLine = true, shape = RoundedCornerShape(16.dp),
            label = { Text("Теги / описание (необязательно)") },
            supportingText = { Text("Слова из словаря tinygroove: 909, techno, microhouse, tight, dry, deep house...") },
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                seedText, { seedText = it.filter { c -> c.isDigit() || c == '-' }.take(12) },
                Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text("Seed") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedButton(onClick = { seedText = Random.nextInt(1, 999_999).toString() }) { Text("Случайный seed") }
        }
        KnobSlider("Decay (length)", decay) { decay = it }
        KnobSlider("Brightness (tone)", brightness) { brightness = it }
        KnobSlider("Pitch", pitch) { pitch = it }
        OutlinedButton(onClick = { decay = 0.5f; brightness = 0.5f; pitch = 0.5f }) { Text("Сбросить контролы (0.5)") }

        Button(
            onClick = {
                val seed = seedText.trim().toLongOrNull()
                if (seed == null) localError = "Seed должен быть целым числом (например 12345)"
                else {
                    localError = null
                    vm.assistant.generatePack(seed, TinyGrooveCatalog.CATEGORIES, buildPackTags(genre, source, prompt), decay, brightness, pitch)
                }
            },
            enabled = !st.packBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) { Text(if (st.packBusy) "Генерация…" else "Сгенерировать пак") }
        Text(
            "Новая генерация ДОПИСЫВАЕТ 16 пэдов к списку пака (несколько генераций = 32 сэмпла); файлы pack_*.wav не удаляются и не перезаписываются.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
        )

        if (st.packBusy) {
            val total = st.packTotal.coerceAtLeast(1)
            LinearProgressIndicator(
                progress = { (st.packDone.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
        if (st.packBusy || st.packPaused) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val pad = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                if (st.packBusy && !st.packPaused) {
                    OutlinedButton(onClick = { vm.assistant.pausePack() }, contentPadding = pad) { Text("Пауза", style = MaterialTheme.typography.labelSmall) }
                } else {
                    Button(onClick = { vm.assistant.resumePack() }, contentPadding = pad) {
                        Text("Продолжить (${st.packDone} из ${st.packTotal})", style = MaterialTheme.typography.labelSmall)
                    }
                }
                OutlinedButton(onClick = { vm.assistant.cancelPack() }, contentPadding = pad) { Text("Отмена", style = MaterialTheme.typography.labelSmall) }
            }
        }
        st.packMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
        st.packError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        // ---- pack list (accumulating; can reorder / remove / clear / play) ----
        if (st.packPads.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) {
                Text(
                    "Пак: ${okPads.size}/${st.packPads.size} сэмплов · ${packBytes / 1024} КБ",
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { vm.assistant.clearPack() },
                    enabled = !st.packBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text("Очистить пак", style = MaterialTheme.typography.labelSmall) }
            }
            Text(
                if (okPads.size > Bank.BANK_N) "В паке ${okPads.size} сэмплов — больше лимита банка (32 своих слота): apply вернёт честную ошибку лимита. Удали лишние из пака."
                else "Порядок списка = порядок слотов при применении. В паке можно оставить до ${Bank.BANK_N} сэмплов.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for ((i, p) in st.packPads.withIndex()) {
                val playing = st.packPlayingFile == p.file && p.file != null
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${i + 1}.", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    IconButton({ p.file?.let { vm.assistant.playPackFile(it) } }, Modifier.size(28.dp), enabled = p.ok && p.file != null) {
                        Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Стоп" else "Играть", Modifier.size(16.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${nicePad(p.category)} · ${p.file ?: "—"}",
                            style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, maxLines = 1,
                            color = if (p.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        )
                        Text(
                            if (p.ok) "${p.sizeBytes} B" else (p.error ?: "ошибка"),
                            style = MaterialTheme.typography.labelSmall, color = if (p.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, maxLines = 1,
                        )
                    }
                    IconButton({ vm.assistant.movePackPad(i, -1) }, Modifier.size(28.dp), enabled = i > 0) { Icon(Icons.Rounded.ArrowUpward, "Вверх", Modifier.size(16.dp)) }
                    IconButton({ vm.assistant.movePackPad(i, +1) }, Modifier.size(28.dp), enabled = i < st.packPads.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Вниз", Modifier.size(16.dp)) }
                    IconButton({ vm.assistant.removePackPad(i) }, Modifier.size(28.dp), enabled = !st.packBusy) { Icon(Icons.Rounded.Close, "Убрать из пака", Modifier.size(16.dp)) }
                }
                // Stage 3D: loop/slices editor for a generated pad (library-backed).
                if (p.padId != null) {
                    val libPad = st.libraryPads.firstOrNull { it.id == p.padId }
                    Row(Modifier.fillMaxWidth().padding(start = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { vm.assistant.packEditToggle(p.padId) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            enabled = libPad != null,
                        ) { Text(if (st.packEditPadId == p.padId) "Скрыть loop/slices" else "Loop/slices", style = MaterialTheme.typography.labelSmall) }
                        if (libPad != null) {
                            val meta = buildString {
                                append(if (libPad.loop != null) "loop ${libPad.loopStart}..${libPad.loopEnd}" else "loop нет")
                                if (libPad.slices.size >= 2) append(" · слайсов ${libPad.slices.size - 1}")
                            }
                            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                    if (libPad != null && st.packEditPadId == p.padId) {
                        PackPadEditor(pad = libPad, playing = st.packSlicePlaying, assistant = vm.assistant)
                    }
                }
            }
        }

        // ---- Stage 3E: local library of generated pads/kits (JSON + WAV, survives restarts) ----
        if (st.libraryPads.isNotEmpty() || st.libraryKits.isNotEmpty()) {
            Text(
                "Библиотека: ${st.libraryPads.size} падов, ${st.libraryKits.size} китов",
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "Пады с моделью, seed, loop и слайсами сохраняются в filesDir/generated — переживают перезапуск.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (st.libraryPads.isNotEmpty()) {
                OutlinedButton(
                    onClick = { vm.assistant.packFromLibrary(16) },
                    enabled = !st.packBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) { Text("В пак из библиотеки (последние 16)", style = MaterialTheme.typography.labelSmall) }
            }
            for (k in st.libraryKits.takeLast(5).reversed()) {
                Text(
                    "· ${k.summary()}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // ---- pack policy + apply to draft ----
        Text("Применить пак к банку (в черновик)", style = MaterialTheme.typography.titleSmall)
        for (p in PackPolicy.entries) {
            Row(Modifier.fillMaxWidth().clickable { vm.assistant.setPackPolicy(p) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = st.packPolicy == p, onClick = { vm.assistant.setPackPolicy(p) })
                Column(Modifier.weight(1f)) {
                    Text(policyLabel(p), style = MaterialTheme.typography.labelLarge)
                    Text(
                        when (p) {
                            PackPolicy.APPEND -> "Новые слоты дописываются в конец банка; существующие слоты и их номера не меняются."
                            PackPolicy.REPLACE_SELECTED -> "Отмеченные чекбоксами ячейки (${st.draftMarked.size}) заменяются сэмплами пака по порядку; лишние сэмплы пака дописываются в конец."
                            PackPolicy.REPLACE_ALL -> "Банк перезаписывается целиком этим паком: все текущие слоты (включая factory) удаляются, слоты перенумеруются."
                        },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        // Stage 3B: explicit diff before commit (what the chosen policy will do to the draft).
        vm.assistant.packDiffText()?.let { diff ->
            Text(
                diff, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
        Button(
            onClick = {
                if (st.packPolicy == PackPolicy.REPLACE_ALL) confirmReplaceAll = true else vm.assistant.applyPackToDraft()
            },
            enabled = okPads.isNotEmpty() && draft != null && !st.packBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        ) { Text("Применить пак к драфту (${policyLabel(st.packPolicy)})") }
        if (draft == null) Text("Сначала «Прочитать банк»", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (okPads.isEmpty()) Text("Сначала сгенерируй пак", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        // ---- write to FM-1: plan → confirm → commit ----
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Запись банка на FM-1", style = MaterialTheme.typography.titleSmall)
        val canWrite = caps.canWriteBank && draft != null && sum != null && sum.changed && sum.tooLong == null && !st.bankLoading && !(st.bankUpload?.active ?: false)
        Text(
            when {
                draft == null -> "Сначала прочитай банк с FM-1."
                sum == null -> "Пересчёт черновика…"
                sum.tooLong != null -> "Драфт не помещается в банк: устрани проблему выше — запись недоступна."
                !sum.changed -> "Нет изменений — записывать нечего."
                else -> "Будут пересобраны и записаны все слоты банка (${sum.slotCount}: своих ${sum.userCount}/${Bank.BANK_N}, factory ${sum.factoryCount})."
            },
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { vm.assistant.prepareDraftPlan() },
            enabled = canWrite && st.bankPlanPending == null,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        ) { Text(if (st.bankLoading) "Подготовка плана…" else "Записать на FM-1") }
        if (!caps.canWriteBank) Text(
            "Запись банка: ${caps.usbReason ?: DeviceMatcher.NEED_LOOM8} (черновик сохраняется на телефоне)",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
        )

        st.bankPlanPending?.let { plan ->
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("План записи банка (ничего не записано)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Слотов: ${plan.samples} (своих ${plan.userSamples}/${Bank.BANK_N}, factory ${plan.factorySamples}) · данные ${plan.dataBytes / 1024} КБ, свободно ${plan.freeBytes / 1024} КБ · rate ${plan.chosenRate} Гц",
                        style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "⚠ Запись пересобирает банк FM-1 целиком: все слоты стираются и заливаются заново; обрыв/выключение может оставить банк невалидным или пустым.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                    )
                    if (plan.diff.removed.isNotEmpty() || plan.diff.moved.isNotEmpty()) {
                        Text(
                            "перестановка/удаление перенумерует user-слоты: новые номера могут не совпасть со старыми (${plan.diff.moved.size} пер., ${plan.diff.removed.size} удал.).",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                    for (r in plan.diff.replaced) Text("~ ${r.oldName} → ${r.newName}${if (r.wasFactory) " (factory теряется)" else ""}", style = MaterialTheme.typography.labelSmall)
                    for (r in plan.diff.removed) Text("− ${r.name}${if (r.factory) " (factory)" else ""}", style = MaterialTheme.typography.labelSmall)
                    for (m in plan.diff.moved) Text("↕ ${m.name}: ${m.from + 1} → ${m.to + 1}", style = MaterialTheme.typography.labelSmall)
                    for (w in plan.warnings) Text("⚠ $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { vm.assistant.confirmDraftPlan() },
                            enabled = !st.bankLoading && !(st.bankUpload?.active ?: false),
                        ) { Text("Подтвердить запись") }
                        OutlinedButton(onClick = { vm.assistant.cancelDraftPlan() }, enabled = !st.bankLoading) { Text("Отмена") }
                    }
                }
            }
        }

        // ---- Make a kit: own kit K1..K8 (kitdata.json + KIT_NAMES/KIT_GET/KIT_PUT; kit.js) ----
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Make a kit (свой кит K1..K8)", style = MaterialTheme.typography.titleSmall)
        Text(
            "Каждой из 11 чёрных клавиш — drum-модель, factory-сэмпл (17 имён: 13 factory + 4 breaks) или сэмпл из текущего банка " +
                "(user 1… = nfact 17 + номер среди своих не-wavetable). Остальное (огибающие, фильтр, уровень) — от стартового кита.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (draft == null) {
            Text(
                "Сначала прочитай банк с FM-1 («Прочитать банк»): кит сохраняется на FM-1 и ссылается на сэмплы банка.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            val kl = st.kitLayout
            if (kl == null) {
                Button(
                    onClick = { vm.assistant.kitRefresh() },
                    enabled = !st.kitBusy && st.device.connected,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) { Text(if (st.kitBusy) "Чтение китов…" else "Загрузить киты (KIT_NAMES)") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    OutlinedButton(onClick = { vm.assistant.kitRefresh() }, enabled = !st.kitBusy) { Text("Обновить киты") }
                    Text(
                        "K1..K8: " + st.kitNames.withIndex().joinToString(" · ") { (i, n) -> "K${i + 1} ${n.ifEmpty { "—" }}" },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Start from: LOOM-8's 11 factory kits + user kits on the FM-1
                val fromOptions: List<Pair<String, String>> =
                    kl.kits.mapIndexed { i, kt -> "f$i" to "LOOM-8: ${kt.name}" } +
                        st.kitNames.mapIndexedNotNull { i, n -> if (n.isNotEmpty()) "u$i" to "K${i + 1}: $n" else null }
                KitPicker(
                    label = "Start from (стартовый кит)",
                    value = st.kitBaseId,
                    options = fromOptions,
                    enabled = !st.kitBusy,
                    onPick = { vm.assistant.kitSetFrom(it) },
                )
                OutlinedTextField(
                    value = st.kitName,
                    onValueChange = { vm.assistant.kitSetName(it) },
                    label = { Text("Имя кита (ASCII, ≤11)") },
                    singleLine = true,
                    enabled = !st.kitBusy,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                // 11 black keys: model / LOOM-8's sounds / user sample of the current draft
                val keyOpts = kl.keys
                for (k in 0 until kl.keyCount) {
                    val ch = st.kitKeys.getOrNull(k)
                    val hint = vm.assistant.kitKeyHint(k)
                    val options = ArrayList<Pair<String, String>>()
                    for (m in kl.models.indices) if (m != kl.sampleModel) options.add("m$m" to kl.models[m].name)
                    for (s in kl.samples.indices) options.add("f$s" to kl.samples[s])
                    val slotList = draft.slots
                    for (i in slotList.indices) {
                        val sl = slotList[i]
                        if (sl.isFactory || sl.isWavetable) continue
                        val pos = KitMaker.ownSlots(slotList).indexOf(i)
                        if (pos < 0) continue
                        options.add("u$i" to "user ${pos + 1}: ${sl.name}")
                    }
                    val curValue = when (ch?.kind) {
                        KitKeyChoice.Kind.MODEL -> "m${ch.model}"
                        KitKeyChoice.Kind.FACTORY -> "f${ch.factory}"
                        KitKeyChoice.Kind.USER -> slotList.indexOfFirst { it.identity == ch.slotId }.takeIf { it >= 0 }?.let { "u$it" } ?: "lost"
                        KitKeyChoice.Kind.LOST -> "lost"
                        null -> ""
                    }
                    if (curValue == "lost") options.add("lost" to "(сэмпла нет в списке)")
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        KitPicker(
                            label = "Клавиша ${k + 1}: ${keyOpts.getOrElse(k) { "" }}${if (k in st.kitChanged) " • изменена" else ""}",
                            value = curValue,
                            options = options,
                            enabled = !st.kitBusy,
                            onPick = { v ->
                                val n = v.drop(1).toIntOrNull()
                                if (v.startsWith("m") && n != null) vm.assistant.kitSetKeyModel(k, n)
                                else if (v.startsWith("f") && n != null) vm.assistant.kitSetKeyFactory(k, n)
                                else if (v.startsWith("u") && n != null) vm.assistant.kitSetKeyUser(k, n)
                            },
                        )
                        if (hint.first.isNotEmpty()) {
                            Text(
                                hint.first,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hint.second) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                // Save to K1..K8
                val slotOptions = st.kitNames.mapIndexed { i, n ->
                    i.toString() to "K${i + 1}${if (n.isNotEmpty()) " (заменит $n)" else " (пустой)"}"
                }
                KitPicker(
                    label = "On the FM-1, save to (K1..K8)",
                    value = st.kitSlot.toString(),
                    options = slotOptions,
                    enabled = !st.kitBusy,
                    onPick = { v -> v.toIntOrNull()?.let { vm.assistant.kitSetSlot(it) } },
                )
                if (draft.changed) {
                    Text(
                        "Изменения банка будут записаны ПЕРВЫМИ (commit банка), затем KIT_PUT: номера user-сэмплов пересчитаются по новому порядку банка.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                // Stage 3A: «Сгенерировать кит» — 11 tinygroove pads → draft → 11 keys → KIT_PUT.
                var kitSeedText by remember { mutableStateOf("1") }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = kitSeedText, onValueChange = { kitSeedText = it.filter { c -> c.isDigit() || c == '-' }.take(9) },
                        modifier = Modifier.width(110.dp), singleLine = true, label = { Text("seed") },
                    )
                    OutlinedButton(
                        onClick = { vm.assistant.generateKit(kitSeedText.toLongOrNull() ?: 1L) },
                        enabled = !st.packBusy && !st.kitBusy && st.draft != null,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("Сгенерировать кит (11 падов)", style = MaterialTheme.typography.labelSmall) }
                }
                st.kitPipelineMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                Button(
                    onClick = { vm.assistant.kitSave() },
                    enabled = caps.canWriteKit && !st.kitBusy && st.kitBase != null && !(st.bankUpload?.active ?: false),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) { Text(if (st.kitBusy) "Сохранение кита…" else "Сохранить кит") }
                if (!caps.canWriteKit) Text(
                    "Сохранение кита: ${caps.usbReason ?: DeviceMatcher.NEED_LOOM8}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                )
                st.kitMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                st.kitError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                st.kitReadback?.let { Text("Readback: $it", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace) }
            }
            if (st.kitBusy && kl == null) {
                Text("Чтение китов…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            st.kitError?.takeIf { kl == null }?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        }

        Spacer(Modifier.height(24.dp))
    }

    // ---- dialog: replace slot (SAF WAV or a file from the generated pack) ----
    val rf = replaceFor?.let { idx -> draft?.slots?.getOrNull(idx)?.let { idx to it } }
    if (rf != null) {
        val (idx, slot) = rf
        AlertDialog(
            onDismissRequest = { replaceFor = null },
            title = { Text("Replace: ${slot.name}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (slot.isFactory)
                        Text("⚠ factory-слот: замена безвозвратно теряет factory-сэмпл, слот станет своим.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    if (slot.isWavetable)
                        Text("wavetable-слот: замена не поддерживается (редактор вернёт ошибку).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = {
                            pendingReplace = idx
                            pendingFactory = slot.isFactory
                            replaceFor = null
                            pickWav.launch(arrayOf("audio/*", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Выбрать WAV-файл (SAF)") }
                    Text("Или заменить файлом из пака:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (st.packPads.isEmpty()) Text("Пак пуст — сгенерируй пак ниже.", style = MaterialTheme.typography.labelSmall)
                    for (p in st.packPads) {
                        val f = p.file
                        if (p.ok && f != null) {
                            OutlinedButton(
                                onClick = {
                                    vm.assistant.draftReplaceFile(idx, f, allowFactory = slot.isFactory)
                                    replaceFor = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("${nicePad(p.category)} · $f", maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ replaceFor = null }) { Text("Закрыть") } },
        )
    }

    // ---- dialog: confirm heavy policy REPLACE_ALL ----
    if (confirmReplaceAll && draft != null) {
        AlertDialog(
            onDismissRequest = { confirmReplaceAll = false },
            title = { Text("Заменить весь банк этим паком?") },
            text = {
                Text(
                    "Черновик банка будет пересобран целиком из ${okPads.size} сэмплов пака: все ${draft.slots.size} текущих слотов " +
                        "(включая factory/wavetable) удалятся, user-слоты получат новые номера 0..${okPads.size - 1}.\n\n" +
                        "Это правка черновика: на FM-1 ничего не записывается до «Записать на FM-1» и подтверждения.",
                )
            },
            confirmButton = {
                Button({ confirmReplaceAll = false; vm.assistant.applyPackToDraft() }) { Text("Заменить") }
            },
            dismissButton = { TextButton({ confirmReplaceAll = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun BankUploadProgress(u: BankUploadState) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            "Загрузка банка: ${u.planId} · ${u.stage}" + if (u.total > 0) " (${u.done}/${u.total})" else "",
            style = MaterialTheme.typography.labelSmall,
            color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (u.active) {
            if (u.total > 0) LinearProgressIndicator(progress = { (u.done.toFloat() / u.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text(
                if (u.stage == "done") "загрузка завершена" else "загрузка не завершена; банк мог остаться невалидным/пустым",
                style = MaterialTheme.typography.labelSmall,
                color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Dropdown picker of the «Make a kit» block: options are (id, label) pairs kept in manager state, not here. */
@Composable
private fun KitPicker(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    enabled: Boolean = true,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == value }?.second ?: value
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(
                onClick = { open = true },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text(current.ifEmpty { "—" }, maxLines = 1, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
                for ((id, text) in options) {
                    DropdownMenuItem(
                        text = { Text(text, style = MaterialTheme.typography.labelMedium) },
                        onClick = { open = false; onPick(id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PickRow(label: String, anyText: String, options: List<String>, value: String?, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(value ?: anyText, maxLines = 1, modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(anyText) }, onClick = { open = false; onPick(null) })
                for (o in options) {
                    DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(o) })
                }
            }
        }
    }
}

@Composable
private fun KnobSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(String.format(Locale.US, "%.2f", value), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = 0f..1f, modifier = Modifier.fillMaxWidth())
    }
}