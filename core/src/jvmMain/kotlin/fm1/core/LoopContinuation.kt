package fm1.core

import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** Stage 6 (beta.13): what the user asked the loop model to do with an existing phrase. */
enum class LoopMode(val id: String, val title: String) {
    /** Сгенерировать новый луп с нуля (контекст источника не используется). */
    NEW("new", "новый луп"),
    /** Продолжить фразу: следующие 2–8 тактов в том же контексте (лад, BPM, стиль, длина, канал, seed). */
    CONTINUATION("continuation", "продолжить"),
    /** Вариация исходной фразы: та же длина и контекст, ноты изменены детерминированно. */
    VARIATION("variation", "вариация");

    companion object {
        fun parse(s: String): LoopMode? = entries.firstOrNull { it.id.equals(s.trim(), ignoreCase = true) }
    }
}

/**
 * «Контекст лупа» — вход модели для continuation/variation: ноты на 16-й сетке, BPM, лад/тональность,
 * длина (такты/шаги), канал, seed. Хранится в pair-записях библиотеки и в ответах чата.
 */
@Serializable
data class LoopContext(
    val notes: List<MidiLoopNote> = emptyList(),
    val bpm: Int = 120,
    val key: String = "",
    val scale: String = "",
    val bars: Int = 2,
    val steps: Int = 32,
    /** Track (0..7) for a device phrase or the first MIDI channel of a loop (0-based). */
    val channel: Int = 0,
    val drums: Boolean = false,
    val seed: Long = 0L,
    val style: String = "",
    val modelId: String = "",
    /** `device` (GET PHRASE), `library`, `loop` or a free label. */
    val source: String = "device",
    val sourceId: String = "",
    val track: Int = 0,
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
    val instrument: String = "",
    val prompt: String = "",
    /** The deterministic model seed actually used for this phrase (mix of the user seed + context). */
    val effectiveSeed: Long = 0L,
    /** Display name of the source loop when it came from the library (empty for a device phrase). */
    val sourceName: String = "",
) {
    val noteCount: Int get() = notes.size

    /** Flat 16th-grid events (step, key, velocity) — the format the AI v1 protocol uses. */
    fun gridEvents(): List<AiProtocol.AiEvent> {
        val stepTicks = MidiLoop.PPQ / 4
        val maxSteps = if (steps > 0) steps else bars * 16
        val merged = LinkedHashMap<Int, AiProtocol.AiEvent>()
        for (n in notes) {
            val st = ((n.startTick + stepTicks / 2) / stepTicks).coerceIn(0, (maxSteps - 1).coerceAtLeast(0))
            val key = if (drums) AiPhraseMapper.drumKitKey(n.pitch) ?: continue else n.pitch
            if (key !in 1..127) continue
            val vel = n.velocity.coerceIn(1, 127)
            val k = st * 128 + key
            val old = merged[k]
            if (old == null || old.velocity < vel) merged[k] = AiProtocol.AiEvent(st, key, vel)
        }
        return merged.values.sortedWith(compareBy<AiProtocol.AiEvent> { it.step }.thenBy { it.note })
    }

    companion object {
        private const val STEP_TICKS = MidiLoop.PPQ / 4

        /** Builds a context from a GET PHRASE reply (the device's active phrase). */
        fun fromPhrase(
            phrase: AiClient.PhraseOutcome,
            track: Int = phrase.trk,
            bpmDefault: Int = 120,
            source: String = "device",
        ): LoopContext {
            val bars = ((phrase.length + 15) / 16).coerceAtLeast(1)
            val ch = if (phrase.drum) 9 else track
            val notes = phrase.events.map { e ->
                val pitch = if (phrase.drum) AiPhraseMapper.kitPitch(e.note) else e.note
                MidiLoopNote(
                    pitch = pitch, velocity = e.velocity.coerceIn(1, 127),
                    startTick = e.step * STEP_TICKS, durTick = STEP_TICKS / 2, channel = ch,
                )
            }
            return LoopContext(
                notes = notes,
                bpm = if (phrase.tempo in 40..240) phrase.tempo else bpmDefault,
                key = phrase.keyName, scale = phrase.scaleName,
                bars = bars, steps = phrase.length.coerceAtLeast(bars * 16),
                channel = track, drums = phrase.drum, seed = 0L,
                source = source, track = track,
            )
        }

        /** Builds a context from a local [MidiLoop] (library / imported `.mid`). Notes snapped to the 16th grid. */
        fun fromLoop(loop: MidiLoop, source: String = "library", track: Int = 0): LoopContext {
            val drums = AiPhraseMapper.isDrumLoop(loop)
            val ch = if (drums) 9 else loop.parts.firstOrNull { !it.role.equals("drums", true) }?.channel ?: 0
            val snapped = loop.parts.flatMap { p -> p.notes.map { n -> p to n } }.map { (p, n) ->
                val st = ((n.startTick + STEP_TICKS / 2) / STEP_TICKS) * STEP_TICKS
                n.copy(startTick = st, channel = if (drums) 9 else n.channel, durTick = n.durTick.coerceAtLeast(STEP_TICKS / 2))
            }
            return LoopContext(
                notes = snapped,
                bpm = loop.bpm.coerceIn(40, 240), key = loop.key, scale = loop.scale,
                bars = loop.bars.coerceAtLeast(1), steps = loop.bars.coerceAtLeast(1) * 16,
                channel = if (track != 0) track else ch, drums = drums, seed = loop.seed,
                style = loop.style, modelId = loop.modelId, source = source, sourceId = loop.id,
                track = track, heat = loop.heat, fill = loop.fill,
                instrument = loop.instrument, prompt = loop.prompt, sourceName = loop.name,
            )
        }
    }

}


