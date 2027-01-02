package fm1.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/**
 * Stage 3 (beta.10): on-device samples and kits in LOOM-8.
 *
 * This file holds the persistent, UI-independent pipeline pieces:
 *  - [GeneratedPad] / [GeneratedKit] — one generated sample / one saved kit (models, seed, loop/slices);
 *  - [GeneratedLibrary] — local library (JSON + WAV files) that survives restarts and allows re-fill;
 *  - [SampleEdits] — loop start/end, slices (4/8/16), slice audition PCM, «regenerate with the same seed»;
 *  - [PackPlanner] — explicit pack write policy (APPEND / REPLACE_SELECTED / REPLACE_ALL) + diff;
 *  - [GenerationQueue] — background generation queue with pause/resume/cancel, saved state and resume
 *    after an app restart, one slot generated at a time (no PCM kept in memory: safe on 8 GB).
 * No Android types here; everything is testable on the JVM.
 */
object Stage3 {
    const val MODEL_TINYGROOVE = "tinygroove"
    const val MODEL_TEXTURE = "tinyaudio-mf"
    const val MAX_PACK_SLOTS = 32
    val SLICE_COUNTS: List<Int> = listOf(4, 8, 16)
    const val DEFAULT_LOOP_SLICES = 4
}

/** One generated pad: model/category/seed provenance plus the editable loop/slice metadata. */
@Serializable
data class GeneratedPad(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** tinygroove category (`kick`, `snare`, ...) or a texture slug. */
    val category: String,
    /** [Stage3.MODEL_TINYGROOVE] or [Stage3.MODEL_TEXTURE]. */
    val model: String = Stage3.MODEL_TINYGROOVE,
    val prompt: String = "",
    val tags: List<String> = emptyList(),
    val seed: Long = 0,
    /** WAV file name in the Samples inbox. */
    val file: String,
    val rate: Int = SampleWav.TARGET_RATE,
    val frames: Int = 0,
    /** Loop range in source frames (null = no loop). */
    val loopStart: Int? = null,
    val loopEnd: Int? = null,
    /** Slice start points as fractions of 65536 (first is always 0; empty = no slices). */
    val slices: List<Int> = emptyList(),
    val createdAt: Long = 0,
) {
    val loop: IntArray? get() {
        val s = loopStart ?: return null
        val e = loopEnd ?: return null
        return if (s >= 0 && s < e && (frames <= 0 || e <= frames)) intArrayOf(s, e) else null
    }

    val cutArray: IntArray? get() = slices.takeIf { it.size >= 2 && it[0] == 0 }?.toIntArray()

    /** One-line summary for the library / chat output. */
    fun summary(): String = buildString {
        append("$name [${model}, seed $seed")
        if (tags.isNotEmpty()) append(", ${tags.take(3).joinToString(" ")}")
        append("]")
        loop?.let { append(" loop ${it[0]}..${it[1]}") }
        if (slices.size >= 2) append(" slices ${slices.size}")
    }
}

/** One kit saved to the library: 11 key choices under a name, model and seed provenance. */
@Serializable
data class GeneratedKit(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** Target user kit on the FM-1 (K1..K8 = 0..7). */
    val slot: Int = 0,
    /** Per key: `user:<padId>`, `factory:<n>` or `model:<n>`. */
    val keys: List<String> = emptyList(),
    /** Pads that make up the kit (their seeds/models live in [GeneratedPad]). */
    val pads: List<String> = emptyList(),
    /** Single seed/model provenance summary (most common pad seed and model). */
    val seed: Long = 0,
    val model: String = Stage3.MODEL_TINYGROOVE,
    val tags: List<String> = emptyList(),
    val createdAt: Long = 0,
) {
    fun summary(): String = "$name → K${slot + 1} (${keys.size} клавиш, seed $seed, $model)"
}

/**
 * Local library of generated pads and kits: JSON metadata + WAV copies under [dir]/pads so it survives
 * restarts, deletions from the Samples inbox and app updates. Writes are atomic (tmp + move).
 */
class GeneratedLibrary(private val dir: File) {
    private val file: File = File(dir, "library.json")
    private val padsDir: File = File(dir, "pads")
    private val lock = Any()
    private var state = LibraryState()

