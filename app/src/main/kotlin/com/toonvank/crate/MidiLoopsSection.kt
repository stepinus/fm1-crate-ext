package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Slider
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
import fm1.core.DrumsEdge
import fm1.core.MidiLoop
import fm1.core.MidiLoopCatalog
import fm1.core.LoopMode
import fm1.core.MidiLoopOps
import fm1.core.MidiLoopModels
import fm1.core.PerformanceScene
import fm1.core.PerformanceScenes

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

        // ---- Stage 6 (beta.13): develop a phrase (continuation / variation) + A/B ----
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Stage6DevelopPanel(vm)
        Stage7LiveAssistPanel(vm)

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

/**
 * Stage 6 (beta.13): «Развить фразу» — continuation (2..8 тактов в том же контексте) / variation
 * (та же длина, ноты изменены) / новый луп. Модель выбирается вручную (Drums Edge или MidiMus-GPT v2),
 * автовыбора нет. Показывает A/B (исходник ↔ развитие), отчёт «что изменилось» и пары из библиотеки.
 */
@Composable
private fun Stage6DevelopPanel(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val mgr = vm.assistant
    var seedText by remember { mutableStateOf("") }
    var trk by remember { mutableStateOf(0) }

    Text("Развитие фразы (этап 6): продолжить / вариация / новый луп", style = MaterialTheme.typography.titleSmall)
    Text(
        "Исходник берётся с FM-1 через GET PHRASE (AI-форк, USB) или из последнего лупа библиотеки/.mid, если форка нет. " +
            "Модель — только вручную. Continuation дописывает следующие такты в том же контексте (BPM/лад/длина/канал/seed), " +
            "variation меняет саму фразу с той же длиной, new — новый луп. Пара «исходник + развитие» сохраняется в библиотеке и переживает перезапуск.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Text("Режим (выбери явно)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (m in listOf(LoopMode.CONTINUATION, LoopMode.VARIATION, LoopMode.NEW)) {
            FilterChip(
                selected = st.midiDevMode == m.id,
                onClick = { mgr.setMidiDevMode(m.id) },
                label = { Text(m.title, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }

    Text("Модель (выбери вручную, автовыбора нет)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (card in MidiLoopCatalog.CARDS) {
            val busyModel = card.id == MidiLoopModels.MIDIMUS_V2 && !st.midiMusModelReady
            FilterChip(
                selected = st.midiDevModel == card.id,
                onClick = { mgr.setMidiDevModel(if (st.midiDevModel == card.id) null else card.id) },
                enabled = !busyModel,
                label = { Text(card.title + (if (busyModel) " (не скачана)" else ""), style = MaterialTheme.typography.labelSmall) },
            )
        }
    }

    Text("Длина (для continuation/new: 2..8 тактов; variation — длина исходника)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (b in 2..8) {
            FilterChip(
                selected = st.midiDevBars == b,
                onClick = { mgr.setMidiDevBars(b) },
                enabled = st.midiDevMode != LoopMode.VARIATION.id,
                label = { Text("$b", style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        OutlinedTextField(
            seedText, { seedText = it.filter { c -> c.isDigit() }.take(12) },
            label = { Text("Seed (пусто — как у исходника; тот же seed → тот же результат)") },
            singleLine = true, modifier = Modifier.weight(1f),
        )
    }
    Text("Трек-источник (для GET PHRASE)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in 0..7) {
            FilterChip(selected = trk == t, onClick = { trk = t }, label = { Text("T${t + 1}", style = MaterialTheme.typography.labelSmall) })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Button(
            onClick = { mgr.developMidiLoop(trk = trk, seed = seedText.toLongOrNull()) },
            enabled = !st.midiDevBusy && st.midiDevModel != null,
        ) { Text("Развить", style = MaterialTheme.typography.labelMedium) }
        Text(
            when {
                st.midiDevModel == null -> "Сначала выбери модель вручную"
                st.midiDevMode == LoopMode.CONTINUATION.id -> "Допишет ${st.midiDevBars} такта(ов) после фразы"
                st.midiDevMode == LoopMode.VARIATION.id -> "Изменит исходную фразу (та же длина)"
                else -> "Новый луп (${st.midiDevBars} такта(ов)) в том же контексте"
            },
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (st.midiDevBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
    st.midiDevMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
    st.midiDevError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

    // ---- A/B listening + diff ----
    val a = st.midiDevLoopA
    val b = st.midiDevLoopB
    if (a != null && b != null) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Text("A/B: исходник ↔ развитие", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = st.midiDevAb == "A",
                        onClick = { mgr.setMidiDevAb("A") },
                        label = { Text("A · исходник (${a.bars} т., ${a.noteCount} нот)", style = MaterialTheme.typography.labelSmall) },
                    )
                    FilterChip(
                        selected = st.midiDevAb == "B",
                        onClick = { mgr.setMidiDevAb("B") },
                        label = { Text("B · развитие (${b.bars} т., ${b.noteCount} нот)", style = MaterialTheme.typography.labelSmall) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Button(onClick = { mgr.playMidiDevAb("A") }) { Text(if (st.midiLoopPreviewPlaying && st.midiDevAb == "A") "■ Стоп A" else "▶ A", style = MaterialTheme.typography.labelSmall) }
                    Button(onClick = { mgr.playMidiDevAb("B") }) { Text(if (st.midiLoopPreviewPlaying && st.midiDevAb == "B") "■ Стоп B" else "▶ B", style = MaterialTheme.typography.labelSmall) }
                    Text("Аудио: локальный синтез (AudioTrack)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val cur = if (st.midiDevAb == "B") b else a
                PianoRoll(cur, modifier = Modifier.fillMaxWidth().height(130.dp).padding(top = 4.dp))
                if (st.midiDevFallback) {
                    Text("Источник: библиотека/.mid (AI-форк GET PHRASE недоступен — честный фолбэк)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(top = 2.dp))
                }
                st.midiDevDiff?.let { d ->
                    Text("Что изменилось: ${d.summary}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                    Text(
                        "режим: ${d.mode} · модель: ${d.modelId} · длина: ${d.sourceLengthSteps}→${d.newLengthSteps} шагов (${d.sourceLengthSteps / 16}→${d.newLengthSteps / 16} тактов) · " +
                            "seed исходника ${d.sourceSeed} / effective ${d.effectiveSeed}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val addTxt = d.added.take(10).joinToString(", ") { "шаг ${it.step}: ${if (it.key.isNotBlank()) it.key else it.pitch.toString()}" }
                    val remTxt = d.removed.take(10).joinToString(", ") { "шаг ${it.step}: ${if (it.key.isNotBlank()) it.key else it.pitch.toString()}" }
                    val shTxt = d.shifted.take(10).joinToString(", ") { "${it.pitch}: ${it.fromStep}→${it.toStep}" }
                    if (addTxt.isNotBlank()) Text("+ добавлено (${d.added.size}): $addTxt", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (remTxt.isNotBlank()) Text("− убрано (${d.removed.size}): $remTxt", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (shTxt.isNotBlank()) Text("↔ сдвинуто (${d.shifted.size}): $shTxt", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Button(onClick = { mgr.writeMidiDevToDevice(trk) }, enabled = !st.midiDevBusy) {
                        Text("Записать в трек T${trk + 1} (APPEND PHRASE)", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Text(
                    "APPEND PHRASE идёт только на AI-форк (build 2+, USB-MIDI) и дописывает фразу B в конец паттерна; откат — «Откатить»/fm1_ai_undo (UNDO LAST). " +
                        "Без форка/на SHRUB — «Экспорт .mid» ниже и IMPORT SEQ на устройстве.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }

    // ---- Saved pairs (survive a restart) ----
    if (st.midiDevPairs.isNotEmpty()) {
        Text("Пары «исходник + развитие»: ${st.midiDevPairs.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
            for (p in st.midiDevPairs.take(10)) {
                val sel = p.pairId == st.midiDevPairId
                Card(
                    colors = CardDefaults.cardColors(containerColor = if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth().clickable { mgr.selectMidiDevPair(p.pairId) },
                ) {
                    Column(Modifier.fillMaxWidth().padding(8.dp)) {
                        Text(
                            "${p.mode} · ${MidiLoopCatalog.capabilities(p.modelId)?.title ?: p.modelId} · seed ${p.seed}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        if (p.summary.isNotBlank()) Text(p.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Нажми, чтобы открыть A/B и «что изменилось» (библиотека, переживает перезапуск)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * Stage 7 (beta.14): live AI-assist of one track (AI v2). ON/OFF, manual model, look-ahead
 * phrases ahead, buffer/queue state, an honest «модель не успевает» flag and a safe STOP/UNDO.
 */
@Composable
private fun Stage7LiveAssistPanel(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val mgr = vm.assistant
    val a = st.liveAssist
    val busy = st.liveAssistBusy
    val on = a.on

    Text("Live AI-assist дорожки (этап 7, AI v2): фразы вперёд по тактам", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
    Text(
        "Модель на телефоне заранее генерирует следующие фразы и держит их в слотах FM-1; FM-1 сама подменяет паттерн на границе такта " +
            "(AI v2: ASSIST ON + FEED PHRASE + CLOCK + STOP). Модель — только вручную. Если телефон пропал, FM-1 играет последнюю валидную фразу. " +
            "Нужен AI-форк (build 3) по USB.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Text("Дорожка", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in 0..7) {
            FilterChip(
                selected = st.liveAssistTrk == t,
                onClick = { mgr.setLiveAssistTrk(t) },
                enabled = !on && !busy,
                label = { Text("T${t + 1}", style = MaterialTheme.typography.labelSmall) },
            )
        }
    }

    Text("Модель (выбери вручную, автовыбора нет)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (card in MidiLoopCatalog.CARDS) {
            val notReady = card.id == MidiLoopModels.MIDIMUS_V2 && !st.midiMusModelReady
            FilterChip(
                selected = st.liveAssistModel == card.id,
                onClick = { mgr.setLiveAssistModel(card.id) },
                enabled = !notReady,
                label = { Text(card.title + (if (notReady) " (не скачана)" else ""), style = MaterialTheme.typography.labelSmall) },
            )
        }
    }

    Text("Фраз впереди (буфер)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (n in 1..3) {
            FilterChip(
                selected = st.liveAssistAhead == n,
                onClick = { mgr.setLiveAssistAhead(n) },
                enabled = !on && !busy,
                label = { Text("$n × ${st.liveAssistBars} т. = ${n * st.liveAssistBars} такта", style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
    Text("Длина фразы и политика", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        for (b in 2..4) {
            FilterChip(
                selected = st.liveAssistBars == b,
                onClick = { mgr.setLiveAssistBars(b) },
                enabled = !on && !busy,
                label = { Text("$b такта", style = MaterialTheme.typography.labelSmall) },
            )
        }
        FilterChip(
            selected = st.liveAssistPolicy == "replace",
            onClick = { mgr.setLiveAssistPolicy("replace") },
            enabled = !on && !busy,
            label = { Text("REPLACE", style = MaterialTheme.typography.labelSmall) },
        )
        FilterChip(
            selected = st.liveAssistPolicy == "queue",
            onClick = { mgr.setLiveAssistPolicy("queue") },
            enabled = !on && !busy,
            label = { Text("QUEUE", style = MaterialTheme.typography.labelSmall) },
        )
    }

    // Stage 8 (beta.15): explicit live-assist parameters (no auto choice; persisted; the model stays manual)
    var seedText by remember { mutableStateOf(st.liveAssistSeed.toString()) }
    var promptText by remember { mutableStateOf(st.liveAssistPrompt) }
    Text("Параметры фраз (как у лупов; сохраняются, модель — только вручную)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (style in DrumsEdge.STYLES) {
            FilterChip(
                selected = st.liveAssistStyle == style,
                onClick = { mgr.setLiveAssistStyle(style) },
                enabled = !on && !busy,
                label = { Text(style, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        for (m in listOf(LoopMode.CONTINUATION, LoopMode.VARIATION)) {
            FilterChip(
                selected = st.liveAssistMode == m.id,
                onClick = { mgr.setLiveAssistMode(m.id) },
                enabled = !on && !busy,
                label = { Text(m.title, style = MaterialTheme.typography.labelSmall) },
            )
        }
        FilterChip(
            selected = st.liveAssistFill,
            onClick = { mgr.setLiveAssistFill(!st.liveAssistFill) },
            enabled = !on && !busy,
            label = { Text(if (st.liveAssistFill) "Fill: да" else "Fill: нет", style = MaterialTheme.typography.labelSmall) },
        )
    }
    Text("BPM: ${st.liveAssistBpm}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(value = st.liveAssistBpm.toFloat(), onValueChange = { mgr.setLiveAssistBpm(it.toInt()) }, valueRange = 60f..200f, enabled = !on && !busy)
    Text("Heat: ${"%.2f".format(st.liveAssistHeat)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(value = st.liveAssistHeat.toFloat(), onValueChange = { mgr.setLiveAssistHeat(it.toDouble()) }, valueRange = 0.1f..2f, enabled = !on && !busy)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(seedText, { v -> seedText = v.filter { it.isDigit() }.take(12); seedText.toLongOrNull()?.let { mgr.setLiveAssistSeed(it) } }, label = { Text("Seed") }, singleLine = true, enabled = !on && !busy, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { seedText = "0"; mgr.setLiveAssistSeed(0L) }, enabled = !on && !busy) { Text("0", style = MaterialTheme.typography.labelSmall) }
    }
    OutlinedTextField(promptText, { v -> promptText = v.take(300); mgr.setLiveAssistPrompt(promptText) }, label = { Text("Промпт для MidiMus (пусто = без промпта)") }, enabled = !on && !busy, modifier = Modifier.fillMaxWidth())

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        if (!on) {
            Button(onClick = { mgr.startLiveAssist() }, enabled = !busy) {
                Text("▶ Включить live-assist T${st.liveAssistTrk + 1}", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            Button(onClick = { mgr.stopLiveAssist() }, enabled = !busy) {
                Text("■ STOP (мягко)", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { mgr.changeLiveAssistModel(if (st.liveAssistModel == MidiLoopModels.DRUMS_EDGE) MidiLoopModels.MIDIMUS_V2 else MidiLoopModels.DRUMS_EDGE) },
                enabled = !busy && (st.liveAssistModel != MidiLoopModels.DRUMS_EDGE || st.midiMusModelReady),
            ) { Text("Заменить модель → ${if (st.liveAssistModel == MidiLoopModels.DRUMS_EDGE) "MidiMus-GPT v2" else "Drums Edge"}", style = MaterialTheme.typography.labelSmall) }
        }
        OutlinedButton(onClick = { mgr.undoLiveAssistPhrases(0) }, enabled = !busy) {
            Text("UNDO AI-фраз", style = MaterialTheme.typography.labelSmall)
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))

    if (on || a.generated > 0) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Text(
                    if (on) "Live-assist: T${a.trk + 1} · ${a.modelId} · ${a.bars} такта · впереди ${a.ahead} (буфер ${a.bufferBars} такта)"
                    else "Live-assist выключен · T${a.trk + 1} · ${a.modelId}",
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    "такт ${a.bar}${if (a.playing) "" else " (стоп)"} · в очереди ${a.queued} · в слотах FM-1 ${a.staged} · " +
                        "сгенерировано ${a.generated} · сыграно фраз ${a.phrases}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "последняя применённая: слот ${if (a.appliedSlot >= 0) a.appliedSlot.toString() else "—"} на такте ${a.appliedBar} · " +
                        "следующая на такте ${a.nextBar} · пропущено ${a.missed}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (a.lag) {
                    Text(
                        "Модель не успевает: на границе такта не было готовой фразы — FM-1 доигрывает последнюю (задержек в цифрах не показываем, это честный факт от FM-1).",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (a.dropped > 0) {
                    Text("Сброшено фраз генератора: ${a.dropped} (FEED не принят — проверь USB)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    st.liveAssistMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
    st.liveAssistError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }
    Text(
        "STOP безопасен: слоты сбрасываются, паттерн остаётся с последней фразой. UNDO убирает последние AI-фразы пачкой (REPLACE-фраза откатывает весь паттерн). " +
            "Выключение приложения/устройства замирает assist — дорожка остаётся с последней валидной фразой. Сохранение проекта — как обычно (.loom8).",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
    )

    Stage9ScenesPanel(vm)
}

/**
 * Stage 9 (beta.16, experimental): «Сцены» — 8 named performance presets inside Live-assist.
 * Same store and safe apply plan as the Perform screen: save/apply/delete/export/import.
 */
@Composable
private fun Stage9ScenesPanel(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val mgr = vm.assistant
    var selected by remember { mutableStateOf<Int?>(null) }
    var saveDialog by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf<Int?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) mgr.exportPerformanceScenesToUri(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) mgr.importPerformanceScenesFromUri(uri)
    }
    val current = mgr.currentPerformanceScene()

    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text("Сцены перформанса (8 слотов, JSON)", style = MaterialTheme.typography.titleSmall)
    Text(
        "Сцена сохраняет текущую настройку целиком: дорожка, модель (только вручную), такты, буфер вперёд, REPLACE/QUEUE, " +
            "стиль/BPM/heat/fill/seed, continuation/variation, промпт MidiMus и ссылку на исходный луп/пару/библиотеку. " +
            "Хранится в filesDir (переживает перезапуск), экспорт/импорт — JSON через системный выбор файла. " +
            "Если assist включён, применение сначала покажет план: мягкий STOP → новые параметры → повторный старт.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    for (chunk in (0 until PerformanceScenes.MAX_SLOTS).chunked(2)) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in chunk) {
                val scene = st.performanceScenes.getOrNull(i)
                val isSelected = selected == i
                val isActive = st.performanceSceneActive == i
                val matches = scene != null && PerformanceScenes.matches(scene, current)
                val changed = scene != null && isActive && !matches
                val tag = when {
                    scene == null -> ""
                    changed -> " · изменена"
                    isActive && matches -> " · активна"
                    matches -> " · = текущая"
                    else -> ""
                }
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            isSelected -> MaterialTheme.colorScheme.secondaryContainer
                            changed -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                            isActive -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        }
                    ),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).clickable { selected = i },
                ) {
                    Column(Modifier.fillMaxWidth().padding(8.dp)) {
                        Text(
                            "${i + 1}. ${scene?.displayName(i) ?: "пусто"}$tag",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                        Text(
                            scene?.summary() ?: "нажми «Сохранить сцену в слот…»",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
            }
            if (chunk.size == 1) Spacer(Modifier.weight(1f))
        }
    }

    val selScene = selected?.let { st.performanceScenes.getOrNull(it) }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { saveDialog = true },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        ) { Text("Сохранить сцену в слот…", style = MaterialTheme.typography.labelMedium) }
        OutlinedButton(
            onClick = { selected?.let { mgr.requestApplyPerformanceScene(it) } },
            enabled = selScene != null && st.performanceScenePending == null,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        ) { Text("Применить", style = MaterialTheme.typography.labelMedium) }
        OutlinedButton(
            onClick = { selected?.let { deleteDialog = it } },
            enabled = selScene != null,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        ) { Text("Удалить", style = MaterialTheme.typography.labelMedium) }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { exportLauncher.launch("fm1-scenes.json") }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text("Экспорт JSON", style = MaterialTheme.typography.labelMedium)
        }
        OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text("Импорт JSON", style = MaterialTheme.typography.labelMedium)
        }
    }

    st.performanceScenePending?.let { plan ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("План применения сцены (нужно подтверждение)", style = MaterialTheme.typography.labelLarge)
                Text(plan.summary, style = MaterialTheme.typography.labelSmall)
                plan.notice?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { mgr.confirmApplyPerformanceScene() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Подтвердить", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = { mgr.cancelApplyPerformanceScene() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Отмена", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    st.performanceSceneMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp)) }
    st.performanceSceneError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

    if (saveDialog) {
        var slot by remember(saveDialog) { mutableStateOf((selected ?: 0).coerceIn(0, PerformanceScenes.MAX_SLOTS - 1)) }
        var name by remember(saveDialog) { mutableStateOf(st.performanceScenes.getOrNull(slot)?.name ?: "") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("Сохранить сцену в слот") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Слот", style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (i in 0 until PerformanceScenes.MAX_SLOTS) {
                            OutlinedButton(
                                onClick = { slot = i; name = st.performanceScenes.getOrNull(i)?.name ?: "" },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                contentPadding = PaddingValues(0.dp),
                            ) { Text("${i + 1}", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(60) },
                        label = { Text("Название (пусто = «Сцена ${slot + 1}»)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Сохраняется: ${current.summary()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { mgr.savePerformanceScene(slot, name); selected = slot; saveDialog = false }) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("Отмена") } },
        )
    }
    deleteDialog?.let { slot ->
        AlertDialog(
            onDismissRequest = { deleteDialog = null },
            title = { Text("Удалить сцену?") },
            text = { Text("Слот ${slot + 1}: ${st.performanceScenes.getOrNull(slot)?.displayName(slot) ?: "пусто"}. Остальные слоты не меняются.") },
            confirmButton = {
                TextButton(onClick = {
                    mgr.deletePerformanceScene(slot)
                    deleteDialog = null
                    if (selected == slot) selected = null
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteDialog = null }) { Text("Отмена") } },
        )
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