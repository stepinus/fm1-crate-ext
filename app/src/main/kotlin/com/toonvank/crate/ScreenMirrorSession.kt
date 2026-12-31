package com.toonvank.crate

import fm1.core.DeviceDesc
import fm1.core.LinkLost
import fm1.core.Loom8ScreenState
import fm1.core.Loom8SysEx
import fm1.core.MirrorFsLights
import fm1.core.MirrorInput
import fm1.core.MirrorProtocol
import fm1.core.ScreenMirror
import fm1.core.ScreenMirrorDecoder
import fm1.core.SysexLink
import fm1.core.Transport
import fm1.core.looksLikeFm1
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ScreenStatus { CONNECTING, STREAMING, TEXT_ONLY, UNSUPPORTED, DISCONNECTED }

/** Everything the Screen tab shows about the connected FM-1's display. */
data class ScreenUiState(
    val status: ScreenStatus = ScreenStatus.DISCONNECTED,
    val message: String? = null,
    val deviceName: String? = null,
    val protocol: MirrorProtocol? = null,
    val version: Int? = null,
    val soundName: String? = null,
    val revision: Long = 0L,
    val input: MirrorInput? = null,
    val lights: MirrorFsLights? = null,
    val text: Loom8ScreenState? = null,
    val gaps: Int = 0,
    val badFrames: Int = 0,
    val frames: Int = 0,
)

/**
 * Streams the screen of a connected FM-1 over USB-MIDI, on the app's existing [Transport] (android.media.midi).
 *
 * Handshake, in the order a stock/LOOM unit was seen to answer:
 * 1. fm1-base mirror (`0x50` refresh) — the `FM1B_MIRROR=1` dev builds of fm1-base/LOOM-8, Polly, Ocarina, ...
 * 2. Big Screen FS v1 (`F0 7D 46 53 01 F7`) — Big Screen firmwares;
 * 3. SR text (`F0 7D 53 52`, HELLO + WHERE) — the official LOOM-8 v0.46 release (its mirror is off) and x0x.
 * Anything else is [ScreenStatus.UNSUPPORTED]. Crate never flashes a firmware to gain pixels.
 *
 * On leave, unplug or an install the session sends `0x50` op 0 (mirror off) and closes the link, and the FM-1
 * lets go of everything at its own timeout as well.
 */
class ScreenMirrorSession(private val transport: Transport, private val scope: CoroutineScope) {
    private val decoder = ScreenMirrorDecoder()
    private val _state = MutableStateFlow(ScreenUiState())
    val state: StateFlow<ScreenUiState> = _state.asStateFlow()

    @Volatile private var job: Job? = null
    @Volatile private var link: SysexLink? = null
    @Volatile private var stopped = false

    fun start() {
        if (job?.isActive == true) return
        stopped = false
        job = scope.launch(Dispatchers.IO) { runSession() }
    }

