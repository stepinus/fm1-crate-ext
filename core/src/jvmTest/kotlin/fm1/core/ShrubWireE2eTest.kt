package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Wire-level e2e for the SHRUB MIDI profile: the real tools, real MIDI bytes, a separate process
 * acting as a SHRUB on the other end of an ALSA loopback ("Midi Through").
 *
 * The peer is `scripts/shrub_midi_bridge.py` (rtmidi, virtual SHRUB): it parses the wire, keeps
 * state and answers PROGRAM/CC back. State is read from the JSON file it keeps up to date.
 *
 * Run (host):
 *   python3 scripts/shrub_midi_bridge.py --state /tmp/shrub_wire_state.json --tcp-port 47130 &
 *   SHRUB_WIRE=1 SHRUB_WIRE_TCP=47130 SHRUB_WIRE_STATE=/tmp/shrub_wire_state.json ./gradlew :core:jvmTest \
 *       --tests 'fm1.core.ShrubWireE2eTest'
 * Without SHRUB_WIRE=1 (or without a MIDI wire) the test reports a skip and passes.
 */
class ShrubWireE2eTest {
    private val enabled: Boolean get() = System.getenv("SHRUB_WIRE") == "1"
    private val statePath: String get() = System.getenv("SHRUB_WIRE_STATE") ?: "/tmp/shrub_wire_state.json"

    /** AssistantDevice that really writes MIDI messages to the wire (a tiny hex-line TCP socket). */
    private class WireDevice(private val sock: java.net.Socket, private val name: String) : AssistantDevice {
        val sent = ArrayList<List<Int>>()
        val incoming = java.util.concurrent.ConcurrentLinkedQueue<MidiInMessage>()
        private val out = sock.getOutputStream()

