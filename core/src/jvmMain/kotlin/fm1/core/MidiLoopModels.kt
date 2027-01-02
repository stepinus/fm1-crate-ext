package fm1.core

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/** What a MIDI loop model can do; shown to the user and used for parameter validation. */
data class MidiLoopCapabilities(
    val modelId: String,
    val title: String,
    val description: String,
    val allowedBars: List<Int>,
    /** Native loop length of the model before tiling to the requested bars (null = not applicable). */
    val nativeBars: Int? = null,
    val tilesNativeBars: Boolean = false,
    val channels: List<String>,
    val supportsPrompt: Boolean,
    val supportsKey: Boolean,
    val supportsScale: Boolean,
    val supportsStyle: Boolean,
    val supportsBpm: Boolean,
    val supportsSeed: Boolean,
    val styles: List<String> = emptyList(),
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val url: String = "",
    val inApk: Boolean = false,
    val requiresDownload: Boolean = false,
    val license: String = "",
)

/** Request to generate a loop. `modelId` is always chosen by the user/chat explicitly — never inferred. */
data class MidiLoopGenerateRequest(
    val modelId: String,
    val bars: Int = 4,
    val bpm: Int = 120,
    val key: String = "",
    val scale: String = "",
    val style: String = "",
    val prompt: String = "",
    val instrument: String = "",
    val noteCount: Int = 24,
    val seed: Long = 0L,
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
)

data class MidiLoopGenerateResult(
    val ok: Boolean,
    val loop: MidiLoop? = null,
    val error: String? = null,
)

/** Unified loop-model interface: Drums Edge (in-APK drums) and MidiMus-GPT v2 (on-device ONNX). */
interface MidiLoopModel {
    val id: String
    val capabilities: MidiLoopCapabilities
    suspend fun generate(
        request: MidiLoopGenerateRequest,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): MidiLoopGenerateResult
}

object MidiLoopModels {
    const val DRUMS_EDGE: String = "drumsedge"
    const val MIDIMUS_V2: String = "midimus-v2"

    /** Model order in the manual list (user still picks one: there is no auto-selection). */
    val ORDER: List<String> = listOf(DRUMS_EDGE, MIDIMUS_V2)
}

/** Model card of the local catalog: download URL + SHA-256 for the on-demand ONNX artifact. */
data class MidiLoopModelCard(
    val id: String,
    val title: String,
    val description: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: String,
)

object MidiLoopCatalog {
    const val MODELS_TAG: String = "models-v1"

    /** Legacy release asset base: `models-v1` is not published (404), kept only as a last-resort fallback. */
    const val RELEASE_BASE: String = "https://github.com/stepinus/fm1-crate-ext/releases/download/$MODELS_TAG"

    /** Primary source: the ONNX file is committed in the fork repo under `models/` and served raw. */
    const val MODELS_RAW_BASE: String = "https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models"

    const val MIDIMUS_ONNX: String = "midimus_v2_kv.onnx"
    const val MIDIMUS_ONNX_BYTES: Long = 48_093_959L
    /** SHA-256 of the fp32 KV-cache single-graph export (`midimus_v2_kv.onnx`). */
    const val MIDIMUS_ONNX_SHA256: String = "57b38f6accac5be3ee287ce8952214f6e624e12a0dce5d4bbe353bb3b8655124"
    const val MIDIMUS_ONNX_URL: String = "$MODELS_RAW_BASE/$MIDIMUS_ONNX"
    const val MIDIMUS_ONNX_FALLBACK_URL: String = "$RELEASE_BASE/$MIDIMUS_ONNX"
    const val MIDIMUS_VOCAB_SHA256: String = "c553b02374200ea4ca1da98b1dc8499bfa7780ca776838fd24445200b314e1d7"

    val DRUMS_EDGE: MidiLoopCapabilities = MidiLoopCapabilities(
        modelId = MidiLoopModels.DRUMS_EDGE,
        title = "Drums Edge",
        description = "Драм-луп: 2 барабана-такта (16 шагов/такт), 9 классов барабанов, 22 стиля. " +
            "Модель в APK (453 КБ), офлайн, seed-детерминизм. Для 4/8 тактов 2-тактный паттерн повторяется.",
        allowedBars = listOf(2, 4, 8),
        nativeBars = 2,
        tilesNativeBars = true,
        channels = listOf("drums (MIDI ch 10)"),
        supportsPrompt = false,
        supportsKey = false,
        supportsScale = false,
        supportsStyle = true,
        supportsBpm = true,
        supportsSeed = true,
        styles = DrumsEdge.ALL_STYLES,
        sizeBytes = DrumsEdge.MODEL_BYTES.toLong(),
        sha256 = DrumsEdge.MODEL_SHA256,
        url = "",
        inApk = true,
        requiresDownload = false,
        license = "Apache-2.0",
    )

