@file:OptIn(ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import fm1.core.Tutor
import fm1.core.TutorCourse
import fm1.core.TutorStep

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
        Text("An OpenAI-compatible endpoint writes short interactive lessons from each firmware's README: a planner reads the manual, then each section is written by its own agent. The key is stored only on this phone.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(url, { url = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Endpoint") }, placeholder = { Text("https://api.openai.com/v1") })
        OutlinedTextField(key, { key = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        OutlinedTextField(model, { model = it; saved = false }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), label = { Text("Model") }, placeholder = { Text("gpt-4o-mini") })
        OutlinedTextField(
            systemPrompt, { systemPrompt = it; saved = false }, Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp), minLines = 4, maxLines = 10,
            label = { Text("System prompt") },
            supportingText = { Text("Optional. Leave empty for the built-in tutor prompt; write it to change the lesson language or tone, for example: \"Write the lesson in English\". It is given to the planner and to every section writer.") },
            placeholder = { Text("Write the lesson in English, calmly and briefly…") },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ vm.saveTutorSettings(url, key, model, systemPrompt); saved = true; onSaved?.invoke() }) { Text(if (saved) "Saved" else "Save tutor settings") }
            if (saved) Text("Ready", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ControlChip(name: String, active: Boolean) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = if (active) 4.dp else 0.dp,
    ) { Text(name, Modifier.padding(horizontal = 9.dp, vertical = 7.dp), fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, style = MaterialTheme.typography.labelMedium) }
}

/** The static FM-1 control map used by the light tutor: highlights the next control without needing an emulator. */
@Composable
private fun TutorBoard(highlight: String?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("FM-1 controls", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in Tutor.CONTROLS) ControlChip(c, c == highlight)
        }
    }
}

private fun stepsOf(course: TutorCourse): List<Pair<String, TutorStep>> =
    course.modules.flatMap { m -> m.steps.map { m.title to it } }

@Composable
fun TutorScreen(vm: CrateViewModel, id: String) {
    val e = vm.tutorEntry?.takeIf { it.id == id } ?: vm.entry(id)
    val course = vm.tutor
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
            if (e != null && Emulator.available && e.sha256 != null) IconButton({ vm.preview(e) }) { Icon(Icons.Rounded.PlayArrow, "Try in emulator") }
        }

        if (course == null || course.modules.isEmpty()) {
            Panel {
                Text(if (vm.tutorLoading) "Building a lesson" else "Learn this firmware", style = MaterialTheme.typography.titleLarge)
                if (vm.tutorLoading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(vm.tutorProgress ?: "Reading the README…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("Tutor reads this firmware's README and turns it into a short, hands-on lesson. You play the steps on your own FM-1 and tap Done. Light mode works without an emulator.", style = MaterialTheme.typography.bodyMedium)
                    vm.tutorError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    if (!vm.tutorConfigured()) {
                        Text("Add your endpoint and key first.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    Button({ if (e != null) vm.generateTutor(e, force = true) }, enabled = e != null && !vm.tutorLoading) { Text(if (vm.tutorConfigured()) "Generate lesson" else "Generate lesson (setup needed)") }
                }
            }
            if (!vm.tutorConfigured()) TutorSettingsPanel(vm)
        } else {
            val steps = remember(course) { stepsOf(course) }
            val idx = vm.tutorIndex.coerceIn(0, steps.lastIndex)
            val (moduleTitle, step) = steps[idx]
            val last = idx == steps.lastIndex
            LinearProgressIndicator({ (idx + 1f) / steps.size.coerceAtLeast(1) }, Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(course.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text("${idx + 1} / ${steps.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(moduleTitle, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Panel {
                Text(step.text, style = MaterialTheme.typography.bodyLarge)
                if (!step.expect.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Expect: ${step.expect}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                step.source?.takeIf { it.isNotBlank() }?.let { src ->
                    Spacer(Modifier.height(8.dp))
                    Text(src, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            val highlight = step.highlight
            if (highlight != null) {
                Panel(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text("Next control", style = MaterialTheme.typography.labelLarge)
                    Text(highlight, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            TutorBoard(highlight)
            if (step.demo.isNotEmpty()) {
                Text("The app can demonstrate this step on the emulator (${step.demo.joinToString { a -> a.turn?.let { "turn $it" } ?: (a.key ?: "?") }})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.tutorMove(-1) }, enabled = idx > 0, modifier = Modifier.weight(1f)) { Text("Back") }
                Button({ if (last) vm.tutorRestart() else vm.tutorMove(1) }, modifier = Modifier.weight(2f)) { Text(if (last) "Finish · start over" else "I did it — next") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ if (e != null) vm.generateTutor(e, force = true) }, enabled = !vm.tutorLoading) { Text("Regenerate") }
                Spacer(Modifier.weight(1f))
                TextButton({ vm.tutorRestart() }) { Text("Restart") }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (e != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Setup", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Start)
            }
            TutorSettingsPanel(vm)
        }
    }
}
