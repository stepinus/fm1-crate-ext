package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream

/**
 * Stage 9 (beta.16, experimental): «Сцены» — named performance presets.
 *
 * A [PerformanceScene] is a complete snapshot of what the user set up for one stage moment:
 * the track, the manually chosen model, phrase length, look-ahead buffer, policy, style/BPM/heat/
 * fill/seed, continuation/variation mode, the MidiMus prompt, and (when there is one) a reference
 * to the source loop/pair/library entry plus its loop parameters. Eight local slots live in a JSON
 * file under `filesDir` (atomic writes, survives restarts) and can be exported/imported as JSON
 * through the system file picker (SAF).
 *
 * The model is always the one saved in the scene — an unknown model is refused, never substituted.
 * Applying a scene while the live assist is on is a safe plan: soft STOP → apply parameters →
 * restart the assist with the new parameters (explicit confirmation first, no silent clicks).
 */
@Serializable
data class SceneLoopParams(
    val bars: Int = 2,
    val bpm: Int = 120,
    val key: String = "",
    val scale: String = "",
    val style: String = "",
    val prompt: String = "",
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
    val seed: Long = 0L,
)

@Serializable
data class PerformanceScene(
    val name: String = "",
    /** Track 0..7 (T1..T8). */
    val trk: Int = 0,
    /** Manual model choice: [MidiLoopModels.DRUMS_EDGE] or [MidiLoopModels.MIDIMUS_V2]. */
    val modelId: String = MidiLoopModels.DRUMS_EDGE,
    /** Phrase length in bars (2..4). */
    val bars: Int = 2,
    /** Look-ahead phrases kept staged (1..3) = the forward buffer. */
    val ahead: Int = 2,
    /** [AI policy][AiProtocol.POLICY_REPLACE] `replace` or `queue`. */
    val policy: String = "replace",
    val style: String = "rock",
    val bpm: Int = 120,
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
    val seed: Long = 0L,
    /** `continuation` or `variation` only (explicit, never auto). */
    val mode: String = LoopMode.CONTINUATION.id,
    val prompt: String = "",
    /** Source loop in the local loop library, if the scene points at one. */
    val loopId: String? = null,
    /** Source pair «исходник + развитие» from stage 6, if the scene points at one. */
    val pairId: String? = null,
    /** Library entry name/ref (generated pad/kit or loop name) if the scene points at one. */
    val libraryRef: String? = null,
    /** Parameters of the source loop (only what is needed to regenerate the same phrase). */
    val loopParams: SceneLoopParams = SceneLoopParams(),
) {
    val normalizedModel: String get() = modelId.trim().lowercase().replace("_", "-")
    val normalizedPolicy: String get() = if (policy.trim().equals("queue", true)) "queue" else "replace"
    val normalizedMode: String get() = LoopMode.parse(mode)
        ?.takeIf { it == LoopMode.CONTINUATION || it == LoopMode.VARIATION }?.id ?: mode.trim().lowercase()
    val normalizedStyle: String get() = style.trim().ifBlank { "rock" }

    /** Honest validation. Never fixes or swaps the model: an unknown model is an error. */
    fun validate(): String? {
        if (name.length > 60) return "имя сцены длиннее 60 символов (${name.length})"
        if (normalizedModel != MidiLoopModels.DRUMS_EDGE && normalizedModel != MidiLoopModels.MIDIMUS_V2) {
            return "неизвестная модель '$modelId' — выбери Drums Edge или MidiMus-GPT v2 вручную"
        }
        if (trk !in 0..7) return "дорожка ${trk} вне 0..7 (T1..T8)"
        if (bars !in 2..4) return "длина фразы ${bars} вне 2..4 такта"
        if (ahead !in 1..3) return "буфер вперёд ${ahead} вне 1..3 фраз"
        if (policy.trim().lowercase() != "replace" && policy.trim().lowercase() != "queue") {
            return "политика '$policy' — только REPLACE или QUEUE"
        }
        if (normalizedModel == MidiLoopModels.DRUMS_EDGE && DrumsEdge.styleOf(normalizedStyle) == null) {
            return "Drums Edge: неизвестный стиль '$style'. Допустимые: ${DrumsEdge.ALL_STYLES.joinToString(", ")}"
        }
        if (bpm !in 60..200) return "BPM ${bpm} вне 60..200"
        if (heat < 0.1 || heat > 2.0 || heat.isNaN()) return "heat ${heat} вне 0.1..2.0"
        if (seed < 0L) return "seed ${seed} должен быть неотрицательным"
        val modeNorm = normalizedMode
        if (modeNorm != LoopMode.CONTINUATION.id && modeNorm != LoopMode.VARIATION.id) {
            return "режим '$mode' — только continuation или variation"
        }
        if (prompt.length > 500) return "промпт длиннее 500 символов (${prompt.length})"
        if ((loopId?.length ?: 0) > 160 || (pairId?.length ?: 0) > 160 || (libraryRef?.length ?: 0) > 160) {
            return "ссылка на луп/пару/библиотеку длиннее 160 символов"
        }
        return null
    }

    /** [LiveAssistConfig] built from this scene, or null when the scene is invalid (no substitution). */
    fun toConfig(): LiveAssistConfig? {
        if (validate() != null) return null
        return LiveAssistConfig(
            trk = trk.coerceIn(0, 7),
            modelId = normalizedModel,
            mode = LoopMode.parse(normalizedMode) ?: LoopMode.CONTINUATION,
            bars = bars.coerceIn(2, 4),
            policy = if (normalizedPolicy == "queue") AiProtocol.POLICY_QUEUE else AiProtocol.POLICY_REPLACE,
            ahead = ahead.coerceIn(1, AiProtocol.MAX_ASSIST_SLOTS - 1),
            seed = seed.coerceAtLeast(0L),
            style = normalizedStyle,
            bpm = bpm.coerceIn(60, 200),
            heat = heat.coerceIn(0.1, 2.0),
            fill = fill,
            prompt = prompt.take(500),
        )
    }

    /** Short human summary for the scene tile: «T2 · Drums Edge · 2 такта · REPLACE · 120 BPM». */
    fun summary(): String {
        val m = when (normalizedMode) {
            LoopMode.VARIATION.id -> "variation"
            else -> "continuation"
        }
        return buildString {
            append(PerformModel.trackLabel(trk)).append(" · ")
            append(PerformModel.modelLabel(modelId)).append(" · ")
            append("${bars} т. · ${normalizedPolicy.uppercase()} · ${bpm} BPM · $m")
            if (normalizedModel == MidiLoopModels.DRUMS_EDGE) append(" · $normalizedStyle")
            if (fill) append(" · fill")
            if (prompt.isNotBlank() && normalizedModel == MidiLoopModels.MIDIMUS_V2) append(" · промпт")
        }
    }

    fun displayName(slot: Int): String = name.trim().ifBlank { "Сцена ${slot + 1}" }
}

