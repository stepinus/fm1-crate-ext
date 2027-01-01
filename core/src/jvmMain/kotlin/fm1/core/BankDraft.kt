package fm1.core

import fm1.core.Bank.BankError
import fm1.core.Bank.BankItem
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

private val slotUidSeq = AtomicLong(0L)

/** Unique stable id for slots not tied to a base-bank index (appended NEW/RAW slots; preserved by copy). */
private fun nextSlotUid(): Long = slotUidSeq.incrementAndGet()

/** Base bank snapshot a [BankDraft] was loaded from (header identity + full read image). */
data class BankBase(
    val count: Int,
    val crc: Long,
    val dataLen: Int,
    val image: ByteArray?,
    val items: List<BankItem> = emptyList(),
) {
    override fun equals(other: Any?): Boolean = other is BankBase && count == other.count && crc == other.crc &&
        dataLen == other.dataLen && (image === other.image || (image != null && other.image != null && image.contentEquals(other.image)))

    override fun hashCode(): Int = 31 * (31 * (31 * count + crc.hashCode()) + dataLen) + (image?.contentHashCode() ?: 0)
}

/**
 * One slot of a bank draft. [KEPT] slots keep the original audio of the base bank byte-for-byte
 * (only header metadata can be patched); [NEW] slots take audio from a staged WAV file; [RAW]
 * slots carry a ready [BankItem] (factory set, breaks, wavetables) whose encoded bytes
 * (adpcm/ckb/n/flags/rate/root/bars/loop/cuts) are kept byte-for-byte on build.
 *
 * `origIndex` is the slot index in the base bank for slots derived from an existing slot (kept or
 * replaced) and null for newly appended slots. `original` is the base [BankItem] (also kept for a
 * replaced slot so the diff can report what was overwritten).
 */
data class BankDraftSlot(
    val kind: Kind,
    val origIndex: Int? = null,
    val original: BankItem? = null,
    val file: String? = null,
    val name: String,
    val root: Int = 60,
    val bars: Int = 0,
    val loop: IntArray? = null,
    val rate: Int? = null,
    val cuts: IntArray? = null,
    val flags: Int = 0,
    val srcRate: Int? = null,
    val srcChannels: Int? = null,
    val srcBits: Int? = null,
    val srcFrames: Long? = null,
    val srcBytes: Long? = null,
    val raw: BankItem? = null,
    /**
     * Stable slot id preserved by [BankDraftSlot.copy] (patchSlot/replaceSlot) so UI/kit references survive
     * edits; base-bank slots use [origIndex] in [identity], appended slots use this unique uid.
     */
    val uid: Long = nextSlotUid(),
    /** True when the user set the root explicitly (patchSlot(root != null)); auto root->53 only when false. */
    val rootSet: Boolean = false,
) {
    enum class Kind { KEPT, NEW, RAW }

    val isFactory: Boolean get() = (flags and Bank.E_FACTORY) != 0
    val isWavetable: Boolean get() = (flags and Bank.E_WT) != 0
    val isOwn: Boolean get() = !isFactory

    /** Stable identity across draft copies/moves: base-bank index for KEPT/RAW, unique uid for appended slots. */
    val identity: String get() = if (origIndex != null) "orig:$origIndex" else "uid:$uid"

    override fun equals(other: Any?): Boolean = other is BankDraftSlot && kind == other.kind && origIndex == other.origIndex &&
        original === other.original && file == other.file && name == other.name && root == other.root &&
        bars == other.bars && loopEq(loop, other.loop) && rate == other.rate && cutsEq(cuts, other.cuts) &&
        flags == other.flags && srcRate == other.srcRate && srcFrames == other.srcFrames && raw === other.raw

    override fun hashCode(): Int = 31 * (31 * name.hashCode() + root) + bars
}

/** Mutable-free bank draft: base snapshot + ordered slots (user + factory/wavetable as read). */
data class BankDraft(
    val base: BankBase,
    val slots: List<BankDraftSlot>,
    /**
     * Global quality default for NEW slots (null = auto: the highest of [Bank.AUTO] that fits).
     * Per-slot [BankDraftSlot.rate] overrides it; `setDefaultRate(rate != 0)` clears those overrides so
     * the whole pack switches at once (the official page's global rate select).
     */
    val defaultRate: Int? = null,
) {
    val userCount: Int get() = slots.count { it.isOwn }
    val factoryCount: Int get() = slots.count { it.isFactory }
    val changed: Boolean get() = !diffOf(this).isEmpty
}

// ---- draft diff ----

data class DraftAdded(val index: Int, val name: String, val file: String)
data class DraftReplaced(val index: Int, val oldName: String, val newName: String, val file: String, val wasFactory: Boolean, val wasWavetable: Boolean)
data class DraftRemoved(val origIndex: Int, val name: String, val factory: Boolean)
data class DraftMoved(val from: Int, val to: Int, val name: String, val factory: Boolean)
data class DraftChanged(val index: Int, val name: String, val fields: List<String>)

data class BankDraftDiff(
    val added: List<DraftAdded>,
    val replaced: List<DraftReplaced>,
    val removed: List<DraftRemoved>,
    val moved: List<DraftMoved>,
    val changed: List<DraftChanged>,
) {
    val reordered: Boolean get() = moved.isNotEmpty()
    val isEmpty: Boolean get() = added.isEmpty() && replaced.isEmpty() && removed.isEmpty() && moved.isEmpty() && changed.isEmpty()
}

