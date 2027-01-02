@file:OptIn(ExperimentalMaterial3Api::class)

package com.toonvank.crate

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fm1.core.DeviceMatcher
import fm1.core.DrumsEdge
import fm1.core.MagentaManifest
import fm1.core.MagentaPattern
import fm1.core.TinyAudioManifest
import kotlin.random.Random

/**
 * ВРЕМЕННАЯ вкладка «Лаборатория моделей»: проверка генеративных моделей на телефоне.
 * Magenta drums: стиль/bars/seed → паттерн 9×16 (маски) → «Применить к треку» (0..7) через общий
 * путь `GeneratedPatternStore` + fm1_template_apply (confirm=false — план, confirm=true — LCP).
 * TinyAudio-MF / Stable Audio 3: prompt/durationMs/seed/engine → WAV в Samples inbox + Play.
 * Где модель не скачана/не настроена — понятная ошибка и кнопка в настройки.
 */
@Composable
fun ModelsScreen(vm: CrateViewModel, embedded: Boolean = false) {
    val st by vm.assistant.state.collectAsState()
    val caps = vm.deviceCaps
    val scroll = rememberScrollState()
    val p = st.magentaPattern

    // Drums Edge (2026, on-device, default) controls
    var dStyle by remember { mutableStateOf("funk") }
    var dBpm by remember { mutableStateOf(110f) }
    var dHeat by remember { mutableStateOf(0.9f) }
    var dFill by remember { mutableStateOf(false) }
    var dBar by remember { mutableStateOf(1) }
    var dSeedText by remember { mutableStateOf(Random.nextInt(1, 999_999).toString()) }
    var confirmDrumsApply by remember { mutableStateOf(false) }
    val de = st.drumsEdgePattern
    val dTrack = st.drumsEdgeTrack.coerceIn(0, 7)

    // Magenta controls (legacy)
    var style by remember { mutableStateOf("groove") }
    var bars by remember { mutableStateOf(1) }
    var seedText by remember { mutableStateOf(Random.nextInt(1, 999_999).toString()) }
    var localError by remember { mutableStateOf<String?>(null) }
    var confirmApply by remember { mutableStateOf(false) }
    val track = st.patternTrack.coerceIn(0, 7)

    // Texture controls
    var prompt by remember { mutableStateOf("") }
    var durationText by remember { mutableStateOf("1000") }
    var texSeed by remember { mutableStateOf("0") }
    var engine by remember { mutableStateOf("auto") }

    val launched = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!launched.value) {
            launched.value = true
            vm.assistant.checkMagentaModel()
            vm.assistant.checkTinyAudioModel()
        }
    }

    Column(
        Modifier.fillMaxSize().then(if (embedded) Modifier else Modifier.systemBarsPadding()).verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(if (embedded) "Генерация" else "Лаборатория моделей", style = MaterialTheme.typography.titleLarge)
        Text(
            "Генеративные модели на телефоне: Drums Edge, Magenta drums и TinyAudio-MF / Stable Audio 3. Генерация работает офлайн; применение паттерна к треку — только с подключённым FM-1 (LCP, USB или BLE).",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!caps.canUseLcp) Text(
            "Применение к FM-1 недоступно: ${caps.reason ?: DeviceMatcher.NEED_LOOM8}. Генерация и пресеты работают.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp),
        )

        // ================= Лупы (MIDI) — stage 2 (beta.9) =================
        MidiLoopsSection(vm)

        // ================= Drums Edge (2026, on-device) — default =================
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Drums Edge (2026, on-device) — по умолчанию", style = MaterialTheme.typography.titleSmall)
        Text(
            "OptimAI Drums Edge (HuggingFace 2026, Apache-2.0): вся модель — один файл drums.bin 453 КБ (2-слойный GRU 192 + головы hit/feel) " +
                "внутри APK, чистый Kotlin-порт, без сети/ключей/WebView. 32 шага (2 такта 4/4) × 9 барабанов, velocity и микротайминг; " +
                "seed — детерминированный numpy PCG64 (одинаковый seed/style/bpm/heat/fill/bar = тот же паттерн). " +
                "Стили rock/funk/jazz/latin/hiphop/soul/afrocuban/neworleans; Magenta 1 оставлена ниже как legacy.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Стиль", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (row in DrumsEdge.STYLES.chunked(4)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    for (s in row) {
                        FilterChip(selected = dStyle == s, onClick = { dStyle = s }, label = { Text(s, style = MaterialTheme.typography.labelSmall) })
                    }
                }
            }
        }
        Text("BPM: ${dBpm.toInt()} (60..200)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Slider(value = dBpm, onValueChange = { dBpm = it }, valueRange = 60f..200f, modifier = Modifier.fillMaxWidth())
        Text("Heat: ${"%.2f".format(dHeat)} (ниже — безопаснее, выше — рискованнее; 0.1..2.0)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = dHeat, onValueChange = { dHeat = it }, valueRange = 0.1f..2f, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Fill", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilterChip(selected = !dFill, onClick = { dFill = false }, label = { Text("без филла", style = MaterialTheme.typography.labelSmall) })
            FilterChip(selected = dFill, onClick = { dFill = true }, label = { Text("Fill (сбивка)", style = MaterialTheme.typography.labelSmall) })
        }
        Text("Бар (какой такт 2-барной генерации оставить: 1 или 2)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (b in 1..DrumsEdge.GENERATED_BARS) {
                FilterChip(selected = dBar == b, onClick = { dBar = b }, label = { Text("$b бар", style = MaterialTheme.typography.labelSmall) })
            }
            Text("16 шагов = 1 бар", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                dSeedText, { dSeedText = it.filter { c -> c.isDigit() }.take(19) },
                Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text("Seed (PCG64)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedButton(onClick = { dSeedText = Random.nextInt(1, 999_999).toString() }) { Text("Случайный") }
        }
        Button(
            onClick = {
                val seed = dSeedText.trim().toLongOrNull()
                if (seed == null) localError = "Seed должен быть неотрицательным целым (например 12345)"
                else {
                    localError = null
                    vm.assistant.generateDrumsEdgePattern(dStyle, dBpm.toDouble(), dHeat.toDouble(), dFill, seed, dBar)
                }
            },
            enabled = !st.drumsEdgeBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) { Text(if (st.drumsEdgeBusy) "Генерация Drums Edge…" else "Сгенерировать") }
        if (st.drumsEdgeBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        st.drumsEdgeMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
        st.drumsEdgeError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        if (de != null) {
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Паттерн ${de.id} · Drums Edge · ${de.style} · bpm ${de.bpm} · heat ${de.heat} · fill ${de.fill} · bar ${de.bars} · seed ${de.seed} · шагов ON: ${MagentaPattern.totalOn(de.masks)}/16",
                        style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
                    )
                    Text("Маски 9 классов × 16 шагов (x = шаг включён; velocity 1..127 и lateness сохранены в шаблоне для превью/будущего; на FM-1 сейчас передаются только шаги/маски — velocity/lateness не применяются):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // 9 x 16 grid
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("класс", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(76.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (step in 0 until DrumsEdge.STEPS_PER_BAR) {
                            Text(
                                "%x".format(step % 16),
                                style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                    for (c in DrumsEdge.CLASSES) {
                        val mask = de.masks[c] ?: 0
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(c, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, modifier = Modifier.width(76.dp), maxLines = 1)
                            for (step in 0 until DrumsEdge.STEPS_PER_BAR) {
                                val on = ((mask shr step) and 1) == 1
                                Box(
                                    Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(2.dp))
                                        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                                )
                            }
                        }
                    }
                    Text(
                        "Kit-маппинг: " + DrumsEdge.CLASSES.joinToString(", ") { "$it→${MagentaPattern.KIT_MAP.getValue(it)}" },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(de.seedNote ?: DrumsEdge.SEED_NOTE, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                    Text("Трек назначения (drum track)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                        for (t in 0..7) {
                            FilterChip(
                                selected = dTrack == t,
                                onClick = { vm.assistant.setDrumsEdgeTrack(t) },
                                label = { Text("T${t + 1}", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        OutlinedButton(
                            onClick = { vm.assistant.applyDrumsEdgePattern(dTrack, false) },
                            enabled = !st.drumsEdgeApplyBusy && !st.drumsEdgeBusy,
                        ) { Text(if (st.drumsEdgeApplyBusy && st.drumsEdgeApplyPlan == null) "План…" else "План") }
                        Button(
                            onClick = { confirmDrumsApply = true },
                            enabled = !st.drumsEdgeApplyBusy && !st.drumsEdgeBusy && caps.canUseLcp,
                        ) { Text(if (st.drumsEdgeApplyBusy) "Применение…" else "Применить к треку T${dTrack + 1}") }
                    }
                    if (!caps.canUseLcp) Text(
                        "Применить к треку: ${caps.reason ?: DeviceMatcher.NEED_LOOM8} (LCP работает по USB и BLE).",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                    )
                    st.drumsEdgeApplyPlan?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                    }
                    st.drumsEdgeApplyResult?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    st.drumsEdgeApplyError?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        // ================= Magenta drums (legacy) =================
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Magenta 1 — legacy (2021), временно только для проверки", style = MaterialTheme.typography.titleSmall)
        Text(
            "На устройстве: @magenta/music 1.23.1 (2021), checkpoint drums_2bar_lokl_small (2018). Модель старше 2 лет — " +
                "поэтому панель помечена legacy и оставлена только как временный тест на телефоне.\n" +
                "Magenta RealTime 3 (google/magenta-realtime-3, дек. 2026) — это аудио-модель (48 кГц стерео, 2.3B, Apple Silicon/GPU), " +
                "не MIDI-генератор; на S22 (Snapdragon, телефон) не запускается, поэтому заменой этому тесту не является.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ModelStatusCard(
            ready = st.magentaModelReady,
            busy = st.magentaModelBusy,
            message = st.magentaModelMessage,
            error = st.magentaModelError,
            readyText = "Модель Magenta drums (legacy 2021) готова (${MagentaManifest.SIZE_LABEL}, офлайн)",
            missingText = "Модель Magenta drums (legacy 2021) не скачана (${MagentaManifest.SIZE_LABEL})",
            downloadLabel = "Скачать Magenta drums (legacy)",
            onDownload = { vm.assistant.downloadMagentaModel() },
            onCheck = { vm.assistant.checkMagentaModel() },
            onCancel = { vm.assistant.cancelMagentaModelDownload() },
            onSettings = { vm.openSettings(SettingsSection.ASSISTANT) },
        )

        Text("Стиль", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            for (s in MagentaPattern.STYLES.keys) {
                FilterChip(selected = style == s, onClick = { style = s }, label = { Text(s, style = MaterialTheme.typography.labelSmall) })
            }
        }
        Text("Bars", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (b in 1..MagentaPattern.GENERATED_BARS) {
                FilterChip(selected = bars == b, onClick = { bars = b }, label = { Text("$b бар", style = MaterialTheme.typography.labelSmall) })
            }
            Text("16 шагов = 1 бар (берётся выбранный бар из 2-барной генерации)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                seedText, { seedText = it.filter { c -> c.isDigit() || c == '-' }.take(12) },
                Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text("Seed") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedButton(onClick = { seedText = Random.nextInt(1, 999_999).toString() }) { Text("Случайный") }
        }
        Button(
            onClick = {
                val seed = seedText.trim().toLongOrNull()
                if (seed == null) localError = "Seed должен быть целым числом (например 12345)"
                else {
                    localError = null
                    vm.assistant.generateMagentaPattern(style, bars, seed)
                }
            },
            enabled = !st.patternBusy && !st.magentaModelBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) { Text(if (st.patternBusy) "Генерация паттерна…" else "Сгенерировать паттерн") }
        localError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        if (st.patternBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        st.patternMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
        st.patternError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }

        if (p != null) {
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Паттерн ${p.id} · ${p.style} · bars ${p.bars} · seed ${p.seed} · шагов ON: ${MagentaPattern.totalOn(p.masks)}/16",
                        style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
                    )
                    Text("Маски 9 классов × 16 шагов (x = шаг включён):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // 9 x 16 grid
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("класс", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(76.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (step in 0 until MagentaPattern.STEPS_PER_BAR) {
                            Text(
                                "%x".format(step % 16),
                                style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                    for (c in MagentaPattern.CLASSES) {
                        val mask = p.masks[c] ?: 0
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(c, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, modifier = Modifier.width(76.dp), maxLines = 1)
                            for (step in 0 until MagentaPattern.STEPS_PER_BAR) {
                                val on = ((mask shr step) and 1) == 1
                                Box(
                                    Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(2.dp))
                                        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                                )
                            }
                        }
                    }
                    Text(
                        "Kit-маппинг: " + MagentaPattern.CLASSES.joinToString(", ") { "$it→${MagentaPattern.KIT_MAP.getValue(it)}" },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Text("Трек назначения (drum track)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                        for (t in 0..7) {
                            FilterChip(
                                selected = track == t,
                                onClick = { vm.assistant.setPatternTrack(t) },
                                label = { Text("T${t + 1}", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        OutlinedButton(
                            onClick = { vm.assistant.applyMagentaPattern(track, false) },
                            enabled = !st.patternApplyBusy && !st.patternBusy,
                        ) { Text(if (st.patternApplyBusy && st.patternApplyPlan == null) "План…" else "План") }
                        Button(
                            onClick = { confirmApply = true },
                            enabled = !st.patternApplyBusy && !st.patternBusy && caps.canUseLcp,
                        ) { Text(if (st.patternApplyBusy) "Применение…" else "Применить к треку T${track + 1}") }
                    }
                    if (!caps.canUseLcp) Text(
                        "Применить к треку: ${caps.reason ?: DeviceMatcher.NEED_LOOM8} (LCP работает по USB и BLE).",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                    )
                    st.patternApplyPlan?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                    }
                    st.patternApplyResult?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    st.patternApplyError?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        // ================= TinyAudio-MF / Stable Audio 3 =================
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("TinyAudio-MF / Stable Audio 3 (текстура → WAV в Samples inbox)", style = MaterialTheme.typography.titleSmall)
        ModelStatusCard(
            ready = st.tinyAudioModelReady,
            busy = st.tinyAudioModelBusy,
            message = st.tinyAudioModelMessage,
            error = st.tinyAudioModelError,
            readyText = "Модель TinyAudio-MF готова (${TinyAudioManifest.SIZE_LABEL}, офлайн)",
            missingText = "Модель TinyAudio-MF не скачана (${TinyAudioManifest.SIZE_LABEL}); для engine=cloud нужен настроенный провайдер SA3",
            downloadLabel = "Скачать TinyAudio-MF",
            onDownload = { vm.assistant.downloadTinyAudioModel() },
            onCheck = { vm.assistant.checkTinyAudioModel() },
            onCancel = { vm.assistant.cancelTinyAudioModelDownload() },
            onSettings = { vm.openSettings(SettingsSection.ASSISTANT) },
        )
        OutlinedTextField(
            prompt, { prompt = it },
            Modifier.fillMaxWidth().padding(top = 4.dp),
            shape = RoundedCornerShape(16.dp),
            label = { Text("Prompt (звук/текстура)") },
            supportingText = { Text("пример: low sub boom · metal chain rattle · heavy door slams shut") },
            maxLines = 3,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                durationText, { durationText = it.filter { c -> c.isDigit() }.take(4) },
                Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text("durationMs (200..2000)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedTextField(
                texSeed, { texSeed = it.filter { c -> c.isDigit() || c == '-' }.take(12) },
                Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text("Seed (0 = по умолч.)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        Text("Engine", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((e, hint) in listOf("auto" to "auto", "local" to "local (TinyAudio-MF)", "cloud" to "cloud (SA3)")) {
                FilterChip(selected = engine == e, onClick = { engine = e }, label = { Text(hint, style = MaterialTheme.typography.labelSmall) })
            }
        }
        Button(
            onClick = {
                val dur = durationText.trim().toIntOrNull()
                val seed = texSeed.trim().toLongOrNull() ?: 0L
                if (dur == null || dur !in 200..2000) localError = "durationMs должен быть числом 200..2000 (например 1000)"
                else {
                    localError = null
                    vm.assistant.generateTexture(prompt, dur, seed, engine)
                }
            },
            enabled = !st.textureBusy && !st.tinyAudioModelBusy,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) { Text(if (st.textureBusy) "Генерация WAV…" else "Сгенерировать WAV") }
        if (st.textureBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        st.textureMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
        st.textureError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp)) }
        if (st.textureError != null) {
            OutlinedButton(onClick = { vm.openSettings(SettingsSection.ASSISTANT) }, modifier = Modifier.padding(top = 4.dp)) { Text("Открыть настройки (модели и SA3)") }
        }
        st.textureFile?.let { file ->
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Сгенерированный WAV", style = MaterialTheme.typography.titleSmall)
                    Text(file, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                    st.texturePath?.let { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val playing = st.modelsPlaying == file
                        Button(onClick = { vm.assistant.playModelsFile(file) }) {
                            Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Стоп" else "Играть", Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (playing) "Стоп" else "Play")
                        }
                        Text("файл лежит в Samples inbox — его можно выбрать в «Replace» на вкладке Samples", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (confirmDrumsApply && de != null) {
        AlertDialog(
            onDismissRequest = { confirmDrumsApply = false },
            title = { Text("Применить паттерн Drums Edge к треку T${dTrack + 1}?") },
            text = {
                Text(
                    "Паттерн ${de.id} (Drums Edge, ${de.style}, bpm ${de.bpm}, bar ${de.bars}, seed ${de.seed}). Будут переключены только отличающиеся drum-шаги звуков кита " +
                        "на треке T${dTrack + 1} (страница 0, шаги 0..15); прочие звуки, треки и сэмплы не трогаются. " +
                        "После записи тул перечитает шаги и проверит совпадение с масками.",
                )
            },
            confirmButton = { Button({ confirmDrumsApply = false; vm.assistant.applyDrumsEdgePattern(dTrack, true) }) { Text("Применить") } },
            dismissButton = { TextButton({ confirmDrumsApply = false }) { Text("Отмена") } },
        )
    }

    if (confirmApply && p != null) {
        AlertDialog(
            onDismissRequest = { confirmApply = false },
            title = { Text("Применить паттерн к треку T${track + 1}?") },
            text = {
                Text(
                    "Паттерн ${p.id} (${p.style}, bars ${p.bars}). Будут переключены только отличающиеся drum-шаги звуков кита " +
                        "на треке T${track + 1} (страница 0, шаги 0..15); прочие звуки, треки и сэмплы не трогаются. " +
                        "После записи тул перечитает шаги и проверит совпадение с масками.",
                )
            },
            confirmButton = { Button({ confirmApply = false; vm.assistant.applyMagentaPattern(track, true) }) { Text("Применить") } },
            dismissButton = { TextButton({ confirmApply = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun ModelStatusCard(
    ready: Boolean,
    busy: Boolean,
    message: String?,
    error: String?,
    readyText: String,
    missingText: String,
    downloadLabel: String,
    onDownload: () -> Unit,
    onCheck: () -> Unit,
    onCancel: () -> Unit,
    onSettings: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val dot = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dot))
                Text(if (ready) readyText else missingText, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (ready) {
                    OutlinedButton(onClick = onCheck, enabled = !busy) { Text("Проверить") }
                } else {
                    Button(onClick = onDownload, enabled = !busy) { Text(if (busy) "Загрузка…" else downloadLabel) }
                    if (busy) OutlinedButton(onClick = onCancel) { Text("Отмена") }
                }
            }
            if (busy || message != null || error != null) {
                Text(
                    error ?: message ?: "Загрузка…",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!ready) {
                TextButton(onClick = onSettings, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                    Text("Настройки → Assistant → Генеративные модели", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}