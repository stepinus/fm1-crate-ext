package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Result of one playback pass of a loop over raw MIDI. */
data class MidiLoopPlayStats(
    val ok: Boolean,
    val eventsSent: Int = 0,
    val noteOns: Int = 0,
    val error: String? = null,
)

/**
 * Real-time loop playback over raw MIDI notes. [send] is either the assistant [AssistantDevice]
 * or the UI's device facade; both implement `midiNote(list, channel, on)`. Every sounding note is
 * tracked so a stop/cancel always sends note-off (and never leaves a hung note on the FM-1).
 */
/** Anything that can play notes in real time and release what it holds (loops, SHRUB arrangements). */
interface MidiLoopSource {
    suspend fun releaseSounding(channelFilter: Int? = null): Int
}

class MidiLoopSequencer(
    private val loop: MidiLoop,
    /** Channel used for every event (default 13 = selected track in LOOM-8 Control). */
    private val channel: Int,
    private val send: suspend (List<MidiNoteSpec>, Int, Boolean) -> DeviceResult,
) : MidiLoopSource {
    class Sounding(val channel: Int, val notes: List<MidiNoteSpec>, var released: Boolean = false)

    private val sounding: MutableList<Sounding> = ArrayList()

    val durationMs: Long get() = loop.durationMs

    private fun eventsWithMs(): List<Pair<Long, MidiLoopEvent>> {
        val events = MidiLoopOps.events(loop)
        val tickMs = 60_000.0 / (loop.bpm.coerceAtLeast(1) * MidiLoop.PPQ)
        return events.map { it to (it.tick * tickMs) }
            .map { (ev, ms) -> ms.toLong() to ev }
            .sortedWith(compareBy<Pair<Long, MidiLoopEvent>> { it.first }.thenBy { if (it.second.on) 1 else 0 })
    }

    /**
     * Plays one pass in real time. [stopRequested] and coroutine cancellation abort mid-way (note-
     * offs are sent in a NonCancellable block). [progress] receives 0..1 by elapsed time.
     */
    suspend fun playOnce(
        stopRequested: () -> Boolean = { false },
        progress: (Float) -> Unit = {},
        onSounding: () -> Unit = {},
    ): MidiLoopPlayStats {
        val events = eventsWithMs()
        if (events.isEmpty()) return MidiLoopPlayStats(false, error = "в лупе нет нот")
        var sent = 0
        var noteOns = 0
        var lastMs = 0L
        try {
            for ((ms, ev) in events) {
                if (stopRequested()) break
                val wait = ms - lastMs
                if (wait > 0) delay(wait)
                lastMs = ms
                val spec = MidiNoteSpec(ev.pitch.coerceIn(0, 127), ev.velocity.coerceIn(1, 127))
                val res = send(listOf(spec), channel, ev.on)
                if (!res.ok) {
                    return MidiLoopPlayStats(false, sent, noteOns, "не удалось отправить MIDI-ноту: ${res.error ?: "ошибка транспорта"}")
                }
                sent++
                if (ev.on) {
                    noteOns++
                    synchronized(sounding) { sounding += Sounding(channel, listOf(spec)) }
                } else {
                    synchronized(sounding) {
                        val idx = sounding.indexOfFirst { !it.released && it.channel == channel && it.notes.any { n -> n.note == spec.note } }
                        if (idx >= 0) sounding.removeAt(idx)
                    }
                }
                progress((ms.toFloat() / loop.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f))
                onSounding()
            }
            // Close the pass with a short tail so the last note-on can sound.
            val tail = (loop.durationMs - lastMs).coerceIn(0, 50)
            if (tail > 0 && !stopRequested()) delay(tail)
        } finally {
            withContext(NonCancellable) { releaseSounding() }
        }
        return MidiLoopPlayStats(true, sent, noteOns)
    }

    /** Sends note-off for every sounding note; returns how many notes were released. */
    override suspend fun releaseSounding(channelFilter: Int?): Int {
        val toRelease = synchronized(sounding) {
            val list = sounding.filter { !it.released && (channelFilter == null || it.channel == channelFilter) }
            list.forEach { it.released = true }
            sounding.removeAll { it.released }
            list
        }
        var released = 0
        for (s in toRelease) {
            val res = send(s.notes, s.channel, false)
            if (res.ok) released += s.notes.size
        }
        return released
    }
}