/** One changed note in an A/B diff report (step is 0-based inside the compared pattern). */
@Serializable
data class DiffNote(val step: Int, val pitch: Int, val velocity: Int = 0, val key: String = "")

/** A note of the source that stays on the same pitch but moved to another step (variation). */
@Serializable
data class DiffShift(val pitch: Int, val fromStep: Int, val toStep: Int)

/** «Что изменилось» between the source phrase and the development (A/B report). */
@Serializable
data class LoopDiff(
    val mode: String,
    val modelId: String,
    val added: List<DiffNote> = emptyList(),
    val removed: List<DiffNote> = emptyList(),
    val shifted: List<DiffShift> = emptyList(),
    val sourceBars: Int = 0,
    val resultBars: Int = 0,
    val sourceLengthSteps: Int = 0,
    val resultLengthSteps: Int = 0,
    /** Combined pattern length when the development is appended after the source (continuation). */
    val newLengthSteps: Int = 0,
    val sourceSeed: Long = 0L,
    val resultSeed: Long = 0L,
    /** Deterministic effective seed actually passed to the model (mix of the user seed + context). */
    val effectiveSeed: Long = 0L,
    val summary: String = "",
) {
    fun toJson(): String = kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(serializer(), this)

    companion object {
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(text: String): LoopDiff? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** Result of a continuation / variation / new-loop generation. */
data class LoopGenerateOutcome(
    val ok: Boolean,
    val loop: MidiLoop? = null,
    val diff: LoopDiff? = null,
    /** The source phrase (empty context for a new loop). */
    val source: LoopContext? = null,
    /** The generated phrase as its own context (A/B side B). */
    val result: LoopContext? = null,
    val error: String? = null,
)

/**
 * Stage 6 (beta.13): deterministic continuation/variation of a phrase.
 *
 *  - **continuation** builds the NEXT [bars] bars in the same context (style/BPM/key/scale/channel/seed):
 *    the model is called with a seed mixed from the user seed and a fingerprint of the source notes,
 *    so a different source phrase gives a different (but reproducible) continuation. Drums Edge is
 *    the in-APK drum model; MidiMus-GPT v2 is the on-device ONNX model (explicit choice, never auto).
 *  - **variation** changes the source phrase itself: the same length and context, notes are moved /
 *    added / removed by a deterministic edit pass seeded from the same inputs.
 *  - **new** ignores the source and generates a fresh loop with the given params.
 *
 * Same (source, mode, model, bars, seed, params) always gives the same MIDI.
 */
object LoopContinuation {
    const val MIN_BARS = 2
    const val MAX_BARS = 8

    /** Deterministic 64-bit mix (splitmix64-style; no platform hash/random). */
    fun mix64(vararg parts: Long): Long {
        var h = 0x9E3779B97F4A7C15uL.toLong()
        for (p in parts) {
            var z = (p + h) * -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
            h = h xor (z xor (z ushr 31))
        }
        return h
    }

    /** Fingerprint of the source phrase (notes + tempo + length), independent of the seed. */
    fun fingerprint(src: LoopContext): Long {
        var h = mix64(src.bpm.toLong(), src.bars.toLong(), if (src.drums) 1L else 0L, src.steps.toLong())
        for (n in src.notes.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch })) {
            h = mix64(h, n.startTick.toLong() * 131L + n.pitch, n.velocity.toLong())
        }
        return h
    }

    /** Effective model seed: user seed mixed with the mode and (for continuation) the source fingerprint. */
    fun effectiveSeed(src: LoopContext, mode: LoopMode, seed: Long): Long {
        val base = seed and 0x7FFFFFFFL
        val modePart = when (mode) {
            LoopMode.NEW -> 0L
            LoopMode.CONTINUATION -> 1L
            LoopMode.VARIATION -> 2L
        }
        val ctx = if (mode == LoopMode.NEW) 0L else fingerprint(src)
        return (mix64(base, modePart, ctx) and 0x7FFFFFFFL).let { if (it == 0L) 1L else it }
    }

    /**
     * Generates a development of [source]. [model] is required for MidiMus-GPT v2 (null -> honest error);
     * Drums Edge is in-APK. The model is never selected automatically.
     */
    suspend fun generate(
        source: LoopContext,
        mode: LoopMode,
        modelId: String,
        bars: Int,
        seed: Long,
        model: MidiLoopModel? = null,
        heat: Double = source.heat,
        fill: Boolean = source.fill,
        style: String = "",
        bpm: Int? = null,
        key: String = "",
        scale: String = "",
        prompt: String = "",
        instrument: String = "",
        noteCount: Int = 24,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): LoopGenerateOutcome {
        val id = modelId.trim().lowercase().replace("_", "-")
        if (id != MidiLoopModels.DRUMS_EDGE && id != MidiLoopModels.MIDIMUS_V2) {
            return LoopGenerateOutcome(false, error = "модель '$modelId' не поддерживается: выбери вручную drumsedge или midimus-v2")
        }
        if (mode != LoopMode.VARIATION && (bars < MIN_BARS || bars > MAX_BARS)) {
            return LoopGenerateOutcome(false, error = "такты $bars вне ${MIN_BARS}..${MAX_BARS} для continuation/variation")
        }
        // Variation always keeps the source length: it edits the source phrase itself.
        val effBars = if (mode == LoopMode.VARIATION) source.bars.coerceAtLeast(1) else bars
        val effSeed = effectiveSeed(source, mode, seed)
        return when (mode) {
            LoopMode.VARIATION -> variation(source, id, effBars, effSeed, seed)
            LoopMode.CONTINUATION -> {
                if (id == MidiLoopModels.DRUMS_EDGE) continuationDrumsEdge(source, effBars, effSeed, seed, heat, fill, style, bpm)
                else continuationModel(source, id, effBars, effSeed, seed, model, style, bpm, key, scale, prompt, instrument, noteCount, progress, cancelled)
            }
            LoopMode.NEW -> {
                if (id == MidiLoopModels.DRUMS_EDGE) newDrumsEdge(source, effBars, seed, effSeed, heat, fill, style, bpm)
                else newModel(id, effBars, seed, effSeed, model, style, bpm, key, scale, prompt, instrument, noteCount, progress, cancelled)
            }
        }
    }

    private fun contextBpm(source: LoopContext, bpm: Int?): Int = (bpm ?: source.bpm).coerceIn(40, 240)

    /** Builds the MidiMus prompt from the source context (key/scale/BPM/instrument + the user's prompt). */
    private fun buildContextPrompt(source: LoopContext, prompt: String, verb: String): String = buildString {
        val parts = ArrayList<String>()
        val key = source.key.trim()
        val scale = source.scale.trim()
        if (key.isNotEmpty() || scale.isNotEmpty()) parts += "$key $scale".trim()
        parts += "${source.bpm} BPM"
        if (source.instrument.isNotBlank()) parts += source.instrument
        if (source.style.isNotBlank()) parts += source.style
        if (source.bars > 0) parts += "source phrase: ${source.bars} bars, ${source.noteCount} notes"
        val head = if (verb == "continue") "Continue the phrase" else "Vary the phrase"
        val body = parts.joinToString(", ")
        append(head)
        if (body.isNotBlank()) append(" ($body)")
        if (prompt.isNotBlank()) append("; ").append(prompt.trim())
    }
    private fun contextStyle(source: LoopContext, style: String): String = style.trim().ifBlank { source.style.trim().ifBlank { "rock" } }
    private fun contextKey(source: LoopContext, key: String): String = key.trim().ifBlank { source.key }
    private fun contextScale(source: LoopContext, scale: String): String = scale.trim().ifBlank { source.scale }

    private suspend fun generateDrumsEdge(
        bars: Int, bpm: Int, style: String, seed: Long, heat: Double, fill: Boolean,
    ): MidiLoopGenerateResult {
        val req = MidiLoopGenerateRequest(
            modelId = MidiLoopModels.DRUMS_EDGE, bars = bars, bpm = bpm, style = style,
            seed = seed, heat = heat.coerceIn(DrumsEdge.HEAT_MIN, DrumsEdge.HEAT_MAX), fill = fill,
        )
        return DrumsEdgeLoopModel.generate(req)
    }

    private fun sourceTwoBars(source: LoopContext): List<MidiLoopNote> = source.notes

    private fun drumsLoopToContext(loop: MidiLoop, source: LoopContext, bars: Int, seed: Long, style: String, modelId: String, sourceLabel: String): LoopContext {
        val notes = loop.parts.flatMap { it.notes }.map { n ->
            val st = ((n.startTick + MidiLoop.PPQ / 8) / (MidiLoop.PPQ / 4)) * (MidiLoop.PPQ / 4)
            n.copy(startTick = st, channel = 9)
        }.filter { it.startTick < bars * MidiLoop.PPQ * 4 }
        return LoopContext(
            notes = notes, bpm = loop.bpm, key = source.key, scale = source.scale, bars = bars, steps = bars * 16,
            channel = source.channel, drums = true, seed = seed, style = style, modelId = modelId,
            source = sourceLabel, track = source.track, heat = loop.heat, fill = loop.fill,
        )
    }

    private suspend fun continuationDrumsEdge(
        source: LoopContext, bars: Int, effSeed: Long, userSeed: Long,
        heat: Double, fill: Boolean, style: String, bpm: Int?,
    ): LoopGenerateOutcome {
        val st = contextStyle(source, style)
        val b = contextBpm(source, bpm)
        val res = generateDrumsEdge(bars, b, st, effSeed, heat, fill)
        if (!res.ok || res.loop == null) return LoopGenerateOutcome(false, error = res.error ?: "Drums Edge не сгенерировал продолжение")
        val ctx = drumsLoopToContext(res.loop, source, bars, userSeed, st, MidiLoopModels.DRUMS_EDGE, "continuation").copy(effectiveSeed = effSeed)
        return finish(source, ctx, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, userSeed, effSeed)
    }

    private suspend fun newDrumsEdge(
        source: LoopContext, bars: Int, userSeed: Long, effSeed: Long,
        heat: Double, fill: Boolean, style: String, bpm: Int?,
    ): LoopGenerateOutcome {
        val st = contextStyle(source, style)
        val b = contextBpm(source, bpm)
        val res = generateDrumsEdge(bars, b, st, userSeed, heat, fill)
        if (!res.ok || res.loop == null) return LoopGenerateOutcome(false, error = res.error ?: "Drums Edge не сгенерировал луп")
        val ctx = drumsLoopToContext(res.loop, source, bars, userSeed, st, MidiLoopModels.DRUMS_EDGE, "new").copy(effectiveSeed = effSeed)
        return finish(source, ctx, LoopMode.NEW, MidiLoopModels.DRUMS_EDGE, userSeed, effSeed)
    }

    private suspend fun continuationModel(
        source: LoopContext, modelId: String, bars: Int, effSeed: Long, userSeed: Long,
        model: MidiLoopModel?, style: String, bpm: Int?, key: String, scale: String, prompt: String,
        instrument: String, noteCount: Int, progress: (Float) -> Unit, cancelled: () -> Boolean,
    ): LoopGenerateOutcome {
        if (model == null) return LoopGenerateOutcome(false, error = "MidiMus-GPT v2 не подключена: скачай ONNX-модель в «Лупы (MIDI)» или выбери Drums Edge (model=drumsedge)")
        val ctxPrompt = buildContextPrompt(source, prompt, "continue")
        val req = MidiLoopGenerateRequest(
            modelId = modelId, bars = bars, bpm = contextBpm(source, bpm),
            key = contextKey(source, key), scale = contextScale(source, scale),
            prompt = ctxPrompt, instrument = instrument.ifBlank { source.instrument }, noteCount = noteCount,
            seed = effSeed, style = contextStyle(source, style), heat = source.heat,
        )
        val res = model.generate(req, progress, cancelled)
        if (!res.ok || res.loop == null) return LoopGenerateOutcome(false, error = res.error ?: "модель не сгенерировала продолжение")
        val loop = res.loop
        val ctx = LoopContext(
            notes = gridSnap(loop.parts.flatMap { it.notes }, bars * 16), bpm = loop.bpm,
            key = contextKey(source, key), scale = contextScale(source, scale), bars = bars, steps = bars * 16,
            channel = source.channel, drums = AiPhraseMapper.isDrumLoop(loop), seed = userSeed,
            style = contextStyle(source, style), modelId = modelId, source = "continuation", track = source.track,
            instrument = req.instrument, prompt = req.prompt,
        ).copy(effectiveSeed = effSeed)
        return finish(source, ctx, LoopMode.CONTINUATION, modelId, userSeed, effSeed)
    }

    private suspend fun newModel(
        modelId: String, bars: Int, userSeed: Long, effSeed: Long, model: MidiLoopModel?,
        style: String, bpm: Int?, key: String, scale: String, prompt: String, instrument: String,
        noteCount: Int, progress: (Float) -> Unit, cancelled: () -> Boolean,
    ): LoopGenerateOutcome {
        if (model == null) return LoopGenerateOutcome(false, error = "MidiMus-GPT v2 не подключена: скачай ONNX-модель в «Лупы (MIDI)» или выбери Drums Edge (model=drumsedge)")
        val req = MidiLoopGenerateRequest(
            modelId = modelId, bars = bars, bpm = (bpm ?: 120).coerceIn(40, 240),
            key = key.trim(), scale = scale.trim(), prompt = prompt.trim(), instrument = instrument.trim(),
            noteCount = noteCount, seed = userSeed, style = style.trim(),
        )
        val res = model.generate(req, progress, cancelled)
        if (!res.ok || res.loop == null) return LoopGenerateOutcome(false, error = res.error ?: "модель не сгенерировала луп")
        val loop = res.loop
        val ctx = LoopContext(
            notes = gridSnap(loop.parts.flatMap { it.notes }, bars * 16), bpm = loop.bpm, key = req.key, scale = req.scale,
            bars = bars, steps = bars * 16, channel = 0, drums = AiPhraseMapper.isDrumLoop(loop), seed = userSeed,
            style = req.style, modelId = modelId, source = "new", instrument = req.instrument, prompt = req.prompt,
        ).copy(effectiveSeed = effSeed)
        val empty = LoopContext(bars = bars, steps = bars * 16, bpm = ctx.bpm, key = ctx.key, scale = ctx.scale)
        return finish(empty, ctx, LoopMode.NEW, modelId, userSeed, effSeed)
    }

    private fun gridSnap(notes: List<MidiLoopNote>, steps: Int): List<MidiLoopNote> {
        val stepTicks = MidiLoop.PPQ / 4
        val limit = steps * stepTicks
        return notes.map { n ->
            val st = ((n.startTick + stepTicks / 2) / stepTicks) * stepTicks
            n.copy(startTick = st, durTick = n.durTick.coerceAtLeast(stepTicks / 2))
        }.filter { it.startTick in 0 until limit }
    }

    /**
     * Variation: edits the source phrase in place (same bars/steps/context). Deterministic edit pass:
     * a seeded RNG shifts some notes by a 16th, removes a few, adds ghost/answer notes from the
     * phrase's own pitch material and nudges velocities. Always produces a phrase different from the source.
     */
    private fun variation(source: LoopContext, modelId: String, bars: Int, effSeed: Long, userSeed: Long): LoopGenerateOutcome {
        val srcBars = source.bars.coerceAtLeast(1)
        val stepTicks = MidiLoop.PPQ / 4
        val steps = srcBars * 16
        val rng = java.util.Random(effSeed)
        // 1. Snap the source notes on the grid as mutable triples.
        class Cell(var step: Int, var pitch: Int, var vel: Int)
        val cells = source.notes.map { n ->
            Cell(
                ((n.startTick + stepTicks / 2) / stepTicks).coerceIn(0, steps - 1),
                n.pitch, n.velocity.coerceIn(1, 127),
            )
        }.toMutableList()
        if (cells.isEmpty()) {
            // An empty source: build a minimal pulse from the model's drum map / key so the phrase is not empty.
            val pitch = if (source.drums) 36 else 60
            cells += Cell(0, pitch, 100); cells += Cell(8, pitch, 90)
        }
        val srcPitches = cells.map { it.pitch }.distinct().sorted()
        val original = cells.map { Triple(it.step, it.pitch, it.vel) }.toSet()
        // 2. Shift: every ~4th note moves by ±1..2 sixteenths (stays inside the phrase).
        val shiftCount = (cells.size / 4).coerceAtLeast(1)
        repeat(shiftCount) {
            val c = cells[rng.nextInt(cells.size)]
            val d = if (rng.nextBoolean()) 1 else -1
            val ns = c.step + d * (1 + rng.nextInt(2))
            if (ns in 0 until steps) c.step = ns
        }
        // 3. Remove some notes (at most 1/6), never all of them and never the downbeat kick/snare.
        val removeCount = (cells.size / 6).coerceAtLeast(if (cells.size > 3) 1 else 0)
        repeat(removeCount) {
            if (cells.size <= 2) return@repeat
            val idx = rng.nextInt(cells.size)
            val c = cells[idx]
            val downbeat = c.step % 16 == 0 && (c.pitch == 36 || c.pitch == 38)
            if (!downbeat) cells.removeAt(idx)
        }
        // 4. Add ghost / answer notes from the phrase's own pitch material on free grid cells.
        val addCount = (cells.size / 5).coerceAtLeast(1).coerceAtMost(6)
        val occupied = HashSet<Long>()
        for (c in cells) occupied += (c.step * 128L + c.pitch)
        var added = 0
        var guard = 0
        while (added < addCount && guard++ < 64) {
            val step = rng.nextInt(steps)
            val pitch = if (source.drums) srcPitches[rng.nextInt(srcPitches.size)] else {
                // melodic: reuse a pitch from the source (or a fifth above one) so the variation stays in the phrase's key
                val base = srcPitches[rng.nextInt(srcPitches.size)]
                val up = when (rng.nextInt(4)) { 0 -> 0; 1 -> 7; 2 -> -5; else -> 12 }
                (base + up).coerceIn(1, 127)
            }
            val key = step * 128L + pitch
            if (key in occupied) continue
            occupied += key
            cells += Cell(step, pitch, 80 + rng.nextInt(30))
            added++
        }
        // 5. Velocity accents: small deterministic nudges.
        for (c in cells) {
            if (c.step % 4 == 0) c.vel = (c.vel + 4).coerceAtMost(127)
            else if (rng.nextInt(3) == 0) c.vel = (c.vel - 8 + rng.nextInt(12)).coerceIn(30, 127)
        }
        // 6. Sort and make sure the variation really differs from the source (same seed -> same result).
        var out = cells.map { Triple(it.step, it.pitch, it.vel) }.sortedWith(compareBy<Triple<Int, Int, Int>> { it.first }.thenBy { it.second })
        if (out.toSet() == original) {
            // Forced minimal change: move the last non-downbeat note one 16th forward/back.
            val c = cells.lastOrNull { it.step % 16 != 0 } ?: cells.last()
            c.step = if (c.step + 1 < steps) c.step + 1 else (c.step - 1).coerceAtLeast(0)
            out = cells.map { Triple(it.step, it.pitch, it.vel) }.sortedWith(compareBy<Triple<Int, Int, Int>> { it.first }.thenBy { it.second })
        }
        val notes = out.mapIndexed { i, (step, pitch, vel) ->
            MidiLoopNote(
                pitch = pitch, velocity = vel, startTick = step * stepTicks,
                durTick = stepTicks / 2, channel = if (source.drums) 9 else if (source.channel in 0..15) source.channel else 0,
            )
        }
        val ctx = source.copy(
            notes = notes, bars = srcBars, steps = steps, seed = userSeed, modelId = modelId,
            source = "variation", sourceId = source.sourceId, style = source.style, drums = source.drums,
        ).copy(effectiveSeed = effSeed)
        return finish(source, ctx, LoopMode.VARIATION, modelId, userSeed, effSeed)
    }

    /** Builds the final outcome: a stored-ready MidiLoop, its context and the A/B diff. */
    private fun finish(
        source: LoopContext, result: LoopContext, mode: LoopMode, modelId: String,
        userSeed: Long, effSeed: Long,
    ): LoopGenerateOutcome {
        val offset = if (mode == LoopMode.CONTINUATION) source.steps else 0
        val diff = diff(source, result, mode, modelId, userSeed, effSeed)
        val name = when (mode) {
            LoopMode.CONTINUATION -> "Продолжение: $modelId ${result.bars} такта, ${result.bpm} BPM, seed $userSeed"
            LoopMode.VARIATION -> "Вариация: $modelId ${result.bars} такта, ${result.bpm} BPM, seed $userSeed"
            LoopMode.NEW -> "Новый луп: $modelId ${result.bars} такта, ${result.bpm} BPM, seed $userSeed"
        }
        val loop = result.toLoop(
            id = "loop-" + UUID.randomUUID(), name = name, modelId = modelId, bars = result.bars, seed = userSeed,
            tags = listOf("stage6", mode.id, modelId),
        )
        return LoopGenerateOutcome(true, loop = loop, diff = diff, source = source, result = result)
    }

    /**
     * A/B diff between the source phrase and its development. For continuation the result is laid out
     * after the source (so every result note is "added" at source.steps + pos and the pattern grows);
     * for variation both are compared on the same grid (added / removed / shifted notes).
     */
    fun diff(source: LoopContext, result: LoopContext, mode: LoopMode, modelId: String, userSeed: Long, effSeed: Long): LoopDiff {
        val stepTicks = MidiLoop.PPQ / 4
        fun cells(c: LoopContext): List<Pair<Int, MidiLoopNote>> = c.notes.map { n ->
            ((n.startTick + stepTicks / 2) / stepTicks).coerceAtLeast(0) to n
        }
        fun label(note: MidiLoopNote, drums: Boolean): String =
            if (drums) ("kit " + (AiPhraseMapper.drumKitKey(note.pitch)?.toString() ?: "?") + " (GM ${note.pitch})") else "MIDI ${note.pitch}"
        val offset = if (mode == LoopMode.CONTINUATION) source.steps else 0
        val srcCells = cells(source)
        val resCells = cells(result).map { (st, n) -> (st + offset) to n }
        val srcKeys = srcCells.map { (st, n) -> st to n.pitch }.toMutableList()
        val added = ArrayList<DiffNote>()
        val shifted = ArrayList<DiffShift>()
        if (mode == LoopMode.VARIATION) {
            // Match identical (step, pitch) first; then same pitch on another step => shifted.
            val resKeys = resCells.map { (st, n) -> st to n.pitch }.toMutableList()
            val usedRes = BooleanArray(resCells.size)
            val remainingSrc = ArrayList<Pair<Int, MidiLoopNote>>()
            for ((st, n) in srcCells) {
                val idx = resCells.indices.firstOrNull { !usedRes[it] && resCells[it].first == st && resCells[it].second.pitch == n.pitch }
                if (idx != null) usedRes[idx] = true else remainingSrc += st to n
            }
            val remainingRes = resCells.indices.filter { !usedRes[it] }.map { resCells[it] }
            val usedRes2 = BooleanArray(remainingRes.size)
            for ((sst, sn) in remainingSrc) {
                val idx = remainingRes.indices.firstOrNull { !usedRes2[it] && remainingRes[it].second.pitch == sn.pitch }
                if (idx != null) {
                    usedRes2[idx] = true
                    shifted += DiffShift(sn.pitch, sst, remainingRes[idx].first)
                } else {
                    // removed
                }
            }
            val removed = ArrayList<DiffNote>()
            for ((sst, sn) in remainingSrc) {
                val wasShifted = shifted.any { it.pitch == sn.pitch && it.fromStep == sst }
                if (!wasShifted) removed += DiffNote(sst, sn.pitch, sn.velocity, label(sn, source.drums))
            }
            for (i in remainingRes.indices) {
                if (usedRes2[i]) continue
                val (st, n) = remainingRes[i]
                added += DiffNote(st, n.pitch, n.velocity, label(n, result.drums))
            }
            return buildDiff(source, result, mode, modelId, userSeed, effSeed, added, removed, shifted, offset, srcBars = source.bars, resBars = result.bars)
        }
        // continuation / new: result notes are all new on the combined timeline
        for ((st, n) in resCells) added += DiffNote(st, n.pitch, n.velocity, label(n, result.drums))
        val removed = if (mode == LoopMode.NEW) srcCells.map { (st, n) -> DiffNote(st, n.pitch, n.velocity, label(n, source.drums)) } else emptyList()
        return buildDiff(source, result, mode, modelId, userSeed, effSeed, added, removed, shifted, offset, srcBars = source.bars, resBars = result.bars)
    }

    private fun buildDiff(
        source: LoopContext, result: LoopContext, mode: LoopMode, modelId: String, userSeed: Long, effSeed: Long,
        added: List<DiffNote>, removed: List<DiffNote>, shifted: List<DiffShift>, offset: Int,
        srcBars: Int, resBars: Int,
    ): LoopDiff {
        val srcSteps = srcBars * 16
        val resSteps = resBars * 16
        val newLen = when (mode) {
            LoopMode.CONTINUATION -> srcSteps + resSteps
            LoopMode.NEW -> resSteps
            LoopMode.VARIATION -> srcSteps
        }
        val summary = buildString {
            append(mode.id).append(" · ").append(modelId)
            append(": +").append(added.size).append(" нот")
            if (removed.isNotEmpty()) append(", −").append(removed.size)
            if (shifted.isNotEmpty()) append(", сдвинуто ").append(shifted.size)
            append("; длина ").append(srcSteps).append("→").append(newLen).append(" шагов")
            if (mode == LoopMode.CONTINUATION) append(" (").append(srcBars).append("+").append(resBars).append(" тактов)")
            append("; seed ").append(userSeed).append("→").append(effSeed)
        }
        return LoopDiff(
            mode = mode.id, modelId = modelId, added = added, removed = removed, shifted = shifted,
            sourceBars = srcBars, resultBars = resBars, sourceLengthSteps = srcSteps, resultLengthSteps = newLen,
            newLengthSteps = newLen, sourceSeed = source.seed, resultSeed = userSeed, effectiveSeed = effSeed,
            summary = summary,
        )
    }
}

