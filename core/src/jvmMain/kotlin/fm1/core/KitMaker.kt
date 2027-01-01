package fm1.core

/** A kit editor failure shown to the user (lost sample, wrong slot, image refused by putError). */
class KitError(message: String) : Exception(message)

/**
 * What one of the 11 black keys plays in the kit being built (the page's keysFrom()):
 * a drum model, a fixed factory sample number 0..nfact-1 (13 factory + 4 breaks rows), a user sample
 * (identified by the stable [BankDraftSlot.identity] of a non-factory, non-wavetable bank entry, so
 * patchSlot copies/renames/renumbering keep pointing at the same sample) or a
 * sample that is no longer in the bank (lost — must be picked again before saving).
 */
data class KitKeyChoice(
    val kind: Kind,
    val model: Int = -1,
    val factory: Int = -1,
    /**
     * Stable identity of the picked user sample ([BankDraftSlot.identity]): base-bank origIndex or the
     * slot's unique uid, matched against the current draft slots (copy/patch/rename safe — no object ref).
     */
    val slotId: String? = null,
    /** The sample number a lost key referred to (shown in the error). */
    val lost: Int = -1,
) {
    enum class Kind { MODEL, FACTORY, USER, LOST }

    companion object {
        fun model(m: Int) = KitKeyChoice(Kind.MODEL, model = m)
        fun factory(s: Int) = KitKeyChoice(Kind.FACTORY, factory = s)
        fun user(slot: BankDraftSlot) = KitKeyChoice(Kind.USER, slotId = slot.identity)
        fun userSlotId(slotId: String) = KitKeyChoice(Kind.USER, slotId = slotId)
        fun lost(s: Int) = KitKeyChoice(Kind.LOST, lost = s)
    }
}

/**
 * Kit sample-number mapping and image building, ported from app/web/samples/kit.js + the page's kitImage():
 * the sample knob's number is the factory rows first (0..nfact-1), then user samples 17+index in the bank's
 * order with wavetables left out (userIndex: nfact + own.indexOf(it)); a kit's key that was NOT changed keeps
 * its sample number updated when the list moves around it, a changed key is written with setModel/setSample.
 */
object KitMaker {

    /** Draft slot indices that hold a firmware user sample slot, in bank order (factory and wavetable slots excluded). */
    fun ownSlots(slots: List<BankDraftSlot>): List<Int> =
        slots.indices.filter { !slots[it].isFactory && !slots[it].isWavetable }

    /** Sample knob number (nfact + own position) for the slot [slotIndex] of [slots], or -1 if it is not a user sample. */
    fun sampleNumber(layout: KitLayout, slots: List<BankDraftSlot>, slotIndex: Int): Int {
        val pos = ownSlots(slots).indexOf(slotIndex)
        return if (pos < 0) -1 else layout.nfact + pos
    }

    /** Sample knob number for the picked slot identity, or -1 when it is gone / no longer a user sample. */
    fun sampleNumber(layout: KitLayout, slots: List<BankDraftSlot>, slotId: String?): Int {
        if (slotId == null) return -1
        val pos = ownSlots(slots).indexOfFirst { slots[it].identity == slotId }
        return if (pos < 0) -1 else layout.nfact + pos
    }

    /** Sample knob number for a picked slot value (matched by stable identity, so copies still match). */
    fun sampleNumber(layout: KitLayout, slots: List<BankDraftSlot>, userSlot: BankDraftSlot?): Int =
        sampleNumber(layout, slots, userSlot?.identity)

    /** UI list of pickable own samples: (draft slot index, sample knob number nfact + position). */
    fun ownSampleChoices(layout: KitLayout, slots: List<BankDraftSlot>): List<Pair<Int, Int>> =
        ownSlots(slots).mapIndexed { pos, slot -> slot to (layout.nfact + pos) }

    /** Reads the 11 keys of [image] as choices against [slots] (kit.js keyOf + keysFrom). */
    fun keysFrom(layout: KitLayout, image: KitImage, slots: List<BankDraftSlot>): List<KitKeyChoice> {
        val own = ownSlots(slots)
        return (0 until layout.keyCount).map { k ->
            val v = image.keyOf(k)
            if (v.model != layout.sampleModel) {
                KitKeyChoice.model(v.model)
            } else {
                val s = v.k.firstOrNull() ?: 0
                if (s < layout.nfact) KitKeyChoice.factory(s)
                else {
                    val pos = s - layout.nfact
                    val slot = own.getOrNull(pos)
                    if (slot == null) KitKeyChoice.lost(s) else KitKeyChoice.user(slots[slot])
                }
            }
        }
    }

