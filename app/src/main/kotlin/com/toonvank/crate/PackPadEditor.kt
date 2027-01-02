package com.toonvank.crate

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fm1.core.GeneratedPad
import fm1.core.Stage3

/**
 * Stage 3D: editing a generated pad before filling it into the bank/kit — loop start/end, slices
 * 4/8/16, audition of a single slice, and «перегенерировать слот с тем же seed». All controls are
 * explicit buttons/fields with visible text (no gesture-only editing): works with keyboard/TalkBack.
 */
@Composable
fun PackPadEditor(pad: GeneratedPad, playing: String?, assistant: AssistantManager) {
    val start0 = (pad.loopStart ?: 0).toString()
    val end0 = (pad.loopEnd ?: pad.frames).toString()
    var loopStart by remember(pad.id, start0) { mutableStateOf(start0) }
    var loopEnd by remember(pad.id, end0) { mutableStateOf(end0) }
    val cuts = pad.slices
    Column(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            "${pad.name} · ${pad.model} · seed ${pad.seed} · ${pad.frames} кадров${pad.category.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Loop", style = MaterialTheme.typography.labelSmall)
            OutlinedTextField(
                value = loopStart, onValueChange = { loopStart = it.filter(Char::isDigit).take(7) },
                modifier = Modifier.width(96.dp), singleLine = true, label = { Text("start") },
            )
            OutlinedTextField(
                value = loopEnd, onValueChange = { loopEnd = it.filter(Char::isDigit).take(7) },
                modifier = Modifier.width(96.dp), singleLine = true, label = { Text("end") },
            )
            Button(
                onClick = { assistant.setPackPadLoop(pad.id, loopStart.toIntOrNull() ?: 0, loopEnd.toIntOrNull() ?: 0) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) { Text("Loop") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { assistant.clearPackPadLoop(pad.id) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) { Text("Без loop", style = MaterialTheme.typography.labelSmall) }
            OutlinedButton(
                onClick = { assistant.setPackPadLoop(pad.id, 0, (pad.frames / 2).coerceAtLeast(1)) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) { Text("Loop 1/2", style = MaterialTheme.typography.labelSmall) }
            OutlinedButton(
                onClick = { assistant.setPackPadLoop(pad.id, 0, (pad.frames / 4).coerceAtLeast(1)) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) { Text("Loop 1/4", style = MaterialTheme.typography.labelSmall) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Slices", style = MaterialTheme.typography.labelSmall)
            for (n in Stage3.SLICE_COUNTS) {
                val padding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                if (cuts.size == n) {
                    Button(onClick = { assistant.setPackPadSlices(pad.id, n) }, contentPadding = padding) { Text("$n") }
                } else {
                    OutlinedButton(onClick = { assistant.setPackPadSlices(pad.id, n) }, contentPadding = padding) { Text("$n") }
                }
            }
            OutlinedButton(
                onClick = { assistant.setPackPadSlices(pad.id, 0) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) { Text("без слайсов", style = MaterialTheme.typography.labelSmall) }
        }
        val total = cuts.size
        if (total > 0) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (i in 0 until total) {
                    val key = "slice:${pad.id}:$i"
                    val padding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    if (playing == key) {
                        Button(onClick = { assistant.playPackSlice(pad.id, i) }, contentPadding = padding) { Text("■ слайс ${i + 1}") }
                    } else {
                        OutlinedButton(onClick = { assistant.playPackSlice(pad.id, i) }, contentPadding = padding) { Text("▶ слайс ${i + 1}") }
                    }
                }
            }
            Text(
                "Аудишн слайса играет только этот кусок; слайсы применяются при заливке (cut points).",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "Слайсов нет: выбери 4/8/16 — слайсы режут сэмпл равными долями и слышны по одному.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { assistant.regeneratePackPad(pad.id) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) { Text("Перегенерировать с тем же seed", style = MaterialTheme.typography.labelSmall) }
        }
    }
}