/** Candidate summary returned by [BankDraftEditor.buildCandidate] (nothing is written to the device). */
data class BankDraftBuild(
    val items: List<BankItem>,
    val userCount: Int,
    val factoryCount: Int,
    val slotCount: Int,
    val maxUser: Int = Bank.BANK_N,
    val maxFactory: Int = Bank.NFENT,
    val dataBytes: Int,
    val freeBytes: Int,
    val chosenRate: Int,
    val changed: Boolean,
    val diff: BankDraftDiff,
    val image: ByteArray? = null,
    val tooLong: String? = null,
)

/** Plan created by [BankSession.planFromDraft]: one-time plan_id + diff/warnings/preview summary. */
data class BankDraftPlan(
    val planId: String,
    val json: String,
    val operation: String,
    val target: String,
    val samples: Int,
    val userSamples: Int,
    val factorySamples: Int,
    val dataBytes: Int,
    val freeBytes: Int,
    val chosenRate: Int,
    val changed: Boolean,
    val entries: List<String>,
    val diff: BankDraftDiff,
    val warnings: List<String>,
)

internal fun loopEq(a: IntArray?, b: IntArray?): Boolean {
    val x = a?.takeIf { it.isNotEmpty() }
    val y = b?.takeIf { it.isNotEmpty() }
    if (x == null || y == null) return x == null && y == null
    return x.contentEquals(y)
}

internal fun cutsEq(a: IntArray?, b: IntArray?): Boolean = loopEq(a, b)

/** Computes the slot-level diff of [draft] against its base bank (added/replaced/removed/moved/changed). */
fun diffOf(draft: BankDraft): BankDraftDiff {
    val added = ArrayList<DraftAdded>()
    val replaced = ArrayList<DraftReplaced>()
    val moved = ArrayList<DraftMoved>()
    val changed = ArrayList<DraftChanged>()
    val referenced = HashSet<Int>()
    for ((idx, s) in draft.slots.withIndex()) {
        val oi = s.origIndex
        if (oi == null) {
            // A RAW slot never came from the base bank. A NEW slot that still carries the item it replaced
            // (a RAW factory/break slot replaced from a pack file) is reported as a replacement.
            if (s.kind == BankDraftSlot.Kind.NEW && s.original != null) {
                val origin = s.original
                replaced.add(
                    DraftReplaced(
                        idx, origin.name, s.name, s.file ?: "",
                        Bank.isFactory(origin), Bank.isWt(origin),
                    )
                )
            } else {
                added.add(DraftAdded(idx, s.name, s.file ?: ""))
            }
            continue
        }
        referenced.add(oi)
        val orig = s.original ?: draft.base.items.getOrNull(oi)
        if (oi != idx) moved.add(DraftMoved(oi, idx, s.name, orig != null && Bank.isFactory(orig)))
        if (s.kind == BankDraftSlot.Kind.NEW) {
            replaced.add(
                DraftReplaced(
                    idx, orig?.name ?: "?", s.name, s.file ?: "",
                    orig != null && Bank.isFactory(orig), orig != null && Bank.isWt(orig),
                )
            )
        } else if (orig != null) {
            val fields = ArrayList<String>()
            if (Bank.cleanName(s.name) != orig.name) fields.add("name")
            if (s.root != orig.root) fields.add("root")
            if (s.bars != orig.bars) fields.add("bars")
            if (!loopEq(s.loop, orig.loop)) fields.add("loop")
            if (!cutsEq(s.cuts, orig.cuts)) fields.add("cuts")
            if (s.rate != orig.rate) fields.add("rate")
            if (fields.isNotEmpty()) changed.add(DraftChanged(idx, s.name, fields))
        }
    }
    val removed = draft.base.items.indices.filter { it !in referenced }
        .map { DraftRemoved(it, draft.base.items[it].name, Bank.isFactory(draft.base.items[it])) }
    return BankDraftDiff(added, replaced, removed, moved, changed)
}

/**
 * Core editor for the LOOM-8 32-slot sample bank. Works on an immutable [BankDraft] and never touches
 * the device except [load] (readBank) and [planFromDraft] / commit through [BankSession].
 */
class BankDraftEditor(private val session: BankSession) {

    /** Reads the whole bank and returns a draft with every slot KEPT as-is (plus base identity). */
    suspend fun load(): BankDraft {
        val r = session.client.readBank()
        val h = r.header
        val base = BankBase(h?.count ?: 0, h?.crc ?: 0L, r.dataLen, r.image, r.items)
        val slots = r.items.mapIndexed { i, it ->
            BankDraftSlot(
                kind = BankDraftSlot.Kind.KEPT,
                origIndex = i,
                original = it,
                name = it.name,
                root = it.root,
                bars = it.bars,
                loop = it.loop,
                rate = it.rate,
                cuts = it.cuts,
                flags = it.flags,
                rootSet = true,
            )
        }
        return BankDraft(base, slots)
    }

    /** Result of [addFilesFitting]/[addWavetablesFitting]: new draft + added files + per-file errors (limit/invalid). */
    data class BatchAdd(val draft: BankDraft, val added: List<String>, val errors: List<String>)

