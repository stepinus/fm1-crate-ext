package com.toonvank.crate

import fm1.core.AI_UNAVAILABLE
import fm1.core.AiProtocol
import fm1.core.AssistantDevice
import fm1.core.AssistantEvent
import fm1.core.BANK_UNAVAILABLE
import fm1.core.BLE_AI_UNAVAILABLE
import fm1.core.BLE_BANK_UNAVAILABLE
import fm1.core.BLE_RESTORE_UNAVAILABLE
import fm1.core.Bank
import fm1.core.BankSessionGate
import fm1.core.BankReply
import fm1.core.DeviceDesc
import fm1.core.DeviceResult
import fm1.core.DeviceSnapshot
import fm1.core.Fm1Firmware
import fm1.core.Fm1FirmwareDetector
import fm1.core.LCP_HELLO_TIMEOUT_MS
import fm1.core.LCP_UNAVAILABLE
import fm1.core.Lcp
import fm1.core.LcpCmd
import fm1.core.LcpCommandResult
import fm1.core.LcpReply
import fm1.core.LcpState
import fm1.core.LinkLost
import fm1.core.Loom8ScreenState
import fm1.core.Loom8SysEx
import fm1.core.Loom8Backup
import fm1.core.MidiInMessage
import fm1.core.MidiMessage
import fm1.core.MidiNoteSpec
import fm1.core.MidiRaw
import fm1.core.RESTORE_UNAVAILABLE
import fm1.core.RestoreResult
import fm1.core.SevenBit
import fm1.core.MirrorProtocol
import fm1.core.PhysicalFm1Transport
import fm1.core.ScreenMirror
import fm1.core.ScreenMirrorDecoder
import fm1.core.ScreenMirrorEvent
import fm1.core.SysexLink
import fm1.core.Transport
import fm1.core.TransportKind
import fm1.core.TransportLcpProfile
import fm1.core.looksLikeFm1
import fm1.core.parseDeviceFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.zip.CRC32

/**
 * The one owner of the USB-MIDI link while the assistant works with the FM-1.
 *
 * [connect] frees other link users (via [releaseOtherLinks]), opens the unit, probes the firmware
 * with [Fm1FirmwareDetector], falls back to the saved choice when detection is inconclusive, and
 * starts a read loop:
 * - LOOM-8: SR HELLO once, SR WHERE every second (screen text into [state]), LC acks into the
 *   event journal, and if the firmware answers the fm1-base/Big Screen mirror protocol the loop
 *   answers its keep-alives and feeds the input/lights reports into [state];
 * - x0x: no read loop traffic (the firmware has no reverse channel); the snapshot stays honestly
 *   empty until the app itself plays notes/transport.
 * All commands go through [PhysicalMidiTransport] under one [Mutex]; any [LinkLost] drops the
 * link, releases held controls and publishes a `disconnected` event.
 *
 * Phase 2 (LOOM-8 Control/LCP patterns/scenes/transport, sample bank) plugs into this class:
 * add new suspend command methods that use [withTransport] / the link and extend [AssistantDevice]
 * and the core tool set; the loop, journal and snapshot stay as they are.
 */
