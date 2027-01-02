@file:OptIn(ExperimentalMaterial3Api::class)

package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fm1.core.AssistantSettings
import fm1.core.ChatMessage
import fm1.core.DestructiveCard
import fm1.core.ManualCitations
import fm1.core.ManualLibrary
import fm1.core.Reachability
import fm1.core.ChatSession
import fm1.core.DeviceSnapshot
import fm1.core.Fm1Firmware
import fm1.core.SessionMeta
import fm1.core.MagentaManifest
import fm1.core.Sa3Defaults
import fm1.core.TinyAudioManifest
import fm1.core.TinyGrooveManifest

/**
 * The Assistant tab: a chat with the FM-1 agent over RouterAI (OpenAI-compatible endpoint).
 *
 * Top bar: session title, History sheet (select/delete chats), New chat, Settings. Below it a
 * device chip (`Disconnected` / `Connected · name · firmware/version`) with Connect/Disconnect.
 * Messages show the reply text and, under it, the tool calls the agent made (`⚙ fm1_button → …`).
 * The composer sends a turn; while busy it shows "Думает / управляет FM-1…". Leaving the tab
 * does not drop the session: the manager lives in the ViewModel.
 */
@Composable
fun AssistantScreen(vm: CrateViewModel) {
    val st by vm.assistant.state.collectAsState()
    val device = st.device
    var input by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val messages = st.current?.messages.orEmpty()

    LaunchedEffect(messages.size, st.busy) {
        if (messages.isNotEmpty()) list.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 12.dp)) {
        // Top bar
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            IconButton({ vm.openPerform() }) { Icon(Icons.Rounded.Theaters, "Сцена") }
            IconButton({ showHistory = true }) { Icon(Icons.Rounded.History, "Chat history") }
            Column(Modifier.weight(1f)) {
                Text("Assistant", style = MaterialTheme.typography.titleLarge)
                Text(
                    st.current?.title ?: "New chat",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            IconButton({ vm.assistant.newSession() }, enabled = !st.busy) { Icon(Icons.Rounded.AddComment, "New chat") }
        }

        DeviceChip(vm, device)
        ManualsLine(st)

        if (!st.configured) {
            Text(
                "AI-часть требует Endpoint и API key (RouterAI: https://routerai.ru/api/v1, модель ~deepseek/deepseek-v4-flash-latest). " +
                    "Открой Settings → Ассистент и модели и заполни поля. Ключ хранится только на этом телефоне и не попадает в бэкап.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
            )
        }

        st.error?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 2.dp))
        }
        st.current?.summary?.takeIf { it.isNotBlank() }?.let { summary ->
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    "Краткое содержание: $summary",
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                )
            }
        }

        if (messages.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(16.dp))
                Text("Чат с fm1-assistant", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Ассистент управляет подключённым FM-1: LOOM-8 — кнопки, энкодеры, MASTER, PLAY/STOP и текст экрана (SR); " +
                        "x0x — только ноты и Start/Stop. Прошивку, установку и библиотеку он не трогает. " +
                        if (device.isShrub) {
                            "Профиль SHRUB активен: доступны только MIDI-инструменты SHRUB (CC, NRPN, программа, " +
                                "транспорт, секвенция, DRUM-паттерн, макросы, clock и раскладка drums/bass/chords). " +
                                "LOOM-8-инструменты на SHRUB не работают; пресет 1 КБ, сэмпл-плеера нет."
                        } else {
                            "Подключи FM-1 кнопкой ниже или позволь ассистенту сделать это самому (fm1_connect)."
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val hints = buildList {
                    add("Что сейчас на экране FM-1?")
                    add("Нажми PLAY и проверь состояние")
                    add("Поверни K1 на 3")
                    add("Сыграй C4")
                    if (device.isShrub) {
                        add("Собрать 4-барный луп для SHRUB")
                        add("Что сейчас на SHRUB: пресет, SEQ, DRUM, темп?")
                    }
                }
                for (hint in hints) {
                    OutlinedButton(onClick = { vm.assistant.send(hint) }, modifier = Modifier.fillMaxWidth(), enabled = !st.busy && st.configured) { Text(hint) }
                }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = list,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                itemsIndexed(messages) { _, m -> MessageBubble(m, vm.assistant.manuals) }
                if (st.busy) {
                    item { BusyLine("Думает / управляет FM-1…", Modifier.padding(6.dp)) }
                }
            }
        }

        // Stage 1: destructive call held by the safety gate — «План → Подтвердить» card.
        st.pendingCard?.let { card -> PendingCard(card, st, vm) }
        if (st.rollbackAvailable || st.safetyMessage != null || st.safetyError != null || st.safetyBusy) {
            SafetyRow(st, vm)
        }

        // Composer
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                input,
                { input = it },
                Modifier.weight(1f),
                shape = RoundedCornerShape(24.dp),
                placeholder = { Text("Спроси ассистента…") },
                maxLines = 4,
                enabled = !st.busy,
            )
            IconButton(
                { val t = input; if (t.isNotBlank()) { input = ""; vm.assistant.send(t) } },
                enabled = input.isNotBlank() && !st.busy && st.configured,
            ) {
                if (st.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Send, "Send")
            }
        }
    }

    if (showHistory) {
        ModalBottomSheet(onDismissRequest = { showHistory = false }) {
            ChatHistorySheet(vm, st.sessions, st.current?.id, onClose = { showHistory = false })
        }
    }
}

