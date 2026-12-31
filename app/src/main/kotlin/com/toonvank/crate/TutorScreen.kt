@file:OptIn(ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fm1.core.Tutor
import fm1.core.TutorCourse
import fm1.core.TutorGoal

/** What each learning goal means for the lesson, shown under the LIVE / PRODUCTION / OTHER chips. */
fun tutorGoalDescription(goal: TutorGoal): String = when (goal) {
    TutorGoal.LIVE ->
        "Лайв 2–3 минуты: house/techno сет (124–130 BPM, 4-on-floor, offbeat hat, 16 шагов), который проходит через все функции FM-1 — транспорт, паттерны/страницы, кик/перк/бас/лид, фильтр, огибающие, FX, переходы (x0x и LOOM-8)."
    TutorGoal.PRODUCTION ->
        "Создать трек: саунд-дизайн → паттерн/шаги → бас/аккорды → аранжировка/сцены → FX/микс → сохранение (x0x и LOOM-8)."
    TutorGoal.OTHER ->
        "Обзор: управление, кнопки, ручки, движки и основные функции x0x или LOOM-8 без обязательного трека."
}

/** Three chips to pick what the owner wants from the lesson; saved as `tutor_goal`. */
@Composable
fun TutorGoalPicker(current: TutorGoal, onPick: (TutorGoal) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TutorGoal.entries.forEach { g ->
                FilterChip(
                    selected = current == g,
                    onClick = { onPick(g) },
                    label = { Text(g.title) },
                    leadingIcon = if (current == g) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                    } else null,
                )
            }
        }
        Text(tutorGoalDescription(current), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** OpenAI-compatible endpoint + API key used only for generating lessons. Also shown in Settings. */
@Composable
fun TutorSettingsPanel(vm: CrateViewModel, onSaved: (() -> Unit)? = null) {
    var url by remember(vm.tutorUrl) { mutableStateOf(vm.tutorUrl) }
    var key by remember(vm.tutorKey) { mutableStateOf(vm.tutorKey) }
    var model by remember(vm.tutorModel) { mutableStateOf(vm.tutorModel) }
    var systemPrompt by remember(vm.tutorSystemPrompt) { mutableStateOf(vm.tutorSystemPrompt) }
    var saved by remember { mutableStateOf(false) }
    Panel {
        Text("Tutor", style = MaterialTheme.typography.titleLarge)
        Text("Встроенные уроки по x0x и LOOM-8 (LIVE, PRODUCTION, обзор) уже лежат в приложении как JSON-файлы и работают без сети и API-ключа. Endpoint и ключ ниже нужны только для необязательной AI-генерации уроков по README прошивки; ключ хранится только на этом телефоне.", style = MaterialTheme.typography.bodyMedium)
        Text(Tutor.X0X_ONLY, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Цель обучения", style = MaterialTheme.typography.titleSmall)
        TutorGoalPicker(vm.tutorGoal, { vm.chooseTutorGoal(it); saved = false })
        TutorPhysicalPanel(vm)
        OutlinedTextField(url, { url = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Endpoint") }, placeholder = { Text(Tutor.DEFAULT_ENDPOINT) })
        OutlinedTextField(key, { key = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        OutlinedTextField(model, { model = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Model") }, placeholder = { Text(Tutor.DEFAULT_MODEL) })
        OutlinedTextField(
            systemPrompt, { systemPrompt = it; saved = false }, Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp), minLines = 4, maxLines = 10,
            label = { Text("System prompt") },
            supportingText = { Text("Optional. Leave empty for the built-in tutor prompt; write it to change the lesson language or tone, for example: \"Write the lesson in English\". It is given to the planner and to every section writer.") },
            placeholder = { Text("Write the lesson in English, calmly and briefly…") },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ vm.saveTutorSettings(url, key, model, systemPrompt, vm.tutorGoal); saved = true; onSaved?.invoke() }) { Text(if (saved) "Saved" else "Save tutor settings") }
            if (saved) Text("Ready", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * The tutor: once a lesson exists it is played on the full-screen virtual FM-1 (see [TutorStage]):
 * the firmware runs on the emulator, each step's action is applied to it through the emulator's
 * MIDI API, and small translucent annotations with highlight, progress and next/prev sit over the
 * controls without blocking them. Before a lesson exists this screen only offers to generate one.
 * Tutor teaches x0x only; other firmwares see a short note instead of the generator.
 */
@Composable
fun TutorScreen(vm: CrateViewModel, id: String) {
    val e = vm.tutorEntry?.takeIf { it.id == id } ?: vm.entry(id)
    val course = vm.tutor
    val supported = e == null || Tutor.supports(e)
    if (course != null && course.modules.isNotEmpty() && supported) {
        if (vm.tutorPhysical) TutorPhysicalStage(vm, e, course) else TutorStage(vm, e, course)
        return
    }
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).systemBarsPadding().padding(horizontal = 16.dp).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text("Tutor", style = MaterialTheme.typography.headlineMedium)
                if (e != null) Text(e.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        if (!supported) {
            Panel {
                Text(Tutor.X0X_ONLY, style = MaterialTheme.typography.titleLarge)
                Text("Tutor пока умеет учить только прошивки семейства x0x и LOOM-8 (включая LOOM-8 v0.46): для них есть встроенные уроки и физический транспорт. Для остальных прошивок уроки не строятся.", style = MaterialTheme.typography.bodyMedium)
            }
            TutorSettingsPanel(vm)
            Spacer(Modifier.height(12.dp))
            return@Column
        }
        Panel {
            Text(if (vm.tutorLoading) "Building a lesson" else "Урок FM-1", style = MaterialTheme.typography.titleLarge)
            if (vm.tutorLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(vm.tutorProgress ?: "Reading the README…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Встроенный урок идёт по шагам на виртуальной FM-1: подсказки и чипы появляются рядом с нужной кнопкой или ручкой, экран не блокируется. Шаг можно сделать самому или нажать «Выполнить за меня» — движок сыграет действия через эмулятор. Физический FM-1 можно держать рядом и повторять; для него в настройках выбирается прошивка x0x или LOOM-8 v0.46.", style = MaterialTheme.typography.bodyMedium)
                Text("Цель обучения", style = MaterialTheme.typography.titleSmall)
                TutorGoalPicker(vm.tutorGoal, { vm.chooseTutorGoal(it) })
                vm.tutorError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Button({ if (e != null) vm.loadBundledTutor(e, vm.tutorGoal) }, enabled = e != null && !vm.tutorLoading) { Text("Открыть урок") }
                Text("Уроки LIVE / PRODUCTION / OTHER встроены в приложение (assets/tutor). AI-генерация ниже — необязательный запасной путь.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (vm.tutorConfigured()) {
                    OutlinedButton({ if (e != null) vm.generateTutor(e, force = true) }, enabled = e != null && !vm.tutorLoading) { Text("Сгенерировать через AI") }
                }
            }
        }
        if (e != null && supported) TutorHardwarePanel(vm, e)
        TutorSettingsPanel(vm)
        Spacer(Modifier.height(12.dp))
    }
}