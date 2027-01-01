package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int

/** One drum model of the kit editor (kitdata.json models[]: name, knob labels, default knobs/knobs 5..8). */
data class KitModel(
    val name: String,
    val knobs: List<String>,
    val def: List<Int>,
    val def2: List<Int>,
)

/** Offsets of the per-key block (DP_* in app/dsp/synth.h, written by app/ui.c kit_pack into kitdata.json). */
data class KitDp(
    val model: Int,
    val k1: Int,
    val random: Int,
    val pan: Int,
    val volume: Int,
    val mode: Int,
    val decay: Int,
)

/** A factory kit shipped in kitdata.json (LOOM-8's 11 kits: Loom … Twill), its 343-byte image as shipped. */
class KitFactoryKit(val name: String, bytes: ByteArray) {
    val img: ByteArray = bytes.copyOf()
    override fun toString(): String = "KitFactoryKit($name, ${img.size} B)"
}

/**
 * The kit layout and factory data parsed from the official `kitdata.json` (app/web/samples/kitdata.json,
 * 14 123 B, written from the firmware's `kitdata` command; MPL-2.0, see NOTICE.md). Numbers are read from
 * the file, never hardcoded here: format 21, kit_len 343, name_len 12, keys_at 51, dp_n 20, x_at 271,
 * dpx_n 4, sample_model 10, nfact 17, nuser 32, 11 keys, 30 models, 17 factory sample names, 11 kits.
 */
data class KitLayout(
    val format: Int,
    val kitLen: Int,
    val nameLen: Int,
    val keysAt: Int,
    val dpN: Int,
    val xAt: Int,
    val dpxN: Int,
    val dp: KitDp,
    val sampleModel: Int,
    val nfact: Int,
    val nuser: Int,
    val keys: List<String>,
    val models: List<KitModel>,
    val samples: List<String>,
    val kits: List<KitFactoryKit>,
) {
    val keyCount: Int get() = keys.size
    val userSlots: Int get() = nuser

    companion object {
        /** Number of user kits on the FM-1 (K1..K8, slot 0..7; NUSER_KITS in app/ui.c). */
        const val USER_KITS = 8
        /** Engine id of a kit (EG_DRUMLINE in app/dsp/synth.h); byte name_len+0 of the image. */
        const val EG_DRUMLINE = 8
        /** Oldest kit format the official page edits (kit.js getKit: fmt >= 18 && fmt <= D.format). */
        const val MIN_READ_FORMAT = 18

        private fun JsonObject.int(name: String): Int = (this[name] as? JsonPrimitive)?.int ?: error("kitdata: нет поля '$name'")
        private fun JsonObject.str(name: String): String = (this[name] as JsonPrimitive).content
        private fun JsonPrimitive.intList(): List<Int> = error("not a list")
        @Suppress("unused")
        private fun JsonArray.ints(): List<Int> = map { (it as JsonPrimitive).int }
        private fun JsonArray.strings(): List<String> = map { (it as JsonPrimitive).content }
        private fun JsonObject.obj(name: String): JsonObject = this[name] as? JsonObject ?: error("kitdata: нет объекта '$name'")
        private fun JsonObject.arr(name: String): JsonArray = this[name] as? JsonArray ?: error("kitdata: нет массива '$name'")

        /** Parses the official kitdata.json (same fields as kit.js/kitdata.json). */
        fun parse(json: String): KitLayout {
            val root = Json.parseToJsonElement(json) as JsonObject
            val dp0 = root.obj("dp")
            val dp = KitDp(
                model = dp0.int("model"), k1 = dp0.int("k1"), random = dp0.int("random"),
                pan = dp0.int("pan"), volume = dp0.int("volume"), mode = dp0.int("mode"),
                decay = dp0.int("decay"),
            )
            val models = root.arr("models").map { m ->
                val o = m as JsonObject
                val def = o.arr("def").ints()
                val def2 = o.arr("def2").ints()
                KitModel(name = o.str("name"), knobs = o.arr("knobs").strings(), def = def, def2 = def2)
            }
            val kits = root.arr("kits").map { k ->
                val o = k as JsonObject
                KitFactoryKit(name = o.str("name"), bytes = o.arr("img").ints().map { (it and 0xFF).toByte() }.toByteArray())
            }
            val layout = KitLayout(
                format = root.int("format"),
                kitLen = root.int("kit_len"),
                nameLen = root.int("name_len"),
                keysAt = root.int("keys_at"),
                dpN = root.int("dp_n"),
                xAt = root.int("x_at"),
                dpxN = root.int("dpx_n"),
                dp = dp,
                sampleModel = root.int("sample_model"),
                nfact = root.int("nfact"),
                nuser = root.int("nuser"),
                keys = root.arr("keys").strings(),
                models = models,
                samples = root.arr("samples").strings(),
                kits = kits,
            )
            for (k in kits) require(k.img.size == layout.kitLen) { "kitdata: кит ${k.name} ${k.img.size} B вместо ${layout.kitLen} B" }
            return layout
        }
    }
}

/** Parsed values of one key: its model, its four knobs (DP K1..) and knobs 5..8 (the X block). */
data class KitKey(val model: Int, val k: List<Int>, val x: List<Int>)

/**
 * A 343-byte kit image (KIT_PUT / KIT_GET payload), ported byte-for-byte from app/web/samples/kit.js:
 * header (name[12] + engine/fields), 11 key blocks at keys_at (dp_n bytes each), the 11 x-blocks at x_at
 * (dpx_n bytes each), then the slots and sends that the kit editor leaves untouched.
 */
class KitImage private constructor(bytes: ByteArray, val layout: KitLayout) {
    private val raw: ByteArray = bytes

    val size: Int get() = raw.size
    val name: String get() = kitNameOf(raw)
    val bytes: ByteArray get() = raw.copyOf()

