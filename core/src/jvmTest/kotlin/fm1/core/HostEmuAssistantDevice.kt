package fm1.core

import kotlinx.coroutines.delay
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A real [AssistantDevice] backed by the LOOM-8 host simulator (`loom_host --serve`), i.e. the
 * firmware's own C code (app C sources, LCP controller, samples/bank, MIDI engine) compiled for the host.
 *
 * The simulator is driven over its stdin/stdout protocol (`sx HEX`, `run MS`, `midi PKT`,
 * `key ...`, `quit`), so every LCP command, sample-bank frame and raw MIDI packet goes through
 * the same firmware parsing/state machines as on the FM-1; nothing here re-implements them.
 *
 * Host limitations (honest, not emulated):
 *  - `.loom8` restore over the USB-MIDI backup wire (00 59 41 ...) is NOT implemented by the host's
 *    `--serve` mode (the simulator restores from its .xy script via `restore FILE` instead), so
 *    [restoreLoom8] reports it as unsupported;
 *  - the host writes device->computer MIDI to OUTDIR/midi_out.txt through stdio without flushing
 *    per message, so [drainMidiIn] only sees data once the C buffer happens to flush (or after the
 *    process exits); see [readMidiOutAll].
 */
class HostEmuAssistantDevice(
    val binary: File,
    val workDir: File,
    private val caps: Int = Lcp.DEFAULT_CAPS,
) : AssistantDevice {

    private val proc: Process
    private val readerThread: Thread
    private val clockThread: Thread
    @Volatile private var clockStop = false
    private val lines = LinkedBlockingQueue<String>()
    private val stdin: BufferedWriter
    private val stdoutBuf = StringBuilder()

    private val sync = Any()
    private var lcp: LcpState = LcpState()
    private var lcpReq = 0
    private var connected = false
    private var starting = false
    private var dead = false
    private var waitReq = 0
    private var waitCmd = 0
    private var waitAck: LcpReply.Ack? = null
    private var waitDone = false
    private val bankReplies = ArrayDeque<Bank.BankFrame>()
    private val aiReplies = ArrayDeque<AiProtocol.AiReply>()

    private var midiInOffset = 0L
    private val midiOutFile: File = File(workDir, "midi_out.txt")

    init {
        workDir.mkdirs()
        val pb = ProcessBuilder(binary.absolutePath, "--serve", workDir.absolutePath)
            .redirectErrorStream(true)
        proc = pb.start()
        stdin = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        readerThread = Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        lines.put(line)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                lines.put("\u0000EOF")
            }
        }.apply { isDaemon = true; name = "host-emu-reader"; start() }
        // Runs the simulator's clock in real time (4x: 8 simulated ms every 2 real ms) so that the
        // assistant's real-time MIDI hold/gap delays (fm1_midi_note, fm1_midi_record_steps) become
        // simulated time between the host's timed MIDI blocks; otherwise note-on and note-off land
        // in the same audio block. All stdio traffic is serialized by [sync].
        clockThread = Thread {
            try {
                while (!clockStop) {
                    Thread.sleep(2)
                    synchronized(sync) {
                        if (connected && !starting && !dead) runCatching { pump(8) }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true; name = "host-emu-clock"; start() }
    }

    private fun sendLine(line: String) {
        synchronized(sync) {
            stdin.write(line)
            stdin.newLine()
            stdin.flush()
        }
    }

    /** Reads lines until one `ok...` line; collects `sx HEX` frames and applies them. */
    private fun pump(ms: Int, deadlineMs: Long = 5000) {
        sendLine("run $ms")
        val end = System.currentTimeMillis() + deadlineMs
        while (true) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) throw IllegalStateException("loom_host: no ok after run $ms (timeout)")
            val line = lines.poll(left, TimeUnit.MILLISECONDS) ?: throw IllegalStateException("loom_host: no answer to run $ms")
            stdoutBuf.append(line).append('\n')
            if (line == "\u0000EOF") { dead = true; throw IllegalStateException("loom_host exited") }
            if (line.startsWith("sx ")) {
                applyFrame(hexToBytes(line.substring(3).trim()))
            } else if (line.startsWith("ok")) {
                return
            } else if (line.startsWith("fail")) {
                throw IllegalStateException("loom_host: $line")
            } else if (line.startsWith("FAIL")) {
                throw IllegalStateException("loom_host: $line")
            }
        }
    }

    private fun applyFrame(frame: ByteArray) {
        AiProtocol.parseReply(frame)?.let { aiReplies.addLast(it); return }
        val reply = Lcp.parse(frame)
        if (reply != null) {
            lcp = lcp.apply(reply, System.currentTimeMillis())
            if (waitReq != 0 && !waitDone) {
                when (reply) {
                    is LcpReply.Ack -> if (reply.req == waitReq) {
                        waitAck = reply
                        if (reply.status != Lcp.ERR_OK || waitCmd != Lcp.CMD_GET_STATE) waitDone = true
                    }
                    is LcpReply.Boundary -> if (waitCmd == Lcp.CMD_GET_STATE && reply.kind == 1 && reply.req == waitReq) {
                        if (waitAck == null) waitAck = LcpReply.Ack(reply.req, waitCmd, Lcp.ERR_OK, reply.rev)
                        waitDone = true
                    }
                    is LcpReply.HelloReply -> if (waitCmd == Lcp.CMD_HELLO && reply.req == waitReq) {
                        waitAck = LcpReply.Ack(reply.req, Lcp.CMD_HELLO, Lcp.ERR_OK, reply.rev)
                        waitDone = true
                    }
                    else -> {}
                }
            }
            return
        }
        Bank.parseReply(frame)?.let { bankReplies.addLast(it) }
    }

    private var clockBase = 0L

    override suspend fun connect(): DeviceSnapshot {
        synchronized(sync) {
            starting = true
            if (midiOutFile.exists()) midiInOffset = midiOutFile.length()
            pump(40)
            waitReq = 0
            waitDone = false
            lcpReq = 1
            waitCmd = Lcp.CMD_HELLO
            waitReq = nextReq()
            val req = waitReq
            sendLine("sx " + bytesToHex(Lcp.encode(Lcp.CMD_HELLO, req, LcpCmd.hello(caps = caps, meterMs = 67))))
            val deadline = System.currentTimeMillis() + LCP_HELLO_TIMEOUT_MS
            while (!waitDone && System.currentTimeMillis() < deadline) pump(5)
            val ok = waitDone && lcp.available
            waitReq = 0
            starting = false
            connected = ok
        }
        return snapshot()
    }

    override suspend fun disconnect() {
        shutdown()
    }

    private fun shutdown() {
        clockStop = true
        synchronized(sync) {
            if (!dead) runCatching { pump(1) }
            connected = false
            dead = true
            runCatching { sendLine("quit") }
            runCatching { stdin.close() }
            runCatching { if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly() }
            readerThread.join(1000)
        }
        runCatching { clockThread.join(200) }
    }

    private fun nextReq(): Int {
        lcpReq = if (lcpReq >= 126) 1 else lcpReq + 1
        return lcpReq
    }

    override suspend fun snapshot(): DeviceSnapshot {
        val s = synchronized(sync) { lcp }
        val t = s.transport
        return DeviceSnapshot(
            connected = connected && s.available,
            name = "LOOM-8 (host emulator)",
            firmware = Fm1Firmware.LOOM8.id,
            version = if (s.hello != null) "0.${s.hello!!.fwMinor}" else "",
            source = "lcp",
            lcp = s.available,
            lcpReason = if (s.available) "ok" else "no_hello_reply",
            playing = t?.let { it.play != 0 },
            tempo = t?.let { it.bpmX10 / 10 },
            track = s.selected?.let { "T${it.uiTrk + 1}" },
        )
    }

    override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
    override suspend fun press(id: Int, down: Boolean): Boolean {
        // Host serve accepts USB-MIDI note packets; map keyboard press to a note-on/off on ch 15?
        // Not needed for these scenarios; report unsupported rather than lying.
        return false
    }
    override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
    override suspend fun master(value: Int): Boolean = false
    override suspend fun releaseAll() {}
    override suspend fun play(): Boolean {
        val r = lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(1), 800)
        return r.ok && r.ack?.status == Lcp.ERR_OK
    }
    override suspend fun stop(): Boolean {
        val r = lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(0), 800)
        return r.ok && r.ack?.status == Lcp.ERR_OK
    }
    override suspend fun setFirmware(fw: Fm1Firmware) {}

    override suspend fun lcpState(): LcpState = synchronized(sync) { lcp }

    override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult = synchronized(sync) {
        if (!connected && cmd != Lcp.CMD_HELLO) return LcpCommandResult(ok = false, error = "not connected")
        if (cmd != Lcp.CMD_HELLO && !lcp.available) {
            return LcpCommandResult(ok = false, error = "$LCP_UNAVAILABLE (прошивка не ответила на LCP HELLO)")
        }
        if (cmd == Lcp.CMD_BYE) {
            sendLine("sx " + bytesToHex(Lcp.encode(cmd, nextReq(), args)))
            return LcpCommandResult(ok = true)
        }
        val req = nextReq()
        waitReq = req; waitCmd = cmd; waitAck = null; waitDone = false
        sendLine("sx " + bytesToHex(Lcp.encode(cmd, req, args)))
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1)
        while (!waitDone && System.currentTimeMillis() < deadline) pump(5)
        val done = waitDone
        val ack = waitAck
        waitReq = 0
        if (!done) {
            return LcpCommandResult(
                ok = false, timeout = true,
                error = if (cmd == Lcp.CMD_HELLO) "no LCP HELLO_REPLY within $timeoutMs ms (stock LOOM-8?)"
                else "LCP timeout after $timeoutMs ms (cmd 0x${cmd.toString(16)} req $req)",
            )
        }
        // Let any snapshot stream that started with this ACK finish so lcpState is coherent.
        if (cmd == Lcp.CMD_GET_STATE && lcp.snapshot?.inProgress == true) {
            val end = System.currentTimeMillis() + 300
            while (lcp.snapshot?.inProgress == true && System.currentTimeMillis() < end) pump(5)
        }
        if (cmd == Lcp.CMD_HELLO) return LcpCommandResult(ok = true, ack = ack)
        LcpCommandResult(ok = ack?.status == Lcp.ERR_OK, ack = ack)
    }

    override suspend fun lcpAwait(timeoutMs: Long, predicate: (LcpState) -> Boolean): LcpState? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(sync) {
            if (!lcp.available) return null
            if (predicate(lcp)) return lcp
        }
        while (System.currentTimeMillis() < deadline) {
            if (!connected && !starting) return null
            synchronized(sync) {
                if (!dead) runCatching { pump(10) }
                if (predicate(lcp)) return lcp
            }
            delay(5)
        }
        return synchronized(sync) { lcp.takeIf(predicate) }
    }

    override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply = synchronized(sync) {
        if (!connected) return BankReply(ok = false, error = "not connected")
        bankReplies.clear()
        sendLine("sx " + bytesToHex(Bank.encodeRequest(cmd, args)))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val hit = bankReplies.firstOrNull { it.cmd == cmd }
            if (hit != null) {
                bankReplies.clear()
                return BankReply(ok = true, data = hit.data, rc = hit.data.lastOrNull())
            }
            runCatching { pump(2) }
        }
        BankReply(ok = false, timeout = true, error = "bank timeout cmd $cmd")
    }

    override suspend fun aiRequest(frame: ByteArray, timeoutMs: Long): AiProtocol.AiReply = synchronized(sync) {
        if (!connected) return AiProtocol.AiReply(0, emptyList(), timeout = false, error = "not connected")
        val req = if (frame.size > 6) frame[6].toInt() and 0x7F else 0
        aiReplies.clear()
        sendLine("sx " + bytesToHex(frame))
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1)
        while (System.currentTimeMillis() < deadline) {
            val hit = aiReplies.firstOrNull { it.req == req }
            if (hit != null) {
                aiReplies.remove(hit)
                return hit
            }
            runCatching { pump(2) }
        }
        AiProtocol.AiReply(0, emptyList(), timeout = true, error = "AI timeout (req $req, ${timeoutMs} ms)")
    }

    /** Stage 5: runs one host-simulator command (e.g. `projsave 1`, `projnew`, `projpick 1`) on the serve stdin. */
    fun hostCommand(line: String) {
        synchronized(sync) { sendLine(line); runCatching { pump(5) } }
    }

    override suspend fun setBankBusy(busy: Boolean) {}
    override suspend fun beginBankSession() {}
    override suspend fun endBankSession() {}
    override suspend fun bankProgress(planId: String, stage: String, done: Int, total: Int) {}

    override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
        val b = bytes.map { it.toInt() and 0xFF }
        if (b.isEmpty()) return DeviceResult(false, "empty MIDI")
        synchronized(sync) {
            if (!connected) return DeviceResult(false, "not connected")
            var i = 0
            while (i < b.size) {
                val st = b[i]
                val len = when {
                    st < 0xF0 -> if ((st and 0xF0) == 0xC0 || (st and 0xF0) == 0xD0) 2 else 3
                    st >= 0xF8 -> 1
                    st in 0xF0..0xF6 -> 3
                    else -> 1
                }
                if (i + len > b.size) break
                val cin = if (st >= 0xF0) 0x0F else (st shr 4) and 0x0F
                val d1 = if (len >= 2) b[i + 1] else 0
                val d2 = if (len >= 3) b[i + 2] else 0
                val pkt = String.format("%02X%02X%02X%02X", d2, d1, st, cin)
                sendLine("midi $pkt")
                i += len
            }
            // The simulator processes MIDI in its audio/MIDI blocks: the clock thread (and the next
            // LCP/lcpAwait pump) advances the simulated time; no synchronous run here.
        }
        return DeviceResult(true)
    }

    override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult =
        midiRaw(MidiRaw.chord(notes, channel, on))

    override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult =
        midiRaw(MidiRaw.cc(channel, cc, value))

    /** Host simulator limitation: see the class comment; normally empty during a live run. */
    override suspend fun drainMidiIn(): List<MidiInMessage> = synchronized(sync) {
        val all = readMidiOutAll()
        val out = ArrayList<MidiInMessage>()
        for (raw in all) {
            val m = MidiRaw.describe(raw) ?: continue
            if (m.kind == MidiRaw.KIND_OTHER) continue
            if (raw[0].toInt() and 0xFF in 0xF0..0xF7) continue
            out += m
        }
        out
    }

    /** Parses OUTDIR/midi_out.txt (device -> computer MIDI captured by the host simulator). */
    fun readMidiOutAll(): List<ByteArray> {
        if (!midiOutFile.isFile) return emptyList()
        val text = runCatching { midiOutFile.readText() }.getOrNull() ?: return emptyList()
        val out = ArrayList<ByteArray>()
        for (line in text.lineSequence()) {
            val m = Regex("""^\d+ ms:\s+([0-9A-Fa-f]{2})\s+([0-9A-Fa-f]{2})\s+([0-9A-Fa-f]{2})\s+->(.*)$""").find(line) ?: continue
            if (!m.groupValues[4].contains("USB")) continue
            val st = m.groupValues[1].toInt(16)
            val d1 = m.groupValues[2].toInt(16)
            val d2 = m.groupValues[3].toInt(16)
            val bytes = when {
                st >= 0xF8 -> byteArrayOf(st.toByte())
                st >= 0xF0 -> byteArrayOf(st.toByte(), d1.toByte(), d2.toByte())
                (st and 0xF0) == 0xC0 || (st and 0xF0) == 0xD0 -> byteArrayOf(st.toByte(), d1.toByte())
                else -> byteArrayOf(st.toByte(), d1.toByte(), d2.toByte())
            }
            out += bytes
        }
        return out
    }

    /** Stops the simulator and returns everything it wrote to stdout (debug log). */
    fun closeAndLog(): String {
        runCatching { shutdown() }
        return stdoutBuf.toString()
    }

    companion object {
        private const val HEX = "0123456789ABCDEF"

        fun hexToBytes(hex: String): ByteArray {
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = HEX.indexOf(hex[i * 2].uppercaseChar())
                val lo = HEX.indexOf(hex[i * 2 + 1].uppercaseChar())
                if (hi < 0 || lo < 0) throw IllegalArgumentException("bad hex")
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        fun bytesToHex(b: ByteArray): String {
            val sb = StringBuilder(b.size * 2)
            for (v in b) {
                val x = v.toInt() and 0xFF
                sb.append(HEX[x shr 4]).append(HEX[x and 0x0F])
            }
            return sb.toString()
        }
    }
}