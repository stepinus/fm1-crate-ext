package fm1.core

import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the LOOM-8 wiki embedded in the assistant system prompt: the essential sections are there,
 * every `fm1_*` tool it names exists in the live registry, every `fm1_name({...})` JSON example
 * decodes through that tool's real args serializer (keys, required fields, types) with valid ranges,
 * and the prompt stays compact enough to send on every turn.
 */
class AssistantManualTest {
    private class NoopDevice : AssistantDevice {
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot()
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    private val toolSet: AssistantToolSet by lazy { AssistantToolSet(NoopDevice()) }
    private val registry: Set<String> by lazy { toolSet.tools.map { it.name }.toSet() }
    private val toolsByName: Map<String, ai.koog.agents.core.tools.SimpleTool<*>> by lazy { toolSet.tools.associateBy { it.name } }

    @Test fun manualMentionsOnlyRegisteredTools() {
        val mentioned = Regex("""\bfm1_[a-z0-9_]+""").findAll(AssistantManual.PROMPT).map { it.value }.toSet()
        assertTrue(mentioned.isNotEmpty(), "the manual must name concrete tools")
        val unknown = mentioned - registry
        assertTrue(unknown.isEmpty(), "manual names tools that do not exist: $unknown")
        // And the tool surface is still the expected 68 tools (12 base + 36 LCP + 8 bank + 2 audio + 3 templates + 4 raw MIDI + 1 sample gen + 1 pattern gen + 1 texture gen).
        assertEquals(94, registry.size, "tool registry changed: ${registry.sorted()}") // + manual tools (beta.8), + midi loop tools (beta.9), + sample pack/kit/library (beta.10), + 10 SHRUB tools (beta.11), + 3 AI v1 tools (beta.12: fm1_ai_append/undo/track_info), + 3 stage 6 tools (beta.13: fm1_ai_get_phrase/develop/ab_diff), + 1 stage 7 tool (beta.14: fm1_ai_assist)
    }

    @Test fun manualJsonExamplesDecodeAgainstRealArgsWithValidRanges() {
        val rx = Regex("""(fm1_[a-z0-9_]+)\(\s*(\{[^{}]*\})\s*\)""")
        val examples = rx.findAll(AssistantManual.PROMPT).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue(examples.size >= 25, "expected plenty of concrete JSON examples, got ${examples.size}")
        for ((name, text) in examples) {
            val tool = toolsByName[name]
            assertTrue(tool != null, "example for unknown tool $name: $text")
            val obj = Json.parseToJsonElement(text).jsonObject
            val allowed = tool!!.argsSerializer.descriptor.elementNames.toSet()
            val extra = obj.keys - allowed
            assertTrue(extra.isEmpty(), "$name example $text has unknown args $extra (allowed: $allowed)")
            // Required fields and JSON types against the real @Serializable args class.
            try {
                tool.decodeArgs(obj)
            } catch (e: Throwable) {
                throw AssertionError("$name example $text does not decode through ${tool.argsSerializer.descriptor.serialName}: ${e.message}", e)
            }
            validateRanges(name, obj)
        }
    }

