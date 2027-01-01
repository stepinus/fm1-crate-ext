package fm1.core

/**
 * How a generated/accumulated sample pack is applied to the current bank draft.
 * Pure policy logic lives in [BankPackPolicy]; the UI renders the labels and asks for confirmation.
 */
enum class PackPolicy {
    /** Append every pack WAV as new own slots at the end of the bank. */
    APPEND,
    /** Replace the marked cells (draft slot indices, ascending) with pack WAVs; leftovers are appended. */
    REPLACE_SELECTED,
    /** Replace the whole bank with the pack (every previous slot, factory included, is removed). */
    REPLACE_ALL,
}

/** One slot's user-facing facts (seconds / kHz / KB / BPM) computed from the draft slot + build item. */
data class BankSlotFacts(
    val seconds: Double, val rateHz: Int, val bytes: Int, val bpm: Int?, val frames: Int,
)

/** UI-facing summary of a built draft: limits, sizes, chosen rate, diff and warnings. No PCM kept. */
data class BankDraftSummary(
    val userCount: Int,
    val factoryCount: Int,
    val slotCount: Int,
    val dataBytes: Int,
    val freeBytes: Int,
    val chosenRate: Int,
    val changed: Boolean,
    val tooLong: String? = null,
    val diff: BankDraftDiff = BankDraftDiff(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
    val warnings: List<String> = emptyList(),
)

/** Pure helpers for the bank draft UI: warnings, summary line, cell labels and slot facts. */
object BankDraftUi {
    /** Warnings the plan would carry for [draft] (also merged into [BankDraftEditor.planFromDraft]). */
    fun warnings(draft: BankDraft, diff: BankDraftDiff = diffOf(draft)): List<String> {
        val warns = ArrayList<String>()
        if (diff.moved.isNotEmpty() || diff.removed.isNotEmpty())
            warns.add("слоты перенумеровываются: номера user 0..N изменятся для сдвинутых слотов (перестановка/удаление меняет нумерацию)")
        for (r in diff.replaced) {
            if (r.wasFactory) warns.add("factory-слот '${r.oldName}' заменён на '${r.newName}': factory-сэмпл потерян безвозвратно, слот становится своим")
            if (r.wasWavetable) warns.add("wavetable-слот '${r.oldName}' заменён обычным сэмплом '${r.newName}'")
        }
        for (rm in diff.removed) if (rm.factory)
            warns.add("удаляется factory-слот '${rm.name}': его нельзя восстановить из банка (только перепрошивка/пересборка с эталона)")
        for (s in draft.slots) {
            if (s.kind == BankDraftSlot.Kind.NEW && s.rate == null && s.srcRate != null && s.srcRate != 22050)
                warns.add("источник ${s.srcRate} Hz (${s.name}): нужный rate выберет build (AUTO 22050→16000→11025)")
        }
        return warns
    }

    /** «Своих N/32 · factory M · данные X КБ · свободно Y КБ · rate …». */
    fun summaryLine(s: BankDraftSummary): String {
        val rate = if (s.chosenRate > 0) "${s.chosenRate} Гц" else "auto"
        return "Своих ${s.userCount}/${Bank.BANK_N} · factory ${s.factoryCount} · данные ${s.dataBytes / 1024} КБ · " +
            "свободно ${s.freeBytes / 1024} КБ · rate $rate"
    }

    /** Short label of a slot: `user N`, `factory` or `table U N` (wavetable occupies a user cell). */
    fun slotLabel(slot: BankDraftSlot, userIndex: Int): String = when {
        slot.isFactory -> "factory"
        slot.isWavetable -> "table U $userIndex"
        else -> "user $userIndex"
    }

    /** Seconds / kHz / bytes / BPM facts of a built slot item. */
    fun facts(item: Bank.BankItem): BankSlotFacts {
        val rate = item.rate ?: Bank.WT_RATE
        val frames = if (item.adpcm.isNotEmpty()) item.n else (item.samples?.size ?: item.n)
        val bytes = if (Bank.isWt(item)) item.adpcm.size else Bank.sampleBytes(frames, item.cuts?.size ?: 0)
        val seconds = if (rate > 0) frames.toDouble() / rate else 0.0
        val bpm = if (item.bars > 0 && seconds > 0.0) ((item.bars * 4 * 60.0) / seconds).toInt() else null
        return BankSlotFacts(seconds, rate, bytes, bpm, frames)
    }
}

/** Turns a built candidate into the lightweight summary kept in UI state. */
fun BankDraftBuild.toSummary(draft: BankDraft): BankDraftSummary = BankDraftSummary(
    userCount = userCount,
    factoryCount = factoryCount,
    slotCount = slotCount,
    dataBytes = dataBytes,
    freeBytes = freeBytes,
    chosenRate = chosenRate,
    changed = changed,
    tooLong = tooLong,
    diff = diff,
    warnings = BankDraftUi.warnings(draft, diff),
)

/**
 * Applies a pack of staged WAV file names to [draft] according to [policy]. Pure draft logic: the
 * editor validates limits/WAV headers and returns a new immutable draft; nothing touches the device.
 */
object BankPackPolicy {
    fun apply(
        editor: BankDraftEditor,
        draft: BankDraft,
        files: List<String>,
        policy: PackPolicy,
        selected: Collection<Int> = emptyList(),
        rate: Int = 0,
    ): BankDraft {
        if (files.isEmpty()) throw Bank.BankError("пак пуст: сначала сгенерируй или добавь сэмплы")
        return when (policy) {
            PackPolicy.APPEND -> editor.addFiles(draft, files, rate = rate)
            PackPolicy.REPLACE_SELECTED -> {
                val idxs = selected.distinct().sorted()
                if (idxs.isEmpty())
                    throw Bank.BankError("не выбрано ни одной ячейки: отметь ячейки (чекбоксы) для замены сэмплами пака")
                for (i in idxs) if (i !in draft.slots.indices)
                    throw Bank.BankError("ячейка $i вне диапазона 0..${draft.slots.size - 1}")
                var d = draft
                var i = 0
                while (i < idxs.size && i < files.size) {
                    d = editor.replaceSlot(d, idxs[i], files[i], allowFactoryReplace = true)
                    i++
                }
                if (files.size > idxs.size) d = editor.addFiles(d, files.drop(idxs.size), rate = rate)
                d
            }
            PackPolicy.REPLACE_ALL -> {
                val empty = BankDraft(draft.base, emptyList())
                editor.addFiles(empty, files, rate = rate)
            }
        }
    }
}