/** Shared constants/messages for the loop chat tools. */
object MidiLoopToolText {
    const val MODELS = "drumsedge (драм-лупы, в APK) или midimus-v2 (мелодия+бас по промпту, ONNX 48 МБ по требованию)"
    const val HONEST_FM1 =
        "Ноты идут по raw MIDI на выбранный канал (по умолчанию 13 = выбранный трек). FM-1 примет их, только если " +
            "LOOM-8 Control слушает MIDI-вход (USB-MIDI или TRS/BLE по возможностям ресивера); трек/звук выбирается на FM-1."
}

@Serializable
data class Fm1MidiLoopGenerateArgs(
    @property:LLMDescription("Модель, выбранная пользователем ЯВНО: \"drumsedge\" (драм-луп, в APK) или \"midimus-v2\" (мелодия+бас по промпту, ONNX скачивается по требованию). Автовыбора нет.")
    val model: String,
    @property:LLMDescription("Такты: 2, 4 или 8 (валидные для модели; Drums Edge генерирует 2 такта и повторяет их для 4/8).")
    val bars: Int = 2,
    @property:LLMDescription("Темп 40..240 BPM (Drums Edge: 60..200).")
    val bpm: Int = 120,
    @property:LLMDescription("Тональность для MidiMus, например \"A\" (пусто — не указывать).")
    val key: String = "",
    @property:LLMDescription("Лад для MidiMus, например \"minor\" или \"major\".")
    val scale: String = "",
    @property:LLMDescription("Стиль Drums Edge (rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans и др.); для MidiMus не используется.")
    val style: String = "",
    @property:LLMDescription("Текстовый промпт MidiMus (например \"syncopated melody, electric piano, house\"). Drums Edge промпт не понимает.")
    val prompt: String = "",
    @property:LLMDescription("Инструмент MidiMus для мелодии, например \"Electric Piano\".")
    val instrument: String = "",
    @property:LLMDescription("Желаемое число нот MidiMus (по умолчанию 24).")
    val noteCount: Int = 24,
    @property:LLMDescription("Seed: одинаковый seed у той же модели с теми же параметрами даёт тот же луп.")
    val seed: Long = 0,
    @property:LLMDescription("Drums Edge heat 0.1..2.0 (по умолчанию 0.9).")
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    @property:LLMDescription("Drums Edge fill (по умолчанию false).")
    val fill: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Generates an on-device MIDI loop with the model the user explicitly named (drumsedge or midimus-v2), " +
        "saves it to the local loop library (id loop-<uuid>), and returns its id/params. No automatic model selection " +
        "or benchmarks. MidiMus-GPT v2 must be downloaded and the ONNX runtime wired; otherwise the tool says so honestly."
)
class Fm1MidiLoopGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiLoopGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiLoopGenerateArgs> = Fm1MidiLoopGenerateArgs.serializer()
    override val name: String = "fm1_midi_loop_generate"
    override val description: String =
        "Generate a MIDI loop on-device with the explicitly chosen model: model=drumsedge or model=midimus-v2; " +
            "bars 2/4/8, bpm, key/scale/style/prompt, seed. Saves to the local loop library."

    override fun summary(args: Fm1MidiLoopGenerateArgs): String =
        "{\"model\":\"${args.model.take(24)}\",\"bars\":${args.bars},\"bpm\":${args.bpm},\"key\":\"${args.key.take(16)}\"," +
            "\"scale\":\"${args.scale.take(16)}\",\"style\":\"${args.style.take(24)}\",\"prompt\":\"${args.prompt.take(80)}\"," +
            "\"instrument\":\"${args.instrument.take(32)}\",\"seed\":${args.seed}}"

    override suspend fun run(args: Fm1MidiLoopGenerateArgs): String {
        val modelId = args.model.trim().lowercase().replace("_", "-")
        val caps = MidiLoopCatalog.capabilities(modelId)
            ?: return buildJsonObject {
                put("ok", false); put("error", "модель '${args.model}' не поддерживается. Доступные: ${MidiLoopToolText.MODELS}. Автовыбора нет — назови модель явно.")
            }.toString()
        val request = MidiLoopGenerateRequest(
            modelId = caps.modelId, bars = args.bars, bpm = args.bpm, key = args.key.trim(), scale = args.scale.trim(),
            style = args.style.trim(), prompt = args.prompt.trim(), instrument = args.instrument.trim(),
            noteCount = args.noteCount, seed = args.seed, heat = args.heat.coerceIn(DrumsEdge.HEAT_MIN, DrumsEdge.HEAT_MAX),
            fill = args.fill,
        )
        val result = when (modelId) {
            MidiLoopModels.DRUMS_EDGE -> DrumsEdgeLoopModel.generate(request)
            MidiLoopModels.MIDIMUS_V2 -> {
                val gen = set.midiLoopGenerator
                if (gen == null) {
                    return buildJsonObject {
                        put("ok", false)
                        put("error", "MidiMus-GPT v2 не подключена: ONNX-рантайм недоступен в этой сборке. Скачай модель в «My FM1 → Генерация → Лупы (MIDI)»; Drums Edge доступен сразу (model=drumsedge).")
                    }.toString()
                }
                gen.generate(request)
            }
            else -> return buildJsonObject { put("ok", false); put("error", "модель не поддерживается") }.toString()
        }
        if (!result.ok || result.loop == null) {
            return buildJsonObject {
                put("ok", false); put("model", modelId); put("error", result.error ?: "генерация не удалась")
            }.toString()
        }
        val generated = result.loop
        val id = "loop-${java.util.UUID.randomUUID()}"
        val name = generated.name.ifBlank { "$modelId ${generated.bars} такта, ${generated.bpm} BPM, seed ${generated.seed}" }
        val loop = generated.copy(id = id, name = name, createdAt = System.currentTimeMillis())
        var saved = false
        var saveError: String? = null
        val lib = set.loopLibrary
        if (lib != null) {
            try { lib.save(loop); saved = true } catch (e: Throwable) { saveError = (e.message ?: e::class.simpleName ?: "ошибка записи").take(160) }
        }
        set.rememberLoop(loop)
        return buildJsonObject {
            put("ok", true)
            put("id", id)
            put("model", modelId)
            put("name", name)
            put("bars", loop.bars)
            put("bpm", loop.bpm)
            put("key", loop.key)
            put("scale", loop.scale)
            put("style", loop.style)
            put("prompt", loop.prompt)
            put("instrument", loop.instrument)
            put("noteCount", loop.requestedNotes)
            put("seed", loop.seed)
            put("notes", loop.noteCount)
            put("saved", saved)
            if (saveError != null) put("saveError", saveError)
            putJsonArray("parts") { for (p in loop.parts) add(JsonPrimitive("${p.role}:${p.notes.size}")) }
            put("durationMs", loop.durationMs)
            putJsonObject("capabilities") {
                put("allowedBars", caps.allowedBars.joinToString("/"))
                put("inApk", caps.inApk)
                put("requiresDownload", caps.requiresDownload)
            }
            put("hint", "Луп сохранён в локальной библиотеке. Сыграть на FM-1: fm1_midi_loop_play({\"loopId\":\"$id\"}); остановить: fm1_midi_loop_stop. Для Drums Edge шаблоном — fm1_template_apply (см. fm1_pattern_generate). ${MidiLoopToolText.HONEST_FM1}")
            put("seedNote", "Одинаковый seed с той же моделью и параметрами даёт тот же луп; MidiMus-GPT v2 — ONNX на устройстве (Apache-2.0); Drums Edge — OptimAI Drums Edge в APK (Apache-2.0).")
        }.toString()
    }
}

