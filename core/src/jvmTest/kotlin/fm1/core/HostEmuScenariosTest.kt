package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.double
import java.io.File
import java.util.Base64
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Host-emulator scenarios for the assistant: drives the real [AssistantToolSet]/[AssistantAgent]
 * code against the LOOM-8 host simulator (`loom_host --serve`), which runs the firmware's own C
 * code (LCP controller, MIDI engine, sample bank, project store) compiled for the host.
 *
 * Disabled (returns immediately) unless FM1_HOST_EMU points to the simulator binary. Set
 * FM1_HOST_EMU_DIR for the work/result directory (default: build/host-emu-run).
 * Live LLM turns run only with FM1_LIVE_AGENT=1 and FM1_ROUTERAI_KEY_FILE pointing to a file that
 * holds the RouterAI key (the key is read into memory, never printed or written to results).
 */
class HostEmuScenariosTest {

    private val empty = ToolArgs.Empty()

    private fun binary(): File? =
        System.getenv("FM1_HOST_EMU")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    private fun outRoot(): File =
        File(System.getenv("FM1_HOST_EMU_DIR")?.takeIf { it.isNotBlank() } ?: "build/host-emu-run").apply { mkdirs() }

    private fun report(name: String, text: String) {
        runCatching {
            val f = File(outRoot(), "report.txt")
            f.appendText("=== $name ===\n$text\n\n")
        }
        println("HOST-EMU [$name] $text")
    }

    private fun newDevice(name: String): HostEmuAssistantDevice? {
        val bin = binary() ?: return null
        val dir = File(outRoot(), "work-$name-${System.currentTimeMillis()}").apply { mkdirs() }
        return HostEmuAssistantDevice(bin, dir)
    }

    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    // ---------------------------------------------------------------- (a) LCP

    @Test
    fun lcpHandshakeStateMenuAndCommands() = runBlocking {
        val dev = newDevice("lcp") ?: return@runBlocking
        try {
            val snap = dev.connect()
            val set = AssistantToolSet(dev, maxOps = 80)
            assertTrue(snap.connected && snap.lcp, "connect: $snap")
            val status = set.lcpStatus.execute(empty)
            val st = dev.lcpState()
            assertEquals(1, st.hello?.ver)
            assertEquals(8, st.hello?.ntrk)
            val getState = set.lcpGetState.execute(empty)
            val s2 = dev.lcpState()
            val menu = set.lcpMenu.execute(empty)
            val sel = set.lcpSelectTrack.execute(Fm1LcpSelectTrackArgs(2))
            val tempo = set.lcpTempo.execute(Fm1LcpTempoArgs(126.0))
            val s3 = dev.lcpState()
            val drum = set.lcpDrumSteps.execute(Fm1LcpDrumStepsArgs(trk = 0, sound = -1, page = 0))
            val params = s2.params.values.take(6).joinToString("; ") { "${it.trk}:${it.pid}=${it.name}:${it.value}" }
            report(
                "lcp",
                "snapshot=$snap\n" +
                    "hello fw=${st.hello?.fwMajor}.${st.hello?.fwMinor} caps=0x${st.hello?.caps?.toString(16)} ntrk=${st.hello?.ntrk} nscene=${st.hello?.nscene} kit0=${st.hello?.kit0}\n" +
                    "status=$status\n" +
                    "getState.reply=${getState.take(300)}\n" +
                    "afterGetState tracks=${s2.tracks.size} transportBpm=${s2.transport?.bpmX10} selected=${s2.selected} sceneActive=${s2.scene?.active} patterns=${s2.patterns?.pat?.toList()}\n" +
                    "params=$params\n" +
                    "menu=$menu\n" +
                    "selectTrack(2)=${sel.take(260)}\n" +
                    "tempo(126.0)=${tempo.take(260)}\n" +
                    "stateAfterTempo: bpmX10=${s3.transport?.bpmX10} selected=${s3.selected?.uiTrk}/${s3.selected?.instTrk}\n" +
                    "drumSteps(trk0)=${drum.take(400)}",
            )
            assertEquals(1260, s3.transport?.bpmX10 ?: -1, "tempo set via LCP must read back")
            assertEquals(2, s3.selected?.uiTrk ?: -1, "SELECT_TRACK must read back")
            assertTrue(s2.tracks.size == 8, "TRACK_INFO for all 8 tracks")
        } finally {
            dev.disconnect()
        }
    }

