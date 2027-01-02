package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import fm1.core.CatalogEntry
import fm1.core.DeviceMatcher
import fm1.core.DeviceTransport

/**
 * Attaching a locally downloaded `.fwsc` to a record the hub cannot download or install
 * (`linkOnly`, `externalInstall`, no package). The file lives in the app's own storage; once
 * attached, Install/Flash goes through the usual install flow. Records the hub can install
 * keep their normal behaviour.
 */
@Composable
fun LocalFileSection(vm: CrateViewModel, e: CatalogEntry, modifier: Modifier = Modifier) {
    val f = vm.localFile(e.id)
    if (e.installable && f == null) return
    val caps = vm.deviceCaps
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.attachLocalFile(e.id, uri)
    }
    Panel(modifier) {
        Text("Локальный файл прошивки", style = MaterialTheme.typography.titleMedium)
        if (e.installable) {
            Text("Обычная установка из хаба доступна. Локальный файл используется только если ты его прикрепил сам.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val why = when {
                e.linkOnly -> "только ссылка на страницу автора"
                e.externalInstall -> "внешняя установка"
                e.pkgPath == null -> "нет файла в хабе"
                else -> "установка из хаба недоступна"
            }
            Text(
                "Из хаба эту прошивку скачать/установить нельзя ($why). Скачай .fwsc сам (страница автора) и прикрепи его сюда — тогда установка пойдёт из коллекции обычным путём.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (f == null) {
            Button({ pick.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.AttachFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Прикрепить файл (.fwsc)")
            }
        } else {
            Surface(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(f.fileName, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "%.0f КБ · sha256 %s…${if (f.product.isNotBlank()) " · ${f.product}" else ""}".format(f.size / 1024.0, f.sha256.take(12)),
                        style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Прикреплено ${dateTime(f.addedAt)} · хранится в приложении", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            val usb = caps.connected && caps.transport == DeviceTransport.USB
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    { vm.installLocal(e) },
                    enabled = usb && !vm.installer.busy,
                    modifier = Modifier.weight(1f),
                ) { Icon(Icons.Rounded.Usb, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Установить из файла") }
                OutlinedButton({ vm.previewLocal(e) }, enabled = Emulator.available) { Text("Проверить") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ pick.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) { Text("Заменить файл") }
                TextButton({ vm.detachLocalFile(e.id) }) { Text("Убрать") }
            }
            if (!usb) Text(
                "Установка из файла: ${if (!caps.connected) DeviceMatcher.NOT_CONNECTED else if (!caps.firmware.supported) DeviceMatcher.NEED_LOOM8 else DeviceMatcher.NEED_USB}",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Small row-level control for records the hub cannot install: attach a local file, or install it once attached. */
@Composable
fun LocalFileIcon(vm: CrateViewModel, e: CatalogEntry) {
    if (e.installable) return
    val f = vm.localFile(e.id)
    val caps = vm.deviceCaps
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.attachLocalFile(e.id, uri)
    }
    if (f == null) {
        IconButton({ pick.launch(arrayOf("*/*")) }, Modifier.size(36.dp)) { Icon(Icons.Rounded.AttachFile, "Прикрепить файл для ${e.name}", Modifier.size(22.dp)) }
    } else {
        IconButton({ vm.installLocal(e) }, Modifier.size(36.dp), enabled = caps.canWriteFm1) { Icon(Icons.Rounded.Usb, "Установить ${e.name} из локального файла", Modifier.size(22.dp)) }
    }
}

/** Public The Firmware Hub rating and reviews (no sign-in); kept apart from GitHub stars. */
@Composable
fun HubPublicRating(vm: CrateViewModel, e: CatalogEntry, altId: String? = null) {
    val score = vm.catalogRatings[e.id] ?: altId?.let { vm.catalogRatings[it] }
    val reviews = vm.hubReviews[e.id] ?: altId?.let { vm.hubReviews[it] }
    if (score == null && reviews == null) return
    Panel {
        Text("The Firmware Hub", style = MaterialTheme.typography.titleMedium)
        if (score != null && score.votes > 0) {
            Text(
                "★ %.2f · %d %s".format(score.average, score.votes, if (score.votes == 1) "голос" else "голосов") +
                    " — рейтинг сообщества на thefirmwarehub.com (не GitHub stars)",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else Text("Пока нет голосов на хабе.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        reviews?.let { r ->
            if (r.votes > 0) {
                val parts = (5 downTo 1).joinToString(" · ") { st -> "$st★ ${r.distribution[st] ?: 0}" }
                Text("Распределение: $parts", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (r.lines.isEmpty()) {
                Text("Отзывов с текстом пока нет.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                for (l in r.lines.take(12)) {
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text("${"★".repeat(l.stars)}${"☆".repeat(5 - l.stars)}" + (if (l.day.isNotBlank()) " · ${l.day}" else ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(l.note, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Text("Отзывы: thefirmwarehub.com", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}