/** Converts a [LoopContext] back into a stored/playable [MidiLoop]. */
fun LoopContext.toLoop(
    id: String,
    name: String = "",
    modelId: String = this.modelId.ifBlank { "continuation" },
    bars: Int = this.bars.coerceAtLeast(1),
    seed: Long = this.seed,
    style: String = this.style,
    tags: List<String> = emptyList(),
): MidiLoop {
    val stepTicks = MidiLoop.PPQ / 4
    val barTicks = MidiLoop.PPQ * 4
    val limit = bars * barTicks
    val clean = notes.map { n ->
        n.copy(
            startTick = n.startTick.coerceIn(0, (limit - 1).coerceAtLeast(0)),
            durTick = n.durTick.coerceAtLeast(1).coerceAtMost(maxOf(1, limit - n.startTick.coerceIn(0, limit))),
            channel = if (drums) 9 else n.channel,
        )
    }.filter { it.startTick < limit }
    val parts: List<MidiLoopPart> = if (drums) {
        listOf(MidiLoopPart(role = "drums", channel = 9, program = 0, notes = clean))
    } else if (clean.isEmpty()) {
        emptyList()
    } else {
        clean.groupBy { it.channel }.map { (ch, ns) ->
            MidiLoopPart(role = if (ch == 1) "bass" else "melody", channel = ch, program = 0, notes = ns)
        }.sortedBy { it.channel }
    }
    return MidiLoop(
        id = id, name = name.ifBlank { "loop $bars bars" }, modelId = modelId, bars = bars, bpm = bpm.coerceIn(40, 240),
        key = key, scale = scale, style = style, prompt = prompt, instrument = instrument, requestedNotes = 24,
        heat = heat, fill = fill, seed = seed, tags = tags, parts = parts, createdAt = System.currentTimeMillis(),
    )
}