    @Serializable
    data class LibraryState(val pads: List<GeneratedPad> = emptyList(), val kits: List<GeneratedKit> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    val pads: List<GeneratedPad> get() = synchronized(lock) { state.pads }
    val kits: List<GeneratedKit> get() = synchronized(lock) { state.kits }

    fun load(): GeneratedLibrary {
        synchronized(lock) {
            state = if (file.isFile) runCatching { json.decodeFromString<LibraryState>(file.readText()) }.getOrElse { LibraryState() }
            else LibraryState()
        }
        return this
    }

    private fun save() {
        dir.mkdirs()
        val tmp = File(dir, "library.json.tmp")
        tmp.writeText(json.encodeToString(state))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Throwable) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Copies [source] (a Samples inbox WAV) into the library and stores metadata. */
    fun addPad(pad: GeneratedPad, source: File? = null): GeneratedPad {
        synchronized(lock) {
            padsDir.mkdirs()
            if (source != null && source.isFile) {
                val dest = File(padsDir, pad.id + ".wav")
                source.copyTo(dest, overwrite = true)
            }
            val next = state.pads.filter { it.id != pad.id } + pad
            state = state.copy(pads = next)
            save()
            return pad
        }
    }

    fun updatePad(pad: GeneratedPad): GeneratedPad = synchronized(lock) {
        state = state.copy(pads = state.pads.map { if (it.id == pad.id) pad else it })
        save()
        pad
    }

    fun removePad(id: String): Boolean = synchronized(lock) {
        val before = state.pads.size
        state = state.copy(pads = state.pads.filter { it.id != id })
        if (state.pads.size != before) {
            File(padsDir, "$id.wav").delete()
            save()
            true
        } else false
    }

    /** WAV stored in the library for [pad] (or the inbox copy when the library has none). */
    fun wavOf(pad: GeneratedPad): File {
        val inLib = File(padsDir, pad.id + ".wav")
        return if (inLib.isFile) inLib else File(dir, pad.file)
    }

    fun addKit(kit: GeneratedKit): GeneratedKit = synchronized(lock) {
        val next = state.kits.filter { it.id != kit.id } + kit
        state = state.copy(kits = next)
        save()
        kit
    }

    fun removeKit(id: String): Boolean = synchronized(lock) {
        val before = state.kits.size
        state = state.copy(kits = state.kits.filter { it.id != id })
        if (state.kits.size != before) { save(); true } else false
    }

    fun findPad(idOrName: String): GeneratedPad? = synchronized(lock) {
        state.pads.firstOrNull { it.id == idOrName } ?: state.pads.firstOrNull { it.name == idOrName }
    }

    fun findKit(idOrName: String): GeneratedKit? = synchronized(lock) {
        state.kits.firstOrNull { it.id == idOrName } ?: state.kits.firstOrNull { it.name == idOrName }
    }

    /**
     * Re-fills the Samples inbox WAVs of every library pad (or of the given [pads]) and returns the
     * written files. Used by «повторная заливка»: the inbox may have been cleared since the last run.
     */
    fun restoreToInbox(pads: List<GeneratedPad>, inbox: File): List<GeneratedPad> {
        if (!inbox.isDirectory && !inbox.mkdirs()) return emptyList()
        val out = ArrayList<GeneratedPad>()
        for (p in pads) {
            val src = File(padsDir, p.id + ".wav")
            if (!src.isFile) continue
            val name = if (inbox.isFileDirectorySafe(p.file)) p.file else "${p.name}_${p.seed}.wav"
            src.copyTo(File(inbox, name), overwrite = true)
            out += p.copy(file = name)
        }
        return out
    }

    private fun File.isFileDirectorySafe(name: String): Boolean =
        name.isNotBlank() && !name.contains('/') && !name.contains('\\') && name != ".." && name != "."
}

/** Editing of a generated pad before it is filled into the bank: loop edges, slices and regeneration. */
object SampleEdits {
    /** Clamps a loop to the pad's frames and requires start < end. */
    fun setLoop(pad: GeneratedPad, startFrame: Int, endFrame: Int): GeneratedPad {
        val frames = pad.frames.coerceAtLeast(1)
        val s = startFrame.coerceIn(0, frames - 1)
        val e = endFrame.coerceIn(s + 1, frames)
        return pad.copy(loopStart = s, loopEnd = e)
    }