object PerformanceScenes {
    const val MAX_SLOTS: Int = 8
    const val VERSION: Int = 1
    const val FILE_NAME: String = "performance-scenes.json"
    const val CORRUPT_SUFFIX: String = ".corrupt"

    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    private val compact: Json = Json { encodeDefaults = true; ignoreUnknownKeys = true; isLenient = true }

    @Serializable
    private data class ScenesFile(val version: Int = VERSION, val slots: List<PerformanceScene?> = emptyList())

    fun emptySlots(): List<PerformanceScene?> = List(MAX_SLOTS) { null }

    fun normalizeSlots(slots: List<PerformanceScene?>): List<PerformanceScene?> {
        val out = ArrayList<PerformanceScene?>(MAX_SLOTS)
        for (i in 0 until MAX_SLOTS) out += slots.getOrNull(i)?.let { normalize(it) }
        return out
    }

    /** Trims/normalizes textual fields without ever changing the chosen model or parameters. */
    fun normalize(s: PerformanceScene): PerformanceScene = s.copy(
        name = s.name.trim().take(60),
        modelId = s.modelId.trim().lowercase().replace("_", "-"),
        policy = s.normalizedPolicy,
        style = s.style.trim().take(24).ifBlank { "rock" },
        prompt = s.prompt.trim().take(500),
        loopId = s.loopId?.trim()?.takeIf { it.isNotEmpty() },
        pairId = s.pairId?.trim()?.takeIf { it.isNotEmpty() },
        libraryRef = s.libraryRef?.trim()?.takeIf { it.isNotEmpty() },
    )