    // ---------------------------------------------------------------- (b) templates

    @Test
    fun templatesListPlanApplyAndHostRestore() = runBlocking {
        val dev = newDevice("templates") ?: return@runBlocking
        try {
            assertTrue(dev.connect().connected)
            val set = AssistantToolSet(dev, maxOps = 80)
            val list = set.templateList.execute(Fm1TemplateListArgs())
            val plan = set.templatePlan.execute(Fm1TemplatePlanArgs("microhouse-groove"))
            val noConfirm = set.templateApply.execute(
                Fm1TemplateApplyArgs("microhouse-groove", confirm = false),
            )
            assertTrue(noConfirm.contains("\"sent\":false") || noConfirm.contains("\"sent\": false"), noConfirm)
            // confirm=true against the host adapter: transport STOP works over LCP, the USB-MIDI
            // restore wire itself is not in the host simulator, so it must fail honestly.
            val insAdapters = set.templateApply.execute(
                Fm1TemplateApplyArgs("microhouse-groove", confirm = true),
            )
            val listObj = obj(list)
            val count = listObj["count"]!!.jsonPrimitive.int
            report(
                "templates-tools",
                "list.count=$count list=${list.take(900)}\nplan=${plan.take(500)}\n" +
                    "apply confirm=false=${noConfirm.take(500)}\n" +
                    "apply confirm=true (host adapter, no USB restore wire)=${insAdapters.take(500)}",
            )
            assertEquals(5, count)
        } finally {
            dev.closeAndLog()
        }

        // Real restore of a .loom8 template through the host simulator's own `restore FILE` command
        // (script mode): the firmware's backup restore runs (sim_restore -> app_backup_restored) and
        // the LCP state/pattern readback before vs after shows whether the project changed.
        val bin = binary() ?: return@runBlocking
        val dir = File(outRoot(), "script-restore-${System.currentTimeMillis()}").apply { mkdirs() }
        val tpl = File(dir, "template.loom8")
        val res = javaClass.classLoader.getResourceAsStream("templates/dub-minimal.loom8")
            ?: error("bundled template dub-minimal.loom8 not on the test classpath")
        res.use { inp -> tpl.outputStream().use { inp.copyTo(it) } }
        val hello = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_HELLO, 1, LcpCmd.hello(caps = Lcp.DEFAULT_CAPS, meterMs = 67)))
        val gsA = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_GET_STATE, 2, LcpCmd.getState()))
        val tsA = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_TRACK_STEPS_GET, 3, LcpCmd.trackStepsGet(0, 0)))
        val dsA = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_DRUM_STEPS_GET, 4, LcpCmd.drumStepsGet(0, Lcp.NONE_7, 0)))
        val gsB = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_GET_STATE, 5, LcpCmd.getState()))
        val tsB = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_TRACK_STEPS_GET, 6, LcpCmd.trackStepsGet(0, 0)))
        val dsB = HostEmuAssistantDevice.bytesToHex(Lcp.encode(Lcp.CMD_DRUM_STEPS_GET, 7, LcpCmd.drumStepsGet(0, Lcp.NONE_7, 0)))
        val script = """
            sysex_log out.syx
            wait 40
            sysex $hello
            wait 400
            sysex $gsA
            wait 400
            sysex $tsA
            wait 300
            sysex $dsA
            wait 300
            restore ${tpl.absolutePath}
            wait 1200
            sysex $gsB
            wait 400
            sysex $tsB
            wait 300
            sysex $dsB
            wait 400
        """.trimIndent()
        val xy = File(dir, "restore.xy")
        xy.writeText(script)
        val p = ProcessBuilder(bin.absolutePath, xy.name, dir.absolutePath)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val out = p.inputStream.bufferedReader().readText()
        val rc = p.waitFor()
        val raw = File(dir, "out.syx").readBytes()
        val frames = splitFrames(raw)
        var cur = LcpState()
        var preState: LcpState? = null
        var afterSnapshot: LcpState? = null
        var i = 0
        for (f in frames) {
            val r = Lcp.parse(f) ?: continue
            if (r is LcpReply.Boundary && r.kind == 0 && r.req == 5 && preState == null) preState = cur
            cur = cur.apply(r, i.toLong())
            if (r is LcpReply.Boundary && r.kind == 1 && r.req == 5) afterSnapshot = cur
            i++
        }
        val finalState = cur
        val before = preState
        val after = afterSnapshot
        val printable = printableStrings(frames.flatMap { it.toList() })
        val sayRestore = printable.filter { it.contains("RESTOR", true) || it.contains("from usb", true) }
        val sb = StringBuilder()
        sb.append("loom_host script rc=$rc out=$out foldedFrames=$i\n")
        sb.append("frames=${frames.size} lcp=${frames.count { Lcp.parse(it) != null }} restoreRelatedText=${sayRestore.take(12)}\n")
        sb.append("before(just before post-restore snapshot): gen/slot/rev=${before?.projGen}/${before?.projSlot}/${before?.rev} bpm=${before?.transport?.bpmX10} pat=${before?.patterns?.pat?.toList()} scene=${before?.scene?.active}\n")
        sb.append("afterSnapshot: gen/slot/rev=${after?.projGen}/${after?.projSlot}/${after?.rev} bpm=${after?.transport?.bpmX10} pat=${after?.patterns?.pat?.toList()} scene=${after?.scene?.active}\n")
        sb.append("final: bpm=${finalState.transport?.bpmX10} pat=${finalState.patterns?.pat?.toList()} scene=${finalState.scene?.active} gen/slot/rev=${finalState.projGen}/${finalState.projSlot}/${finalState.rev}\n")
        val tsBefore = before?.steps(0, 0)?.step
        val tsAfter = finalState.steps(0, 0)?.step
        val dsBefore = before?.drum(0, 0)?.masks
        val dsAfter = finalState.drum(0, 0)?.masks
        sb.append("track0 steps before=${tsBefore?.let { "%04X".format(it) }} after=${tsAfter?.let { "%04X".format(it) }}\n")
        sb.append("drum0 masks before=${dsBefore} after=${dsAfter}\n")
        sb.append("tracks before=${before?.tracks?.values?.map { it.name }} after=${finalState.tracks.values.map { it.name }}\n")
        report("templates-host-restore", sb.toString())
        assertTrue(before != null && after != null, "need before/after LCP snapshots (frames=${frames.size})")
        val changed = before!!.transport?.bpmX10 != finalState.transport?.bpmX10 ||
            tsBefore != tsAfter || dsBefore != dsAfter
        assertTrue(changed, "template restore must change project/tempo/pattern; see report")
    }

    private fun splitFrames(raw: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < raw.size) {
            if ((raw[i].toInt() and 0xFF) == 0xF0) {
                var j = i + 1
                while (j < raw.size && (raw[j].toInt() and 0xFF) != 0xF7) j++
                if (j < raw.size) {
                    out += raw.copyOfRange(i, j + 1)
                    i = j + 1
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun printableStrings(bytes: List<Byte>): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v in 32..126) sb.append(v.toChar()) else {
                if (sb.length >= 4) out += sb.toString()
                sb.clear()
            }
        }
        if (sb.length >= 4) out += sb.toString()
        return out
    }

    // ---------------------------------------------------------------- (c) raw MIDI

    @Test
    fun rawMidiNoteCcAndStepRecord() = runBlocking {
        val dev = newDevice("midi") ?: return@runBlocking
        try {
            assertTrue(dev.connect().connected)
            val set = AssistantToolSet(dev, maxOps = 80)
            val note = set.midiNote.execute(Fm1MidiNoteArgs(notes = "60:100,64:90", channel = 13, durationMs = 25))
            val cc = set.midiCc.execute(Fm1MidiCcArgs(cc = 74, value = 64, channel = 13))
            val before = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 1, page = 0))
            val recPlan = set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 1, chords = "60:100; 64:90,67:100"))
            val rec = set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 1, chords = "60:100; 64:90,67:100", confirm = true))
            delay(200) // let the host's clock process the note-offs and the RECORD_SET(0)
            val after = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 1, page = 0))
            // Drum kit (T1, the default track): observe cursor behaviour through MIDI step record.
            val recDrum = set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "36:100; 38:90,40:100", confirm = true))
            delay(200)
            val drumAfter = set.lcpDrumSteps.execute(Fm1LcpDrumStepsArgs(trk = 0, sound = -1, page = 0))
            val drumTrack = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
            dev.drainMidiIn()
            val listen = set.midiListen.execute(Fm1MidiListenArgs(ms = 120))
            val lateMidi = dev.readMidiOutAll().map { b -> b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) } }
            report(
                "midi",
                "midiNote=${note.take(300)}\nmidiCc=${cc.take(300)}\n" +
                    "record plan=${recPlan.take(300)}\nrecord confirm=true=${rec.take(700)}\n" +
                    "trackSteps(trk1) before=${before.take(400)}\n trackSteps(trk1) after=${after.take(400)}\n drumSteps after=${drumAfter.take(600)}\n drumTrackSteps=${drumTrack.take(300)} recDrum=${recDrum.take(200)}\n" +
                    "listen=${listen.take(400)}\nmidiOut(device->host, read after listen window)=${lateMidi.take(20)}",
            )
            assertTrue(note.contains("\"ok\":true") || note.contains("\"ok\": true"), note)
            assertTrue(cc.contains("\"ok\":true") || cc.contains("\"ok\": true"), cc)
            assertTrue(rec.contains("\"recorded\":2") || rec.contains("\"recorded\": 2"), rec)
            // the step-record should have written two steps on the synth track T2 (chords 60 then 64+67)
            val onsets1 = Regex("\"onsets\"\\s*:\\s*\\[([^\\]]*)\\]").find(after)?.groupValues?.get(1) ?: ""
            assertTrue(onsets1.contains("0") && onsets1.contains("1"), "T2 step record must fill steps 0 and 1: $after")
        } finally {
            val log = dev.closeAndLog()
            report("midi-close", "last stdout=${log.takeLast(400)}")
        }
    }

    // ---------------------------------------------------------------- (d) sample bank

    @Test
    fun sampleBankListPlanAndCommit() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outRoot(), "work-bank-${System.currentTimeMillis()}").apply { mkdirs() }
        val inbox = File(dir, "inbox").apply { mkdirs() }
        writeWav(File(inbox, "sine.wav"), rate = 22050, frames = 4410)
        val dev = HostEmuAssistantDevice(bin, dir)
        try {
            assertTrue(dev.connect().connected)
            val set = AssistantToolSet(dev, maxOps = 80, bankInbox = inbox)
            val info0 = set.bankInfo.execute(empty)
            val staged = set.bankListStaged.execute(empty)
            val plan = set.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
            val pid = Regex("\"plan_id\"\\s*:\\s*\"([^\"]+)\"").find(plan)?.groupValues?.get(1) ?: ""
            val noConfirm = if (pid.isNotEmpty()) set.bankCommit.execute(Fm1BankCommitArgs(pid, confirm = false)) else "no plan id"
            val commit = if (pid.isNotEmpty()) set.bankCommit.execute(Fm1BankCommitArgs(pid, confirm = true)) else "no plan id"
            val info1 = set.bankInfo.execute(empty)
            report(
                "bank",
                "info0=${info0.take(500)}\nstaged=${staged.take(500)}\nplan=${plan.take(500)}\n" +
                    "commit confirm=false=${noConfirm.take(400)}\ncommit confirm=true=${commit.take(700)}\ninfo1=${info1.take(500)}",
            )
            assertTrue(staged.contains("sine.wav"), staged)
            assertTrue(plan.contains("\"planned\":true") || plan.contains("\"planned\": true"), plan)
            assertTrue(commit.contains("\"committed\":true") || commit.contains("\"committed\": true"), commit)
        } finally {
            val log = dev.closeAndLog()
            report("bank-close", log.takeLast(300))
        }
    }

    private fun writeWav(f: File, rate: Int = 22050, frames: Int = 800) {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (8000 * sin(2 * PI * 440 * i / rate)).roundToInt().coerceIn(-32768, 32767)
            data[2 * i] = (v and 255).toByte(); data[2 * i + 1] = ((v shr 8) and 255).toByte()
        }
        val out = java.io.ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        s("data"); u32(data.size); out.write(data)
        f.writeBytes(out.toByteArray())
    }

    // ---------------------------------------------------------------- (e) Magenta pattern

    @Test
    fun magentaGeneratedPatternApply() = runBlocking {
        val dev = newDevice("magenta") ?: return@runBlocking
        try {
            assertTrue(dev.connect().connected)
            val store = GeneratedPatternStore(null)
            val id = store.newId()
            val masks = mapOf(
                "kick" to MagentaPattern.maskBits(List(16) { if (it % 4 == 0) 1 else 0 }),
                "snare" to MagentaPattern.maskBits(List(16) { if (it == 4 || it == 12) 1 else 0 }),
                "hat_closed" to MagentaPattern.maskBits(List(16) { if (it % 4 == 2) 1 else 0 }),
                "hat_open" to 0,
                "tom_low" to 0,
                "tom_mid" to 0,
                "tom_high" to 0,
                "crash" to 0,
                "ride" to 0,
            )
            assertTrue(store.save(GeneratedPattern(id = id, style = "minimal", temperature = 0.4, masks = masks)))
            val set = AssistantToolSet(dev, maxOps = 80, patternStore = store)
            val plan = set.templateApply.execute(Fm1TemplateApplyArgs(id, confirm = false, trk = 0))
            val before = set.lcpDrumSteps.execute(Fm1LcpDrumStepsArgs(trk = 0, sound = -1, page = 0))
            val applied = set.templateApply.execute(Fm1TemplateApplyArgs(id, confirm = true, trk = 0))
            val after = set.lcpDrumSteps.execute(Fm1LcpDrumStepsArgs(trk = 0, sound = -1, page = 0))
            report(
                "magenta",
                "id=$id\nplan.confirm=false=${plan.take(600)}\ndrumBefore=${before.take(500)}\n" +
                    "apply=${applied.take(900)}\ndrumAfter=${after.take(500)}",
            )
            assertTrue(applied.contains("\"verified\":true") || applied.contains("\"verified\": true"), applied)
            assertTrue(applied.contains("\"status\":\"applied\"") || applied.contains("\"status\": \"applied\""), applied)
        } finally {
            dev.closeAndLog()
        }
    }

    // ---------------------------------------------------------------- (f) live AssistantAgent

    @Test
    fun liveAssistantAgentTurns() = runBlocking {
        if (System.getenv("FM1_LIVE_AGENT") != "1") {
            println("HOST-EMU [agent] skipped: set FM1_LIVE_AGENT=1 and FM1_ROUTERAI_KEY_FILE to run")
            return@runBlocking
        }
        val keyPath = System.getenv("FM1_ROUTERAI_KEY_FILE")?.takeIf { it.isNotBlank() }?.let { File(it) }
        val key = keyPath?.takeIf { it.isFile }?.readText()?.trim().orEmpty()
        if (key.isEmpty()) {
            println("HOST-EMU [agent] skipped: key file missing or empty ($keyPath)")
            return@runBlocking
        }
        val dev = newDevice("agent") ?: return@runBlocking
        try {
            assertTrue(dev.connect().connected)
            val settings = AssistantSettings(apiKey = key)
            val store = GeneratedPatternStore(null)
            var session = ChatSession(id = "host-emu", createdAt = System.currentTimeMillis())
            val turns = listOf(
                "Покажи статус FM-1: прошивка, доступность LCP и текущий темп. Ничего не меняй.",
                "Что изменится, если применить шаблон microhouse-groove? Покажи только план, ничего не отправляй на устройство.",
                "Сыграй на FM-1 ноту 60 на канале 13 коротко (25 мс) и запиши ответ.",
            )
            val sb = StringBuilder()
            for ((i, text) in turns.withIndex()) {
                val t0 = System.currentTimeMillis()
                val turn = AssistantAgent.runTurn(
                    session = session.copy(messages = session.messages),
                    userText = text,
                    settings = settings,
                    device = dev,
                    maxIterations = 60,
                    patternStore = store,
                )
                val ms = System.currentTimeMillis() - t0
                sb.append("--- turn ${i + 1} (${ms} ms)\nuser: $text\nanswer: ${turn.answer}\n")
                sb.append("tools: ${turn.traces.joinToString(" | ") { it.tool + " " + it.args.take(160) + " -> " + it.result.take(220) }}\n")
                session = session.copy(
                    messages = session.messages + ChatMessage("user", text, t0) +
                        ChatMessage("assistant", turn.answer, System.currentTimeMillis(), turn.traces),
                )
            }
            report("agent", sb.toString())
            assertTrue(session.messages.any { it.role == "assistant" && it.content.isNotBlank() })
        } finally {
            val log = dev.closeAndLog()
            report("agent-close", log.takeLast(300))
        }
    }
}