    /** Moves one loop edge ([edge] 0 = start, 1 = end), clamped by [Waveform.moveLoop]. */
    fun moveLoopEdge(pad: GeneratedPad, edge: Int, frame: Int): GeneratedPad {
        val frames = pad.frames.coerceAtLeast(1)
        val cur = when {
            pad.loopStart != null && pad.loopEnd != null && pad.loopStart < pad.loopEnd -> intArrayOf(pad.loopStart, pad.loopEnd)
            else -> intArrayOf(0, frames)
        }
        val out = Waveform.moveLoop(cur, edge, frame, frames) ?: return pad
        return pad.copy(loopStart = out[0], loopEnd = out[1])
    }

    fun clearLoop(pad: GeneratedPad): GeneratedPad = pad.copy(loopStart = null, loopEnd = null)

    /** Even slice starts for [count] slices: 0, 65536/count, 2*65536/count, ... (first point is 0). */
    fun evenSlices(count: Int): List<Int> {
        require(count in Stage3.SLICE_COUNTS) { "slices: поддерживается 4/8/16, запрошено $count" }
        return (0 until count).map { it * 65536 / count }
    }

    /** Sets the slice count on a pad (4/8/16) and resets custom points to the even grid. */
    fun setSliceCount(pad: GeneratedPad, count: Int): GeneratedPad {
        if (count <= 0) return pad.copy(slices = emptyList())
        return pad.copy(slices = evenSlices(count))
    }

    fun clearSlices(pad: GeneratedPad): GeneratedPad = pad.copy(slices = emptyList())

    /** Moves slice point [index] (1..n-1) to fraction [fraction] of 65536 with neighbour clamping. */
    fun moveSlice(pad: GeneratedPad, index: Int, fraction: Int): GeneratedPad {
        val cuts = pad.cutArray ?: return pad
        val frames = pad.frames.coerceAtLeast(1)
        val next = Waveform.moveCut(cuts, index, fraction.toDouble(), frames) ?: return pad
        return pad.copy(slices = next.toList())
    }

    /** Adds a slice point at [fraction] (duplicates/too-close points are refused, like the web editor). */
    fun addSlice(pad: GeneratedPad, fraction: Int): GeneratedPad {
        val cur = pad.cutArray
        val frames = pad.frames.coerceAtLeast(1)
        val next = Waveform.addCut(cur, fraction.toDouble(), frames) ?: return pad
        return pad.copy(slices = next.toList())
    }

    fun removeSlice(pad: GeneratedPad, index: Int): GeneratedPad {
        val cur = pad.cutArray ?: return pad
        val next = Waveform.removeCut(cur, index) ?: return pad.copy(slices = emptyList())
        return pad.copy(slices = next.toList())
    }

    /** Frame ranges [start..end) of every slice of [pad] (empty when there are no slices). */
    fun sliceRanges(pad: GeneratedPad): List<IntRange> {
        val cuts = pad.cutArray ?: return emptyList()
        val n = pad.frames
        if (n <= 0) return emptyList()
        val out = ArrayList<IntRange>(cuts.size)
        for (i in cuts.indices) {
            val a = (cuts[i].toLong() * n / 65536).toInt().coerceIn(0, n)
            val b = if (i + 1 < cuts.size) (cuts[i + 1].toLong() * n / 65536).toInt().coerceIn(0, n) else n
            out += a until max(a, b)
        }
        return out
    }

    /** Decoded PCM of one slice for audition (null when the slice index is out of range or the WAV is gone). */
    fun slicePcm(pad: GeneratedPad, sliceIndex: Int, inbox: File?): IntArray? {
        val ranges = sliceRanges(pad)
        val range = ranges.getOrNull(sliceIndex) ?: return null
        val pcm = pcmOf(pad, inbox) ?: return null
        val a = range.first.coerceIn(0, pcm.size)
        val b = (range.last + 1).coerceIn(a, pcm.size)
        return pcm.copyOfRange(a, b)
    }

    fun pcmOf(pad: GeneratedPad, inbox: File?): IntArray? {
        val dir = inbox ?: return null
        val f = File(dir, pad.file)
        if (!f.isFile) return null
        val w = runCatching { Bank.readWav(f.readBytes()) }.getOrNull() ?: return null
        return IntArray(w.x.size) { i -> kotlin.math.round(w.x[i] * 32768.0).toInt().coerceIn(-32768, 32767) }
    }