    val MIDIMUS_V2: MidiLoopCapabilities = MidiLoopCapabilities(
        modelId = MidiLoopModels.MIDIMUS_V2,
        title = "MidiMus-GPT v2",
        description = "Мелодия и бас (2 дорожки: melody, bass) по текстовому промпту: инструмент, жанр, тональность, BPM. " +
            "ONNX-модель 48 МБ скачивается по требованию (не в APK), генерация на устройстве, срез до нужного числа тактов.",
        allowedBars = listOf(2, 4, 8),
        nativeBars = null,
        tilesNativeBars = false,
        channels = listOf("melody (MIDI ch 1)", "bass (MIDI ch 2)"),
        supportsPrompt = true,
        supportsKey = true,
        supportsScale = true,
        supportsStyle = false,
        supportsBpm = true,
        supportsSeed = true,
        sizeBytes = MIDIMUS_ONNX_BYTES,
        sha256 = MIDIMUS_ONNX_SHA256,
        url = MIDIMUS_ONNX_URL,
        inApk = false,
        requiresDownload = true,
        license = "Apache-2.0",
    )

    /** Manual list of loop models. No auto-selection/benchmark: the user picks [MidiLoopModelCard.id]. */
    val CARDS: List<MidiLoopModelCard> = listOf(
        MidiLoopModelCard(
            id = DRUMS_EDGE.modelId, title = DRUMS_EDGE.title, description = DRUMS_EDGE.description,
            sizeBytes = DRUMS_EDGE.sizeBytes, sha256 = DRUMS_EDGE.sha256, url = DRUMS_EDGE.url,
        ),
        MidiLoopModelCard(
            id = MIDIMUS_V2.modelId, title = MIDIMUS_V2.title, description = MIDIMUS_V2.description,
            sizeBytes = MIDIMUS_V2.sizeBytes, sha256 = MIDIMUS_V2.sha256, url = MIDIMUS_V2.url,
        ),
    )

    fun capabilities(modelId: String): MidiLoopCapabilities? = when (modelId) {
        MidiLoopModels.DRUMS_EDGE -> DRUMS_EDGE
        MidiLoopModels.MIDIMUS_V2 -> MIDIMUS_V2
        else -> null
    }

    /**
     * Validates [request] against the model's capabilities. Returns an honest Russian error message
     * or null when valid. Never changes the model — caller always names it.
     */
    fun validate(request: MidiLoopGenerateRequest, caps: MidiLoopCapabilities): String? {
        if (request.bars !in caps.allowedBars) {
            return "${caps.title}: такты ${caps.allowedBars.joinToString("/")}, запрошено ${request.bars}"
        }
        if (request.bpm !in 40..240) return "BPM должен быть 40..240, запрошено ${request.bpm}"
        if (caps.modelId == MidiLoopModels.DRUMS_EDGE && request.bpm !in DrumsEdge.BPM_MIN.toInt()..DrumsEdge.BPM_MAX.toInt()) {
            return "Drums Edge: BPM ${DrumsEdge.BPM_MIN.toInt()}..${DrumsEdge.BPM_MAX.toInt()}, запрошено ${request.bpm}"
        }
        if (request.seed < 0) return "seed должен быть неотрицательным, запрошено ${request.seed}"
        if (caps.supportsStyle && request.style.isNotBlank() && DrumsEdge.styleOf(request.style) == null) {
            return "Drums Edge: неизвестный стиль '${request.style}'. Допустимые: ${caps.styles.joinToString(", ")}"
        }
        if (caps.supportsPrompt && request.prompt.length > 500) return "промпт слишком длинный (${request.prompt.length} > 500 символов)"
        return null
    }
}