    /** Asks for the whole screen again (base refresh / FS hello / SR WHERE). */
    fun refresh() {
        val l = link ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                when (decoder.protocol) {
                    MirrorProtocol.BIG_SCREEN -> l.send(ScreenMirror.fsHello(true))
                    MirrorProtocol.FM1_BASE -> l.send(ScreenMirror.fm1Refresh())
                    else -> { decoder.beginTextTurn(); l.send(Loom8SysEx.srHello()); l.send(Loom8SysEx.srWhere()) }
                }
            }
        }
    }

    /** Turns the mirror off (`0x50` op 0), closes the link and reports Disconnected. Safe to call twice. */
    fun stop() {
        stopped = true
        val l = link
        link = null
        job?.cancel()
        job = null
        scope.launch(Dispatchers.IO) {
            if (l != null) {
                runCatching { l.send(ScreenMirror.fm1Off()) }
                runCatching { l.close() }
            }
            _state.value = ScreenUiState(
                status = ScreenStatus.DISCONNECTED,
                message = "Disconnected",
                deviceName = _state.value.deviceName,
                protocol = _state.value.protocol,
                revision = _state.value.revision,
            )
        }
    }

    /** A copy of the current 240 x 240 picture as ARGB, or null before any pixel arrived. Thread-safe. */
    fun frame(): IntArray? {
        val rev = _state.value.revision
        if (rev == 0L) return null
        return runCatching { synchronized(decoder) { decoder.framebuffer.argb() } }.getOrNull()
    }

    private suspend fun runSession() {
        publish(ScreenStatus.CONNECTING, "Looking for an FM-1 on USB-MIDI…")
        val match: (DeviceDesc) -> Boolean = { d -> d.looksLikeFm1() && !d.isLoader && !d.name.contains("Update", true) }
        val opened = try { transport.open(3_000, match) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
        if (opened == null) {
            if (!stopped) publish(ScreenStatus.DISCONNECTED, "FM-1 not found. Plug it in, switch it on, then tap Connect.")
            return
        }
        if (stopped) { runCatching { opened.close() }; return }
        link = opened
        val name = opened.desc?.name ?: "FM-1"
        try {
            // 1: fm1-base mirror
            opened.send(ScreenMirror.fm1Refresh())
            if (await(opened, name, 1_300) { decoder.protocol == MirrorProtocol.FM1_BASE }) { streamBase(opened, name); return }
            // 2: Big Screen FS v1
            opened.send(ScreenMirror.fsHello(true))
            if (await(opened, name, 1_300) { decoder.protocol == MirrorProtocol.BIG_SCREEN }) { streamFs(opened, name); return }
            // 3: SR screen reader text
            decoder.beginTextTurn()
            opened.send(Loom8SysEx.srHello())
            opened.send(Loom8SysEx.srWhere())
            if (await(opened, name, 1_300) { decoder.textMessages > 0 }) { streamText(opened, name); return }
            // nothing that streams or speaks a screen
            runCatching { opened.send(ScreenMirror.fm1Off()) }
            runCatching { opened.close() }
            if (link === opened) link = null
            publish(
                ScreenStatus.UNSUPPORTED,
                "This firmware has no screen channel: x0x and stock V15 do not stream pixels or text.",
                name,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkLost) {
            lost(name)
        } catch (e: Throwable) {
            if (!stopped) {
                runCatching { opened.send(ScreenMirror.fm1Off()) }
                runCatching { opened.close() }
                if (link === opened) link = null
                publish(ScreenStatus.DISCONNECTED, e.message ?: "The FM-1 disconnected.", name)
            }
        }
    }

    /** Reads frames up to [timeoutMs], feeding the decoder, until [predicate] holds. */
    private suspend fun await(link: SysexLink, name: String, timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (stopped) return false
            val frame = link.receive(150) ?: continue
            synchronized(decoder) { decoder.feed(frame) }
            if (predicate()) return true
        }
        return predicate()
    }

    private suspend fun streamBase(link: SysexLink, name: String) {
        publish(ScreenStatus.STREAMING, "Mirror streaming", name)
        var keep = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            if (now - keep >= KEEPALIVE_MS) { keep = now; link.send(ScreenMirror.fm1KeepAlive()) }
            val frame = link.receive(200) ?: continue
            synchronized(decoder) { decoder.feed(frame) }
            if (decoder.needsRefresh) { decoder.consumeRefresh(); link.send(ScreenMirror.fm1Refresh()) }
            publish(ScreenStatus.STREAMING, null, name)
        }
    }

    private suspend fun streamFs(link: SysexLink, name: String) {
        publish(ScreenStatus.STREAMING, "Big Screen streaming", name)
        var keep = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            if (now - keep >= KEEPALIVE_MS) { keep = now; link.send(ScreenMirror.fsKeepAlive()) }
            val frame = link.receive(200) ?: continue
            synchronized(decoder) { decoder.feed(frame) }
            if (decoder.needsRefresh) { decoder.consumeRefresh(); link.send(ScreenMirror.fsHello(true)) }
            publish(ScreenStatus.STREAMING, null, name)
        }
    }

    private suspend fun streamText(link: SysexLink, name: String) {
        publish(ScreenStatus.TEXT_ONLY, "Text only: this firmware does not stream pixels", name)
        var last = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            if (now - last >= TEXT_POLL_MS) {
                last = now
                decoder.beginTextTurn()
                link.send(Loom8SysEx.srWhere())
            }
            val frame = link.receive(250) ?: continue
            synchronized(decoder) { decoder.feed(frame) }
            publish(ScreenStatus.TEXT_ONLY, null, name)
        }
    }

    private fun lost(name: String?) {
        val l = link
        link = null
        if (l != null) runCatching { l.close() }
        if (!stopped) publish(ScreenStatus.DISCONNECTED, "The FM-1 was disconnected.", name)
    }

    private fun publish(status: ScreenStatus, message: String?, name: String? = _state.value.deviceName) {
        _state.value = ScreenUiState(
            status = status,
            message = message,
            deviceName = name,
            protocol = decoder.protocol,
            version = decoder.hello?.version,
            soundName = decoder.fsSound,
            revision = decoder.framebuffer.revision,
            input = decoder.input,
            lights = decoder.fsLights,
            text = decoder.text,
            gaps = decoder.gaps,
            badFrames = decoder.badFrames,
            frames = decoder.rects + decoder.fills,
        )
    }

    private companion object {
        const val KEEPALIVE_MS = 1_000L
        const val TEXT_POLL_MS = 1_500L
    }
}