class AssistantDeviceController(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val savedFirmware: () -> Fm1Firmware,
    private val persistFirmware: (Fm1Firmware) -> Unit,
    private val releaseOtherLinks: suspend () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) : AssistantDevice {
    private val _state = MutableStateFlow(DeviceSnapshot())
    /** What the assistant (and the UI) knows about the FM-1 right now. */
    val state: StateFlow<DeviceSnapshot> = _state.asStateFlow()

    private val conn = Mutex()
    private val cmd = Mutex()
    private val events = ArrayDeque<AssistantEvent>()
    private val eventsLock = Any()
    private var lastEvent: Triple<String, String, Long>? = null

    private var link: SysexLink? = null
    private var phys: PhysicalMidiTransport? = null
    private var fw: Fm1Firmware = Fm1Firmware.X0X
    /** Kind of the currently open link; drives LCP profile and USB-only gating. */
    private var currentKind: TransportKind = TransportKind.USB_MIDI
    override val kind: TransportKind get() = currentKind
    private var readJob: Job? = null
    private var decoder = ScreenMirrorDecoder()
    private var lastRaw: String? = null
    private var lastInputKey: String? = null

    // ---- LCP v1 (LOOM-8 Control only) ----
    private class LcpWait(val req: Int, val cmd: Int, val done: CompletableDeferred<LcpReply.Ack?>) {
        var ack: LcpReply.Ack? = null
    }
    private val lcpCmdMutex = Mutex()
    private val lcpSync = Any()
    private var lcpStateRef: LcpState = LcpState()
    private var lcpActive = false
    private var lcpReqSeq = 0
    private var lcpWait: LcpWait? = null

    // ---- sample bank transport (F0 7D 46 4C; LOOM-8 stock and Control, not x0x) ----
    private val bankMutex = Mutex()
    private val bankSync = Any()
    private class BankWait(val cmd: Int, val done: CompletableDeferred<BankReply>)
    private var bankWait: BankWait? = null
    private var bankBusy = false
    private var bankSessionActive = false
    private val bankGate = BankSessionGate()

    // ---- AI v1 protocol (F0 7D 4C 41; LOOM-8 AI fork only, USB-MIDI) ----
    private val aiMutex = Mutex()
    private val aiSync = Any()
    private class AiWait(val req: Int, val done: CompletableDeferred<AiProtocol.AiReply>)
    private var aiWait: AiWait? = null

    // ---- LOOM-8 backup restore (fm1-base backup.c: host 0x41, device read requests/replies 0x30) ----
    private class RestoreState(val image: ByteArray, val done: CompletableDeferred<RestoreResult>) {
        var sent: Int = 0
    }
    private val restoreSync = Any()
    private var restoreState: RestoreState? = null

    // ---- raw MIDI IN (channel messages, real-time, system common; SysEx stays on the frame path) ----
    private val midiInSync = Any()
    private val midiIn = ArrayDeque<MidiInMessage>()

    /** Serializes every write to the shared MIDI link so poll frames and bank/LCP frames never overlap. */
    private val wireSend = Mutex()
    private suspend fun sendWire(l: SysexLink, bytes: ByteArray) {
        wireSend.withLock { l.send(bytes) }
    }

    /** UI hook for bank upload progress (plan id, stage, done, total). */
    var bankProgressListener: ((String, String, Int, Int) -> Unit)? = null

    override suspend fun connect(): DeviceSnapshot = conn.withLock {
        releaseOtherLinks()
        closeLocked()
        openLocked(force = null)
    }

    /** Opens the link and probes the firmware. [force] overrides detection/saved choice (explicit owner pick). */
    private suspend fun openLocked(force: Fm1Firmware?): DeviceSnapshot {
        val requestedKind = transport.kind
        val match: (DeviceDesc) -> Boolean = { d -> d.looksLikeFm1() && !d.isLoader && !d.name.contains("Update", true) }
        val opened = runCatching { transport.open(if (requestedKind == TransportKind.BLE_MIDI) 10_000 else 3_000, match) }.getOrNull()
        if (opened == null) {
            currentKind = requestedKind
            _state.value = DeviceSnapshot(connected = false, lastEventAt = now())
            event("connection", if (requestedKind == TransportKind.BLE_MIDI) "FM-1 not found on Bluetooth MIDI" else "FM-1 not found on USB-MIDI")
            return _state.value
        }
        val usbName = opened.desc?.name ?: "FM-1"
        val detection = try {
            Fm1FirmwareDetector.detect(opened, opened.desc)
        } catch (e: CancellationException) {
            runCatching { opened.close() }
            throw e
        } catch (e: LinkLost) {
            runCatching { opened.close() }
            _state.value = DeviceSnapshot(connected = false, lastEventAt = now())
            event("connection", "FM-1 disconnected while probing")
            return _state.value
        } catch (e: Throwable) {
            null
        }
        val chosen = force ?: detection?.firmware ?: savedFirmware()
        persistFirmware(chosen)
        fw = chosen
        val openedKind = if (opened.kind != TransportKind.USB_MIDI) opened.kind else requestedKind
        currentKind = openedKind
        val p = PhysicalMidiTransport(opened, firmware = chosen)
        link = opened
        phys = p
        decoder = ScreenMirrorDecoder()
        lastRaw = null
        lastInputKey = null
        resetLcp()
        synchronized(midiInSync) { midiIn.clear() }
        val version = detection?.version.orEmpty()
        val name = detection?.deviceName?.takeIf { it.isNotBlank() } ?: usbName
        // LOOM-8 Control: HELLO with USB caps 0x9F (meter_ms=67) or the reduced BLE caps (no METERS/MIRROR,
        // wider poll interval) so the 96-byte BLE TX queue is not flooded; stock LOOM-8 ignores HELLO.
        var lcpOk = false
        var lcpReason: String? = if (chosen == Fm1Firmware.LOOM8) null else "not_loom8"
        if (chosen == Fm1Firmware.LOOM8) {
            val r = tryLcpHandshake(opened, openedKind)
            lcpOk = r.first
            lcpReason = r.second
        }
        _state.value = DeviceSnapshot(
            connected = true,
            name = name,
            firmware = chosen.id,
            version = version,
            source = detection?.source?.id ?: "saved",
            capabilities = p.capabilities,
            lcp = lcpOk,
            lcpReason = lcpReason,
            transport = openedKind.id,
            lastEventAt = now(),
        )
        event("connection", "connected: $name (${chosen.title}${if (version.isNotBlank()) " · $version" else ""})${if (lcpOk) " · LCP active" else ""}${if (openedKind == TransportKind.BLE_MIDI) " · BLE MIDI" else ""}")
        startReadLoop(opened, chosen, openedKind)
        return _state.value
    }

    private fun resetLcp() {
        synchronized(lcpSync) {
            lcpStateRef = LcpState()
            lcpActive = false
            lcpReqSeq = 0
            lcpWait = null
        }
    }

    /**
     * LCP handshake right after the link opens: sends HELLO (req 1, caps 0x9F, meter_ms 67) and reads
     * up to [LCP_HELLO_TIMEOUT_MS] for HELLO_REPLY. Stock LOOM-8 ignores it, so the controller stays in SR/LC/mirror
     * mode and reports LCP unavailable with the reason kept in [DeviceSnapshot.lcpReason]. Non-hello
     * frames seen meanwhile are dropped (the read loop will poll SR/mirror again).
     */
    private suspend fun tryLcpHandshake(opened: SysexLink, kind: TransportKind): Pair<Boolean, String> {
        val req = 1
        val caps = TransportLcpProfile.lcpCaps(kind)
        val meterMs = TransportLcpProfile.lcpMeterMs(kind)
        val sent = runCatching { opened.send(Lcp.encode(Lcp.CMD_HELLO, req, LcpCmd.hello(caps = caps, meterMs = meterMs))) }
        if (sent.isFailure) return false to "send_failed"
        val deadline = now() + LCP_HELLO_TIMEOUT_MS
        var hello: LcpReply.HelloReply? = null
        while (now() < deadline) {
            val left = (deadline - now()).coerceAtLeast(1)
            val frame = try {
                opened.receive(left)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            } ?: continue
            val reply = Lcp.parse(frame) ?: continue
            if (reply is LcpReply.HelloReply && reply.req == req) {
                hello = reply
                break
            }
        }
        if (hello == null) return false to "no_hello_reply"
        synchronized(lcpSync) {
            lcpReqSeq = req
            lcpActive = true
            lcpStateRef = lcpStateRef.apply(hello, now())
        }
        return true to "ok"
    }

    override suspend fun disconnect() = conn.withLock {
        val had = link != null
        closeLocked()
        _state.value = DeviceSnapshot(connected = false, name = _state.value.name, firmware = fw.id, lastEventAt = now())
        if (had) event("connection", "FM-1 disconnected")
    }

    /**
     * Cancels the read loop, drops [phys]/[link] and closes the USB-MIDI link: through
     * [PhysicalMidiTransport.close], which first sends releaseAll (releases held remote buttons
     * and keys and hands MASTER back to the pot on LOOM-8; x0x has nothing to send) and then
     * closes the underlying link; if only a raw link is left, closes it directly. Safe when
     * already closed; does not touch [_state] (the caller publishes the disconnected snapshot
     * and the event).
     */
    private suspend fun closeLocked() {
        readJob?.cancel(); readJob = null
        val p = phys; phys = null
        val l = link; link = null
        synchronized(lcpSync) {
            lcpWait?.let { w ->
                val a = LcpReply.Ack(w.req, w.cmd, Lcp.ERR_STATE, 0)
                w.ack = a; w.done.complete(a)
            }
            lcpWait = null
            lcpActive = false
            lcpStateRef = LcpState()
        }
        dropBank("link closed")
        dropRestore("FM-1 отключён во время restore")
        synchronized(midiInSync) { midiIn.clear() }
        if (p != null) runCatching { p.close() } else runCatching { l?.close() }
    }

    override suspend fun snapshot(): DeviceSnapshot = _state.value

    override suspend fun drainEvents(): List<AssistantEvent> = synchronized(eventsLock) {
        val out = events.toList()
        events.clear()
        out
    }

    override suspend fun press(id: Int, down: Boolean): Boolean = cmd.withLock {
        phys?.press(id, down) ?: false
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean = cmd.withLock {
        phys?.turn(encoder, clicks) ?: false
    }

    override suspend fun master(value: Int): Boolean = cmd.withLock {
        phys?.master(value) ?: false
    }

    override suspend fun releaseAll() {
        // LOOM-8: releases held remote buttons/keys and hands MASTER back to the pot.
        // x0x: nothing to release (it has no held state).
        cmd.withLock { phys?.releaseAll() }
    }

    override suspend fun play(): Boolean = cmd.withLock {
        val p = phys ?: return@withLock false
        val play = PhysicalFm1Transport.PLAY_BUTTON
        if (fw != Fm1Firmware.LOOM8) {
            if (p.playing) return@withLock true
            val ok = p.press(play, true)
            p.press(play, false)
            ok
        } else {
            val ok = p.press(play, true)
            if (ok) p.press(play, false)
            ok
        }
    }

    override suspend fun stop(): Boolean = cmd.withLock {
        val p = phys ?: return@withLock false
        val play = PhysicalFm1Transport.PLAY_BUTTON
        if (fw != Fm1Firmware.LOOM8) {
            if (!p.playing) return@withLock true
            val ok = p.press(play, true)
            p.press(play, false)
            ok
        } else {
            val ok = p.press(play, true)
            if (ok) p.press(play, false)
            ok
        }
    }

    override suspend fun setFirmware(fw: Fm1Firmware) {
        conn.withLock {
            persistFirmware(fw)
            val was = link != null
            closeLocked()
            if (was) {
                openLocked(fw)
            } else {
                this.fw = fw
                _state.value = _state.value.copy(firmware = fw.id)
                event("connection", "firmware selected: ${fw.title}")
            }
        }
    }

    // ---- raw MIDI (notes/CC/clock/SysEx) on the shared link ----

    override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
        if (bytes.isEmpty()) return DeviceResult(false, "пустое MIDI-сообщение")
        val l = link ?: return DeviceResult(false, "not connected; call fm1_connect first")
        if (!lcpAllowed()) {
            return DeviceResult(false, "bank session active: raw MIDI paused while a sample-bank operation or restore runs")
        }
        val sent = runCatching { sendWire(l, bytes) }
        if (sent.isSuccess) return DeviceResult(true)
        val e = sent.exceptionOrNull()
        if (e is LinkLost) lost(l)
        return DeviceResult(false, "MIDI send failed: ${e?.message?.take(160) ?: "unknown"}")
    }

    override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
        if (channel !in 0..15) return DeviceResult(false, "channel must be 0..15")
        if (notes.isEmpty()) return DeviceResult(false, "нет нот для отправки")
        for (n in notes) {
            if (n.note !in 0..127) return DeviceResult(false, "note ${n.note} must be 0..127")
            if (n.velocity !in 0..127) return DeviceResult(false, "velocity ${n.velocity} must be 0..127")
            if (on && n.velocity !in 1..127) return DeviceResult(false, "velocity ${n.velocity} must be 1..127 for note-on")
        }
        return midiRaw(MidiRaw.chord(notes, channel, on))
    }

    override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult {
        if (channel !in 0..15) return DeviceResult(false, "channel must be 0..15")
        if (cc !in 0..127) return DeviceResult(false, "cc must be 0..127")
        if (value !in 0..127) return DeviceResult(false, "value must be 0..127")
        return midiRaw(MidiRaw.cc(channel, cc, value))
    }

    override suspend fun drainMidiIn(): List<MidiInMessage> = synchronized(midiInSync) {
        val out = midiIn.toList()
        midiIn.clear()
        out
    }

    // ---- LCP v1 API ----

    override suspend fun lcpState(): LcpState = synchronized(lcpSync) {
        if (lcpActive) lcpStateRef else LcpState()
    }

    override suspend fun lcpAwait(timeoutMs: Long, predicate: (LcpState) -> Boolean): LcpState? {
        val deadline = now() + timeoutMs
        while (true) {
            val st = lcpState()
            if (!st.available) return null
            if (predicate(st)) return st
            if (now() >= deadline) return null
            delay(20)
        }
    }

    override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult =
        lcpCmdMutex.withLock {
            if (!lcpAllowed()) return@withLock LcpCommandResult(ok = false, error = "bank session active: LCP commands are paused while a sample-bank operation (info/read/plan/commit) runs")
            val l = link ?: return@withLock LcpCommandResult(ok = false, error = "not connected; call fm1_connect first")
            if (fw == Fm1Firmware.X0X) return@withLock LcpCommandResult(ok = false, error = LCP_UNAVAILABLE)
            val active = synchronized(lcpSync) { lcpActive && lcpStateRef.available }
            if (cmd != Lcp.CMD_HELLO && !active) {
                return@withLock LcpCommandResult(ok = false, error = "$LCP_UNAVAILABLE (прошивка не ответила на LCP HELLO)")
            }
            if (cmd == Lcp.CMD_BYE) {
                val sent = runCatching { sendWire(l, Lcp.encode(cmd, nextLcpReq(), args)) }
                return@withLock if (sent.isSuccess) LcpCommandResult(ok = true) else LcpCommandResult(ok = false, error = "LCP send failed: ${sent.exceptionOrNull()?.message}")
            }
            val req = nextLcpReq()
            val w = LcpWait(req, cmd, CompletableDeferred())
            synchronized(lcpSync) { lcpWait = w }
            val sent = runCatching { sendWire(l, Lcp.encode(cmd, req, args)) }
            if (sent.isFailure) {
                synchronized(lcpSync) { if (lcpWait === w) lcpWait = null }
                return@withLock LcpCommandResult(ok = false, error = "LCP send failed: ${sent.exceptionOrNull()?.message}")
            }
            val got = withTimeoutOrNull(timeoutMs) { w.done.await() }
            synchronized(lcpSync) { if (lcpWait === w) lcpWait = null }
            when {
                got == null -> {
                    val what = if (cmd == Lcp.CMD_HELLO) "no LCP HELLO_REPLY within $timeoutMs ms (stock LOOM-8?)"
                    else "LCP timeout after $timeoutMs ms (cmd 0x${cmd.toString(16)} req $req)"
                    LcpCommandResult(ok = false, timeout = true, error = what)
                }
                cmd == Lcp.CMD_HELLO -> LcpCommandResult(ok = true, ack = got)
                else -> LcpCommandResult(ok = got.status == Lcp.ERR_OK, ack = got)
            }
        }

    private fun nextLcpReq(): Int = synchronized(lcpSync) {
        lcpReqSeq = if (lcpReqSeq >= 126) 1 else lcpReqSeq + 1
        lcpReqSeq
    }

    /** Applies one decoded LCP reply to the cache and wakes the matching request waiter. */
    private fun handleLcpReply(reply: LcpReply) {
        var becameActive = false
        synchronized(lcpSync) {
            val prev = lcpStateRef
            lcpStateRef = prev.apply(reply, now())
            if (reply is LcpReply.HelloReply && !lcpActive) {
                lcpActive = true
                becameActive = true
            }
            val w = lcpWait
            if (w != null) {
                when (reply) {
                    is LcpReply.Ack -> if (reply.req == w.req) {
                        w.ack = reply
                        if (reply.status != Lcp.ERR_OK || w.cmd != Lcp.CMD_GET_STATE) w.done.complete(reply)
                    }
                    is LcpReply.Boundary -> if (w.cmd == Lcp.CMD_GET_STATE && reply.kind == 1 && reply.req == w.req) {
                        w.done.complete(w.ack ?: LcpReply.Ack(reply.req, w.cmd, Lcp.ERR_OK, reply.rev))
                    }
                    is LcpReply.HelloReply -> if (w.cmd == Lcp.CMD_HELLO && reply.req == w.req) {
                        w.done.complete(LcpReply.Ack(reply.req, Lcp.CMD_HELLO, Lcp.ERR_OK, reply.rev))
                    }
                    else -> {}
                }
            }
        }
        if (becameActive) {
            val h = synchronized(lcpSync) { lcpStateRef.hello }
            if (h != null) {
                val caps = h.caps
                val desc = buildString {
                    append("caps=0x").append(caps.toString(16).uppercase().padStart(2, '0'))
                    append(", rev=").append(h.rev).append(", ntrk=").append(h.ntrk).append(", nscene=").append(h.nscene)
                }
                event("lcp", "LOOM-8 Control (LCP) active: $desc")
                val cur = _state.value
                if (cur.connected) _state.value = cur.copy(lcp = true, lcpReason = "ok")
            }
        }
        val h = synchronized(lcpSync) { lcpStateRef.hello }
        if (h != null && _state.value.connected && !_state.value.lcp) {
            _state.value = _state.value.copy(lcp = true, lcpReason = "ok")
        }
    }

    private fun dropLcp() {
        synchronized(lcpSync) {
            lcpWait?.let { w ->
                val a = LcpReply.Ack(w.req, w.cmd, Lcp.ERR_STATE, 0)
                w.ack = a
                w.done.complete(a)
            }
            lcpWait = null
            lcpActive = false
            lcpStateRef = LcpState()
        }
        dropBank("link lost")
        dropAi("link lost")
        dropRestore("FM-1 отключён во время restore: ничего не подтверждено")
    }

    private fun dropAi(error: String) {
        synchronized(aiSync) {
            aiWait?.let { w -> w.done.complete(AiProtocol.AiReply(0, emptyList(), timeout = false, error = error)) }
            aiWait = null
        }
    }

    private fun restoreActive(): Boolean = synchronized(restoreSync) { restoreState != null }

    private fun dropRestore(error: String) {
        val st = synchronized(restoreSync) {
            val cur = restoreState
            restoreState = null
            cur
        }
        st?.done?.complete(RestoreResult(ok = false, stage = "error", bytesSent = st.sent, error = error))
    }

    private fun dropBank(error: String) {
        synchronized(bankSync) {
            bankWait?.let { w -> w.done.complete(BankReply(false, error = error)) }
            bankWait = null
            bankBusy = false
            bankSessionActive = false
        }
        bankGate.reset()
    }

    private fun bankQuiet(): Boolean = synchronized(bankSync) {
        restoreActive() || bankBusy || bankSessionActive || bankGate.active()
    }

    /** LCP is refused while any bank operation/upload or restore is active (poll traffic is paused too). */
    private fun lcpAllowed(): Boolean = synchronized(bankSync) {
        !restoreActive() && !bankBusy && !bankSessionActive && bankGate.lcpAllowed()
    }

    /**
     * Sends one poll frame (SR/mirror/keep-alive/refresh) under the shared wire mutex and re-checks the bank
     * state immediately before sending: if a bank session started meanwhile, the frame is skipped so a poll
     * frame can never slip in after a bank operation began.
     */
    private suspend fun sendPoll(l: SysexLink, bytes: ByteArray): Boolean = wireSend.withLock {
        if (bankQuiet()) return@withLock false
        l.send(bytes)
        true
    }

    private fun handleAiReply(frame: ByteArray): Boolean {
        val ar = AiProtocol.parseReply(frame) ?: return false
        synchronized(aiSync) {
            val w = aiWait
            if (w != null && w.req == ar.req) w.done.complete(ar)
        }
        return true
    }

    override suspend fun aiRequest(frame: ByteArray, timeoutMs: Long): AiProtocol.AiReply {
        val l = link ?: return AiProtocol.AiReply(0, emptyList(), timeout = false, error = "not connected; call fm1_connect first")
        if (currentKind == TransportKind.BLE_MIDI)
            return AiProtocol.AiReply(0, emptyList(), timeout = false, error = BLE_AI_UNAVAILABLE)
        if (fw == Fm1Firmware.X0X)
            return AiProtocol.AiReply(0, emptyList(), timeout = false, error = AI_UNAVAILABLE)
        val req = if (frame.size > 6) frame[6].toInt() and 0x7F else 0
        return aiMutex.withLock {
            if (link !== l) return@withLock AiProtocol.AiReply(0, emptyList(), error = "link lost")
            if (bankQuiet()) return@withLock AiProtocol.AiReply(0, emptyList(), error = "bank session active: AI v1 запрос отложен")
            val done = CompletableDeferred<AiProtocol.AiReply>()
            synchronized(aiSync) { aiWait = AiWait(req, done) }
            val sent = runCatching { sendWire(l, frame) }
            if (sent.isFailure) {
                synchronized(aiSync) { if (aiWait?.done === done) aiWait = null }
                if (sent.exceptionOrNull() is LinkLost) lost(l)
                return@withLock AiProtocol.AiReply(0, emptyList(), error = "AI send failed: ${sent.exceptionOrNull()?.message}")
            }
            val got = withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) { done.await() }
            synchronized(aiSync) { if (aiWait?.done === done) aiWait = null }
            got ?: AiProtocol.AiReply(0, emptyList(), timeout = true, error = "AI timeout (req $req, $timeoutMs ms)")
        }
    }

    private fun handleBankReply(frame: ByteArray): Boolean {
        val bf = Bank.parseReply(frame) ?: return false
        synchronized(bankSync) {
            val w = bankWait
            if (w != null && w.cmd == bf.cmd) {
                w.done.complete(BankReply(ok = true, data = bf.data, rc = bf.data.lastOrNull()))
            }
        }
        return true
    }

    override suspend fun setBankBusy(busy: Boolean) {
        synchronized(bankSync) { bankBusy = busy }
    }

    override suspend fun beginBankSession() {
        bankGate.begin()
        synchronized(bankSync) { bankSessionActive = true }
    }

    override suspend fun endBankSession() {
        bankGate.end()
        synchronized(bankSync) { bankSessionActive = bankGate.active() }
    }

    override suspend fun bankProgress(planId: String, stage: String, done: Int, total: Int) {
        runCatching { bankProgressListener?.invoke(planId, stage, done, total) }
    }

    override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply {
        val l = link ?: return BankReply(false, error = "not connected; call fm1_connect first")
        if (currentKind == TransportKind.BLE_MIDI) return BankReply(false, error = BLE_BANK_UNAVAILABLE)
        if (fw != Fm1Firmware.LOOM8) return BankReply(false, error = "$BANK_UNAVAILABLE (x0x не поддерживает банк сэмплов)")
        return bankMutex.withLock {
            bankGate.begin()
            try {
                if (link !== l) return@withLock BankReply(false, error = "link lost")
                val done = CompletableDeferred<BankReply>()
                synchronized(bankSync) { bankWait = BankWait(cmd, done) }
                val sent = runCatching { sendWire(l, Bank.encodeRequest(cmd, args)) }
                if (sent.isFailure) {
                    synchronized(bankSync) { if (bankWait?.done === done) bankWait = null }
                    if (sent.exceptionOrNull() is LinkLost) lost(l)
                    return@withLock BankReply(false, error = "bank send failed: ${sent.exceptionOrNull()?.message}")
                }
                val got = withTimeoutOrNull(timeoutMs) { done.await() }
                synchronized(bankSync) { if (bankWait?.done === done) bankWait = null }
                got ?: BankReply(false, timeout = true, error = "bank cmd $cmd: no reply within $timeoutMs ms")
            } finally {
                bankGate.end()
            }
        }
    }

    override suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long): RestoreResult {
        val l = link ?: return RestoreResult(ok = false, stage = "error", error = "FM-1 не подключён: вызови fm1_connect и повтори")
        if (currentKind == TransportKind.BLE_MIDI) {
            return RestoreResult(ok = false, stage = "unsupported", error = BLE_RESTORE_UNAVAILABLE)
        }
        if (fw != Fm1Firmware.LOOM8) {
            return RestoreResult(ok = false, stage = "unsupported", error = "$RESTORE_UNAVAILABLE (прошивка ${fw.id})")
        }
        runCatching { Loom8Backup.parseSingleProject(data) }.getOrElse { e ->
            return RestoreResult(ok = false, stage = "invalid", error = "некорректный .loom8: ${e.message?.take(160)}")
        }
        val crc = CRC32().apply { update(data) }.value
        val done = CompletableDeferred<RestoreResult>()
        val st = RestoreState(data, done)
        synchronized(restoreSync) {
            if (restoreState != null) return RestoreResult(ok = false, stage = "busy", error = "restore уже выполняется")
            restoreState = st
        }
        val body = ByteArray(8)
        fun le32(o: Int, v: Long) {
            for (i in 0..3) body[o + i] = ((v ushr (8 * i)) and 0xFF).toByte()
        }
        le32(0, data.size.toLong())
        le32(4, crc)
        val sent = runCatching { sendWire(l, restoreFrame(0x41, body)) }
        if (sent.isFailure) {
            val err = "не удалось отправить запрос restore: ${sent.exceptionOrNull()?.message?.take(160)}"
            finishRestore(st, RestoreResult(ok = false, stage = "error", bytesSent = st.sent, error = err))
            if (sent.exceptionOrNull() is LinkLost) lost(l)
            return done.await()
        }
        return try {
            val res = withTimeoutOrNull(timeoutMs) { done.await() }
            if (res == null) {
                val err = RestoreResult(
                    ok = false, stage = "timeout", timeout = true, bytesSent = st.sent,
                    error = "FM-1 не запросил данные restore за ${timeoutMs / 1000} с: проверь, что он подключён, " +
                        "остановлен (STOP) и прошивка поддерживает USB restore; ничего не подтверждено.",
                )
                finishRestore(st, err)
                err
            } else res
        } catch (e: CancellationException) {
            finishRestore(st, RestoreResult(ok = false, stage = "error", bytesSent = st.sent, error = "restore отменён"))
            throw e
        }
    }

    /** 00 59 cmd len body chk framing (ota.c), F0 ... F7 with 7-bit packing; same as fm1_install.frame. */
    private fun restoreFrame(cmd: Int, body: ByteArray): ByteArray {
        val msg = ByteArray(6 + body.size + 1)
        msg[0] = 0
        msg[1] = 0x59
        msg[2] = cmd.toByte()
        msg[3] = (body.size and 0xFF).toByte()
        msg[4] = ((body.size shr 8) and 0xFF).toByte()
        msg[5] = 0
        System.arraycopy(body, 0, msg, 6, body.size)
        var sum = 0
        for (i in 6 until 6 + body.size) sum += msg[i].toInt() and 0xFF
        msg[6 + body.size] = (sum.inv() and 0xFF).toByte()
        return byteArrayOf(0xF0.toByte()) + SevenBit.pack(msg) + byteArrayOf(0xF7.toByte())
    }

    /** Reply to a device read request (fm1_install.response): 00 59 30 (n+8) 00 fl addr4 len3 data chk. */
    private fun restoreResponse(addr: Long, data: ByteArray, fl: Int): ByteArray {
        val n = data.size
        val body = ByteArray(14 + n)
        body[0] = 0
        body[1] = 0x59
        body[2] = 0x30
        body[3] = ((n + 8) and 0xFF).toByte()
        body[4] = (((n + 8) shr 8) and 0xFF).toByte()
        body[5] = 0
        body[6] = (fl and 0xFF).toByte()
        for (i in 0..3) body[7 + i] = ((addr ushr (8 * i)) and 0xFF).toByte()
        body[11] = (n and 0xFF).toByte()
        body[12] = ((n shr 8) and 0xFF).toByte()
        body[13] = 0
        System.arraycopy(data, 0, body, 14, n)
        var sum = 0
        for (i in 6 until body.size) sum += body[i].toInt() and 0xFF
        val msg = ByteArray(body.size + 1)
        System.arraycopy(body, 0, msg, 0, body.size)
        msg[body.size] = (sum.inv() and 0xFF).toByte()
        return byteArrayOf(0xF0.toByte()) + SevenBit.pack(msg) + byteArrayOf(0xF7.toByte())
    }

    /** Device read request 00 59 30: -> (flags, addr, len), null when the frame is not one (bad checksum/short). */
    private fun parseRestoreRequest(frame: ByteArray): Triple<Int, Long, Int>? {
        if (frame.size < 2 || frame[0] != 0xF0.toByte() || frame[frame.size - 1] != 0xF7.toByte()) return null
        val u = runCatching { SevenBit.unpack(frame.copyOfRange(1, frame.size - 1)) }.getOrNull() ?: return null
        if (u.size != 15 || u[0].toInt() != 0 || (u[1].toInt() and 0xFF) != 0x59 || (u[2].toInt() and 0xFF) != 0x30) return null
        var sum = 0
        for (i in 6..13) sum += u[i].toInt() and 0xFF
        if ((sum.inv() and 0xFF) != (u[14].toInt() and 0xFF)) return null
        val fl = u[6].toInt() and 0xFF
        var addr = 0L
        for (i in 0..3) addr = addr or ((u[7 + i].toLong() and 0xFF) shl (8 * i))
        val n = (u[11].toInt() and 0xFF) or ((u[12].toInt() and 0xFF) shl 8) or ((u[13].toInt() and 0xFF) shl 16)
        return Triple(fl, addr, n)
    }

    private fun finishRestore(st: RestoreState, result: RestoreResult) {
        synchronized(restoreSync) { if (restoreState === st) restoreState = null }
        st.done.complete(result)
    }

    /**
     * Handles one frame while a restore is active. The FM-1 asks for pieces of the image (addr < len),
     * then reads the control address RS_ASK_ADDR (data checked, waiting for SEL on the device),
     * RS_OK_ADDR (restored) or RS_FAIL_ADDR|code. ASK completes the call with [RestoreResult.awaitingSel]
     * so the tool returns instead of waiting for the user's SEL; the read loop keeps running.
     */
    private suspend fun handleRestoreFrame(l: SysexLink, frame: ByteArray) {
        val st = synchronized(restoreSync) { restoreState } ?: return
        val r = parseRestoreRequest(frame) ?: return
        val (fl, addr, n) = r
        val top = ((addr ushr 24) and 0xFF).toInt()
        val okBytes = "success\u0000".toByteArray(Charsets.US_ASCII)
        when (top) {
            0xC1 -> { // RS_ASK_ADDR: data received and verified; the device asks RESTORE FROM USB?
                sendWire(l, restoreResponse(addr, okBytes, fl))
                st.sent = st.image.size
                finishRestore(st, RestoreResult(ok = true, stage = "awaiting_sel", awaitingSel = true, bytesSent = st.image.size))
            }
            0xC0 -> { // RS_OK_ADDR: restored and reloaded
                sendWire(l, restoreResponse(addr, okBytes, fl))
                st.sent = st.image.size
                finishRestore(st, RestoreResult(ok = true, stage = "restored", bytesSent = st.image.size))
            }
            0xCF -> { // RS_FAIL_ADDR | code
                sendWire(l, restoreResponse(addr, okBytes, fl))
                val code = (addr and 0xFFFF).toInt()
                finishRestore(st, RestoreResult(ok = false, stage = "error", bytesSent = st.sent, error = restoreErrorText(code)))
            }
            else -> {
                if (n > MAX_RESTORE_REQUEST || addr < 0 || addr >= st.image.size.toLong()) {
                    finishRestore(st, RestoreResult(
                        ok = false, stage = "error", bytesSent = st.sent,
                        error = "FM-1 запросил данные вне образа (${addr}+$n при ${st.image.size} B); restore прерван",
                    ))
                    return
                }
                val padded = ByteArray(n)
                val have = minOf(n.toLong(), st.image.size - addr).toInt()
                System.arraycopy(st.image, addr.toInt(), padded, 0, have)
                sendWire(l, restoreResponse(addr, padded, fl))
                st.sent = maxOf(st.sent, minOf(addr + n, st.image.size.toLong()).toInt())
            }
        }
    }

    private fun restoreErrorText(code: Int): String = when (code) {
        1 -> "неверный размер файла (код 1)"
        2 -> "сбой передачи: FM-1 не получил данные (код 2)"
        3 -> "неверный заголовок файла: не LM8B v2 или другая прошивка (код 3)"
        4 -> "неверный заголовок объекта (код 4)"
        5 -> "CRC-32 объекта не совпал (код 5): файл повреждён при передаче"
        6 -> "общий CRC-32 не совпал (код 6)"
        7 -> "ошибка стирания flash (код 7)"
        8 -> "ошибка записи flash (код 8)"
        9 -> "read-back не совпал: flash не держит записанное (код 9)"
        10 -> "FM-1 играет: STOP FIRST — останови транспорт и повтори restore (код 10)"
        11 -> "на FM-1 выбрано «нет» (HOME), восстановление отменено, ничего не изменено (код 11)"
        12 -> "ошибка записи заголовков (код 12)"
        13 -> "FM-1 не получил подтверждение SEL за отведённое время (код 13), ничего не изменено"
        14 -> "нет места в памяти FM-1 (код 14): вставь карту, перезагрузи FM-1 и повтори"
        else -> "FM-1 не восстановил бэкап (код $code)"
    }

    private fun startReadLoop(l: SysexLink, firmware: Fm1Firmware, kind: TransportKind) {
        readJob?.cancel()
        val pollMs = TransportLcpProfile.pollIntervalMs(kind)
        val mirrorAllowed = TransportLcpProfile.mirrorAllowed(kind)
        readJob = scope.launch(Dispatchers.IO) {
            val started = now()
            var lastSr = 0L
            var srHelloSent = false
            var mirrorAsked = false
            var lastKeep = 0L
            try {
                while (isActive && link === l) {
                    val t = now()
                    val quiet = bankQuiet()
                    // Poll traffic (mirror, SR, keep-alives) is paused during a bank transaction so it cannot
                    // collide with sample-bank frames on the shared MIDI link.
                    if (!quiet) {
                        // Mirror: ask once whether this firmware streams the fm1-base picture. Never over BLE:
                        // ~60-byte mirror frames overflow the 96-byte BLE TX queue.
                        if (mirrorAllowed && firmware == Fm1Firmware.LOOM8 && !mirrorAsked && t - started >= 200) {
                            if (runCatching { sendPoll(l, ScreenMirror.fm1Refresh()) }.getOrDefault(false)) mirrorAsked = true
                        }
                        if (firmware == Fm1Firmware.LOOM8 && t - lastSr >= SR_POLL_MS && !bankQuiet()) {
                            lastSr = t
                            if (!srHelloSent && runCatching { sendPoll(l, Loom8SysEx.srHello()) }.getOrDefault(false)) srHelloSent = true
                            if (!bankQuiet()) {
                                decoder.beginTextTurn()
                                sendPoll(l, Loom8SysEx.srWhere())
                            }
                        }
                        if (mirrorAllowed && t - lastKeep >= KEEP_MS) {
                            lastKeep = t
                            when (decoder.protocol) {
                                MirrorProtocol.FM1_BASE -> runCatching { sendPoll(l, ScreenMirror.fm1KeepAlive()) }
                                MirrorProtocol.BIG_SCREEN -> runCatching { sendPoll(l, ScreenMirror.fsKeepAlive()) }
                                else -> {}
                            }
                        }
                    }
                    val msg = l.receiveMessage(pollMs) ?: continue
                    if (msg !is MidiMessage.SysEx) {
                        // Raw channel/real-time input: keep for fm1_midi_listen; SysEx stays on the frame path.
                        MidiRaw.describe(msg.bytes)?.let { m ->
                            synchronized(midiInSync) {
                                midiIn.addLast(m)
                                while (midiIn.size > MAX_MIDI_IN) midiIn.removeFirst()
                            }
                        }
                        continue
                    }
                    val frame = msg.bytes
                    if (restoreActive()) {
                        handleRestoreFrame(l, frame)
                        continue
                    }
                    if (handleAiReply(frame)) continue
                    if (handleBankReply(frame)) continue
                    val lcpReply = Lcp.parse(frame)
                    if (lcpReply != null) {
                        handleLcpReply(lcpReply)
                        continue
                    }
                    val df = parseDeviceFrame(frame, decoder)
                    if (decoder.needsRefresh) {
                        decoder.consumeRefresh()
                        runCatching {
                            when (decoder.protocol) {
                                MirrorProtocol.FM1_BASE -> sendPoll(l, ScreenMirror.fm1Refresh())
                                MirrorProtocol.BIG_SCREEN -> sendPoll(l, ScreenMirror.fsHello(true))
                                else -> {}
                            }
                        }
                    }
                    if (df == null) continue
                    // SR SAY chunks accumulate inside the decoder until the next WHERE; use its state.
                    val state = if (df.srSay != null) {
                        runCatching { (decoder.feed(frame) as? ScreenMirrorEvent.Text)?.state }.getOrNull() ?: df.text
                    } else df.text
                    applyFrame(l, df, state)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkLost) {
                lost(l)
            } catch (e: Throwable) {
                lost(l)
            }
        }
    }

    private fun applyFrame(l: SysexLink, df: fm1.core.DeviceFrame, screen: Loom8ScreenState?) {
        if (link !== l) return
        val cur = _state.value
        if (df.srHello != null) {
            val h = df.srHello!!
            if (h.name.isNotBlank() && cur.name.isBlank()) _state.value = cur.copy(name = h.name)
            event("sr", "SR HELLO: ${h.name} (protocol v${h.version})")
            return
        }
        if (screen != null || df.srSay != null) {
            val raw = (screen?.raw ?: df.srSay.orEmpty()).trim()
            if (raw.isNotBlank() && raw != lastRaw) {
                lastRaw = raw
                val s = screen
                _state.value = _state.value.copy(
                    rawText = raw,
                    page = s?.page,
                    menu = s?.menu,
                    track = s?.track,
                    knobs = s?.knobs.orEmpty(),
                    listRow = s?.listRow,
                    playing = s?.playing,
                    tempo = s?.tempo,
                    lastEventAt = now(),
                )
                event("screen", raw)
            }
            return
        }
        if (df.lcAck != null) {
            event("ack", "remote ack op ${df.lcAck}")
            return
        }
        if (df.input != null) {
            val i = df.input!!
            val key = "${i.buttons}/${i.keys}/${i.encoders}/${i.master}"
            _state.value = _state.value.copy(input = i, lastEventAt = now())
            if (key != lastInputKey) {
                lastInputKey = key
                val enc = i.encoders.withIndex().filter { it.value != 0 }.joinToString(", ") { "enc${it.index}=${it.value}" }.ifBlank { "encoders 0" }
                val lit = i.litButtonNames.joinToString("+").ifBlank { "none" }
                event("input", "buttons ${i.buttons}, keys ${i.keys}, $enc, master ${i.master}, lit $lit")
            }
            return
        }
        if (df.lights != null) {
            val li = df.lights!!
            _state.value = _state.value.copy(lights = li, lastEventAt = now())
            event("lights", "lit buttons ${li.litButtons.joinToString(",").ifBlank { "none" }}; keys ${li.litKeys.joinToString(",").ifBlank { "none" }}")
            return
        }
        if (df.mirrorHello) { event("mirror", "mirror protocol active"); return }
        if (df.remoteAck != null) {
            val ack = df.remoteAck!!
            event("ack", "mirror remote #${ack.first} ok=${ack.second}")
            return
        }
        if (df.sound != null) { event("sound", "sound: ${df.sound}"); return }
        // Pixel data: no journal line (too noisy); the picture itself is not stored by the assistant.
    }

    private suspend fun lost(l: SysexLink) {
        if (link !== l) return
        readJob = null
        val p = phys; phys = null
        link = null
        dropLcp()
        if (p != null) runCatching { p.close() } else runCatching { l.close() }
        _state.value = DeviceSnapshot(connected = false, name = _state.value.name, firmware = fw.id, lastEventAt = now())
        event("connection", "FM-1 disconnected")
    }

    private fun event(kind: String, text: String) {
        val at = now()
        val last = lastEvent
        if (last != null && last.first == kind && last.second == text && at - last.third < 1000) return
        lastEvent = Triple(kind, text, at)
        val e = AssistantEvent(at, kind, text)
        synchronized(eventsLock) {
            events.addLast(e)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        _state.value = _state.value.copy(lastEventAt = at)
    }

    private companion object {
        const val SR_POLL_MS = 1_000L
        const val KEEP_MS = 1_000L
        const val MAX_EVENTS = 100
        const val MAX_RESTORE_REQUEST = 512
        const val MAX_MIDI_IN = 200
    }
}