/** On-demand store for the MidiMus ONNX artifact + text vocab (`filesDir/models/midimus-v2`). */
class MidiMusModelStore(
    val dir: java.io.File,
    fetch: ModelFetcher = defaultModelFetcher,
) {
    val specs: List<ModelFileSpec> = listOf(
        ModelFileSpec(MidiLoopCatalog.MIDIMUS_ONNX, MidiLoopCatalog.MIDIMUS_ONNX_URL, MidiLoopCatalog.MIDIMUS_ONNX_BYTES, MidiLoopCatalog.MIDIMUS_ONNX_SHA256),
    )
    /**
     * Primary URL is the raw file in the fork repo's `models/`; if that transfer fails the legacy
     * release asset is tried once as a fallback (it is not published today, so the raw URL is the
     * one that works). Cancellation is never retried.
     */
    private val fallbackFetch: ModelFetcher = { url, dest, maxBytes, progress ->
        try {
            fetch(url, dest, maxBytes, progress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (url == MidiLoopCatalog.MIDIMUS_ONNX_URL) {
                fetch(MidiLoopCatalog.MIDIMUS_ONNX_FALLBACK_URL, dest, maxBytes, progress)
            } else {
                throw e
            }
        }
    }
    private val inner = TinyGrooveModelStore(dir, specs, fallbackFetch)
    val onnxFile: java.io.File get() = java.io.File(dir, MidiLoopCatalog.MIDIMUS_ONNX)
    val totalBytes: Long get() = inner.totalBytes
    fun ready(): Boolean = inner.ready()
    fun present(): Boolean = inner.present()
    fun presentBytes(): Long = inner.presentBytes()
    suspend fun ensure(
        progress: (done: Long, total: Long, file: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Long = inner.ensure(progress, cancelled)
}

/** Adapter: Drums Edge (in-APK GRU drum generator) as a [MidiLoopModel] producing a GM drum loop. */
object DrumsEdgeLoopModel : MidiLoopModel {
    override val id: String = MidiLoopModels.DRUMS_EDGE
    override val capabilities: MidiLoopCapabilities = MidiLoopCatalog.DRUMS_EDGE

    /** Model class -> GM drum pitch. */
    val DRUM_PITCH: Map<String, Int> = mapOf(
        "kick" to 36, "snare" to 38, "hat_closed" to 42, "hat_open" to 46,
        "tom_low" to 41, "tom_mid" to 45, "tom_high" to 48, "crash" to 49, "ride" to 51,
    )

    override suspend fun generate(
        request: MidiLoopGenerateRequest,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): MidiLoopGenerateResult {
        val err = MidiLoopCatalog.validate(request, capabilities)
        if (err != null) return MidiLoopGenerateResult(false, error = err)
        if (cancelled()) return MidiLoopGenerateResult(false, error = "Генерация отменена")
        val style = request.style.trim().ifBlank { "rock" }
        val pattern = try {
            DrumsEdge.generate(
                style = style, bpm = request.bpm.toDouble(), heat = request.heat, fill = request.fill,
                seed = request.seed, bar = 1,
            )
        } catch (e: IllegalArgumentException) {
            return MidiLoopGenerateResult(false, error = e.message ?: "некорректные параметры Drums Edge")
        } catch (e: Throwable) {
            return MidiLoopGenerateResult(false, error = "ошибка Drums Edge: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}")
        }
        progress(0.6f)
        val barTicks = MidiLoop.PPQ * 4
        val stepTicks = barTicks / DrumsEdge.STEPS_PER_BAR // 120 at PPQ 480
        val native = ArrayList<MidiLoopNote>()
        for ((step, strokes) in pattern.steps.withIndex()) {
            for (stroke in strokes) {
                val pitch = DRUM_PITCH[stroke.cls] ?: continue
                native += MidiLoopNote(
                    pitch = pitch, velocity = stroke.velocity,
                    startTick = step * stepTicks, durTick = stepTicks / 2, channel = 9,
                )
            }
        }
        // Drums Edge natively generates 2 bars; 4/8-bar loops tile that pattern.
        val totalTicks = request.bars * barTicks
        val notes = ArrayList<MidiLoopNote>()
        var offset = 0
        while (offset < totalTicks) {
            for (n in native) {
                val st = n.startTick + offset
                if (st < totalTicks) notes += n.copy(startTick = st, durTick = n.durTick.coerceAtMost(totalTicks - st).coerceAtLeast(1))
            }
            offset += 2 * barTicks
        }
        progress(1f)
        val loop = MidiLoop(
            id = "not-saved",
            name = "Drums Edge ${style} ${request.bars} такта, ${request.bpm} BPM",
            modelId = id, bars = request.bars, bpm = request.bpm,
            style = style, prompt = request.prompt, instrument = request.instrument, requestedNotes = request.noteCount,
            heat = request.heat, fill = request.fill, seed = request.seed,
            tags = listOf("drums", "drumsedge", style),
            parts = listOf(MidiLoopPart(role = "drums", channel = 9, program = 0, notes = notes)),
            createdAt = System.currentTimeMillis(),
        )
        return MidiLoopGenerateResult(true, loop = loop)
    }
}