    /**
     * Appends as many staged WAV files as fit into the 32 own slots; files that do not fit or fail
     * validation are reported per file in [BatchAdd.errors] instead of failing the whole batch silently.
     */
    fun addFilesFitting(draft: BankDraft, files: List<String>, names: List<String> = emptyList(), rate: Int = 0): BatchAdd {
        var d = draft
        val added = ArrayList<String>()
        val errors = ArrayList<String>()
        for ((i, f) in files.withIndex()) {
            val nm = names.getOrNull(i)
            try {
                d = if (nm != null) addFiles(d, listOf(f), names = listOf(nm), rate = rate)
                else addFiles(d, listOf(f), rate = rate)
                added.add(f)
            } catch (e: BankError) {
                errors.add("$f: ${e.message ?: "не добавлен"}")
            }
        }
        return BatchAdd(d, added, errors)
    }

    /** Wavetable counterpart of [addFilesFitting]: adds what fits and reports per-file errors. */
    fun addWavetablesFitting(draft: BankDraft, files: List<String>, names: List<String> = emptyList()): BatchAdd {
        var d = draft
        val added = ArrayList<String>()
        val errors = ArrayList<String>()
        for ((i, f) in files.withIndex()) {
            val nm = names.getOrNull(i)
            try {
                d = if (nm != null) addWavetables(d, listOf(f), names = listOf(nm))
                else addWavetables(d, listOf(f))
                added.add(f)
            } catch (e: BankError) {
                errors.add("$f: ${e.message ?: "не добавлен"}")
            }
        }
        return BatchAdd(d, added, errors)
    }

    /** Appends staged WAV files as NEW slots (metadata/limits validated; PCM is decoded only on build/plan). */
    fun addFiles(draft: BankDraft, files: List<String>, names: List<String> = emptyList(), rate: Int = 0): BankDraft {
        if (files.isEmpty()) throw BankError("список файлов пуст: нечего добавлять")
        if (rate != 0 && rate !in Bank.RATES.toList())
            throw BankError("rate must be 0 (auto: ${Bank.AUTO.joinToString("/")}) or one of ${Bank.RATES.joinToString("/")}")
        val ownNow = draft.userCount
        if (ownNow + files.size > Bank.BANK_N)
            throw BankError(
                "лимит слотов: в банке $ownNow своих слотов, добавляется ${files.size} — превышен максимум ${Bank.BANK_N} своих слотов " +
                    "(32 user + ${Bank.NFENT} factory); сначала удалите ненужные слоты"
            )
        val newSlots = files.mapIndexed { i, f ->
            val m = session.stagedMeta(f)
            val nm = Bank.cleanName(names.getOrElse(i) { f.substringBeforeLast('.') })
            BankDraftSlot(
                kind = BankDraftSlot.Kind.NEW,
                origIndex = null,
                original = null,
                file = f,
                name = nm,
                root = Bank.noteFromName(nm),
                rootSet = false,
                bars = 0,
                loop = null,
                rate = if (rate == 0) null else rate,
                cuts = null,
                flags = 0,
                srcRate = m.rate,
                srcChannels = m.channels,
                srcBits = m.bits,
                srcFrames = m.frames,
                srcBytes = m.sizeBytes,
            )
        }
        return draft.copy(slots = draft.slots + newSlots)
    }

    /** Appends ready items (factory set, breaks, wavetables) as RAW slots; encoded bytes are kept as-is. */
    fun addRawItems(draft: BankDraft, items: List<BankItem>, files: List<String>? = null): BankDraft {
        if (items.isEmpty()) return draft
        val ownAdd = items.count { !Bank.isFactory(it) }
        if (draft.userCount + ownAdd > Bank.BANK_N)
            throw BankError(
                "лимит слотов: в банке ${draft.userCount} своих слотов, добавляется $ownAdd — превышен максимум ${Bank.BANK_N} своих слотов " +
                    "(32 user + ${Bank.NFENT} factory); сначала удалите ненужные слоты"
            )
        val facAdd = items.count { Bank.isFactory(it) }
        if (draft.factoryCount + facAdd > Bank.NFENT)
            throw BankError("лимит factory-слотов: ${draft.factoryCount + facAdd} при максимуме ${Bank.NFENT}")
        if (draft.slots.size + items.size > Bank.NENT)
            throw BankError("лимит слотов банка: ${draft.slots.size + items.size} при максимуме ${Bank.NENT}")
        val newSlots = items.mapIndexed { i, it ->
            BankDraftSlot(
                kind = BankDraftSlot.Kind.RAW,
                origIndex = null,
                original = null,
                file = files?.getOrNull(i),
                name = it.name,
                root = it.root,
                bars = it.bars,
                loop = it.loop,
                rate = it.rate,
                cuts = it.cuts,
                flags = it.flags,
                raw = it,
                rootSet = true,
            )
        }
        return draft.copy(slots = draft.slots + newSlots)
    }

    /** Adds the factory set's items missing from the draft (by name among E_FACTORY slots), as RAW slots. */
    fun addFactory(draft: BankDraft, factory: List<BankItem>): BankDraft {
        val missing = factory.filter { f ->
            draft.slots.none { it.isFactory && it.name == f.name }
        }
        return addRawItems(draft, missing)
    }

    /** Removes every factory (E_FACTORY) slot from the draft (official «Leave out LOOM-8's sounds»). */
    fun removeFactory(draft: BankDraft): BankDraft =
        draft.copy(slots = draft.slots.filterNot { it.isFactory })

    /** Adds break RAW slots whose names are not in the draft yet (official «Add the breaks»). */
    fun addBreaks(draft: BankDraft, breaks: List<BankItem>): BankDraft {
        val missing = breaks.filter { b -> draft.slots.none { it.name == b.name } }
        return addRawItems(draft, missing, missing.map { "${it.name}.wav" })
    }