    /** Deterministic JSON (encodeDefaults, fixed field order). */
    fun encode(slots: List<PerformanceScene?>): String {
        val file = ScenesFile(version = VERSION, slots = normalizeSlots(slots))
        return json.encodeToString(file)
    }

    data class SceneDecode(
        val ok: Boolean,
        val slots: List<PerformanceScene?> = emptySlots(),
        val error: String? = null,
        /** Old file (no version / legacy keys) rewritten into the current shape. */
        val migrated: Boolean = false,
        /** Entries that were not valid scene objects and were left empty (never invented). */
        val skipped: Int = 0,
    )

    /**
     * Parses a scenes file. Empty input → empty slots (ok). Corrupted JSON → ok=false and the
     * caller keeps/backs up the original file. Old files (version absent, `scenes`/`items`,
     * legacy key names, array instead of object, map of slot → scene) are migrated field by field,
     * missing fields take safe defaults, unknown keys are ignored. Scenes with an unknown model are
     * kept as they are and refused later by [PerformanceScene.validate] — never substituted.
     */
    fun decode(text: String): SceneDecode {
        val raw = text.trim()
        if (raw.isEmpty()) return SceneDecode(ok = true, slots = emptySlots())
        val root: JsonElement = try {
            Json.parseToJsonElement(raw)
        } catch (e: Throwable) {
            return SceneDecode(ok = false, error = "повреждённый JSON: ${(e.message ?: "ошибка разбора").take(120)}")
        }
        var version = VERSION
        var migrated = false
        var skipped = 0
        val entries: List<Pair<Int?, JsonElement>> = when (root) {
            is JsonArray -> root.map { null to it }
            is JsonObject -> {
                val v = (root["version"] as? JsonPrimitive)?.longOrNull?.toInt()
                if (v == null) migrated = true else version = v
                val slotsEl = root["slots"] ?: root["scenes"] ?: root["items"]
                when (slotsEl) {
                    is JsonArray -> {
                        if (root.containsKey("scenes") || root.containsKey("items")) migrated = true
                        slotsEl.map { null to it }
                    }
                    is JsonObject -> {
                        migrated = true
                        slotsEl.entries.map { (k, v) -> k.toIntOrNull() to v }
                    }
                    null -> {
                        // A single scene object stored at the top level (legacy).
                        if (root.containsKey("modelId") || root.containsKey("trk") || root.containsKey("model")) {
                            migrated = true
                            listOf(null to root)
                        } else {
                            migrated = true
                            emptyList()
                        }
                    }
                    else -> return SceneDecode(ok = false, error = "поле slots не является списком")
                }
            }
            else -> return SceneDecode(ok = false, error = "ожидался JSON-объект или массив сцен")
        }
        val out = arrayOfNulls<PerformanceScene>(MAX_SLOTS)
        var legacyIndex = 0
        for ((slotHint, el) in entries) {
            if (el is JsonNull) { legacyIndex++; continue }
            if (el !is JsonObject) { skipped++; legacyIndex++; continue }
            val normalizedEl = migrateLegacyKeys(el, refMigrated = { migrated = true })
            val scene = try {
                compact.decodeFromJsonElement(PerformanceScene.serializer(), normalizedEl)
            } catch (e: Throwable) {
                skipped++
                legacyIndex++
                continue
            }
            var idx = slotHint?.takeIf { it in 0 until MAX_SLOTS } ?: legacyIndex
            if (idx !in 0 until MAX_SLOTS) idx = legacyIndex
            if (idx in 0 until MAX_SLOTS && out[idx] == null) out[idx] = normalize(scene)
            else {
                // Slot already taken or out of range: place in the next free slot, never drop it.
                val free = (0 until MAX_SLOTS).firstOrNull { out[it] == null }
                if (free != null) out[free] = normalize(scene) else skipped++
            }
            legacyIndex++
        }
        if (version != VERSION) migrated = true
        if (version > VERSION && version > VERSION + 100) {
            return SceneDecode(ok = false, error = "версия файла сцен $version новее поддерживаемой $VERSION")
        }
        if (entries.isNotEmpty() && skipped == entries.size && entries.none { it.second is JsonNull }) {
            return SceneDecode(ok = false, error = "ни одна запись не является сценой ($skipped пропущено)")
        }
        return SceneDecode(ok = true, slots = out.toList(), migrated = migrated, skipped = skipped)
    }