@Serializable
data class Fm1MidiLoopPlayArgs(
    @property:LLMDescription("id лупа из локальной библиотеки (loop-<uuid>). Пусто — последний сгенерированный в этом диалоге.")
    val loopId: String = "",
    @property:LLMDescription("Zero-based MIDI-канал для нот: 13 = выбранный трек в LOOM-8 Control (по умолчанию); 9 = GM-барабаны.")
    val channel: Int = 13,
    @property:LLMDescription("Сколько проходов сыграть подряд (1..4; по умолчанию 1).")
    val passes: Int = 1,
) : ToolArgs

@LLMDescription(
    "Plays a MIDI loop from the local library on the FM-1 as raw MIDI notes in tempo (one pass by default; passes 1..4), " +
        "with note-off after every note. Blocks for the loop duration. Use fm1_midi_loop_stop to release sounding notes."
)
class Fm1MidiLoopPlayTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiLoopPlayArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiLoopPlayArgs> = Fm1MidiLoopPlayArgs.serializer()
    override val name: String = "fm1_midi_loop_play"
    override val description: String =
        "Play a saved MIDI loop on the FM-1 via raw MIDI notes in tempo (loopId, channel default 13, passes 1..4)."

    override fun summary(args: Fm1MidiLoopPlayArgs): String =
        "{\"loopId\":\"${args.loopId.take(64)}\",\"channel\":${args.channel},\"passes\":${args.passes}}"

    override suspend fun run(args: Fm1MidiLoopPlayArgs): String {
        if (args.channel !in 0..15) return buildJsonObject { put("ok", false); put("error", "channel должен быть 0..15, получено ${args.channel}") }.toString()
        if (args.passes !in 1..4) return buildJsonObject { put("ok", false); put("error", "passes должен быть 1..4, получено ${args.passes}") }.toString()
        val loop = resolveLoop(set, args.loopId)
            ?: return buildJsonObject { put("ok", false); put("error", "луп '${args.loopId.ifBlank { "(последний)" }}' не найден в локальной библиотеке") }.toString()
        val seq = MidiLoopSequencer(loop, args.channel) { notes, ch, on -> set.device.midiNote(notes, ch, on) }
        set.registerSounding(seq)
        var events = 0; var noteOns = 0
        try {
            for (pass in 0 until args.passes) {
                val stats = seq.playOnce()
                if (!stats.ok) {
                    return buildJsonObject {
                        put("ok", false); put("loopId", loop.id); put("error", stats.error ?: "ошибка отправки MIDI")
                    }.toString()
                }
                events += stats.eventsSent; noteOns += stats.noteOns
            }
        } finally {
            set.unregisterSounding(seq)
        }
        return buildJsonObject {
            put("ok", true)
            put("loopId", loop.id)
            put("model", loop.modelId)
            put("channel", args.channel)
            put("passes", args.passes)
            put("bpm", loop.bpm)
            put("bars", loop.bars)
            put("eventsSent", events)
            put("noteOns", noteOns)
            put("durationMs", loop.durationMs * args.passes)
            put("note", MidiLoopToolText.HONEST_FM1)
            put("hint", "Если ноты не звучат: проверь, что LOOM-8 Control слушает MIDI-вход (USB/TRS/BLE) и выбран нужный трек; для барабанов можно передать channel=9.")
        }.toString()
    }

    companion object {
        fun resolveLoop(set: AssistantToolSet, loopId: String): MidiLoop? {
            val id = loopId.trim().ifBlank { set.lastLoopId } ?: return null
            set.loopLibrary?.load(id)?.let { return it }
            return set.rememberedLoop(id)
        }
    }
}

@Serializable
data class Fm1MidiLoopStopArgs(
    @property:LLMDescription("Zero-based MIDI-канал, на котором отпустить ноты (13 = выбранный трек).")
    val channel: Int = 13,
) : ToolArgs

@LLMDescription("Stops MIDI-loop playback: sends note-off for every note that the loop tools held on the FM-1.")
class Fm1MidiLoopStopTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiLoopStopArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiLoopStopArgs> = Fm1MidiLoopStopArgs.serializer()
    override val name: String = "fm1_midi_loop_stop"
    override val description: String = "Release all notes held by the MIDI loop playback (channel default 13) and stop the loop."

    override fun summary(args: Fm1MidiLoopStopArgs): String = "{\"channel\":${args.channel}}"

    override suspend fun run(args: Fm1MidiLoopStopArgs): String {
        if (args.channel !in 0..15) return buildJsonObject { put("ok", false); put("error", "channel должен быть 0..15, получено ${args.channel}") }.toString()
        val released = set.releaseLoopSounding(args.channel)
        return buildJsonObject {
            put("ok", true)
            put("released", released)
            put("channel", args.channel)
            put("stopped", true)
        }.toString()
    }
}