    /** Printable ASCII, at most name_len - 1 chars (kit.js setName cleaning). */
    fun cleanName(layout: KitLayout, name: String): String =
        name.filter { it.code in 0x20..0x7e }.take(layout.nameLen - 1)

    /**
     * Builds the kit image from the base, the name and the 11 key choices (the page's kitImage()):
     * a changed key becomes its model or sample; an unchanged user sample key only updates its sample
     * number to the slot's current position in the (possibly re-ordered) draft [slots].
     */
    fun kitImage(
        layout: KitLayout,
        base: KitImage,
        name: String,
        keys: List<KitKeyChoice>,
        changed: Set<Int>,
        slots: List<BankDraftSlot>,
    ): KitImage {
        if (keys.size != layout.keyCount)
            throw KitError("кит: нужно ${layout.keyCount} клавиш, выбрано ${keys.size}")
        val own = ownSlots(slots)
        var img = base.withName(name.ifEmpty { "My kit" })
        keys.forEachIndexed { k, ch ->
            val label = layout.keys.getOrElse(k) { "key ${k + 1}" }
            val s: Int
            when (ch.kind) {
                KitKeyChoice.Kind.LOST ->
                    throw KitError("Чёрная клавиша ${k + 1} ($label): сэмпла ${ch.lost} нет в текущем банке — выбери для неё другой звук.")
                KitKeyChoice.Kind.MODEL -> {
                    if (ch.model !in layout.models.indices)
                        throw KitError("Чёрная клавиша ${k + 1} ($label): модель ${ch.model} вне списка 0..${layout.models.lastIndex}")
                    s = -1
                }
                KitKeyChoice.Kind.FACTORY -> {
                    if (ch.factory !in 0 until layout.nfact)
                        throw KitError("Чёрная клавиша ${k + 1} ($label): factory-сэмпл ${ch.factory} вне 0..${layout.nfact - 1}")
                    s = ch.factory
                }
                KitKeyChoice.Kind.USER -> {
                    val pos = own.indexOfFirst { slots[it].identity == ch.slotId }
                    if (pos < 0)
                        throw KitError("Чёрная клавиша ${k + 1} ($label): выбранного сэмпла больше нет в банке — выбери другой звук.")
                    s = layout.nfact + pos
                }
            }
            img = when {
                k in changed && ch.kind == KitKeyChoice.Kind.MODEL -> img.withKeyModel(k, ch.model)
                k in changed -> img.withKeySample(k, s)
                ch.kind == KitKeyChoice.Kind.USER -> img.withKeySampleNumber(k, s)
                else -> img
            }
        }
        return img
    }
}

/** Result of [KitSaver.save]: the sent image, PUT rc, the KIT_GET readback and whether the bank was committed first. */
data class KitSaveResult(
    val image: KitImage,
    val rc: Int,
    val readback: KitImage?,
    val bankCommitted: Boolean,
)

/**
 * The whole «Save kit» flow: the kit image is built from the draft's final order and validated first
 * ([KitMaker.kitImage] + [KitImage.putError]); only if it is valid is the changed bank committed
 * (plan + commit through the caller's [commitBank]), then KIT_PUT sends the image and KIT_GET reads the
 * slot back (the page's kitImage → putKit → getKit order, with the bank commit between validation and
 * PUT so a validation error never writes the bank). No device logic here: the lambdas are wired to
 * BankSession/KitClient in the app and to fakes in the tests, so the order is checked directly.
 */
class KitSaver(
    private val layout: KitLayout,
    private val commitBank: suspend () -> Unit,
    private val put: suspend (Int, KitImage) -> Int,
    private val readback: suspend (Int) -> KitImage? = { null },
) {
    suspend fun save(
        base: KitImage,
        name: String,
        keys: List<KitKeyChoice>,
        changed: Set<Int>,
        slots: List<BankDraftSlot>,
        slot: Int,
        hasBankChanges: Boolean,
    ): KitSaveResult {
        if (slot !in 0 until KitLayout.USER_KITS)
            throw KitError("Слот кита $slot вне K1..K8 (0..${KitLayout.USER_KITS - 1})")
        // Build and validate first: a lost sample / bad key / invalid image must not commit the bank.
        val image = KitMaker.kitImage(layout, base, name, keys, changed, slots)
        image.putError()?.let { throw KitError("Kit не готов к отправке: $it") }
        if (hasBankChanges) commitBank()
        val rc = put(slot, image)
        val back = if (rc == 0) readback(slot) else null
        return KitSaveResult(image, rc, back, hasBankChanges)
    }
}