    /** Legacy key aliases → current field names (values are kept; nothing is invented). */
    private fun migrateLegacyKeys(obj: JsonObject, refMigrated: () -> Unit): JsonObject {
        val aliases = mapOf(
            "track" to "trk", "model" to "modelId", "buffer" to "ahead", "phraseBars" to "bars",
            "loop" to "loopId", "pair" to "pairId", "library" to "libraryRef", "loopName" to "libraryRef",
        )
        var changed = false
        val map = LinkedHashMap<String, JsonElement>(obj)
        for ((old, new) in aliases) {
            if (!map.containsKey(new) && map.containsKey(old)) {
                map[new] = map.getValue(old)
                map.remove(old)
                changed = true
            }
        }
        if (changed) refMigrated()
        return JsonObject(map)
    }

    /** Compares two scenes by their musical/stage fields (the name is not part of the comparison). */
    fun matches(a: PerformanceScene, b: PerformanceScene): Boolean {
        val na = normalize(a); val nb = normalize(b)
        return na.copy(name = "") == nb.copy(name = "")
    }
}

/**
 * JSON store of the 8 scene slots under `filesDir` (`filesDir/assistant/performance-scenes.json`,
 * can be any file in tests). Reads are lenient/migrating, writes are atomic (temp file + fsync +
 * rename in the same directory), and a corrupted file is copied aside (`.corrupt`), never silently
 * overwritten. An invalid scene is refused on save (unknown model is never substituted).
 */
class PerformanceSceneStore(val file: File) {
    var lastError: String? = null
        private set

    /** Reads the file; missing/empty → 8 empty slots; corrupted → backup + 8 empty slots. */
    fun load(): List<PerformanceScene?> {
        if (!file.exists() || file.length() == 0L) { lastError = null; return PerformanceScenes.emptySlots() }
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (e: Throwable) {
            lastError = "не удалось прочитать файл сцен: ${(e.message ?: "ошибка").take(120)}"
            return PerformanceScenes.emptySlots()
        }
        val dec = PerformanceScenes.decode(text)
        if (!dec.ok) {
            lastError = dec.error ?: "повреждённый файл сцен"
            runCatching { file.copyTo(File(file.parentFile, file.name + PerformanceScenes.CORRUPT_SUFFIX), overwrite = true) }
            return PerformanceScenes.emptySlots()
        }
        val slots = PerformanceScenes.normalizeSlots(dec.slots)
        if (dec.migrated || dec.skipped > 0) {
            // Persist the migrated/normalized shape; the original is kept only if it was corrupted.
            runCatching { writeAtomic(PerformanceScenes.encode(slots)) }
        }
        lastError = null
        return slots
    }

    /** Validates every non-null scene and writes the 8 slots atomically. Invalid scene → refused. */
    fun save(slots: List<PerformanceScene?>) {
        val norm = PerformanceScenes.normalizeSlots(slots)
        norm.forEachIndexed { i, s ->
            if (s != null) {
                val err = s.validate()
                require(err == null) { "слот ${i + 1}: $err" }
            }
        }
        writeAtomic(PerformanceScenes.encode(norm))
        lastError = null
    }

    /** Puts (or clears, when [scene] is null) one slot 0..7 and saves atomically. */
    fun put(slot: Int, scene: PerformanceScene?) {
        require(slot in 0 until PerformanceScenes.MAX_SLOTS) { "слот $slot вне 0..${PerformanceScenes.MAX_SLOTS - 1}" }
        val cur = load().toMutableList()
        val s = scene?.let { PerformanceScenes.normalize(it) }
        if (s != null) {
            val err = s.validate()
            require(err == null) { err ?: "" }
        }
        cur[slot] = s
        save(cur)
    }

    fun delete(slot: Int) { put(slot, null) }

    /** Deterministic export text for SAF (same content as the storage file). */
    fun exportJson(): String = PerformanceScenes.encode(load())

