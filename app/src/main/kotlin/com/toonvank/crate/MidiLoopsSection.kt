package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import fm1.core.MidiLoop
import fm1.core.MidiLoopCatalog
import fm1.core.MidiLoopOps
import fm1.core.MidiLoopModels

/**
 * «Лупы (MIDI)» — on-device MIDI loops with ONLY manual model choice (Drums Edge or MidiMus-GPT v2).
 * No auto-selection, no benchmark/latency ranking: the user taps a model card, sets parameters
 * the model actually understands, generates in the background (progress + cancel), previews the
 * piano roll with local playback, keeps loops in the local library (JSON + .mid), exports/imports
 * .mid, and plays the loop on the FM-1 over raw MIDI (loop until stopped).
 */
@Composable
fun MidiLoopsSection(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val mgr = vm.assistant

    // Manual selection only: nothing pre-selected, nothing inferred.
    var selectedModel by remember { mutableStateOf<String?>(null) }
    var bars by remember { mutableStateOf(4) }
    var bpmText by remember { mutableStateOf("120") }
    var keyText by remember { mutableStateOf("C") }
    var scaleText by remember { mutableStateOf("minor") }
    var styleText by remember { mutableStateOf("funk") }
    var promptText by remember { mutableStateOf("") }
    var instrumentText by remember { mutableStateOf("piano") }
    var noteCountText by remember { mutableStateOf("24") }
    var seedText by remember { mutableStateOf("42") }
    var onFmChannel by remember { mutableStateOf(13) }
    var nameText by remember { mutableStateOf("") }
    var tagsText by remember { mutableStateOf("") }
    var previewLoop by remember { mutableStateOf(false) }

    val caps = selectedModel?.let { MidiLoopCatalog.capabilities(it) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/midi")) { uri ->
        val cur = mgr.state.value.midiLoopCurrent
        if (uri != null && cur != null) mgr.exportMidiLoopToUri(cur.id, uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) mgr.importMidiLoopFromUri(uri)
    }

    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Лупы (MIDI)", style = MaterialTheme.typography.titleSmall)
        Text(
            "Генерация MIDI-лупов на телефоне. Модель выбираешь вручную — ничего не подбирается автоматически. " +
                "Drums Edge — драм-луп (модель в APK), MidiMus-GPT v2 — мелодия и бас по промпту (ONNX 48 МБ скачивается по требованию, не в APK). " +
                "Одинаковый seed и параметры → одинаковый MIDI. В памяти держится одна модель: сессия ONNX закрывается сразу после генерации.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ---- Manual model list ----
        Text("Модель (выбери вручную)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (card in MidiLoopCatalog.CARDS) {
                val selected = selectedModel == card.id
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth().clickable { selectedModel = card.id },
                ) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Top) {
                        RadioButton(selected = selected, onClick = { selectedModel = card.id })
                        Column(Modifier.weight(1f)) {
                            Text(card.title, style = MaterialTheme.typography.titleSmall)
                            Text(card.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val sizeLabel = if (card.sizeBytes >= 1_000_000) String.format("%.1f МБ", card.sizeBytes / 1_048_576.0) else "${card.sizeBytes / 1024} КБ"
                            val status = when (card.id) {
                                MidiLoopModels.DRUMS_EDGE -> "в APK · $sizeLabel · офлайн"
                                else -> when {
                                    st.midiMusModelBusy -> "загрузка…"
                                    st.midiMusModelReady -> "скачана на устройство · $sizeLabel · офлайн"
                                    else -> "не скачана · $sizeLabel · нужна загрузка"
                                }
                            }
                            Text("Статус: $status", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            if (card.sha256.isNotBlank() && card.id == MidiLoopModels.MIDIMUS_V2) {
                                Text("SHA-256 (проверяется при загрузке): ${card.sha256.take(16)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                            }
                            if (card.id == MidiLoopModels.MIDIMUS_V2) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                                    Button(
                                        onClick = { mgr.downloadMidiMusModel() },
                                        enabled = !st.midiMusModelBusy && !st.midiMusModelReady,
                                    ) { Text(if (st.midiMusModelReady) "Скачана" else "Скачать 48 МБ", style = MaterialTheme.typography.labelSmall) }
                                    if (st.midiMusModelBusy) {
                                        OutlinedButton(onClick = { mgr.cancelMidiMusModelDownload() }) { Text("Отмена", style = MaterialTheme.typography.labelSmall) }
                                    }
                                    OutlinedButton(onClick = { mgr.checkMidiMusModel() }, enabled = !st.midiMusModelBusy) { Text("Проверить", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (st.midiMusModelBusy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        st.midiMusModelMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
        st.midiMusModelError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        // ---- Parameters of the selected model ----
        if (caps == null) {
            Text("Выбери модель выше — параметры появятся после ручного выбора.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        } else {
            Text("Параметры: ${caps.title}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
            Text("Такты", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (b in caps.allowedBars) {
                    FilterChip(selected = bars == b, onClick = { bars = b }, label = { Text("$b", style = MaterialTheme.typography.labelSmall) })
                }
            }
            if (caps.nativeBars != null && caps.tilesNativeBars && bars != caps.nativeBars) {
                Text("Модель генерирует ${caps.nativeBars} такта; для $bars тактов паттерн повторяется.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(bpmText, { bpmText = it.filter { c -> c.isDigit() }.take(3) }, label = { Text("BPM (40..240)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(seedText, { seedText = it.filter { c -> c.isDigit() }.take(12) }, label = { Text("Seed") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            if (caps.supportsKey) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(keyText, { keyText = it.take(8) }, label = { Text("Тональность") }, singleLine = true, modifier = Modifier.weight(1f))
                    if (caps.supportsScale) {
                        OutlinedTextField(scaleText, { scaleText = it.take(16) }, label = { Text("Лад (major/minor)") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (caps.supportsStyle) {
                Text("Стиль (Drums Edge)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    for (s in listOf("funk", "house", "hiphop", "rock", "jazz", "trap")) {
                        FilterChip(selected = styleText == s, onClick = { styleText = s }, label = { Text(s, style = MaterialTheme.typography.labelSmall) })
                    }
                }
                Text("Другие стили: ${caps.styles.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (caps.supportsPrompt) {
                OutlinedTextField(promptText, { promptText = it.take(500) }, label = { Text("Промпт (жанр/настроение; можно пусто)") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(instrumentText, { instrumentText = it.take(40) }, label = { Text("Инструмент (piano/electric piano/guitar/synth bass/flute…)") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(noteCountText, { noteCountText = it.filter { c -> c.isDigit() }.take(3) }, label = { Text("Нот (4..64)") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Button(
                    onClick = {
                        mgr.generateMidiLoop(
                            modelId = caps.modelId,
                            bars = bars,
                            bpm = bpmText.toIntOrNull() ?: 120,
                            key = if (caps.supportsKey) keyText else "",
                            scale = if (caps.supportsScale) scaleText else "",
                            style = if (caps.supportsStyle) styleText else "",
                            prompt = if (caps.supportsPrompt) promptText else "",
                            instrument = if (caps.supportsPrompt) instrumentText else "",
                            noteCount = if (caps.supportsPrompt) (noteCountText.toIntOrNull() ?: 24) else 24,
                            seed = seedText.toLongOrNull() ?: 0L,
                        )
                    },
                    enabled = !st.midiLoopBusy && (!caps.requiresDownload || st.midiMusModelReady),
                ) { Text("Сгенерировать", style = MaterialTheme.typography.labelMedium) }
                if (st.midiLoopBusy) {
                    OutlinedButton(onClick = { mgr.cancelMidiLoopGeneration() }) { Text("Отмена", style = MaterialTheme.typography.labelMedium) }
                }
            }
            if (st.midiLoopBusy) LinearProgressIndicator(progress = { st.midiLoopProgress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            st.midiLoopMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
            st.midiLoopError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }
        }

        // ---- Current loop: piano roll, preview, FM-1, save/export/import ----
        val cur = st.midiLoopCurrent
        if (cur != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Текущий луп: ${cur.name}", style = MaterialTheme.typography.titleSmall)
            Text(
                "${MidiLoopCatalog.capabilities(cur.modelId)?.title ?: cur.modelId} · ${cur.bars} такта · ${cur.bpm} BPM · seed ${cur.seed} · ${cur.noteCount} нот · " +
                    cur.parts.joinToString(", ") { "${it.role}:${it.notes.size}" } + (if (cur.key.isNotBlank()) " · ${cur.key} ${cur.scale}".trim() else ""),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PianoRoll(cur, modifier = Modifier.fillMaxWidth().height(170.dp).padding(top = 6.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Button(onClick = { mgr.toggleMidiLoopPreview(previewLoop) }) {
                    Text(if (st.midiLoopPreviewPlaying) "■ Стоп" else "▶ Превью", style = MaterialTheme.typography.labelSmall)
                }
                FilterChip(
                    selected = previewLoop,
                    onClick = { previewLoop = !previewLoop; if (st.midiLoopPreviewPlaying) mgr.stopMidiLoopPreview() },
                    label = { Text("loop ${if (previewLoop) "вкл" else "выкл"}", style = MaterialTheme.typography.labelSmall) },
                )
                TextButton(onClick = { mgr.repeatMidiLoop() }, enabled = !st.midiLoopBusy) { Text("Повторить с тем же seed", style = MaterialTheme.typography.labelSmall) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { mgr.playMidiLoopOnFm1(onFmChannel) }, enabled = !st.midiLoopSending) {
                    Text("Играть на FM-1", style = MaterialTheme.typography.labelSmall)
                }
                if (st.midiLoopSending) OutlinedButton(onClick = { mgr.stopMidiLoopOnFm1() }) { Text("Стоп FM-1", style = MaterialTheme.typography.labelSmall) }
                Text("MIDI-канал:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (ch in listOf(13, 9, 1)) {
                    FilterChip(selected = onFmChannel == ch, onClick = { onFmChannel = ch }, label = { Text(if (ch == 13) "13 (LOOM-8 трек)" else if (ch == 9) "9 (барабаны)" else "1", style = MaterialTheme.typography.labelSmall) })
                }
            }
            Text(
                "Ноты идут в темпе лупа по raw MIDI (USB-MIDI или BLE), цикл до «Стоп FM-1»; при остановке всегда отправляется note-off. " +
                    "LOOM-8 Control должен слушать MIDI-вход — если он не в режиме MIDI-входа, включи его; на BLE/USB транспорт должен быть подключён. Драм-луп также можно применить шаблоном ниже (Drums Edge).",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
            st.midiLoopSendMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
            st.midiLoopSendError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedTextField(nameText.ifBlank { cur.name }, { nameText = it.take(80) }, label = { Text("Имя лупа") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(tagsText.ifBlank { cur.tags.joinToString(", ") }, { tagsText = it.take(120) }, label = { Text("Теги (через запятую)") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                Button(onClick = { mgr.saveMidiLoopMeta(nameText.ifBlank { cur.name }, tagsText.split(',').map { t -> t.trim() }.ifEmpty { cur.tags }) }) { Text("Сохранить в библиотеку", style = MaterialTheme.typography.labelSmall) }
                OutlinedButton(onClick = { exportLauncher.launch(cur.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { "loop" } + ".mid") }) { Text("Экспорт .mid", style = MaterialTheme.typography.labelSmall) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                OutlinedButton(onClick = { mgr.exportMidiLoopToFolder(cur.id) }) { Text("Экспорт в папку приложения", style = MaterialTheme.typography.labelSmall) }
            }
        } else {
            st.midiLoopMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
            st.midiLoopError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
        }

        // ---- Local library ----
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Библиотека лупов: ${st.midiLoopLibrary.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("audio/midi", "audio/x-midi", "application/octet-stream", "*/*")) }) { Text("Импорт .mid", style = MaterialTheme.typography.labelSmall) }
            OutlinedButton(onClick = { mgr.importMidiLoopsFromFolder() }) { Text("Импорт из папки", style = MaterialTheme.typography.labelSmall) }
        }
        Text(
            "Библиотека хранится на устройстве (JSON + .mid, переживает перезапуск). Папка импорта: Android/data/com.toonvank.crate/files/import; экспорт: files/exports.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (st.midiLoopLibrary.isEmpty()) {
            Text("Пока пусто — сгенерируй или импортируй .mid.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                for (l in st.midiLoopLibrary) {
                    val sel = cur != null && cur.id == l.id
                    Card(
                        colors = CardDefaults.cardColors(containerColor = if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth().clickable { mgr.selectMidiLoop(l.id) },
                    ) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(l.name, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${MidiLoopCatalog.capabilities(l.modelId)?.title ?: l.modelId} · ${l.bars} такта · ${l.bpm} BPM · seed ${l.seed} · ${l.noteCount} нот" +
                                        (if (l.tags.isNotEmpty()) " · ${l.tags.joinToString(",")}" else ""),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { mgr.deleteMidiLoop(l.id) }) { Text("Удалить", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
        }
        st.midiLoopMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
        st.midiLoopError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
        Spacer(Modifier.height(4.dp))
    }
}

/** Simple piano-roll / step-grid of the loop: bars, 16-step grid per bar and note blocks per part. */
@Composable
fun PianoRoll(loop: MidiLoop, modifier: Modifier = Modifier) {
    val notes = remember(loop) { loop.parts.flatMap { p -> p.notes.map { p.role to it } } }
    val bars = loop.bars.coerceAtLeast(1)
    val total = loop.totalTicks.coerceAtLeast(1)
    val minP = (notes.minOfOrNull { it.second.pitch } ?: 36) - 1
    val maxP = (notes.maxOfOrNull { it.second.pitch } ?: 60) + 1
    val colors = mapOf("drums" to Color(0xFFEF8A3A), "bass" to Color(0xFF4F8BFF), "melody" to Color(0xFF52C26B))
    Canvas(modifier.background(Color(0xFF14171C), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))) {
        val w = size.width; val h = size.height
        val ppq = MidiLoop.PPQ
        // Bar lines + 4 beat lines
        val barW = w / bars
        for (b in 0..bars) {
            val x = b * barW
            drawLine(Color(0xFF3A414D), Offset(x, 0f), Offset(x, h), strokeWidth = if (b % 4 == 0) 2f else 1.4f)
        }
        for (beat in 0 until bars * 4) {
            val x = beat * (w / (bars * 4))
            drawLine(Color(0xFF232A33), Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
        }
        for ((role, n) in notes) {
            val x0 = (n.startTick.toFloat() / total) * w
            val x1 = ((n.startTick + n.durTick.coerceAtLeast(ppq / 8)).toFloat() / total) * w
            val y = ((maxP - n.pitch).toFloat() / (maxP - minP).coerceAtLeast(1)) * h
            val nh = (h / (maxP - minP).coerceAtLeast(1)).coerceIn(2f, 6f)
            drawRect(color = colors[role] ?: Color(0xFF52C26B), topLeft = Offset(x0, y), size = Size((x1 - x0).coerceAtLeast(2f), nh))
        }
    }
}