    fun toBytes(): ByteArray = raw.copyOf()

    fun key(k: Int): KitKey {
        require(k in 0 until layout.keyCount) { "key $k outside 0..${layout.keyCount - 1}" }
        val at = layout.keysAt + k * layout.dpN
        val x = layout.xAt + k * layout.dpxN
        return KitKey(
            model = u8(at + layout.dp.model),
            k = (0 until 4).map { u8(at + layout.dp.k1 + it) },
            x = (0 until layout.dpxN).map { u8(x + it) },
        )
    }

    /** All 11 keys: model + knobs + x-block. */
    fun keys(): List<KitKey> = (0 until layout.keyCount).map { key(it) }

    private fun u8(i: Int): Int = raw[i].toInt() and 0xFF

    /** Same as kit.js keyOf(D, img, k). */
    fun keyOf(k: Int): KitKey = key(k)

    /** Copy named [name] (up to name_len - 1 printable ASCII chars, zero padded; kit.js setName). */
    fun withName(name: String): KitImage = copyWith { out ->
        val clean = name.filter { it.code in 0x20..0x7e }.take(layout.nameLen - 1)
        out.fill(0, 0, layout.nameLen)
        for (i in clean.indices) out[i] = clean[i].code.toByte()
    }

    /** Copy with key [k] on model [m] at that model's own knobs (def/def2) and decay 127 (kit.js setModel). */
    fun withKeyModel(k: Int, m: Int): KitImage {
        require(k in 0 until layout.keyCount) { "key $k outside 0..${layout.keyCount - 1}" }
        val md = layout.models.getOrNull(m) ?: throw IllegalArgumentException("kit model $m outside 0..${layout.models.lastIndex}")
        return copyWith { out ->
            val at = layout.keysAt + k * layout.dpN
            val x = layout.xAt + k * layout.dpxN
            out[at + layout.dp.model] = m.toByte()
            for (j in 0 until 4) out[at + layout.dp.k1 + j] = md.def.getOrElse(j) { 0 }.toByte()
            for (j in 0 until layout.dpxN) out[x + j] = md.def2.getOrElse(j) { 0 }.toByte()
            out[at + layout.dp.decay] = 127
        }
    }

    /** Copy with key [k] on the sample model playing sample number [s] (kit.js setSample). */
    fun withKeySample(k: Int, s: Int): KitImage {
        if (s !in 0..127) throw IllegalArgumentException("sample number $s outside 0..127")
        return withKeyModel(k, layout.sampleModel).withKeySampleNumber(k, s)
    }

    /** Only the sample knob (DP K1) of key [k] set to [s] — keeps the rest of the key (kit.js kitImage). */
    fun withKeySampleNumber(k: Int, s: Int): KitImage {
        require(k in 0 until layout.keyCount) { "key $k outside 0..${layout.keyCount - 1}" }
        if (s !in 0..127) throw IllegalArgumentException("sample number $s outside 0..127")
        return copyWith { out -> out[layout.keysAt + k * layout.dpN + layout.dp.k1] = s.toByte() }
    }

    /** Raw byte write (for tests/goldens; keeps the image size). */
    fun withRaw(index: Int, value: Int): KitImage = copyWith { out -> out[index] = value.toByte() }

    private inline fun copyWith(block: (ByteArray) -> Unit): KitImage {
        val out = raw.copyOf()
        block(out)
        return KitImage(out, layout)
    }

    /** Why KIT_PUT would refuse this image (null when it is a valid drum kit for this layout). */
    fun putError(): String? {
        if (raw.size != layout.kitLen) return "kit image is ${raw.size} bytes, expected ${layout.kitLen}"
        if (raw[0].toInt() == 0) return "kit name is empty"
        val engine = raw.getOrElse(layout.nameLen) { 0 }.toInt() and 0xFF
        if (engine != KitLayout.EG_DRUMLINE) return "kit engine is $engine, expected EG_DRUMLINE (${KitLayout.EG_DRUMLINE})"
        return null
    }

    private fun kitNameOf(b: ByteArray): String {
        val sb = StringBuilder()
        for (i in 0 until layout.nameLen) {
            val c = b[i].toInt() and 0xFF
            if (c == 0) break
            sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    override fun equals(other: Any?): Boolean = other is KitImage && raw.contentEquals(other.raw) && layout === other.layout
    override fun hashCode(): Int = raw.contentHashCode()
    override fun toString(): String = "KitImage(${name.ifEmpty { "(no name)" }}, ${raw.size} B, ${raw.contentHashCode()})"

    companion object {
        /** Parses a kit image; null when the length does not match the layout's kit_len (kit.js getKit check). */
        fun parse(bytes: ByteArray, layout: KitLayout): KitImage? =
            if (bytes.size == layout.kitLen) KitImage(bytes.copyOf(), layout) else null

        /** Parses a kit image or throws on a wrong size. */
        fun of(bytes: ByteArray, layout: KitLayout): KitImage =
            parse(bytes, layout) ?: throw IllegalArgumentException("kit image is ${bytes.size} bytes, expected ${layout.kitLen}")

        /** A zeroed image of the layout's size (no name; not valid for KIT_PUT until named). */
        fun empty(layout: KitLayout): KitImage = KitImage(ByteArray(layout.kitLen), layout)
    }
}

/** KIT_PUT rc as the official presets page says it (presets.js PUT_RC; 0 = saved). */
fun kitRcText(rc: Int): String = when (rc) {
    0 -> "saved"
    1 -> "no such slot, or the wrong size"
    3 -> "the FM-1 could not save it"
    5 -> "not a sound or kit LOOM-8 knows"
    9 -> "made for a newer LOOM-8: update it first"
    else -> Bank.rcText(rc)
}