/** A saved «исходник + развитие» pair from the loop library (tags `pair:<id>` + `pair-role:`). */
@Serializable
data class LoopPair(
    val pairId: String,
    val mode: String = "",
    val modelId: String = "",
    val sourceId: String = "",
    val resultId: String = "",
    val seed: Long = 0L,
    val createdAt: Long = 0L,
    val summary: String = "",
) {
    companion object {
        const val TAG_PREFIX = "pair:"
        const val ROLE_SOURCE = "pair-role:source"
        const val ROLE_RESULT = "pair-role:result"
        const val MODE_PREFIX = "pair-mode:"
        const val MODEL_PREFIX = "pair-model:"
        const val SEED_PREFIX = "pair-seed:"
        const val SUMMARY_PREFIX = "pair-summary:"
    }
}

/**
 * Persisted A/B pairs in the loop library: both loops are ordinary library entries (JSON + `.mid`),
 * tagged with `pair:<id>`, `pair-role:source|result`, `pair-mode:<mode>`, `pair-model:<id>`,
 * `pair-seed:<seed>`. Because everything is stored in the loop JSON files, a pair survives an app
 * restart with no extra index file.
 */
fun MidiLoopLibrary.savePair(
    source: MidiLoop,
    result: MidiLoop,
    pairId: String = "pair-" + UUID.randomUUID(),
    mode: String = "",
    modelId: String = "",
    seed: Long = 0L,
    summary: String = "",
    createdAt: Long = System.currentTimeMillis(),
): LoopPair {
    fun base(l: MidiLoop): List<String> = l.tags.filterNot { t ->
        t.startsWith(LoopPair.TAG_PREFIX) || t.startsWith("pair-role:") || t.startsWith("pair-mode:") ||
            t.startsWith("pair-model:") || t.startsWith("pair-seed:") || t.startsWith("pair-summary:")
    }
    val common = listOf(
        LoopPair.TAG_PREFIX + pairId, LoopPair.MODE_PREFIX + mode, LoopPair.MODEL_PREFIX + modelId,
        LoopPair.SEED_PREFIX + seed, LoopPair.SUMMARY_PREFIX + summary.replace('\n', ' ').take(240),
    )
    val srcTags = (base(source) + common + LoopPair.ROLE_SOURCE).distinct()
    val resTags = (base(result) + common + LoopPair.ROLE_RESULT).distinct()
    val src = save(source.copy(tags = srcTags, createdAt = if (source.createdAt > 0) source.createdAt else createdAt))
    val res = save(result.copy(tags = resTags, createdAt = createdAt))
    return LoopPair(pairId = pairId, mode = mode, modelId = modelId, sourceId = src.id, resultId = res.id, seed = seed, createdAt = createdAt, summary = summary)
}