    /**
     * «Перегенерировать слот с тем же seed»: runs the generator again with the pad's model, category,
     * prompt, tags and seed and writes a new WAV. For tinygroove the same seed + params reproduce the
     * same sound, so the loop/slices stay valid and are carried over when the frame count matches.
     */
    suspend fun regenerate(
        pad: GeneratedPad,
        sampleGenerator: SampleGenerator?,
        textureGenerator: TextureGenerator?,
        outDir: File,
        durationMs: Int = 1000,
    ): GeneratedPad {
        val (bytes, rate, frames) = when (pad.model) {
            Stage3.MODEL_TEXTURE -> {
                val gen = textureGenerator ?: throw IllegalStateException("Генератор текстур TinyAudio-MF недоступен")
                val res = gen.generate(TextureGenerateRequest(prompt = pad.prompt.ifBlank { pad.name }, seed = pad.seed))
                if (!res.ok || res.samples.isEmpty()) throw IllegalStateException(res.error?.take(300) ?: "генератор вернул пустой звук")
                val trimmed = TinyAudioPost.trimOneShot(res.samples, res.sampleRate, durationMs)
                val p = SampleWav.postProcess(trimmed, res.sampleRate) ?: throw IllegalStateException("генератор вернул тишину")
                Triple(p.wavBytes, p.rate, p.frames)
            }
            else -> {
                val gen = sampleGenerator ?: throw IllegalStateException("Генератор сэмплов tinygroove недоступен")
                val parsed = TinyGroovePromptParser.parse(pad.prompt, pad.category)
                val req = if (parsed != null) SampleGenerateRequest(parsed.category, parsed.tags, parsed.decay, parsed.brightness, parsed.pitch, pad.seed)
                else SampleGenerateRequest(pad.category, pad.tags, seed = pad.seed)
                val res = gen.generate(req)
                if (!res.ok || res.samples.isEmpty()) throw IllegalStateException(res.error?.take(300) ?: "генератор вернул пустой звук")
                val p = SampleWav.postProcess(res.samples, res.sampleRate) ?: throw IllegalStateException("генератор вернул тишину")
                Triple(p.wavBytes, p.rate, p.frames)
            }
        }
        if (!outDir.isDirectory && !outDir.mkdirs()) throw IllegalStateException("Samples inbox недоступен: ${outDir.path}")
        val seedPart = if (pad.seed < 0) "m${-pad.seed}" else pad.seed.toString()
        val base = if (pad.model == Stage3.MODEL_TEXTURE) "txt_${slug(pad.prompt.ifBlank { pad.category })}_$seedPart" else "tg_${pad.category}_$seedPart"
        val file = SampleWav.writeNewWav(outDir, base, bytes)
        val sameShape = frames == pad.frames
        return pad.copy(
            file = file.name,
            rate = rate,
            frames = frames,
            loopStart = if (sameShape) pad.loopStart else null,
            loopEnd = if (sameShape) pad.loopEnd else null,
            slices = if (sameShape) pad.slices else emptyList(),
            createdAt = System.currentTimeMillis(),
        )
    }

    private fun slug(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).trim('_').ifBlank { "sample" }
}

/** One entry of the pack write diff shown before commit. */
data class PackDiffEntry(val slot: Int, val action: String, val oldName: String?, val newName: String?) {
    fun text(): String = when (action) {
        "replace" -> "слот $slot: «${oldName ?: "—"}» → «${newName ?: "—"}» (замена)"
        "remove" -> "слот $slot: «${oldName ?: "—"}» удаляется"
        "append" -> "новый слот: «${newName ?: "—"}» (дописать)"
        else -> "слот $slot: $oldName → $newName"
    }
}

/** Explicit pack diff: «N из N готово» plus the per-slot effect of each policy. */
data class PackDiff(
    val policy: PackPolicy,
    val entries: List<PackDiffEntry>,
    val packCount: Int,
    val added: Int,
    val replaced: Int,
    val removed: Int,
    val kept: Int,
) {
    fun text(): String = buildString {
        append("Политика: ${PackPlanner.policyLabel(policy)} · сэмплов в паке: $packCount · ")
        append("добавится $added, заменится $replaced, удалится $removed, без изменений $kept")
        if (entries.isNotEmpty()) {
            append('\n')
            for (e in entries) append("  • ").append(e.text()).append('\n')
        }
    }
}

/** Pack write policy (already implemented in [BankPackPolicy]) + the pre-commit diff. */
object PackPlanner {
    fun policyLabel(p: PackPolicy): String = when (p) {
        PackPolicy.APPEND -> "Дописать в конец"
        PackPolicy.REPLACE_SELECTED -> "Заменить выбранные ячейки"
        PackPolicy.REPLACE_ALL -> "Заменить весь банк этим паком"
    }