    private fun validateRanges(name: String, o: JsonObject) {
        fun int(k: String) = o[k]?.jsonPrimitive?.intOrNull
        fun dbl(k: String) = o[k]?.jsonPrimitive?.doubleOrNull
        fun str(k: String) = o[k]?.jsonPrimitive?.takeIf { it.isString }?.content
        fun req(cond: Boolean, msg: String) { assertTrue(cond, "$name $o: $msg") }

        int("trk")?.let { trk ->
            when (name) {
                "fm1_lcp_drum_steps", "fm1_lcp_drum_step_toggle" -> req(trk in 0..7, "drum trk must be 0..7")
                "fm1_lcp_preset_step" -> req(trk in -1..7, "preset trk must be -1..7")
                else -> req(trk in -1..13, "trk must be -1..13")
            }
        }
        int("sound")?.let { req(it in -1..10, "sound must be -1..10") }
        int("snd")?.let { req(it in -1..10, "snd must be -1..10") }
        int("step")?.let {
            if (name == "fm1_lcp_step_toggle") req(it in 0..15, "step pad must be 0..15")
            else req(it in 0..255, "step must be 0..255")
        }
        int("page")?.let { req(it in -1..15, "page must be -1..15") }
        dbl("bpm")?.let { req(it in 40.0..220.0, "bpm must be 40..220") }
        dbl("heat")?.let { req(it in 0.1..2.0, "heat must be 0.1..2.0") }
        str("engine")?.let { if (name == "fm1_pattern_generate") req(it in setOf("auto", "drumsedge", "magenta"), "pattern engine must be auto/drumsedge/magenta") }
        str("model")?.let { if (name == "fm1_midi_loop_generate") req(it in setOf("drumsedge", "midimus-v2"), "loop model must be drumsedge/midimus-v2 (manual choice only)") }
        if (name == "fm1_lcp_tempo") req(dbl("bpm") != null, "tempo needs bpm")
        int("scene")?.let {
            val lo = if (name == "fm1_lcp_song_edit_slot") -1 else 0
            req(it in lo..31, "scene must be $lo..31")
        }
        int("bars")?.let { req(it in -1..64, "bars must be -1..64") }
        int("loop")?.let { req(it in -1..1, "loop must be -1..1") }
        int("len")?.let { req(it in 1..256, "len must be 1..256") }
        int("dir")?.let { req(it != 0 && it in -64..63, "dir must be signed non-zero -64..63") }
        int("pat")?.let { req(it in -1..7, "pat must be -1..7") }
        int("src")?.let { req(it in 0..7, "src must be 0..7") }
        int("dst")?.let { req(it in 0..7, "dst must be 0..7") }
        int("slot")?.let {
            when (name) {
                "fm1_lcp_project_save", "fm1_lcp_project_load" -> req(it in 0..15, "project slot must be 0..15")
                "fm1_lcp_song_play" -> req(it == 0, "song slot via LCP must be 0")
                "fm1_lcp_song_edit_slot" -> req(it in 0..63, "song edit slot must be 0..63")
            }
        }
        int("pid")?.let { req(it in 0..8, "pid must be 0..8") }
        int("delta")?.let { req(it in -64..63, "delta must be -64..63") }
        int("opt")?.let { req(it == -1 || it in 0..125 || it == 127, "opt must be -1, 0..125 or 127") }
        int("kind")?.let { req(it in 0..4, "mute kind must be 0..4") }
        int("sub")?.let { req(it in 0..10, "sub must be 0..10") }
        int("value")?.let {
            when (name) {
                "fm1_master" -> req(it in 0..4097, "master value must be 0..4097")
                "fm1_lcp_mute_set" -> req(it in 0..2, "mute value must be 0..2")
                else -> req(it >= 0, "value must be >= 0")
            }
        }
        if (name == "fm1_lcp_record_set") req(int("mode") in 0..3, "record mode must be 0..3")
        int("holdMs")?.let { req(it in 20..2000, "holdMs must be 20..2000") }
        int("durationMs")?.let { req(it in 20..2000, "durationMs must be 20..2000") }
        int("velocity")?.let { req(it in 0..127, "velocity must be 0..127") }
        int("ms")?.let { req(it in 0..2000, "wait ms must be 0..2000") }
        int("channel")?.let { req(it in 0..15, "MIDI channel must be 0..15") }
        int("cc")?.let { req(it in 0..127, "cc must be 0..127") }
        int("track")?.let { req(it in 0..7, "track must be 0..7 (T1..T8)") }
        str("notes")?.let { if (name == "fm1_midi_note") req(it.isNotBlank(), "midi notes must be non-empty") }
        str("chords")?.let { req(it.isNotBlank(), "midi chords must be non-empty") }
        int("note")?.let { req(it in 1..127, "Conductor note must be 1..127") }
        str("mode")?.let { if (name == "fm1_lcp_transport") req(it in setOf("play", "stop", "continue", "toggle"), "mode must be play/stop/continue/toggle") }
        str("op")?.let { req(it in setOf("SEL", "NEXT", "PREV", "HOME", "GLO", "ARP", "EDIT", "SEQ", "REC_ON", "REC_OFF", "MV_L", "MV_R", "ENG+", "ENG-", "GLO_MIX", "FX_SENDS", "ENV", "LFO", "UNDO"), "unknown ui op $it") }
        str("button")?.let { req(it in setOf("OCT-", "OCT+", "FX", "SCL", "ENV", "LFO", "EDIT", "GLO", "HOME", "SAVE", "ARP", "SEQ", "PLAY", "REC"), "unknown button $it") }
        str("knob")?.let { req(it in setOf("SELECT", "PRESET", "ALGO", "K1", "K2", "K3", "K4"), "unknown knob $it") }
        str("note")?.let { req(Regex("""[A-G]#?[3-5]""").matches(it), "fm1_note note must be F3..G5: $it") }
        str("prompt")?.let { req(it.isNotBlank(), "prompt must be non-empty") }
        str("file")?.let { req(it.isNotBlank(), "file must be non-empty") }
        str("planId")?.let { req(it.isNotBlank(), "planId must be non-empty") }
        o["confirm"]?.let { req(it.jsonPrimitive.booleanOrNull != null, "confirm must be boolean") }
        o["on"]?.let { req(it.jsonPrimitive.booleanOrNull != null, "on must be boolean") }
    }