/** All saved pairs, newest first (both sides must still exist in the library). */
fun MidiLoopLibrary.pairs(): List<LoopPair> {
    val byPair = HashMap<String, MutableMap<String, MidiLoop>>()
    for (l in list()) {
        val pid = l.tags.firstOrNull { it.startsWith(LoopPair.TAG_PREFIX) }?.removePrefix(LoopPair.TAG_PREFIX) ?: continue
        val role = when {
            LoopPair.ROLE_SOURCE in l.tags -> "source"
            LoopPair.ROLE_RESULT in l.tags -> "result"
            else -> continue
        }
        val prev = byPair[pid]
        if (prev == null) {
            val m = HashMap<String, MidiLoop>()
            m[role] = l
            byPair[pid] = m
        } else prev[role] = l
    }
    return byPair.mapNotNull { (pid, m) ->
        val src = m["source"] ?: return@mapNotNull null
        val res = m["result"] ?: return@mapNotNull null
        fun tag(l: MidiLoop, p: String) = l.tags.firstOrNull { it.startsWith(p) }?.removePrefix(p) ?: ""
        LoopPair(
            pairId = pid, mode = tag(res, LoopPair.MODE_PREFIX), modelId = tag(res, LoopPair.MODEL_PREFIX),
            sourceId = src.id, resultId = res.id,
            seed = tag(res, LoopPair.SEED_PREFIX).toLongOrNull() ?: 0L,
            createdAt = res.createdAt, summary = tag(res, LoopPair.SUMMARY_PREFIX),
        )
    }.sortedByDescending { it.createdAt }
}

