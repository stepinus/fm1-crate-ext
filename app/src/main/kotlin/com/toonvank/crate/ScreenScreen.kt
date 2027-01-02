@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.toonvank.crate

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import fm1.core.MirrorFsLights
import fm1.core.MirrorInput
import fm1.core.MirrorProtocol
import fm1.core.ScreenMirror
import kotlinx.coroutines.delay

private val KEY_NAMES = listOf(
    "F3", "F#3", "G3", "G#3", "A3", "A#3", "B3",
    "C4", "C#4", "D4", "D#4", "E4", "F4", "F#4", "G4", "G#4", "A4", "A#4", "B4",
    "C5", "C#5", "D5", "D#5", "E5", "F5", "F#5", "G5",
)

private fun keyNames(mask: Int): List<String> = KEY_NAMES.filterIndexed { i, _ -> mask and (1 shl i) != 0 }

/**
 * The Screen tab: the display of the connected FM-1 (240 x 240), streamed over USB-MIDI.
 *
 * Pixel protocols: fm1-base mirror and Big Screen FS v1. A LOOM-8 v0.46 release (mirror off) or x0x that
 * answers the screen-reader protocol shows its text state instead; x0x/stock without any screen channel
 * gets an explanation. Nothing here ever flashes a firmware.
 */