    @Test fun manualCoversPlatformLcpRecipeAndBankWorkflow() {
        val p = AssistantManual.PROMPT
        assertContains(p, "Мануал LOOM-8")
        for (needle in listOf(
            "PAT LEN", "SCALE", "DIRECTION", "соло", "сцена", "16", "PID",
            "AUX_BRAIN", "AUX_PUNCH", "AUX_FX1", "AUX_FX2", "smpl", "Conductor", "не синт-бас",
            "flip", "переключатель", "прочитай маску", "шаг уже включён", "ПРОПУСТИ",
            "LOOM-8 Control (0.47)", "available:false", "не повторяй LCP-инструменты",
            "минимал техно", "4-on-floor", "kick", "hat", "clap", "базовый бит на 16 операций включая status", "бюджет 250", "250 операций", "503",
            "fm1_lcp_status", "fm1_lcp_tempo", "fm1_lcp_drum_step_toggle", "fm1_lcp_transport",
            "fm1_lcp_track_steps", "fm1_lcp_menu_action", "fm1_lcp_confirm", "fm1_lcp_project_save",
            "fm1_bank_list_staged", "fm1_bank_plan_add_sample", "fm1_bank_commit", "fm1_bank_read",
            "fm1_audio_analyze", "review_audio", "Аудио модель", "Self-review", "3–4 ревью",
            "fm1_template_list", "fm1_template_plan", "fm1_template_apply", "заменит слот 1; другие слоты/пресеты не трогаются",
            "awaiting_sel", "SEL", "RESTORE FROM USB?", "single-project", "полный проект с нотами/pitch/velocity",
            "fm1_midi_note", "fm1_midi_cc", "fm1_midi_record_steps", "fm1_midi_listen",
            "fm1_sample_generate", "tinygroove", "Генеративные модели", "Скачать tinygroove",
            "fm1_pattern_generate", "Magenta", "drums_2bar_lokl_small", "Скачать Magenta drums", "magenta-<uuid>", "9 классов", "16 шагов", "seedNote",
            "Drums Edge", "drumsedge-<uuid>", "\"engine\":\"drumsedge\"", "rock, funk", "0.1..2.0", "только шаги", "velocity",
            "fm1_texture_generate", "TinyAudio-MF", "Stable Audio 3", "sa3cpp", "durationMs", "engine", "txt_<slug>_<seed>_<n>.wav", "a heavy door slams shut in a stone hallway",
            "909 techno kick, tight decay", "microhouse rimshot, dry", "warehouse clap",
            "fm1_midi_loop_generate", "fm1_midi_loop_play", "fm1_midi_loop_stop", "midimus-v2", "loop-<uuid>",
            "RECORD_SET(2)", "канал 13", "выбранный трек", "step record", "TRS", "BLE",
            "confirm", "planId", "allowFactoryReplace", "factory",
            "не поддерживается", "SONG_STATE", "x0x", "fm1_button", "fm1_note",
        )) {
            assertContains(p, needle)
        }
        assertFalse(p.contains("fm1_lcp_get_presets"), "unsupported preset tools must not be invented")
        assertFalse(p.contains("рамках 28"), "stale 28-step wording")
        assertFalse(p.contains("10 sample"), "11th kit sound is smpl")
        // The per-turn tool budget was raised from 16 to 250 with a matching 503-iteration budget; the
        // manual must not state the old 16-op cap or the intermediate 500 figure.
        for (stale in listOf("лимит 16 операций", "16 операций на ход", "до 16 операций", "ровно 16 операций включая status", "17-й вызов",
            "бюджет 500", "500 операций", "из 500", "до 500", "501-й")) {
            assertFalse(p.contains(stale), "stale budget wording in manual: $stale")
        }
        assertEquals(250, AssistantToolSet.DEFAULT_MAX_OPS)
        assertEquals(503, AssistantAgent.DEFAULT_MAX_ITERATIONS)
    }