    /**
     * Imports scenes from a JSON picked through SAF: parses, validates every non-empty scene and
     * writes all 8 slots atomically. Corrupted files, empty files and unknown models are refused
     * with a clear message and leave the store untouched.
     */
    fun importJson(text: String): PerformanceScenes.SceneDecode {
        if (text.isBlank()) {
            val msg = "файл сцен пуст"
            lastError = msg
            return PerformanceScenes.SceneDecode(ok = false, error = msg)
        }
        val dec = PerformanceScenes.decode(text)
        if (!dec.ok) {
            lastError = dec.error ?: "повреждённый файл сцен"
            return dec
        }
        val slots = PerformanceScenes.normalizeSlots(dec.slots)
        val problems = slots.mapIndexedNotNull { i, s -> s?.validate()?.let { "слот ${i + 1}: $it" } }
        if (problems.isNotEmpty()) {
            val msg = problems.joinToString("; ").take(240)
            lastError = msg
            return PerformanceScenes.SceneDecode(ok = false, error = msg, migrated = dec.migrated, skipped = dec.skipped)
        }
        if (slots.all { it == null }) {
            val msg = "в файле нет сцен"
            lastError = msg
            return PerformanceScenes.SceneDecode(ok = false, error = msg)
        }
        save(slots)
        lastError = null
        return dec.copy(ok = true, slots = slots)
    }

    private fun writeAtomic(text: String) {
        val parent = file.parentFile ?: File(".")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(file)) {
            // Filesystems without atomic replace: remove target then rename (still never partial).
            file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

/** What applying a scene does, computed without touching the device or Android. */
data class SceneApplyPlan(
    val slot: Int,
    val sceneName: String,
    val valid: Boolean,
    val error: String? = null,
    /** The assist is on: the user must confirm the plan (soft STOP → params → restart). */
    val requiresConfirm: Boolean = false,
    val steps: List<String> = emptyList(),
    val summary: String = "",
    val wasAssistOn: Boolean = false,
    val willRestartAssist: Boolean = false,
    /** When the restart cannot happen (FM-1 not connected), say so explicitly. */
    val notice: String? = null,
)

/**
 * Pure rules for applying a saved scene safely. Nothing here clicks by itself:
 *  - assist off → apply parameters straight away (one step);
 *  - assist on → plan with explicit confirmation, then soft STOP of the assist, apply the new
 *    parameters and restart the assist with the scene's config (same manual model).
 */
object SceneApplyModel {
    const val STEP_ASSIST_STOP: String = "assist-stop"
    const val STEP_APPLY_PARAMS: String = "apply-params"
    const val STEP_ASSIST_RESTART: String = "assist-restart"

    fun plan(
        slot: Int,
        scene: PerformanceScene?,
        assistOn: Boolean,
        modelReady: Boolean = true,
        connected: Boolean = true,
        busy: Boolean = false,
    ): SceneApplyPlan {
        val name = scene?.displayName(slot) ?: "Слот ${slot + 1}"
        if (scene == null) {
            return SceneApplyPlan(slot, name, valid = false, error = "слот ${slot + 1} пуст — сохрани сцену сначала")
        }
        val err = scene.validate()
        if (err != null) return SceneApplyPlan(slot, name, valid = false, error = err)
        if (scene.normalizedModel == MidiLoopModels.MIDIMUS_V2 && !modelReady) {
            return SceneApplyPlan(
                slot, name, valid = false,
                error = "MidiMus-GPT v2 не скачана — сцена не применится, модель не подменяется автоматически",
            )
        }
        if (busy) {
            return SceneApplyPlan(slot, name, valid = false, error = "assist занят — дождись окончания операции")
        }
        if (!assistOn) {
            return SceneApplyPlan(
                slot, name, valid = true, requiresConfirm = false,
                steps = listOf(STEP_APPLY_PARAMS),
                summary = "Применить сцену «$name»: ${scene.summary()}",
                wasAssistOn = false, willRestartAssist = false,
            )
        }
        val canRestart = connected
        val steps = buildList {
            add(STEP_ASSIST_STOP)
            add(STEP_APPLY_PARAMS)
            if (canRestart) add(STEP_ASSIST_RESTART)
        }
        return SceneApplyPlan(
            slot, name, valid = true, requiresConfirm = true, steps = steps,
            summary = "Применить сцену «$name»? Assist включён: мягкий STOP → новые параметры" +
                (if (canRestart) " → повторный старт assist (${scene.summary()})" else " (FM-1 не подключён, assist останется выключен)"),
            wasAssistOn = true, willRestartAssist = canRestart,
            notice = if (canRestart) null else "FM-1 не подключён: assist будет остановлен мягко, параметры применены, автозапуск невозможен",
        )
    }
}