    /** Removes the break slots by name (official breaksButton «Leave out the breaks»). */
    fun removeBreaks(draft: BankDraft, breaks: List<BankItem>): BankDraft {
        val names = breaks.map { it.name }.toSet()
        return draft.copy(slots = draft.slots.filterNot { it.name in names && !it.isFactory })
    }

    /**
     * Adds staged WAV files as wavetable RAW slots (E_WT, 16 frames x 128 int8 via [Bank.wavetableOf]);
     * each occupies a user slot like the official page's «Add wavetables».
     */
    fun addWavetables(draft: BankDraft, files: List<String>, names: List<String> = emptyList()): BankDraft {
        if (files.isEmpty()) throw BankError("список файлов пуст: нечего добавлять")
        if (draft.userCount + files.size > Bank.BANK_N)
            throw BankError(
                "лимит слотов: в банке ${draft.userCount} своих слотов, добавляется ${files.size} — превышен максимум ${Bank.BANK_N} своих слотов"
            )
        val items = files.mapIndexed { i, f ->
            val clean = Bank.cleanName(
                names.getOrElse(i) { f.substringBeforeLast('.').replace(Regex("^\\d+[ _]"), "") }
            )
            val raw = session.stagedWavetable(f)
            Bank.BankItem(
                name = clean, n = raw.size, root = 60, loop = null, bars = 0,
                rate = Bank.WT_RATE, flags = Bank.E_WT, ckb = ByteArray(0), adpcm = raw,
            )
        }
        return addRawItems(draft, items, files)
    }

    /** Resets the draft back to the base bank snapshot (official «Discard changes» on the snapshot); no device I/O. */
    fun reset(draft: BankDraft): BankDraft = draftFromBase(draft.base, draft.defaultRate)

    /**
     * Global quality for NEW slots (official page select: Auto / 32000 / 22050 / 16000 / 11025).
     * `rate = 0` is Auto (null); a concrete rate is applied to every NEW slot at once by clearing
     * per-slot overrides (`BankDraftSlot.rate = null`), so imported and generated pads follow it;
     * per-slot quality in the editor still overrides it afterwards.
     */
    fun setDefaultRate(draft: BankDraft, rate: Int): BankDraft {
        val r: Int? = when {
            rate == 0 -> null
            rate in Bank.RATES.toList() -> rate
            else -> throw BankError("rate must be 0 (auto: ${Bank.AUTO.joinToString("/")}) or one of ${Bank.RATES.joinToString("/")}")
        }
        val slots = draft.slots.map { s ->
            if (s.kind == BankDraftSlot.Kind.NEW && s.rate != null) s.copy(rate = null) else s
        }
        return draft.copy(slots = slots, defaultRate = r)
    }