    @Test fun manualIsIncludedInSystemPromptEvenWithCustomRules() {
        val session = ChatSession(id = "s", title = "t")
        val defaultPrompt = AssistantAgent.systemPrompt(AssistantSettings(), session)
        assertContains(defaultPrompt, AssistantManual.PROMPT)
        assertContains(defaultPrompt, AssistantAgent.DEFAULT_SYSTEM.take(60))
        assertContains(AssistantAgent.DEFAULT_SYSTEM, "установи/перешей LOOM-8 Control (0.47)")
        val custom = AssistantAgent.systemPrompt(AssistantSettings(systemPrompt = "CUSTOM: будь краток"), session)
        assertContains(custom, "CUSTOM: будь краток")
        assertContains(custom, AssistantManual.PROMPT)
        assertFalse(custom.contains(AssistantAgent.DEFAULT_SYSTEM.take(40)))
    }

    @Test fun manualReviewAudioExampleDecodesAndStaysWithinLimits() {
        val p = AssistantManual.PROMPT
        val rx = Regex("""review_audio\(\s*(\{[^{}]*\})\s*\)""")
        val examples = rx.findAll(p).map { it.groupValues[1] }.toList()
        assertTrue(examples.isNotEmpty(), "the manual must carry a review_audio JSON example")
        val tool = toolsByName["review_audio"]
        assertTrue(tool != null, "review_audio tool is registered")
        for (text in examples) {
            val obj = Json.parseToJsonElement(text).jsonObject
            val allowed = tool!!.argsSerializer.descriptor.elementNames.toSet()
            assertEquals(setOf("source", "file", "goal", "pack", "limit"), allowed)
            assertTrue((obj.keys - allowed).isEmpty(), "review_audio example has unknown args: $text")
            tool.decodeArgs(obj)
            assertTrue(obj["file"]!!.jsonPrimitive.content.isNotBlank(), "review_audio example file must be non-empty")
            assertTrue(obj["source"]!!.jsonPrimitive.content in setOf("review", "recording", "inbox"), "review_audio source must be review/recording/inbox")
        }
        // Manual prompt and full system prompt stay within the size budget.
        val manual = AssistantManual.PROMPT.length
        assertTrue(manual in 4000..19000, "manual size $manual chars")
        val total = AssistantAgent.DEFAULT_SYSTEM.length + manual
        assertTrue(total < 23000, "system prompt is $total chars")
    }

    @Test fun promptStaysCompact() {
        val total = AssistantAgent.DEFAULT_SYSTEM.length + AssistantManual.PROMPT.length
        assertTrue(AssistantManual.PROMPT.length in 4000..19000, "manual size ${AssistantManual.PROMPT.length} chars")
        assertTrue(total < 23000, "system prompt is $total chars; look at trimming before it grows further")
    }
}