        init {
            Thread {
                runCatching {
                    sock.getInputStream().bufferedReader().forEachLine { line ->
                        val bytes = line.trim().split(" ").filter { it.isNotEmpty() }.map { it.toInt(16) }
                        if (bytes.isEmpty()) return@forEachLine
                        val status = bytes[0]
                        when (status and 0xF0) {
                            0xC0 -> incoming.add(MidiInMessage(kind = "program", bytes = bytes, channel = status and 0x0F, data1 = bytes.getOrNull(1)))
                            0xB0 -> incoming.add(
                                MidiInMessage(kind = "cc", bytes = bytes, channel = status and 0x0F, data1 = bytes.getOrNull(1), data2 = bytes.getOrNull(2)),
                            )
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun write(bytes: ByteArray) {
            val list = bytes.map { it.toInt() and 0xFF }
            synchronized(this) { sent += list }
            out.write((list.joinToString(" ") { "%02X".format(it) } + "\n").toByteArray())
            out.flush()
        }

        override suspend fun connect(): DeviceSnapshot = snapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(
            connected = true, name = name, firmware = Fm1Firmware.SHRUB.id, version = "V2.94", source = "usb-name",
            transport = "usb",
        )
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}

        override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult {
            write(byteArrayOf((0xB0 or channel).toByte(), cc.toByte(), value.toByte()))
            return DeviceResult(true)
        }

        override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
            for (n in notes) {
                val status = if (on) 0x90 else 0x80
                write(byteArrayOf((status or channel).toByte(), n.note.toByte(), (if (on) n.velocity else 0).toByte()))
            }
            return DeviceResult(true)
        }

        override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
            var i = 0
            while (i < bytes.size) {
                val status = bytes[i].toInt() and 0xFF
                val len = when (status and 0xF0) {
                    0xC0, 0xD0 -> 2
                    in 0x80..0xE0 -> 3
                    else -> 1
                }
                write(bytes.copyOfRange(i, minOf(bytes.size, i + len)))
                i += len
            }
            return DeviceResult(true)
        }

        override suspend fun drainMidiIn(): List<MidiInMessage> {
            val outList = ArrayList<MidiInMessage>()
            while (true) outList += incoming.poll() ?: break
            return outList
        }
    }

    private fun openWire(): Pair<java.net.Socket, WireDevice>? {
        val port = System.getenv("SHRUB_WIRE_TCP")?.toIntOrNull() ?: return null
        val sock = runCatching { java.net.Socket("127.0.0.1", port) }.getOrNull() ?: return null
        return sock to WireDevice(sock, "SHRUB wire")
    }

    private fun readState(): JsonObject? {
        val f = File(statePath)
        if (!f.exists() || f.length() < 10) return null
        return runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
    }

    private fun waitFor(timeoutMs: Long, cond: (JsonObject) -> Boolean): JsonObject? {
        val end = System.currentTimeMillis() + timeoutMs
        var last: JsonObject? = null
        while (System.currentTimeMillis() < end) {
            last = readState()
            if (last != null && cond(last)) return last
            Thread.sleep(120)
        }
        return last
    }

    private fun JsonObject.int(field: String): Int? = this[field]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
    private fun JsonObject.bool(field: String): Boolean? = this[field]?.jsonPrimitive?.boolean

    @Test fun stage4WireE2eAgainstVirtualShrubOnMidiThrough() = runBlocking {
        if (!enabled) {
            println("ShrubWireE2eTest: skipped (set SHRUB_WIRE=1 and run scripts/shrub_midi_bridge.py)")
            return@runBlocking
        }
        val opened = openWire()
        if (opened == null) {
            println("ShrubWireE2eTest: skipped (no SHRUB wire: set SHRUB_WIRE_TCP and run the bridge with --tcp-port)")
            return@runBlocking
        }
        val (sock, wire) = opened
        try {
            // Wait for the bridge to publish its state (fresh process, started by the caller).
            val before = waitFor(5_000) { it.containsKey("preset") }
            requireNotNull(before) { "no SHRUB bridge state at $statePath — start scripts/shrub_midi_bridge.py" }
            val baseClock = before?.int("clock") ?: 0
            val baseNotes = before?.get("notes")?.jsonArray?.size ?: 0
            val baseRec = before?.get("rec_notes")?.jsonArray?.size ?: 0
            val set = AssistantToolSet(wire)

            // 1) SHRUB profile is active on the SHRUB port — LOOM-8 tools are refused, SHRUB work.
            assertTrue(wire.snapshot().isShrub, "wire snapshot must be the SHRUB profile")

            // 2) CC by name, PC 1-based, transport, seq, drum, macro — over the wire.
            val cc = set.shrubCc.execute(ShrubCcArgs(name = "cutoff", value = 100))
            assertTrue(Json.parseToJsonElement(cc).jsonObject["ok"]!!.jsonPrimitive.boolean, cc)
            val pc = set.shrubProgram.execute(ShrubProgramArgs(preset = 42))
            assertTrue(Json.parseToJsonElement(pc).jsonObject["ok"]!!.jsonPrimitive.boolean, pc)
            assertTrue(Json.parseToJsonElement(set.shrubSeqSelect.execute(ShrubSeqSelectArgs(seq = 3))).jsonObject["ok"]!!.jsonPrimitive.boolean)
            assertTrue(Json.parseToJsonElement(set.shrubDrumPattern.execute(ShrubDrumPatternArgs(pattern = 2))).jsonObject["ok"]!!.jsonPrimitive.boolean)
            assertTrue(Json.parseToJsonElement(set.shrubMacro.execute(ShrubMacroArgs(macro = 1, value = 90))).jsonObject["ok"]!!.jsonPrimitive.boolean)

            // 3) REC on → play → REC off (CC 9 toggles on the device side).
            assertTrue(Json.parseToJsonElement(set.shrubTransport.execute(ShrubTransportArgs(action = "rec_on"))).jsonObject["ok"]!!.jsonPrimitive.boolean)
            assertTrue(Json.parseToJsonElement(set.shrubTransport.execute(ShrubTransportArgs(action = "rec_off"))).jsonObject["ok"]!!.jsonPrimitive.boolean)

            // 4) 4-bar set: drums → DRUM CH (10, GM), bass → BASS CH (2), chords → IN CH (1), recorded into SHRUB.
            val rec = set.shrubArrangement.execute(
                ShrubArrangementArgs(action = "record", bars = 2, bpm = 180, key = "A", scale = "minor", style = "funk", seed = 7, confirm = true),
            )
            val recJson = Json.parseToJsonElement(rec).jsonObject
            assertTrue(recJson["ok"]!!.jsonPrimitive.boolean, rec)
            assertTrue(recJson["sent"]!!.jsonPrimitive.boolean, rec)

            // 5) Clock leader: START + 24 ppqn clocks + STOP at 120 BPM, 2 beats.
            val clk = set.shrubClock.execute(ShrubClockArgs(mode = "leader", bpm = 120, beats = 2))
            assertTrue(Json.parseToJsonElement(clk).jsonObject["ok"]!!.jsonPrimitive.boolean, clk)

            // Give the bridge a moment, then read what really crossed the wire.
            val st = waitFor(8_000) {
                it.int("preset") == 42 && (it.int("clock") ?: 0) >= baseClock + 48 &&
                    (it["notes"]?.jsonArray?.size ?: 0) > baseNotes && it.bool("playing") == false && it.bool("recording") == false
            } ?: error("bridge state not updated at $statePath")
            assertEquals(42, st.int("preset"), "PC 42 (1-based) on the wire")
            assertEquals(3, st.int("seq"), "CC 14 SEQ select 3")
            assertEquals(2, st.int("drum"), "CC 15 DRUM pattern 2")
            assertEquals(90, st["macros"]!!.jsonArray[0].jsonPrimitive.content.toIntOrNull(), "CC 16 macro 1 = 90")
            assertFalse(st.bool("recording")!!, "REC must be off at the end")
            assertFalse(st.bool("playing")!!, "transport stop must have been sent")

            val notes = st["notes"]!!.jsonArray.map { it.jsonArray }
            val channels = notes.map { it[0].jsonPrimitive.content.toInt() }.toSet()
            assertTrue(channels.containsAll(setOf(0, 1, 9)), "notes must go to IN CH (0), BASS CH (1) and DRUM CH (9), got $channels")
            // Drums on ch 10 use GM pitches (kick/snare/hats...): 35..59 set.
            val drumPitches = notes.filter { it[0].jsonPrimitive.content.toInt() == 9 }.map { it[1].jsonPrimitive.content.toInt() }.toSet()
            assertTrue(drumPitches.isNotEmpty() && drumPitches.all { it in 27..87 }, "DRUM CH notes must be GM drums: $drumPitches")
            assertTrue(drumPitches.any { it == 36 || it == 35 }, "a kick (36/35) must be in the drum part: $drumPitches")
            // The recorded pass was captured while REC was on (REC NOTES = ON on the device).
            val recNotes = (st["rec_notes"]?.jsonArray?.size ?: 0) - baseRec
            assertTrue(recNotes > 0, "notes must arrive while REC is armed (REC NOTES = ON on the device)")

            assertTrue((st.int("clock") ?: 0) >= baseClock + 48, "2 beats at 24 ppqn = 48 clocks, got ${(st.int("clock") ?: 0) - baseClock}")

            val clockStarts = st.int("clock_starts") ?: 0
            val clockStops = st.int("clock_stops") ?: 0
            assertTrue(clockStarts >= 1 && clockStops >= 1, "START/STOP must cross the wire (starts=$clockStarts stops=$clockStops)")
            assertTrue((st.int("clock") ?: 0) >= 48, "2 beats at 24 ppqn = 48+ clocks, got ${st.int("clock")}")

            // No SysEx — the profile never sends any, the bridge records all of them.
            val sysex = st["sysex"]!!.jsonArray.size
            assertEquals(0, sysex, "no SysEx may cross the wire: ${st["sysex"]}")
            assertTrue(st["errs"]!!.jsonArray.isEmpty(), "bridge errors: ${st["errs"]}")
        } finally {
            runCatching { sock.close() }
        }
    }
}