    /**
     * Frames of a NEW slot in its own coordinate system after a global/per-slot target rate:
     * source WAV frames when no target differs, otherwise the resampled length (Bank.lengthAt for
     * source resampling in build/atRate). KEPT/RAW return their post-resample frames.
     */
    fun slotFrames(s: BankDraftSlot, defaultRate: Int? = null): Int {
        if (s.kind == BankDraftSlot.Kind.NEW) {
            val srcFrames = (s.srcFrames ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val srcRate = s.srcRate ?: 0
            val target = s.rate ?: defaultRate ?: 0
            return if (srcRate > 0 && target > 0 && target != srcRate) Bank.lengthAt(srcFrames, srcRate, target) else srcFrames
        }
        val o = when (s.kind) {
            BankDraftSlot.Kind.KEPT -> s.original
            BankDraftSlot.Kind.RAW -> s.raw
            else -> null
        }
        val srcFrames = if (o == null) 0 else if (o.adpcm.isNotEmpty()) o.n else (o.samples?.size ?: o.n)
        val rate = s.rate ?: o?.rate
        return if (o?.rate != null && rate != null && rate != o.rate) Bank.resampledLength(srcFrames, o.rate, rate) else srcFrames
    }

    private fun draftFromBase(base: BankBase, defaultRate: Int? = null): BankDraft {
        val slots = base.items.mapIndexed { i, it ->
            BankDraftSlot(
                kind = BankDraftSlot.Kind.KEPT,
                origIndex = i,
                original = it,
                name = it.name,
                root = it.root,
                bars = it.bars,
                loop = it.loop,
                rate = it.rate,
                cuts = it.cuts,
                flags = it.flags,
                rootSet = true,
            )
        }
        return BankDraft(base, slots, defaultRate = defaultRate)
    }

    /**
     * Replaces slot [index] with a staged WAV (NEW slot, keeps position). Name/root/bars default to the
     * old slot; loop/cuts default to the WAV's own loop / none. Factory replacement is refused unless
     * [allowFactoryReplace]=true (permanently loses the factory sample); wavetable replacement is refused.
     */
    fun replaceSlot(
        draft: BankDraft, index: Int, file: String,
        name: String? = null, root: Int? = null, bars: Int? = null,
        loop: IntArray? = null, rate: Int? = null, cuts: IntArray? = null,
        allowFactoryReplace: Boolean = false,
    ): BankDraft {
        val old = slotAt(draft, index)
        val orig = old.original ?: old.raw
        if (orig != null && (old.kind == BankDraftSlot.Kind.KEPT || old.kind == BankDraftSlot.Kind.RAW)) {
            if (Bank.isWt(orig)) throw BankError("слот $index — wavetable (флаги 0x02): замена wavetable не поддерживается")
            if (Bank.isFactory(orig) && !allowFactoryReplace)
                throw BankError("слот $index — factory-слот '${orig.name}': его замена безвозвратно теряет factory-сэмпл; передайте allowFactoryReplace=true если пользователь сознательно согласен")
        }
        val m = session.stagedMeta(file)
        val nm = newName(name ?: old.name, file)
        val rt = root ?: old.root
        if (rt !in 0..127) throw BankError("root note must be 0..127")
        val b = bars ?: old.bars
        if (b !in 0..Bank.BARS_MAX) throw BankError("bars must be 0..${Bank.BARS_MAX}")
        val r = normalizeNewRate(rate)
        if (old.isFactory) {
            // replacing a factory slot turns it into an own slot
            if (draft.userCount + 1 > Bank.BANK_N)
                throw BankError("лимит слотов: замена factory-слота сделает своим ${draft.userCount + 1}-й слот при максимуме ${Bank.BANK_N}")
        }
        validateLoop(loop, m.frames)
        validateCuts(cuts, null)
        val slot = BankDraftSlot(
            kind = BankDraftSlot.Kind.NEW,
            origIndex = old.origIndex,
            original = old.original ?: old.raw,
            file = file,
            name = nm,
            root = rt,
            bars = b,
            loop = loop?.takeIf { it.isNotEmpty() },
            rate = r,
            cuts = cuts?.takeIf { it.isNotEmpty() },
            flags = 0,
            srcRate = m.rate,
            srcChannels = m.channels,
            srcBits = m.bits,
            srcFrames = m.frames,
            srcBytes = m.sizeBytes,
            uid = old.uid,
            rootSet = root != null,
        )
        val out = draft.slots.toMutableList()
        out[index] = slot
        return draft.copy(slots = out)
    }

    /** Removes the slot at [index]; all following slots shift down (renumbered on build). */
    fun removeSlot(draft: BankDraft, index: Int): BankDraft {
        slotAt(draft, index)
        return draft.copy(slots = draft.slots.filterIndexed { i, _ -> i != index })
    }

    /** Moves the slot at [from] to position [to]; every slot between is renumbered. */
    fun moveSlot(draft: BankDraft, from: Int, to: Int): BankDraft {
        slotAt(draft, from)
        if (to !in draft.slots.indices) throw BankError("куда перемещать: slot $to вне диапазона 0..${draft.slots.size - 1}")
        val out = draft.slots.toMutableList()
        val s = out.removeAt(from)
        out.add(to, s)
        return draft.copy(slots = out)
    }

    /**
     * Patches header metadata of a slot without replacing its audio. For KEPT slots only the header
     * changes (audio data is preserved byte-for-byte). `null` arguments keep the current value;
     * `loop = IntArray(0)` / `cuts = IntArray(0)` clear loop/slices; `rate = 0` means auto for NEW
     * slots (keeps the original rate for KEPT slots).
     */
    fun patchSlot(
        draft: BankDraft, index: Int,
        name: String? = null, root: Int? = null, bars: Int? = null,
        loop: IntArray? = null, rate: Int? = null, cuts: IntArray? = null,
    ): BankDraft {
        val s = slotAt(draft, index)
        val orig = s.original ?: s.raw
        val isWtSlot = (s.kind == BankDraftSlot.Kind.KEPT || s.kind == BankDraftSlot.Kind.RAW) && orig != null && Bank.isWt(orig)
        if (isWtSlot && (root != null || bars != null || loop != null || rate != null || cuts != null))
            throw BankError("wavetable-слот '${s.name}': можно менять только имя")
        var nm = s.name
        if (name != null) {
            nm = Bank.cleanName(name)
        }
        var rt = s.root
        var rootExplicit = s.rootSet
        if (root != null) {
            if (root !in 0..127) throw BankError("root note must be 0..127")
            rt = root
            rootExplicit = true
        }
        var b = s.bars
        if (bars != null) {
            if (bars !in 0..Bank.BARS_MAX) throw BankError("bars must be 0..${Bank.BARS_MAX}")
            b = bars
        }
        // Upstream: auto root->53 (LOOP_ROOT) applies ONLY to a NEW slot that starts looping (bars>0) and only
        // when the user has not set the root explicitly; bars back to 0 restores the name-derived default.
        if (s.kind == BankDraftSlot.Kind.NEW && root == null && !rootExplicit && bars != null) {
            if (bars > 0) rt = Bank.LOOP_ROOT
            else if (bars == 0) rt = Bank.noteFromName(nm)
        }
        var r = s.rate
        if (rate != null) {
            r = if (s.kind == BankDraftSlot.Kind.KEPT || s.kind == BankDraftSlot.Kind.RAW) {
                if (rate == 0) orig?.rate ?: s.rate
                else {
                    if (rate !in 4000..48000) throw BankError("rate must be 4000..48000 for a kept slot, got $rate")
                    rate
                }
            } else normalizeNewRate(rate)
        }
        var lp = s.loop
        if (loop == null && lp != null && lp.size == 2 && s.kind != BankDraftSlot.Kind.NEW) {
            // Rate patched without an explicit loop: the draft loop lives in the current (old) rate's
            // samples, so rescale it to the resulting length instead of validating stale coordinates.
            val curRate = s.rate ?: when (s.kind) {
                BankDraftSlot.Kind.KEPT -> orig?.rate
                BankDraftSlot.Kind.RAW -> s.raw?.rate
                BankDraftSlot.Kind.NEW -> null
            }
            if (curRate != null && r != null && r != curRate) {
                val len = when (s.kind) {
                    BankDraftSlot.Kind.KEPT -> keptFrames(orig, r)
                    BankDraftSlot.Kind.RAW -> keptFrames(s.raw, r)
                    BankDraftSlot.Kind.NEW -> null
                }
                val lo = (lp[0].toLong() * r / curRate).toInt()
                val hi = (lp[1].toLong() * r / curRate).coerceAtMost(len ?: Long.MAX_VALUE).toInt()
                lp = intArrayOf(lo, hi)
            }
        }
        if (loop != null) {
            val maxFrames = when (s.kind) {
                BankDraftSlot.Kind.KEPT -> keptFrames(orig, r)
                BankDraftSlot.Kind.RAW -> keptFrames(s.raw, r)
                BankDraftSlot.Kind.NEW -> s.srcFrames
            }
            validateLoop(loop, maxFrames)
            // Keep IntArray(0) as the explicit "clear loop" marker (null means "leave unchanged").
            lp = loop
        }
        var c = s.cuts
        if (cuts != null) {
            val knownFrames = when (s.kind) {
                BankDraftSlot.Kind.KEPT -> keptFrames(orig, r)
                BankDraftSlot.Kind.RAW -> keptFrames(s.raw, r)
                BankDraftSlot.Kind.NEW -> null
            }
            validateCuts(cuts, knownFrames)
            c = cuts.takeIf { it.isNotEmpty() }
        }
        val out = draft.slots.toMutableList()
        out[index] = s.copy(name = nm, root = rt, bars = b, loop = lp, rate = r, cuts = c, rootSet = rootExplicit)
        return draft.copy(slots = out)
    }

    /** Frames of a KEPT/RAW item after patching its rate (same resampling as [keptItem]/[rawItem]). */
    private fun keptFrames(o: BankItem?, targetRate: Int?): Long? {
        if (o == null) return null
        val srcFrames = if (o.adpcm.isNotEmpty()) o.n else (o.samples?.size ?: o.n)
        val oldRate = o.rate
        return if (oldRate != null && targetRate != null && targetRate != oldRate)
            Bank.resampledLength(srcFrames, oldRate, targetRate).toLong()
        else srcFrames.toLong()
    }

    /** Builds the candidate [BankItem] list and a full summary (limits, sizes, changed, tooLong). No device I/O. */
    fun buildCandidate(draft: BankDraft): BankDraftBuild {
        val diff = diffOf(draft)
        val own = draft.userCount
        val fac = draft.factoryCount
        if (own > Bank.BANK_N)
            throw BankError(
                "лимит слотов: ${own} своих слотов при максимуме ${Bank.BANK_N} (32 user + ${Bank.NFENT} factory); удалите ненужные слоты"
            )
        if (fac > Bank.NFENT)
            throw BankError("лимит factory-слотов: $fac при максимуме ${Bank.NFENT}")
        if (draft.slots.isEmpty()) {
            return BankDraftBuild(
                items = emptyList(), userCount = 0, factoryCount = 0, slotCount = 0,
                dataBytes = 0, freeBytes = Bank.BANK_MAX_DATA, chosenRate = 0,
                changed = !diff.isEmpty, diff = diff, image = null, tooLong = null,
            )
        }
        val items = draft.slots.map { slotToItem(it) }
        // Global default quality applies to NEW slots without a per-slot override. When no NEW slot
        // follows the default, pass null so the official AUTO ladder (22050→16000→11025) stays in charge.
        val useDefault = draft.defaultRate != null && draft.slots.any { it.kind == BankDraftSlot.Kind.NEW && it.rate == null }
        val forced = if (useDefault) draft.defaultRate else null
        val built = try {
            Bank.build(items, forced)
        } catch (e: Bank.TooLong) {
            val fallbackRate = forced ?: Bank.AUTO.last()
            val est = estimateBytes(items, fallbackRate)
            return BankDraftBuild(
                items = items, userCount = own, factoryCount = fac, slotCount = items.size,
                dataBytes = est, freeBytes = max(0, Bank.freeBytes(est)), chosenRate = fallbackRate,
                changed = !diff.isEmpty, diff = diff, image = null, tooLong = e.message ?: "too long",
            )
        } catch (e: BankError) {
            val msg = e.message ?: "invalid bank"
            throw BankError(
                when {
                    msg.contains("1..32") || msg.contains("samples in the bank") ->
                        "лимит слотов: ${own} своих слотов при максимуме ${Bank.BANK_N} (32 user + ${Bank.NFENT} factory) — $msg"
                    else -> msg
                }
            )
        }
        val dataLen = built.img.size - Bank.BANK_HDR
        // Materialize NEW items at the chosen rate so the returned items carry their final PCM (n/samples/loop)
        // for UI facts and for mkPlan (which then builds the identical image from them).
        val finalItems = items.map { it0 ->
            if (it0.adpcm.isNotEmpty() || it0.samples != null) it0
            else {
                val rr = it0.rate ?: built.chose
                val ar = Bank.atRate(it0.x ?: DoubleArray(0), it0.xRate, it0.loop, rr)
                it0.copy(samples = ar.s, loop = ar.loop, rate = rr, n = ar.s.size)
            }
        }
        return BankDraftBuild(
            items = finalItems, userCount = own, factoryCount = fac, slotCount = items.size,
            dataBytes = dataLen, freeBytes = Bank.freeBytes(dataLen), chosenRate = built.chose,
            changed = !diff.isEmpty, diff = diff, image = built.img, tooLong = null,
        )
    }

    /**
     * Builds a one-time bank plan from [draft] (nothing is written until commit(planId, confirm=true)).
     * Refuses when the draft does not differ from the bank, when the bank changed since [load], when
     * the candidate is too long or exceeds 32 own / 13 factory slots.
     */
    suspend fun planFromDraft(draft: BankDraft, message: String? = null): BankDraftPlan {
        val build = buildCandidate(draft)
        if (build.tooLong != null) throw BankError(build.tooLong)
        if (!build.changed) throw BankError("драфт не отличается от банка на FM-1 — нечего записывать")
        val cur = session.currentBaseInfo()
        if (cur.first != draft.base.count || cur.second != draft.base.crc || cur.third != draft.base.dataLen)
            throw BankError(
                "банк на FM-1 изменился с момента загрузки драфта — перечитайте банк заново " +
                    "(драфт построен на ${draft.base.count} слотах, crc 0x${draft.base.crc.toString(16)}, ${draft.base.dataLen} B; " +
                    "сейчас на FM-1: ${cur.first} слотов, crc 0x${cur.second.toString(16)}, ${cur.third} B)"
            )
        val d = build.diff
        val warns = BankDraftUi.warnings(draft, d).toMutableList()
        if (d.added.isNotEmpty() && draft.userCount > Bank.BANK_N) throw BankError("лимит слотов: ${draft.userCount} > ${Bank.BANK_N}")
        val p = session.mkPlan(
            op = "draft",
            target = if (d.added.isEmpty() && d.replaced.isEmpty()) "${d.removed.size + d.moved.size} slots" else "${d.added.size + d.replaced.size} new",
            candidate = build.items,
            rate = build.chosenRate,
            warn0 = warns,
            base = BankSession.Base(emptyList(), draft.base.count, draft.base.crc, draft.base.dataLen),
        )
        val msg = message ?: "План из драфта готов: ${p.count} слотов (своих ${p.own}/${Bank.BANK_N}, factory ${p.factory}), " +
            "данные ${p.dataLen / 1024} КБ, свободно ${p.freeBytes / 1024} КБ. Банк пересобирается целиком; на устройство ничего не записано. " +
            "fm1_bank_commit(plan_id, confirm=true) — только с согласия пользователя."
        val json = buildJsonObject {
            val base = p.let { session.planJson(it, msg) }
            // Merge the plan JSON with the draft diff so the UI has everything in one payload.
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(base) as kotlinx.serialization.json.JsonObject
            for ((k, v) in obj) put(k, v)
            put("changed", true)
            put("diff", buildJsonObject {
                put("added", buildJsonArray { for (a in d.added) add(buildJsonObject {
                    put("index", a.index); put("name", a.name); put("file", a.file)
                }) })
                put("replaced", buildJsonArray { for (r in d.replaced) add(buildJsonObject {
                    put("index", r.index); put("old_name", r.oldName); put("new_name", r.newName); put("file", r.file)
                    put("was_factory", r.wasFactory); put("was_wavetable", r.wasWavetable)
                }) })
                put("removed", buildJsonArray { for (r in d.removed) add(buildJsonObject {
                    put("slot", r.origIndex); put("name", r.name); put("factory", r.factory)
                }) })
                put("moved", buildJsonArray { for (m in d.moved) add(buildJsonObject {
                    put("from", m.from); put("to", m.to); put("name", m.name); put("factory", m.factory)
                }) })
                put("changed", buildJsonArray { for (c in d.changed) add(buildJsonObject {
                    put("index", c.index); put("name", c.name)
                    put("fields", buildJsonArray { for (f in c.fields) add(JsonPrimitive(f)) })
                }) })
                put("reordered", d.reordered)
            })
        }.toString()
        return BankDraftPlan(
            planId = p.id, json = json, operation = p.op, target = p.target,
            samples = p.count, userSamples = p.own, factorySamples = p.factory,
            dataBytes = p.dataLen, freeBytes = p.freeBytes, chosenRate = p.chosenRate,
            changed = true, entries = p.entries, diff = d, warnings = p.warnings,
        )
    }

    // ---- internal helpers ----

    private fun slotAt(draft: BankDraft, index: Int): BankDraftSlot {
        if (index !in draft.slots.indices)
            throw BankError("slot $index вне диапазона 0..${draft.slots.size - 1}")
        return draft.slots[index]
    }

    private fun newName(raw: String?, file: String): String {
        val nm = Bank.cleanName(raw?.takeIf { it.isNotBlank() } ?: file.substringBeforeLast('.'))
        return nm
    }

    private fun normalizeNewRate(rate: Int?): Int? = when {
        rate == null || rate == 0 -> null
        rate in Bank.RATES.toList() -> rate
        else -> throw BankError("rate must be 0 (auto: ${Bank.AUTO.joinToString("/")}) or one of ${Bank.RATES.joinToString("/")}")
    }

    private fun validateLoop(loop: IntArray?, maxFrames: Long?) {
        if (loop == null || loop.isEmpty()) return
        if (loop.size != 2) throw BankError("loop must be [start, end] in samples")
        val ls = loop[0]
        val le = loop[1]
        if (ls < 0 || ls >= le) throw BankError("loop $ls..$le is not a valid range")
        if (maxFrames != null && le > maxFrames) throw BankError("loop $ls..$le is outside 0..$maxFrames samples")
    }

    private fun validateCuts(cuts: IntArray?, knownFrames: Long?) {
        if (cuts == null || cuts.isEmpty()) return
        if (cuts.size < 2 || cuts.size > Bank.CUT_MAX)
            throw BankError("slices: 2..${Bank.CUT_MAX} points required, got ${cuts.size}")
        if (cuts[0] != 0) throw BankError("slices must start with 0")
        if (cuts.any { it !in 0..65535 }) throw BankError("slice points must be 0..65535")
        if (knownFrames != null && !Bank.cutsValid(cuts, knownFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
            throw BankError("slices: a slice is too short or not valid for $knownFrames samples")
    }

    private fun slotToItem(s: BankDraftSlot): BankItem = when (s.kind) {
        BankDraftSlot.Kind.KEPT -> keptItem(s)
        BankDraftSlot.Kind.NEW -> session.buildDraftItem(
            file = s.file ?: throw BankError("NEW slot '${s.name}' has no staged file"),
            name = s.name, root = s.root, bars = s.bars,
            loop = s.loop, cuts = s.cuts, rate = s.rate,
            defaultRoot = -1, defaultBars = 0,
        )
        BankDraftSlot.Kind.RAW -> rawItem(s)
    }

    private fun keptItem(s: BankDraftSlot): BankItem {
        val o = s.original ?: throw BankError("KEPT slot '${s.name}' has no original item")
        if (Bank.isWt(o)) {
            // Wavetable: only the name lives in the header (root/bars/loop/rate are fixed by the format).
            return o.copy(name = Bank.cleanName(s.name), flags = o.flags)
        }
        return metadataItem(s, o)
    }

    private fun rawItem(s: BankDraftSlot): BankItem {
        val o = s.raw ?: throw BankError("RAW slot '${s.name}' has no item")
        if (Bank.isWt(o)) return o.copy(name = Bank.cleanName(s.name), flags = o.flags)
        return metadataItem(s, o)
    }

    /**
     * Header-patched copy of a KEPT/RAW item (audio preserved byte-for-byte unless the rate really changes).
     * Loop semantics: `s.loop == null` leaves the item's loop alone (rescaled for a resampled item),
     * `s.loop` empty clears it, a 2-element array sets it.
     */
    private fun metadataItem(s: BankDraftSlot, o: BankItem): BankItem {
        val nm = Bank.cleanName(s.name)
        if (s.root !in 0..127) throw BankError("root note must be 0..127")
        if (s.bars !in 0..Bank.BARS_MAX) throw BankError("bars must be 0..${Bank.BARS_MAX}")
        val r = s.rate ?: o.rate
        if (r == null || r < 4000 || r > 48000) throw BankError("${nm}: $r Hz (4000..48000)")
        val loopIn = s.loop
        val clearLoop = loopIn != null && loopIn.isEmpty()
        val wantLoop = loopIn?.takeIf { it.isNotEmpty() }
        val c = s.cuts?.takeIf { it.isNotEmpty() }
        if (o.rate != null && r != o.rate) {
            // Real quality change: decode IMA ADPCM, resample to the new rate, encode again (atRateKept).
            val q = Bank.atRateKept(o, r)
            val len = q.samples?.size ?: 0
            if (wantLoop != null && (wantLoop.size != 2 || wantLoop[0] < 0 || wantLoop[0] >= wantLoop[1] || wantLoop[1] > len))
                throw BankError("${nm}: loop ${wantLoop[0]}..${wantLoop[1]} is not a valid range in $len samples")
            if (c != null && !Bank.cutsValid(c, len))
                throw BankError("${nm}: slices are not valid for $len samples after resampling to $r Hz")
            val lp = when {
                clearLoop -> null
                wantLoop != null -> wantLoop
                else -> q.loop
            }
            return q.copy(name = nm, root = s.root, bars = s.bars, loop = lp, cuts = c, flags = o.flags)
        }
        if (c != null && !Bank.cutsValid(c, o.n))
            throw BankError("${nm}: slices are not valid for ${o.n} samples (2..${Bank.CUT_MAX} points, first 0, each >= ${Bank.CUT_MIN} samples)")
        if (wantLoop != null && (wantLoop.size != 2 || wantLoop[0] < 0 || wantLoop[0] >= wantLoop[1] || wantLoop[1] > o.n))
            throw BankError("${nm}: loop ${wantLoop[0]}..${wantLoop[1]} is not a valid range in ${o.n} samples")
        val lp = when {
            clearLoop -> null
            wantLoop != null -> wantLoop
            else -> o.loop
        }
        return o.copy(name = nm, root = s.root, bars = s.bars, loop = lp, rate = r, cuts = c, flags = o.flags)
    }

    private fun estimateBytes(items: List<BankItem>, rate: Int = Bank.AUTO.last()): Int {
        val r = rate
        return items.sumOf { it0 ->
            val len = when {
                Bank.isWt(it0) -> it0.adpcm.size
                it0.adpcm.isNotEmpty() -> it0.n
                it0.samples != null -> it0.samples.size
                else -> Bank.lengthAt(it0.x?.size ?: 0, it0.xRate, it0.rate ?: r)
            }
            Bank.sampleBytes(len, it0.cuts?.size ?: 0)
        }
    }
}