@file:OptIn(ExperimentalMaterial3Api::class)

package com.toonvank.crate

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fm1.core.Bank
import fm1.core.TinyGrooveCatalog
import fm1.core.TinyGrooveManifest
import fm1.core.TinyGroovePromptParser
import kotlin.random.Random

/** Official demo pad layout: 4 rows x 4 pads. */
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

/**
 * «Генератор драм-пака» — official tinygroove demo style: 4×4 grid of the 16 drum categories,
 * global controls (genre / source / tags / seed / decay / brightness / pitch), per-pad Play/Stop
 * preview (AudioTrack), pack regeneration and upload of the pack to the FM-1 sample bank through
 * the existing staged-inbox → bank plan → commit pipeline.
 */
@Composable
fun DrumPackScreen(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val scroll = rememberScrollState()
    var genre by remember { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf("") }
    var seedText by remember { mutableStateOf(Random.nextInt(1, 999_999).toString()) }
    var decay by remember { mutableStateOf(0.5f) }
    var brightness by remember { mutableStateOf(0.5f) }
    var pitch by remember { mutableStateOf(0.5f) }
    var selected by remember { mutableStateOf("kick") }
    var localError by remember { mutableStateOf<String?>(null) }
    val genres = remember { TinyGrooveCatalog.TAGS.filter { it.startsWith("genre:") }.map { it.removePrefix("genre:") } }
    val sources = remember { TinyGrooveCatalog.TAGS.filter { it.startsWith("source:") }.map { it.removePrefix("source:") } }

    val launched = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!launched.value) { launched.value = true; vm.assistant.refreshStaged() } }

    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 8.dp)) {
        // Top bar
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton({ vm.back() }) { Icon(Icons.Rounded.ArrowBack, "Назад") }
            Column(Modifier.weight(1f)) {
                Text("Генератор драм-пака", style = MaterialTheme.typography.titleLarge)
                Text("tinygroove TG-16 · локально на телефоне", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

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

        // 4x4 pad grid
        Text("16 пэдов", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
        for (row in PACK_LAYOUT.chunked(4)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (cat in row) {
                    val pad = st.packPads.firstOrNull { it.category == cat }
                    val isSel = selected == cat
                    val busy = st.packBusy && st.packCurrent == cat
                    val playing = st.packPlaying == cat
                    Surface(
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp).clickable { selected = cat },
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
            Text("Выбран: ${nicePad(selected)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = {
                    val seed = seedText.trim().toLongOrNull()
                    if (seed == null) localError = "Seed должен быть целым числом (например 12345)"
                    else {
                        localError = null
                        vm.assistant.generatePack(seed, listOf(selected), buildPackTags(genre, source, prompt), decay, brightness, pitch)
                    }
                },
                enabled = !st.packBusy,
            ) { Text("Перегенерировать пэд") }
        }
        localError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // Controls
        Text("Контролы пака", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { decay = 0.5f; brightness = 0.5f; pitch = 0.5f }) { Text("Сбросить контролы (0.5)") }
        }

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

        if (st.packBusy) {
            val total = st.packTotal.coerceAtLeast(1)
            LinearProgressIndicator(
                progress = { (st.packDone.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
        st.packMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
        st.packError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        // Pack summary + FM-1 upload
        val okPads = st.packPads.filter { it.ok }
        val packBytes = okPads.sumOf { it.sizeBytes }
        Text("Загрузка пака на FM-1", style = MaterialTheme.typography.titleSmall)
        Text(
            if (st.packPads.isEmpty()) "Пак ещё не сгенерирован: нажми «Сгенерировать пак»."
            else "Пак: ${okPads.size}/${st.packPads.size} сэмплов · ${packBytes / 1024} КБ (WAV 22.05 кГц mono в Samples inbox, seed ${st.packSeed}).",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            if (st.device.connected) "FM-1 подключён${if (st.device.name.isNotBlank()) " · ${st.device.name}" else ""}"
            else "FM-1 не подключён: подключи по USB (кнопка Connect в Assistant или на вкладке FM-1).",
            style = MaterialTheme.typography.labelSmall,
            color = if (st.device.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Button(
            onClick = { vm.assistant.preparePackUpload() },
            enabled = okPads.isNotEmpty() && !st.packUploadBusy && !st.packBusy && !(st.bankUpload?.active ?: false),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        ) { Text(if (st.packUploadBusy) "Подготовка плана…" else "Загрузить пак на FM-1") }
        st.packUploadMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
        st.packUploadError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        st.packPlan?.let { plan ->
            Surface(Modifier.fillMaxWidth().padding(top = 4.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("План банка (ничего не записано)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Слотов: ${plan.samples} (своих ${plan.userSamples}/${Bank.BANK_N}, factory ${plan.factorySamples}) · " +
                            "данные ${plan.dataBytes / 1024} КБ, свободно ${plan.freeBytes / 1024} КБ · rate ${plan.chosenRate} Гц",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    val added = plan.entries.filterNot { it in plan.existingEntries }
                    Text(
                        "Будет перезаписан весь банк FM-1: существующие слоты (${plan.existingEntries.size}) сохраняются" +
                            if (plan.existingEntries.isNotEmpty()) ": ${plan.existingEntries.joinToString(", ")}" else " (банк пуст)",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Добавляются (${added.size}): ${added.joinToString(", ")}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for (w in plan.warnings) {
                        Text("⚠ $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { vm.assistant.confirmPackUpload() },
                            enabled = !st.packUploadBusy && !(st.bankUpload?.active ?: false),
                        ) { Text("Записать банк на FM-1") }
                        OutlinedButton(onClick = { vm.assistant.cancelPackPlan() }, enabled = !st.packUploadBusy) { Text("Отмена") }
                    }
                }
            }
        }

        st.bankUpload?.let { u ->
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Загрузка банка: ${u.planId} · ${u.stage}" + if (u.total > 0) " (${u.done}/${u.total})" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (u.active) {
                    if (u.total > 0) {
                        LinearProgressIndicator(progress = { (u.done.toFloat() / u.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text(
                        if (u.stage == "done") "загрузка завершена" else "загрузка не завершена; банк мог остаться невалидным/пустым",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Pad file list preview
        if (st.packPads.isNotEmpty()) {
            Text("Файлы пака в Samples inbox", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            for (p in st.packPads) {
                Text(
                    "${p.file ?: "—"} · ${nicePad(p.category)} · " + (if (p.ok) "${p.sizeBytes} B" else (p.error ?: "ошибка")),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (p.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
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
            Text(String.format("%.2f", value), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = 0f..1f, modifier = Modifier.fillMaxWidth())
    }
}