@Composable
fun DeviceChip(vm: CrateViewModel, d: DeviceSnapshot) {
    val connected = d.connected
    val fw = remember(d.firmware) { if (d.firmware.isBlank()) null else Fm1Firmware.parse(d.firmware) }
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val dot = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dot))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        connected -> "Connected · ${d.name.ifBlank { "FM-1" }} · ${fw?.title ?: "firmware?"}${if (d.version.isNotBlank()) " ${d.version}" else ""}"
                        else -> "Disconnected"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
                if (connected) {
                    val bits = buildList {
                        d.page?.let { add("экран: $it${if (d.menu != null) " (${d.menu})" else ""}") }
                        d.track?.let { add("трек $it") }
                        d.playing?.let { add(if (it) "играет" else "остановлен") }
                        d.tempo?.let { add("темп $it") }
                        if (d.input != null) add("mirror: есть")
                    }
                    if (bits.isNotEmpty()) Text(bits.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    d.rawText?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                }
                Text(Reachability.profileLine(d), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            if (connected) OutlinedButton({ vm.assistant.disconnectDevice() }) { Text("Disconnect") }
            else Button({ vm.assistant.connectDevice() }) { Text("Connect") }
        }
    }
}

/** One line under the device chip: which manuals are loaded and from where (remote/cache/APK). */
@Composable
private fun ManualsLine(st: AssistantUiState) {
    val line = st.manualsLine.ifBlank { "мануалы загружаются…" }
    Text(
        "Мануалы: $line" + (st.manualsNote?.let { " · $it" } ?: ""),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

/** «План → Подтвердить» card for a destructive tool call: diff/targets, auto-snapshot, confirm/cancel. */
@Composable
private fun PendingCard(card: DestructiveCard, st: AssistantUiState, vm: CrateViewModel) {
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("План → Подтвердить · ${card.tool}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(card.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 3)
            for (t in card.targets) {
                Text("• $t", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            card.snapshot?.summary()?.takeIf { it.isNotBlank() }?.let {
                Text("Снимок для отката: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 2)
            }
            Text("На FM-1 ничего не записано, пока не нажата «Подтвердить».", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.assistant.confirmDestructive() }, enabled = !st.safetyBusy) { Text("Подтвердить") }
                OutlinedButton({ vm.assistant.dismissDestructive() }, enabled = !st.safetyBusy) { Text("Отмена") }
            }
        }
    }
}

/** «Откатить» button + result line of the last confirm/rollback. */
@Composable
private fun SafetyRow(st: AssistantUiState, vm: CrateViewModel) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (st.rollbackAvailable) {
            OutlinedButton({ vm.assistant.rollbackDestructive() }, enabled = !st.safetyBusy) { Text("Откатить") }
        }
        Column(Modifier.weight(1f)) {
            st.safetyMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3) }
            st.safetyError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 3) }
        }
    }
}

