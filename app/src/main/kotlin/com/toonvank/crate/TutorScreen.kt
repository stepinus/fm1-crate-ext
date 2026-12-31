@file:OptIn(ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fm1.core.Tutor
import fm1.core.TutorCourse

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
        Text("An OpenAI-compatible endpoint writes short interactive lessons from each firmware's README: a planner reads the manual, then each section is written by its own agent. Steps are played on the virtual FM-1 in the app. The key is stored only on this phone.", style = MaterialTheme.typography.bodyMedium)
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
            Button({ vm.saveTutorSettings(url, key, model, systemPrompt); saved = true; onSaved?.invoke() }) { Text(if (saved) "Saved" else "Save tutor settings") }
            if (saved) Text("Ready", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * The tutor: once a lesson exists it is played on the full-screen virtual FM-1 (see [TutorStage]):
 * the firmware runs on the emulator, each step's action is applied to it through the emulator's
 * MIDI API, and an annotation card with highlight, progress and next/prev sits over the controls.
 * Before a lesson exists this screen only offers to generate one.
 */
@Composable
fun TutorScreen(vm: CrateViewModel, id: String) {
    val e = vm.tutorEntry?.takeIf { it.id == id } ?: vm.entry(id)
    val course = vm.tutor
    if (course != null && course.modules.isNotEmpty()) {
        TutorStage(vm, e, course)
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
        Panel {
            Text(if (vm.tutorLoading) "Building a lesson" else "Learn this firmware", style = MaterialTheme.typography.titleLarge)
            if (vm.tutorLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(vm.tutorProgress ?: "Reading the README…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Tutor turns this firmware's README into a short, hands-on lesson and plays each step on the virtual FM-1 right in the app, with the control to touch highlighted. You can also follow along on your own FM-1.", style = MaterialTheme.typography.bodyMedium)
                vm.tutorError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (!vm.tutorConfigured()) {
                    Text("Add your API key for ${Tutor.DEFAULT_ENDPOINT} first (the endpoint and model are already filled in).", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Button({ if (e != null) vm.generateTutor(e, force = true) }, enabled = e != null && !vm.tutorLoading) { Text(if (vm.tutorConfigured()) "Generate lesson" else "Generate lesson (add key)") }
            }
        }
        TutorSettingsPanel(vm)
        Spacer(Modifier.height(12.dp))
    }
}