@Composable
fun ScreenScreen(vm: CrateViewModel, embedded: Boolean = false) {
    val ui = vm.screen
    var shownRev by remember { mutableLongStateOf(0L) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(Unit) { onDispose { vm.disconnectScreen() } }
    LaunchedEffect(Unit) {
        if (vm.screen.status == ScreenStatus.DISCONNECTED && vm.screen.message == null) vm.connectScreen()
    }
    // Coalesce pixel updates to ~60 Hz and drop the picture when a new session starts (revision resets to 0).
    LaunchedEffect(ui.revision) {
        if (ui.revision > 0L) {
            if (ui.revision != shownRev) {
                delay(16)
                shownRev = ui.revision
                picture = runCatching {
                    vm.screenFrame()?.let { Bitmap.createBitmap(it, ScreenMirror.W, ScreenMirror.H, Bitmap.Config.ARGB_8888).asImageBitmap() }
                }.getOrNull()
            }
        } else {
            shownRev = 0L
            picture = null
        }
    }

    val live = ui.status == ScreenStatus.STREAMING || ui.status == ScreenStatus.TEXT_ONLY
    val sub = when (ui.status) {
        ScreenStatus.CONNECTING -> "Looking for an FM-1…"
        ScreenStatus.STREAMING -> listOfNotNull(ui.deviceName, "240 × 240").joinToString(" · ")
        ScreenStatus.TEXT_ONLY -> listOfNotNull(ui.deviceName, "text only").joinToString(" · ")
        ScreenStatus.UNSUPPORTED -> "No screen stream from this firmware"
        ScreenStatus.DISCONNECTED -> ui.message ?: "Not connected"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        if (!embedded) Title("Screen", sub) {
            if (live) FilledTonalIconButton(vm::refreshScreen) { Icon(Icons.Rounded.Refresh, "Refresh the screen") }
        }

        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (ui.status) {
                    ScreenStatus.CONNECTING -> LoadingIndicator(Modifier.size(24.dp))
                    ScreenStatus.STREAMING -> Icon(Icons.Rounded.Cast, null, tint = MaterialTheme.colorScheme.primary)
                    ScreenStatus.TEXT_ONLY -> Icon(Icons.Rounded.Subtitles, null, tint = MaterialTheme.colorScheme.secondary)
                    ScreenStatus.UNSUPPORTED -> Icon(Icons.Rounded.CastConnected, null, tint = MaterialTheme.colorScheme.error)
                    ScreenStatus.DISCONNECTED -> Icon(Icons.Rounded.Cast, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        when (ui.status) {
                            ScreenStatus.CONNECTING -> "Connecting"
                            ScreenStatus.STREAMING -> "Streaming"
                            ScreenStatus.TEXT_ONLY -> "Screen as text"
                            ScreenStatus.UNSUPPORTED -> "Not supported"
                            ScreenStatus.DISCONNECTED -> "Not connected"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ui.message?.takeIf { it != sub }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(vm::connectScreen, enabled = ui.status != ScreenStatus.CONNECTING && !live) { Text("Connect") }
                OutlinedButton(vm::disconnectScreen, enabled = ui.status != ScreenStatus.DISCONNECTED || ui.revision > 0L) { Text("Disconnect") }
            }
        }

        if (picture != null && (ui.status == ScreenStatus.STREAMING || ui.protocol == MirrorProtocol.FM1_BASE || ui.protocol == MirrorProtocol.BIG_SCREEN)) {
            MirrorPicture(picture!!)
        } else {
            ScreenPlaceholder(ui.status)
        }

        IdentityPanel(ui)
        ui.input?.let { InputPanel(it) }
        ui.lights?.let { LightsPanel(it) }
        if (ui.status == ScreenStatus.TEXT_ONLY) {
            if (ui.text != null) TextScreenPanel(ui.text!!, ui)
            TextOnlyNote()
        } else if (ui.status == ScreenStatus.UNSUPPORTED) {
            UnsupportedNote()
        } else if (ui.status == ScreenStatus.DISCONNECTED && picture == null) {
            UnsupportedNote(disconnected = true)
        }
    }
}

/** The live 240 x 240 picture, nearest-neighbour, scaled by whole pixels where the width allows. */
@Composable
private fun MirrorPicture(image: ImageBitmap) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val availPx = with(density) { maxWidth.toPx() }.toInt()
        val cells = if (availPx >= ScreenMirror.W) availPx / ScreenMirror.W else 0
        val side = if (cells >= 1) with(density) { (ScreenMirror.W * cells).toDp() } else maxWidth
        Surface(shape = RoundedCornerShape(18.dp), color = Color.Black, modifier = Modifier.size(side)) {
            Canvas(Modifier.fillMaxSize()) {
                val sidePx = size.width.toInt()
                drawImage(
                    image = image,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(ScreenMirror.W, ScreenMirror.H),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(sidePx, sidePx),
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}

@Composable
private fun ScreenPlaceholder(status: ScreenStatus) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.size(240.dp),
        ) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    when (status) {
                        ScreenStatus.CONNECTING -> Icons.Rounded.Cast
                        ScreenStatus.TEXT_ONLY -> Icons.Rounded.Subtitles
                        else -> Icons.Rounded.TvOff
                    },
                    null,
                    Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    when (status) {
                        ScreenStatus.CONNECTING -> "Waiting for the FM-1's screen…"
                        ScreenStatus.TEXT_ONLY -> "This firmware sends its screen as text."
                        ScreenStatus.UNSUPPORTED -> "This firmware does not stream its screen."
                        ScreenStatus.DISCONNECTED -> "No FM-1 connected."
                        ScreenStatus.STREAMING -> "Waiting for the first frame…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun IdentityPanel(ui: ScreenUiState) {
    val proto = when (ui.protocol) {
        MirrorProtocol.FM1_BASE -> "fm1-base mirror" + (ui.version?.let { " v$it" } ?: "")
        MirrorProtocol.BIG_SCREEN -> "Big Screen FS v1" + (ui.soundName?.let { " · $it" } ?: "")
        MirrorProtocol.SR_TEXT -> "SR screen text"
        null -> null
    }
    if (ui.deviceName == null && proto == null && ui.frames == 0) return
    Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Text("Connected FM-1", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(ui.deviceName ?: "FM-1", style = MaterialTheme.typography.titleMedium)
        val line = listOfNotNull(proto, if (ui.frames > 0) "${ui.frames} picture updates" else null).joinToString(" · ")
        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ui.gaps > 0 || ui.badFrames > 0) {
            Text(
                listOfNotNull(
                    if (ui.gaps > 0) "${ui.gaps} lost frame" + (if (ui.gaps == 1) "" else "s") else null,
                    if (ui.badFrames > 0) "${ui.badFrames} damaged frame" + (if (ui.badFrames == 1) "" else "s") else null,
                ).joinToString(" · ") + " — asked the FM-1 for the whole screen again",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun InputPanel(input: MirrorInput) {
    val heldButtons = ScreenMirror.buttonNames(input.buttons)
    val heldKeys = keyNames(input.keys)
    val turns = input.encoders.mapIndexedNotNull { i, d -> if (d != 0) "${ScreenMirror.ENCODER_NAMES.getOrElse(i) { "E$i" }} ${if (d > 0) "+" else ""}$d" else null }
    Panel {
        Text("Panel", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (heldButtons.isNotEmpty()) Text("Held: ${heldButtons.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        if (heldKeys.isNotEmpty()) Text("Keys: ${heldKeys.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        if (turns.isNotEmpty()) Text("Turned: ${turns.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        Text("MASTER ${input.master} / 4096", style = MaterialTheme.typography.bodyMedium)
        val lit = input.litButtonNames
        val dim = ScreenMirror.buttonNames(input.dimButtons)
        val dimKeys = keyNames(input.dimKeys)
        val litKeys = keyNames(input.litKeys)
        if (lit.isNotEmpty() || litKeys.isNotEmpty()) Text(
            listOfNotNull(
                lit.takeIf { it.isNotEmpty() }?.let { "Lit: ${it.joinToString(", ")}" },
                litKeys.takeIf { it.isNotEmpty() }?.let { "Lit keys: ${it.joinToString(", ")}" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (dim.isNotEmpty() || dimKeys.isNotEmpty()) Text(
            listOfNotNull(
                dim.takeIf { it.isNotEmpty() }?.let { "Dim: ${it.joinToString(", ")}" },
                dimKeys.takeIf { it.isNotEmpty() }?.let { "Dim keys: ${it.joinToString(", ")}" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LightsPanel(lights: MirrorFsLights) {
    Panel {
        Text("Panel lights", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        val lit = ScreenMirror.buttonNames(lights.litButtons.toMask())
        val dim = ScreenMirror.buttonNames(lights.dimButtons.toMask())
        if (lit.isNotEmpty()) Text("Lit: ${lit.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        if (lights.litKeys.isNotEmpty()) Text("Lit keys: ${lights.litKeys.sorted().joinToString(", ") { KEY_NAMES.getOrElse(it) { "K$it" } }}", style = MaterialTheme.typography.bodyMedium)
        if (dim.isNotEmpty()) Text("Dim: ${dim.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (lights.dimKeys.isNotEmpty()) Text("Dim keys: ${lights.dimKeys.sorted().joinToString(", ") { KEY_NAMES.getOrElse(it) { "K$it" } }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (lit.isEmpty() && dim.isEmpty() && lights.litKeys.isEmpty() && lights.dimKeys.isEmpty()) Text("No lights reported.", style = MaterialTheme.typography.bodySmall)
    }
}

private fun Set<Int>.toMask(): Int = fold(0) { m, i -> m or (1 shl i) }

/** Rendered SR text state: page, track, knobs, tempo, playing, plus the raw words. */
@Composable
private fun TextScreenPanel(s: fm1.core.Loom8ScreenState, ui: ScreenUiState) {
    Panel {
        Text("Screen text", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        val chips = buildList {
            s.page?.let { add("Page: $it") }
            if (s.pageIndex != null && s.pageCount != null) add("${s.pageIndex} of ${s.pageCount}")
            s.track?.let { add("Track: $it") }
            s.tempo?.let { add("Tempo: $it") }
            s.playing?.let { add(if (it) "Playing" else "Stopped") }
            s.menu?.let { add("Menu: $it") }
            s.listRow?.let { add("Row: $it") }
        }
        if (chips.isNotEmpty()) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { for (c in chips) Tag(c) }
        if (s.knobs.isNotEmpty()) {
            Text("Knobs", style = MaterialTheme.typography.titleSmall)
            for (k in s.knobs) Text("· $k", style = MaterialTheme.typography.bodyMedium)
        }
        if (s.raw.isNotBlank()) {
            Text("Raw", style = MaterialTheme.typography.titleSmall)
            Text(s.raw, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.revision == 0L) Text("Updated by asking the FM-1 where it is, every 1.5 s.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TextOnlyNote() {
    Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Text("Pixels are off in this firmware", style = MaterialTheme.typography.titleMedium)
        Text("The official LOOM-8 v0.46 release has its screen mirror off (mirror = false): it answers the screen-reader protocol (SR) only, so Crate shows its text state above.", style = MaterialTheme.typography.bodyMedium)
        Text("Pixel mirroring works on fm1-base / LOOM-8 dev builds with FM1B_MIRROR=1 (mirror = true in fm1.toml) and on Big Screen firmwares. fm1-assistant never flashes a firmware by itself.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UnsupportedNote(disconnected: Boolean = false) {
    Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Text(if (disconnected) "Connect an FM-1 to see its screen" else "No screen stream on this firmware", style = MaterialTheme.typography.titleMedium)
        Text("- fm1-base / LOOM-8 dev builds with FM1B_MIRROR=1 (mirror = true) and Big Screen firmwares stream pixels.", style = MaterialTheme.typography.bodySmall)
        Text("- The official LOOM-8 v0.46 release sends screen text only (its mirror is off).", style = MaterialTheme.typography.bodySmall)
        Text("- x0x and stock V15 firmware have no screen protocol.", style = MaterialTheme.typography.bodySmall)
        Text("fm1-assistant never flashes a firmware automatically. Install a mirror or Big Screen build yourself if you want pixels here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}