    /**
     * Computes what applying [pack] to [draft] with [policy] would do, without changing the draft.
     * Mirrors [BankPackPolicy.apply]: APPEND appends; REPLACE_SELECTED replaces the sorted selected
     * cells and appends leftovers; REPLACE_ALL removes every existing slot and writes the pack.
     */
    fun diff(draft: BankDraft, pack: List<GeneratedPad>, policy: PackPolicy, selected: Collection<Int> = emptyList()): PackDiff {
        val entries = ArrayList<PackDiffEntry>()
        val total = draft.slots.size
        when (policy) {
            PackPolicy.APPEND -> {
                pack.forEachIndexed { i, p -> entries += PackDiffEntry(total + i, "append", null, p.name) }
                return PackDiff(policy, entries, pack.size, added = pack.size, replaced = 0, removed = 0, kept = 0)
            }
            PackPolicy.REPLACE_SELECTED -> {
                val idxs = selected.distinct().sorted().filter { it in draft.slots.indices }
                var replaced = 0
                idxs.forEachIndexed { i, slot ->
                    if (i < pack.size) {
                        entries += PackDiffEntry(slot, "replace", draft.slots[slot].name, pack[i].name)
                        replaced++
                    }
                }
                var added = 0
                if (pack.size > idxs.size) {
                    pack.drop(idxs.size).forEachIndexed { i, p ->
                        entries += PackDiffEntry(total + i, "append", null, p.name)
                        added++
                    }
                }
                return PackDiff(policy, entries, pack.size, added = added, replaced = replaced, removed = 0, kept = total - idxs.size.coerceAtMost(pack.size))
            }
            PackPolicy.REPLACE_ALL -> {
                draft.slots.forEachIndexed { i, s -> entries += PackDiffEntry(i, "remove", s.name, null) }
                pack.forEachIndexed { i, p -> entries += PackDiffEntry(i, "replace", if (i < total) draft.slots[i].name else null, p.name) }
                return PackDiff(policy, entries, pack.size, added = 0, replaced = pack.size, removed = total, kept = 0)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Persistent generation queue (stage 3C)
// ---------------------------------------------------------------------------------------------

enum class QueueStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

/** One slot of the background generation queue. Holds no PCM: only the request and the result path. */
@Serializable
data class QueueItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val category: String,
    val model: String = Stage3.MODEL_TINYGROOVE,
    val prompt: String = "",
    val tags: List<String> = emptyList(),
    val seed: Long = 0,
    val decay: Float? = null,
    val brightness: Float? = null,
    val pitch: Float? = null,
    val durationMs: Int = 1000,
    val status: QueueStatus = QueueStatus.QUEUED,
    val error: String? = null,
    val padId: String? = null,
    val file: String? = null,
    val frames: Int = 0,
    val attempts: Int = 0,
)

@Serializable
data class QueueState(
    val items: List<QueueItem> = emptyList(),
    val paused: Boolean = false,
    val startedAt: Long = 0,
    val updatedAt: Long = 0,
) {
    val total: Int get() = items.size
    val done: Int get() = items.count { it.status == QueueStatus.DONE }
    val failed: Int get() = items.count { it.status == QueueStatus.FAILED }
    val cancelled: Int get() = items.count { it.status == QueueStatus.CANCELLED }
    val pending: Int get() = items.count { it.status == QueueStatus.QUEUED || it.status == QueueStatus.RUNNING }
    val finished: Boolean get() = pending == 0

    /** «N из N готово» report requested by the roadmap. */
    fun report(): String = "Готово: $done из $total" +
        (if (failed > 0) ", ошибок: $failed" else "") +
        (if (cancelled > 0) ", отменено: $cancelled" else "") +
        (if (pending > 0) ", в очереди: $pending" else "") +
        (if (paused) " (пауза)" else "")
}

/**
 * Background generation queue with persisted state:
 *  - pause()/resume() between slots (a running slot finishes, then the queue waits);
 *  - cancel() cancels every still queued slot;
 *  - on reload after an app restart a RUNNING item goes back to QUEUED (resume), so «свернул/перезапустил
 *    → продолжить» works;
 *  - one slot is generated at a time and only its WAV is kept, never its PCM (memory-safe for 32 pads).
 */
class GenerationQueue(
    private val stateFile: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pausePollMs: Long = 40,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val lock = Any()
    private var _state: QueueState = loadFromDisk().let { recovered(it) }

    val state: QueueState get() = synchronized(lock) { _state }

    private fun loadFromDisk(): QueueState = if (stateFile.isFile) {
        runCatching { json.decodeFromString<QueueState>(stateFile.readText()) }.getOrElse { QueueState() }
    } else QueueState()

    /** A RUNNING item found on disk was interrupted by an app kill: put it back to QUEUED for resume. */
    private fun recovered(s: QueueState): QueueState = s.copy(
        items = s.items.map { if (it.status == QueueStatus.RUNNING) it.copy(status = QueueStatus.QUEUED) else it },
        updatedAt = if (s.items.any { it.status == QueueStatus.RUNNING }) clock() else s.updatedAt,
    )

    private fun save() {
        synchronized(lock) {
            stateFile.parentFile?.mkdirs()
            val tmp = File(stateFile.parentFile, stateFile.name + ".tmp")
            tmp.writeText(json.encodeToString(_state))
            try {
                Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Throwable) {
                Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    /** Loads the persisted queue (recovering interrupted items) and saves the recovered state. */
    fun load(): QueueState {
        synchronized(lock) {
            _state = recovered(loadFromDisk())
            save()
            return _state
        }
    }

    fun enqueue(items: List<QueueItem>): QueueState {
        synchronized(lock) {
            val queued = items.map { it.copy(status = QueueStatus.QUEUED, error = null) }
            _state = _state.copy(items = _state.items + queued, startedAt = clock(), updatedAt = clock())
            save()
            return _state
        }
    }

    /** Replaces the whole queue with [items] (new pack). */
    fun reset(items: List<QueueItem>): QueueState {
        synchronized(lock) {
            _state = QueueState(items = items.map { it.copy(status = QueueStatus.QUEUED, error = null) }, paused = false, startedAt = clock(), updatedAt = clock())
            save()
            return _state
        }
    }

    fun pause(): QueueState {
        synchronized(lock) { _state = _state.copy(paused = true, updatedAt = clock()); save(); return _state }
    }

    fun resumeQueue(): QueueState {
        synchronized(lock) { _state = _state.copy(paused = false, updatedAt = clock()); save(); return _state }
    }

    /** Cancels every queued slot (the slot currently generating finishes and keeps its result). */
    fun cancel(): QueueState {
        synchronized(lock) {
            _state = _state.copy(
                items = _state.items.map { if (it.status == QueueStatus.QUEUED) it.copy(status = QueueStatus.CANCELLED) else it },
                updatedAt = clock(),
            )
            save()
            return _state
        }
    }

    fun clearFinished(): QueueState {
        synchronized(lock) {
            _state = _state.copy(items = _state.items.filter { it.status == QueueStatus.QUEUED || it.status == QueueStatus.RUNNING }, updatedAt = clock())
            save()
            return _state
        }
    }

    private fun update(id: String, f: (QueueItem) -> QueueItem) {
        synchronized(lock) {
            _state = _state.copy(items = _state.items.map { if (it.id == id) f(it) else it }, updatedAt = clock())
            save()
        }
    }

    /**
     * Runs every QUEUED slot in order, one at a time. Calls [onPad] after each successful slot (the
     * app/library stores it), [onProgress] with (done, total, current item). Pauses between slots
     * while [pause] is on; [cancel] turns remaining queued slots into CANCELLED before they start.
     */
    suspend fun run(
        sampleGenerator: SampleGenerator?,
        textureGenerator: TextureGenerator? = null,
        outDir: File,
        onProgress: (done: Int, total: Int, current: QueueItem) -> Unit = { _, _, _ -> },
        onPad: (GeneratedPad) -> Unit = {},
    ): QueueState {
        if (!outDir.isDirectory && !outDir.mkdirs()) throw IllegalStateException("Samples inbox недоступен: ${outDir.path}")
        while (true) {
            // Pause between slots: wait until resumed or all queued slots are cancelled.
            while (state.paused && state.pending > 0) delay(pausePollMs)
            val next = state.items.firstOrNull { it.status == QueueStatus.QUEUED } ?: break
            if (state.paused) break
            update(next.id) { it.copy(status = QueueStatus.RUNNING, attempts = it.attempts + 1, error = null) }
            onProgress(state.done, state.total, next)
            try {
                val pad = generateOne(next, sampleGenerator, textureGenerator, outDir)
                update(next.id) { it.copy(status = QueueStatus.DONE, padId = pad.id, file = pad.file, frames = pad.frames, error = null) }
                runCatching { onPad(pad) }
            } catch (e: CancellationException) {
                update(next.id) { it.copy(status = QueueStatus.QUEUED) }
                throw e
            } catch (e: Throwable) {
                update(next.id) { it.copy(status = QueueStatus.FAILED, error = (e.message ?: e::class.simpleName ?: "ошибка").take(300)) }
            }
            onProgress(state.done, state.total, next)
        }
        return state
    }

    private suspend fun generateOne(
        item: QueueItem,
        sampleGenerator: SampleGenerator?,
        textureGenerator: TextureGenerator?,
        outDir: File,
    ): GeneratedPad {
        if (item.model == Stage3.MODEL_TEXTURE) {
            val gen = textureGenerator ?: throw IllegalStateException("Генератор текстур TinyAudio-MF недоступен (модель не скачана или не подключена)")
            val res = gen.generate(TextureGenerateRequest(prompt = item.prompt.ifBlank { item.name }, seed = item.seed))
            if (!res.ok || res.samples.isEmpty()) throw IllegalStateException(res.error?.take(300) ?: "генератор вернул пустой звук")
            val trimmed = TinyAudioPost.trimOneShot(res.samples, res.sampleRate, item.durationMs)
            val p = SampleWav.postProcess(trimmed, res.sampleRate) ?: throw IllegalStateException("генератор вернул тишину")
            val base = "txt_${item.category}_${seedPart(item.seed)}"
            val file = SampleWav.writeNewWav(outDir, base, p.wavBytes)
            return GeneratedPad(
                name = item.name, category = item.category, model = item.model, prompt = item.prompt,
                tags = item.tags, seed = item.seed, file = file.name, rate = p.rate, frames = p.frames,
                createdAt = clock(),
            )
        }
        val gen = sampleGenerator ?: throw IllegalStateException("Генератор сэмплов tinygroove недоступен (модель не скачана или не подключена)")
        val req = SampleGenerateRequest(
            category = item.category, tags = item.tags, decay = item.decay, brightness = item.brightness,
            pitch = item.pitch, seed = item.seed,
        )
        val res = gen.generate(req)
        if (!res.ok || res.samples.isEmpty()) throw IllegalStateException(res.error?.take(300) ?: "генератор вернул пустой звук")
        val p = SampleWav.postProcess(res.samples, res.sampleRate) ?: throw IllegalStateException("генератор вернул пустой/бессмысленный звук")
        val base = "tg_${item.category}_${seedPart(item.seed)}"
        val file = SampleWav.writeNewWav(outDir, base, p.wavBytes)
        return GeneratedPad(
            name = item.name, category = item.category, model = item.model, prompt = item.prompt,
            tags = item.tags, seed = item.seed, file = file.name, rate = p.rate, frames = p.frames,
            createdAt = clock(),
        )
    }

    private fun seedPart(seed: Long): String = if (seed < 0) "m${-seed}" else seed.toString()

    companion object {
        /** Builds a queue of [count] drum slots cycling through [categories], each with its own derived seed. */
        fun drumItems(count: Int, categories: List<String> = TinyGrooveCatalog.CATEGORIES, baseSeed: Long = 0): List<QueueItem> {
            val cats = categories.filter { it in TinyGrooveCatalog.CATEGORIES }.ifEmpty { TinyGrooveCatalog.CATEGORIES }
            return (0 until count.coerceIn(1, Stage3.MAX_PACK_SLOTS)).map { i ->
                val cat = cats[i % cats.size]
                QueueItem(id = "q$i", name = "${cat}_${i + 1}", category = cat, model = Stage3.MODEL_TINYGROOVE, seed = baseSeed + i)
            }
        }
    }
}