fun MidiLoopLibrary.lastPair(): LoopPair? = pairs().firstOrNull()

fun MidiLoopLibrary.pairLoops(p: LoopPair): Pair<MidiLoop, MidiLoop>? {
    val a = load(p.sourceId) ?: return null
    val b = load(p.resultId) ?: return null
    return a to b
}

/** Fallback source when there is no AI fork: the last generated/imported loop of the library. */
fun MidiLoopLibrary.lastLoopOrNull(): MidiLoop? =
    list().filterNot { LoopPair.ROLE_RESULT in it.tags }.maxByOrNull { it.createdAt } ?: list().maxByOrNull { it.createdAt }

/** Writes a `.mid` for `result` next to the library (or into [dir]) for SHRUB `IMPORT SEQ`. */
fun writeMidiForImport(loop: MidiLoop, dir: File, fileName: String? = null): File {
    dir.mkdirs()
    val safe = (fileName ?: loop.name).replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { loop.id }.take(48)
    val file = File(dir, if (safe.endsWith(".mid")) safe else "$safe.mid")
    file.writeBytes(MidiLoopOps.toMidiBytes(loop))
    return file
}

/** Deterministic ordering helper used by the A/B report (kept public for tests). */
fun diffNoteOrder(a: DiffNote, b: DiffNote): Int = if (a.step != b.step) a.step - b.step else a.pitch - b.pitch