@Composable
private fun MessageBubble(m: ChatMessage, manuals: ManualLibrary?) {
    val user = m.role == "user"
    Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 340.dp),
            RoundedCornerShape(18.dp),
            color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(m.content, style = MaterialTheme.typography.bodyMedium, color = if (user) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                if (!user) {
                    val report = remember(m.content, manuals) { ManualCitations.check(m.content, manuals) }
                    if (report.cited) {
                        Text(
                            "Источники: ${report.sources.ifBlank { "—" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!report.ok) {
                            Text(
                                "⚠ ${report.note}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                if (m.traces.isNotEmpty()) {
                    for (t in m.traces) {
                        Text(
                            "⚙ ${t.tool}(${t.args.take(80)}) → ${t.result.replace('\n', ' ').take(120)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatHistorySheet(vm: CrateViewModel, sessions: List<SessionMeta>, currentId: String?, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Chats", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Button({ vm.assistant.newSession(); onClose() }) {
                Icon(Icons.Rounded.AddComment, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("New chat")
            }
        }
        if (sessions.isEmpty()) {
            Text("История пуста. Задай первый вопрос — чат сохранится на этом телефоне.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(sessions, key = { it.id }) { s ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(
                            if (s.id == currentId) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                        ).clickable {
                            vm.assistant.selectSession(s.id)
                            onClose()
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title.ifBlank { "New chat" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, fontWeight = if (s.id == currentId) FontWeight.Bold else FontWeight.Normal)
                            Text(
                                "${dateTime(s.updatedAt)} · ${s.messageCount} сообщений",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (s.summaryPreview.isNotBlank()) {
                                Text(s.summaryPreview, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                        }
                        IconButton({ vm.assistant.deleteSession(s.id) }) { Icon(Icons.Rounded.DeleteOutline, "Delete chat") }
                    }
                }
            }
        }
    }
}

/**
 * Settings → Assistant: the OpenAI-compatible endpoint, API key (password field, never logged),
 * model and optional system prompt. Blanks fall back to RouterAI defaults.
 */
@Composable
fun AssistantSettingsPanel(vm: CrateViewModel, onSaved: (() -> Unit)? = null) {
    var url by remember(vm.assistantUrl) { mutableStateOf(vm.assistantUrl) }
    var key by remember(vm.assistantKey) { mutableStateOf(vm.assistantKey) }
    var model by remember(vm.assistantModel) { mutableStateOf(vm.assistantModel) }
    var prompt by remember(vm.assistantSystemPrompt) { mutableStateOf(vm.assistantSystemPrompt) }
    var audioModel by remember(vm.assistantAudioModel) { mutableStateOf(vm.assistantAudioModel) }
    var sfxProvider by remember(vm.assistantSfxProvider) { mutableStateOf(vm.assistantSfxProvider) }
    var sfxBase by remember(vm.assistantSfxBaseUrl) { mutableStateOf(vm.assistantSfxBaseUrl) }
    var sfxModel by remember(vm.assistantSfxModel) { mutableStateOf(vm.assistantSfxModel) }
    var sfxKey by remember(vm.assistantSfxApiKey) { mutableStateOf(vm.assistantSfxApiKey) }
    var sfxTimeout by remember(vm.assistantSfxTimeoutSec) { mutableStateOf(vm.assistantSfxTimeoutSec.toString()) }
    var sfxSaved by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val st by vm.assistant.state.collectAsState()
    val reviewPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            vm.assistant.importReviewAudio(uri)
        }
    }
    val defaults = AssistantSettings()
    Panel {
        Text("Assistant", style = MaterialTheme.typography.titleLarge)
        Text(
            "fm1-assistant работает только через OpenAI-совместимый endpoint (по умолчанию RouterAI: ${defaults.endpoint}, модель ${defaults.model}). " +
                "Пустые поля берут значения RouterAI по умолчанию. Ключ хранится только на этом телефоне и не попадает в резервную копию.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(url, { url = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Assistant endpoint") }, placeholder = { Text(defaults.endpoint) })
        OutlinedTextField(
            key, { key = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp),
            label = { Text("Assistant API key") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(model, { model = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Assistant model") }, placeholder = { Text(defaults.model) })
        OutlinedTextField(
            audioModel, { audioModel = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true,
            shape = RoundedCornerShape(18.dp),
            label = { Text("Аудио модель") },
            placeholder = { Text("google/gemini-2.5-flash") },
            supportingText = { Text("Модель RouterAI с поддержкой аудио для fm1_audio_analyze и review_audio (например, google/gemini-2.5-flash). Пусто — ошибка до сети: тулы скажут, что аудио модель не задана.") },
        )
        OutlinedTextField(
            prompt, { prompt = it; saved = false }, Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp), minLines = 3, maxLines = 8,
            label = { Text("Assistant system prompt") },
            supportingText = { Text("Необязательно. Пусто — встроенный промпт ассистента (FM-1 только через tools, без прошивки/установки).") },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ vm.saveAssistantSettings(url, key, model, prompt, audioModel); saved = true; onSaved?.invoke() }) { Text(if (saved) "Saved" else "Save assistant settings") }
            if (saved) Text("Ready", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
        HorizontalDivider()
        Text("Self-review звука (review_audio)", style = MaterialTheme.typography.titleSmall)
        Text(
            "Записи из папки filesDir/assistant/review-audio доступны как source=review. Превью встроенного эмулятора (Recordings) доступны как source=recording. " +
                "Реальный FM-1 по USB звук НЕ передаёт: запиши его отдельно (микрофон/диктофон/линия) и импортируй сюда WAV или другое аудио (MP3/M4A/OGG конвертируются в WAV).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { reviewPick.launch(arrayOf("audio/*")) }, enabled = !st.reviewBusy) {
                Text(if (st.reviewBusy) "Импорт…" else "Добавить WAV для review_audio")
            }
        }
        st.reviewError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        st.reviewMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        HorizontalDivider()
        Text("Генеративные модели", style = MaterialTheme.typography.titleSmall)
        Text(
            "tinygroove — локальная генерация драм-сэмплов на телефоне (ONNX Runtime, ${TinyGrooveManifest.SIZE_LABEL}, офлайн, без ключей и сети). " +
                "Модель скачивается по требованию в filesDir/models/tinygroove и НЕ входит в APK; в Sample inbox попадает готовый WAV для fm1_sample_generate. " +
                "Категории: kick, snare, clap, hat_closed, hat_open, rim, shaker, tom, conga, cowbell, clave, crash, ride, snap, tambourine, bongo; теги: 909, techno, microhouse, warehouse, tight, dry...",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { if (st.modelReady) vm.assistant.checkModel() else vm.assistant.downloadModel() },
                enabled = !st.modelBusy,
            ) {
                Text(
                    if (st.modelBusy) "Загрузка…"
                    else if (st.modelReady) "Проверить модель"
                    else "Скачать tinygroove (${TinyGrooveManifest.SIZE_LABEL})"
                )
            }
            if (st.modelBusy) OutlinedButton(onClick = { vm.assistant.cancelModelDownload() }) { Text("Отмена") }
        }
        Text(
            if (st.modelReady) "Готово: модель tinygroove скачана и проверена (размер и SHA-256)"
            else "Не скачано: fm1_sample_generate честно скажет, что модель не скачана",
            style = MaterialTheme.typography.labelSmall,
            color = if (st.modelReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        st.modelError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        st.modelMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        Text(
            "Magenta drums — генерация 16-шаговых драм-паттернов на телефоне (Magenta.js MusicVAE drums_2bar_lokl_small, ${MagentaManifest.SIZE_LABEL}, Apache-2.0, офлайн после скачивания). " +
                "Чекпоинт скачивается по требованию в filesDir/models/magenta и НЕ входит в APK; JS-движок лежит в assets/magenta. " +
                "Паттерны (9 классов kick, snare, hat_closed, hat_open, tom_low, tom_mid, tom_high, crash, ride × 16 шагов) создаёт tool fm1_pattern_generate и применяет fm1_template_apply.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { if (st.magentaModelReady) vm.assistant.checkMagentaModel() else vm.assistant.downloadMagentaModel() },
                enabled = !st.magentaModelBusy,
            ) {
                Text(
                    if (st.magentaModelBusy) "Загрузка…"
                    else if (st.magentaModelReady) "Проверить модель Magenta"
                    else "Скачать Magenta drums (${MagentaManifest.SIZE_LABEL})"
                )
            }
            if (st.magentaModelBusy) OutlinedButton(onClick = { vm.assistant.cancelMagentaModelDownload() }) { Text("Отмена") }
        }
        Text(
            if (st.magentaModelReady) "Готово: модель Magenta drums скачана и проверена (размер и SHA-256)"
            else "Не скачано: fm1_pattern_generate честно скажет, что модель не скачана",
            style = MaterialTheme.typography.labelSmall,
            color = if (st.magentaModelReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        st.magentaModelError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        st.magentaModelMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        Text(
            "TinyAudio-MF (эксперим.) — генерация коротких текстур/звуковых эффектов по тексту на телефоне (ONNX Runtime, 2-секундный int8-экспорт сообщества, ${TinyAudioManifest.SIZE_LABEL}, MIT, офлайн после скачивания). " +
                "Файлы скачиваются по требованию в filesDir/models/tinyaudio-mf2s и НЕ входят в APK. Tool fm1_texture_generate (engine=local/auto) обрезает 2 с до one-shot до 2 с, ресемплит в 22.05 кГц mono WAV и кладёт в Samples inbox txt_<slug>_<seed>_<n>.wav. " +
                "Экспериментально: на слабых телефонах возможна нехватка памяти (~0.9 ГБ RSS); модель не заменяет облачный Stable Audio 3 по качеству.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { if (st.tinyAudioModelReady) vm.assistant.checkTinyAudioModel() else vm.assistant.downloadTinyAudioModel() },
                enabled = !st.tinyAudioModelBusy,
            ) {
                Text(
                    if (st.tinyAudioModelBusy) "Загрузка…"
                    else if (st.tinyAudioModelReady) "Проверить модель TinyAudio-MF"
                    else "Скачать TinyAudio-MF (эксперим., ${TinyAudioManifest.SIZE_LABEL})"
                )
            }
            if (st.tinyAudioModelBusy) OutlinedButton(onClick = { vm.assistant.cancelTinyAudioModelDownload() }) { Text("Отмена") }
        }
        Text(
            if (st.tinyAudioModelReady) "Готово: модель TinyAudio-MF скачана и проверена (размер и SHA-256)"
            else "Не скачано: fm1_texture_generate в локальном режиме честно скажет, что модель не скачана (${TinyAudioManifest.SIZE_LABEL}, нужно ~2× свободного места)",
            style = MaterialTheme.typography.labelSmall,
            color = if (st.tinyAudioModelReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        st.tinyAudioModelError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        st.tinyAudioModelMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        HorizontalDivider()
        Text("Stable Audio 3 (облако)", style = MaterialTheme.typography.titleSmall)
        Text(
            "Облачная генерация текстур для fm1_texture_generate (engine=cloud или auto, если локальная модель не скачана). " +
                "sa3cpp — свой сервер на sa3.cpp (по умолчанию ${Sa3Defaults.BASE_SA3CPP}; http разрешён только для localhost/127.0.0.1/10.0.2.2, ключ не нужен). " +
                "fal — fal.ai (по умолчанию ${Sa3Defaults.BASE_FAL}, путь ${Sa3Defaults.FAL_MODEL_PATH}, нужен API-ключ fal). " +
                "Веса Stable Audio 3 (Stability AI Community License) в APK не входят и работают только на внешнем сервисе; запрос уходит туда только в облачном режиме. Ключ хранится только на этом телефоне и не выводится в ошибках/JSON.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in listOf(
                Sa3Defaults.PROVIDER_NONE to "Нет",
                Sa3Defaults.PROVIDER_SA3CPP to "sa3cpp",
                Sa3Defaults.PROVIDER_FAL to "fal",
            )) {
                FilterChip(
                    selected = sfxProvider == value,
                    onClick = { sfxProvider = value; sfxSaved = false },
                    label = { Text(label) },
                )
            }
        }
        if (sfxProvider != Sa3Defaults.PROVIDER_NONE) {
            OutlinedTextField(
                sfxBase, { sfxBase = it; sfxSaved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp),
                label = { Text("Base URL") },
                placeholder = { Text(Sa3Defaults.defaultBase(sfxProvider)) },
                supportingText = { Text(if (sfxProvider == Sa3Defaults.PROVIDER_SA3CPP) "Пусто — ${Sa3Defaults.BASE_SA3CPP}; https или локальный http" else "Пусто — ${Sa3Defaults.BASE_FAL}; только https") },
            )
            if (sfxProvider == Sa3Defaults.PROVIDER_FAL) {
                OutlinedTextField(
                    sfxModel, { sfxModel = it; sfxSaved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp),
                    label = { Text("Путь модели fal") },
                    placeholder = { Text(Sa3Defaults.FAL_MODEL_PATH) },
                    supportingText = { Text("Пусто — ${Sa3Defaults.FAL_MODEL_PATH}") },
                )
                OutlinedTextField(
                    sfxKey, { sfxKey = it; sfxSaved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp),
                    label = { Text("API-ключ fal") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = { Text("Хранится только на этом телефоне (prefs), не логируется и не попадает в JSON/ошибки. Для sa3cpp ключ не нужен.") },
                )
            }
            OutlinedTextField(
                sfxTimeout, { sfxTimeout = it.filter { ch -> ch.isDigit() }.take(4); sfxSaved = false }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(18.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text("Таймаут ожидания, с") }, placeholder = { Text("120") },
                supportingText = { Text("5..600, по умолчанию 120 с") },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({
                val parsedTimeout = sfxTimeout.toIntOrNull() ?: 120
                vm.saveAssistantSfxSettings(sfxProvider, sfxBase, sfxModel, if (sfxProvider == Sa3Defaults.PROVIDER_FAL) sfxKey else "", parsedTimeout)
                sfxSaved = true
            }) { Text(if (sfxSaved) "Сохранено" else "Сохранить Stable Audio 3") }
            if (sfxSaved) Text("Готово", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}
@Composable
fun SamplesPanel(vm: CrateViewModel, st: AssistantUiState) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.assistant.refreshStaged() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            vm.assistant.importSample(uri)
        }
    }
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(10.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Staged inbox компонентов", style = MaterialTheme.typography.titleSmall)
            Text(
                "Файлы отсюда доступны только tools ассистента (fm1_bank_list_staged / fm1_bank_plan_*). " +
                    "WAV — обязательно; MP3/OGG/M4A декодируются через системный MediaCodec. Перед загрузкой банка ассистент покажет план и спросит подтверждение.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { pick.launch(arrayOf("audio/*")) }, enabled = !st.samplesBusy) {
                    Text(if (st.samplesBusy) "Импорт…" else "Добавить файл")
                }
                OutlinedButton(onClick = { vm.assistant.refreshStaged() }, enabled = !st.stagedLoading) { Text("Обновить") }
            }
            st.samplesError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            st.samplesMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            if (st.staged.isEmpty()) {
                Text(if (st.stagedLoading) "Чтение inbox…" else "Inbox пуст: добавьте WAV-файл.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (f in st.staged) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.file, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        val r = f.rate; val fr = f.frames; val ch = f.channels; val bi = f.bits
                        val meta = if (f.error == null && r != null && fr != null && ch != null && bi != null) {
                            val dur = (fr.toDouble() / r).let { (it * 100).toLong() / 100.0 }
                            "${dur} с · ${r} Hz · ${ch} ch · ${bi} bit" + (f.loop?.let { " · loop ${it[0]}..${it[1]}" } ?: "")
                        } else {
                            "${f.sizeBytes} B · ${f.error ?: "не WAV"}"
                        }
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { vm.assistant.deleteStaged(f.file) }) { Text("Удалить") }
                }
            }
            st.bankPlan?.let { plan ->
                HorizontalDivider()
                Text("План банка (ожидает подтверждения)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                Text(plan, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            st.bankUpload?.let { u ->
                HorizontalDivider()
                Text(
                    "Загрузка банка: ${u.planId} · ${u.stage}" + if (u.total > 0) " (${u.done}/${u.total})" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (u.active) {
                    if (u.total > 0) {
                        val frac = (u.done.toFloat() / u.total.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                } else {
                    Text(
                        if (u.stage == "done") "загрузка завершена" else "загрузка не завершена; банк мог остаться невалидным/пустым",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (u.stage == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
