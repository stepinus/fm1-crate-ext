package com.toonvank.crate

import fm1.core.AssistantDevice
import fm1.core.AssistantEvent
import fm1.core.BANK_UNAVAILABLE
import fm1.core.Bank
import fm1.core.BankSessionGate
import fm1.core.BankReply
import fm1.core.DeviceDesc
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
import fm1.core.MirrorProtocol
import fm1.core.PhysicalFm1Transport
import fm1.core.ScreenMirror
import fm1.core.ScreenMirrorDecoder
import fm1.core.ScreenMirrorEvent
import fm1.core.SysexLink
import fm1.core.Transport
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
        val match: (DeviceDesc) -> Boolean = { d -> d.looksLikeFm1() && !d.isLoader && !d.name.contains("Update", true) }
        val opened = runCatching { transport.open(3_000, match) }.getOrNull()
        if (opened == null) {
            _state.value = DeviceSnapshot(connected = false, lastEventAt = now())
            event("connection", "FM-1 not found on USB-MIDI")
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
        val p = PhysicalMidiTransport(opened, firmware = chosen)
        link = opened
        phys = p
        decoder = ScreenMirrorDecoder()
        lastRaw = null
        lastInputKey = null
        resetLcp()
        val version = detection?.version.orEmpty()
        val name = detection?.deviceName?.takeIf { it.isNotBlank() } ?: usbName
        // LOOM-8 Control: HELLO with caps 0x9F (meter_ms=67); stock LOOM-8 ignores it and stays without LCP.
        var lcpOk = false
        var lcpReason: String? = if (chosen == Fm1Firmware.LOOM8) null else "not_loom8"
        if (chosen == Fm1Firmware.LOOM8) {
            val r = tryLcpHandshake(opened)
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
            lastEventAt = now(),
        )
        event("connection", "connected: $name (${chosen.title}${if (version.isNotBlank()) " · $version" else ""})${if (lcpOk) " · LCP active" else ""}")
        startReadLoop(opened, chosen)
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
    private suspend fun tryLcpHandshake(opened: SysexLink): Pair<Boolean, String> {
        val req = 1
        val sent = runCatching { opened.send(Lcp.encode(Lcp.CMD_HELLO, req, LcpCmd.hello())) }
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
        if (fw == Fm1Firmware.X0X) {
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
        if (fw == Fm1Firmware.X0X) {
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

    private fun bankQuiet(): Boolean = synchronized(bankSync) { bankBusy || bankSessionActive || bankGate.active() }

    /** LCP is refused while any bank operation/upload is active (SR/mirror/keep-alive poll traffic is paused too). */
    private fun lcpAllowed(): Boolean = synchronized(bankSync) { !bankBusy && !bankSessionActive && bankGate.lcpAllowed() }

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

    private fun startReadLoop(l: SysexLink, firmware: Fm1Firmware) {
        readJob?.cancel()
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
                        // Mirror: ask once whether this firmware streams the fm1-base picture.
                        if (firmware == Fm1Firmware.LOOM8 && !mirrorAsked && t - started >= 200) {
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
                        if (t - lastKeep >= KEEP_MS) {
                            lastKeep = t
                            when (decoder.protocol) {
                                MirrorProtocol.FM1_BASE -> runCatching { sendPoll(l, ScreenMirror.fm1KeepAlive()) }
                                MirrorProtocol.BIG_SCREEN -> runCatching { sendPoll(l, ScreenMirror.fsKeepAlive()) }
                                else -> {}
                            }
                        }
                    }
                    val frame = l.receive(250) ?: continue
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
    }
}