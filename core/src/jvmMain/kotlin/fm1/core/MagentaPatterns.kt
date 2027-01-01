package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Magenta.js MusicVAE `drums_2bar_lokl_small` (Apache-2.0, @magenta/music 1.23.1) vocabulary.
 *
 * The model always generates 2 bars = 32 sixteenth-note steps in 9 drum classes; the tool keeps ONE
 * 16-step bar (`bars` = 1 or 2) and maps the 9 classes onto the 11 FM-1 kit sounds 0..10. The class
 * names are the `DEFAULT_DRUM_PITCH_CLASSES` buckets of `mm.data.DrumsConverter` (columns 0..8 of its
 * 32x10 one-hot tensor; column 9 is no-hit).
 */
object MagentaPattern {
    /** DrumsConverter classes 0..8 (column 9 = no-hit). */
    val CLASSES: List<String> = listOf(
        "kick", "snare", "hat_closed", "hat_open", "tom_low", "tom_mid", "tom_high", "crash", "ride",
    )

    /** Style -> MusicVAE sampling temperature (unknown styles are rejected by the tool). */
    val STYLES: Map<String, Double> = mapOf(
        "minimal" to 0.4,
        "groove" to 0.5,
        "hypnotic" to 0.6,
        "busy" to 0.75,
        "techno" to 0.75,
    )

    const val DEFAULT_TEMPERATURE = 0.5
    const val STEPS_PER_BAR = 16
    const val GENERATED_BARS = 2
    const val GENERATED_STEPS = STEPS_PER_BAR * GENERATED_BARS

    /** FM-1 kit sound names 0..10 (see the manual section 1: 11 kit sounds of a drum track). */
    val KIT_SOUNDS: List<String> = listOf(
        "kick", "snare", "hat", "clap", "shakr", "tamb", "strng", "cong", "tom", "fm", "smpl",
    )

    /**
     * Magenta class -> FM-1 kit sound. Reasonable mapping: closed hat keeps the hat slot, open hat
     * (Magenta's metallic/open-percussion bucket) goes to tamb, low tom to cong, mid/high toms share
     * the single tom slot (masks OR), crash uses the sampler slot, ride the steady shaker tick.
     * clap, strng and fm are left untouched.
     */
    val KIT_MAP: Map<String, Int> = linkedMapOf(
        "kick" to 0,
        "snare" to 1,
        "hat_closed" to 2,
        "hat_open" to 5,
        "tom_low" to 7,
        "tom_mid" to 8,
        "tom_high" to 8,
        "crash" to 10,
        "ride" to 4,
    )

    /** One-line description of each class -> kit sound mapping for the plan output. */
    val MAPPING_NOTES: Map<String, String> = linkedMapOf(
        "kick" to "kick 0 (bass drum)",
        "snare" to "snare 1",
        "hat_closed" to "hat 2 (closed hat)",
        "hat_open" to "tamb 5 (open/metallic percussion)",
        "tom_low" to "cong 7 (low tom -> conga)",
        "tom_mid" to "tom 8",
        "tom_high" to "tom 8 (merged with tom_mid via OR)",
        "crash" to "smpl 10 (crash -> sampler slot)",
        "ride" to "shakr 4 (steady metallic tick)",
    )

    fun styleOf(style: String): String? = style.trim().lowercase().takeIf { it in STYLES }
    fun temperature(style: String): Double? {
        val s = styleOf(style) ?: return null
        return STYLES[s]
    }

    /** 16 booleans (0/1) of a 16-bit mask, step 0 = bit 0. */
    fun stepsOf(mask: Int): List<Int> = List(STEPS_PER_BAR) { (mask shr it) and 1 }

    /** 16-bit mask from a list of 0/1 steps (bit i = step i); anything beyond 16 steps is ignored. */
    fun maskBits(steps: List<Int>): Int {
        var m = 0
        for (i in 0 until minOf(STEPS_PER_BAR, steps.size)) if (steps[i] != 0) m = m or (1 shl i)
        return m
    }

    fun totalOn(masks: Map<String, Int>): Int = masks.values.sumOf { Integer.bitCount(it and 0xFFFF) }

    /**
     * Merges class masks mapped onto the same FM-1 kit sound with OR. Only the kit sounds that at
     * least one class maps to are present in the result.
     */
    fun kitTargets(masks: Map<String, Int>): Map<Int, Int> {
        val out = sortedMapOf<Int, Int>()
        for (cls in CLASSES) {
            val sound = KIT_MAP[cls] ?: continue
            val m = (masks[cls] ?: 0) and 0xFFFF
            out[sound] = (out[sound] ?: 0) or m
        }
        return out
    }

    fun kitName(sound: Int): String = KIT_SOUNDS.getOrNull(sound) ?: "sound$sound"
}

/** One request to the on-device Magenta pattern engine (WebView + TF.js). */
data class PatternGenerateRequest(
    val style: String,
    val temperature: Double,
    /** Which bar of the 2-bar generation to keep: 1 or 2. */
    val bars: Int = 1,
    val seed: Long = 0,
)

/**
 * Result of a pattern generator: 9 class names -> 16-bit masks (bit i = step i of the chosen bar).
 * Failures are honest: [ok] is false and [error] explains what went wrong. [seedNote] documents
 * what the seed really controls in the engine.
 */
data class PatternGenerateResult(
    val ok: Boolean,
    val masks: Map<String, Int> = emptyMap(),
    val error: String? = null,
    val seedNote: String? = null,
)

/** On-device drum pattern generator implemented in the app (MagentaPatternEngine over WebView). */
fun interface PatternGenerator {
    suspend fun generate(request: PatternGenerateRequest): PatternGenerateResult
}

/** One generated (not bundled) pattern template, stored as a JSON file next to the chat sessions. */
@Serializable
data class GeneratedPattern(
    val id: String,
    val style: String,
    val temperature: Double,
    val bars: Int = 1,
    val seed: Long = 0,
    val classes: List<String> = MagentaPattern.CLASSES,
    /** Class name -> 16-bit mask (bit i = step i, 0..15). */
    val masks: Map<String, Int> = emptyMap(),
    val seedNote: String? = null,
    val createdAt: Long = 0,
    /** Generator engine: null/"magenta" = legacy MusicVAE, "drumsedge" = on-device OptimAI Drums Edge (2026). */
    val engine: String? = null,
    val bpm: Double? = null,
    val heat: Double? = null,
    val fill: Boolean? = null,
    /** Class -> 16 per-step MIDI velocities (0 = off); empty for legacy Magenta patterns. */
    val velocities: Map<String, List<Int>> = emptyMap(),
    /** Class -> 16 per-step lateness values as a share of a sixteenth; empty for legacy Magenta patterns. */
    val lateness: Map<String, List<Double>> = emptyMap(),
)

/**
 * Session store for generated patterns (`<dir>/<id>.json`), accessible to `fm1_template_apply`.
 * With `dir = null` it is a per-process memory store (tests / no filesystem). A damaged file reads
 * as null, never crashes.
 */
class GeneratedPatternStore(private val dir: File? = null) {
    private val cache = ConcurrentHashMap<String, GeneratedPattern>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    private fun safeId(id: String): String? =
        id.trim().takeIf { it.matches(Regex("(magenta|drumsedge)-[A-Za-z0-9-]{1,64}")) }

    /** Legacy Magenta id (default) or a Drums Edge id when [prefix] is "drumsedge". */
    fun newId(prefix: String = "magenta"): String {
        val p = if (prefix == "drumsedge") "drumsedge" else "magenta"
        return "$p-${UUID.randomUUID()}"
    }

    /** New id for a Drums Edge (2026, on-device) generated pattern. */
    fun newDrumsEdgeId(): String = newId("drumsedge")

    /** Persists [p]; returns false when the id is invalid or the file could not be written. */
    @Synchronized
    fun save(p: GeneratedPattern): Boolean {
        val id = safeId(p.id) ?: return false
        val stored = p.copy(id = id)
        val d = dir
        if (d == null) {
            cache[id] = stored
            return true
        }
        runCatching { d.mkdirs() }
        val f = File(d, "$id.json")
        val t = File(d, "$id.tmp")
        return try {
            val text = json.encodeToString(GeneratedPattern.serializer(), stored)
            t.writeText(text)
            if (!t.renameTo(f)) { f.writeText(text); t.delete() }
            cache[id] = stored
            true
        } catch (_: Throwable) {
            runCatching { t.delete() }
            false
        }
    }

    fun load(id: String): GeneratedPattern? {
        val key = safeId(id) ?: return null
        cache[key]?.let { return it }
        val d = dir ?: return null
        val f = File(d, "$key.json")
        if (!f.isFile) return null
        val raw = runCatching { f.readText() }.getOrNull() ?: return null
        val p = runCatching { json.decodeFromString(GeneratedPattern.serializer(), raw) }.getOrNull() ?: return null
        cache[key] = p
        return p
    }
}

/**
 * Magenta drums_2bar_lokl_small checkpoint (Google Magenta, Apache-2.0), ~18.5 MB (8 files: config,
 * converter, weights_manifest and 5 weight shards). Real URLs on Google Cloud Storage
 * (storage.googleapis.com/magentadata/js/checkpoints/music_vae/drums_2bar_lokl_small/...);
 * SHA-256/sizes match the local reference copy. Downloaded on demand into filesDir/models/magenta;
 * never in the APK. The JS bundle (magentamusic.js) ships in assets/magenta because it is small
 * (2.49 MB, Apache-2.0) and contains the TF.js runtime.
 */
object MagentaManifest {
    const val DIR = "models/magenta"
    const val VERSION = "1.23.1"
    const val SIZE_LABEL = "18.5 МБ"
    private const val BASE =
        "https://storage.googleapis.com/magentadata/js/checkpoints/music_vae/drums_2bar_lokl_small"

    val FILES: List<ModelFileSpec> = listOf(
        ModelFileSpec("config.json", "$BASE/config.json", 150L,
            "6ddee1a01ada0cd6d3208c3f288dd132730feb03208e2fbd00cdba696001a08c"),
        ModelFileSpec("converter.json", "$BASE/converter.json", 93L,
            "02de5db5e65741ec8a62c3e2edf27ce748f24e4bdfc804717a80b1dfc223a246"),
        ModelFileSpec("weights_manifest.json", "$BASE/weights_manifest.json", 1_647L,
            "a1ec42f804c20572ac05bc309ded6d32e1ec7b302cdf65a9aedfe4b2ad1a9dc6"),
        ModelFileSpec("group1-shard1of5", "$BASE/group1-shard1of5", 4_194_304L,
            "eaf88232a7d4438aef660af1a7e004c37d472f77cff2e729278dbfae317f53fa"),
        ModelFileSpec("group1-shard2of5", "$BASE/group1-shard2of5", 4_194_304L,
            "458e91426701929905eecb596c92ae9359d1f1167f5d578c066ff846a58a4caf"),
        ModelFileSpec("group1-shard3of5", "$BASE/group1-shard3of5", 4_194_304L,
            "5dab15a5acdee4c4b44065784ed3972f9b7d6d2ad7bf74d50da69b624a170187"),
        ModelFileSpec("group1-shard4of5", "$BASE/group1-shard4of5", 4_194_304L,
            "41ee8217c9c49484deb58b31204c9ea3f6a90a565b6973779b9c91841bba17d4"),
        ModelFileSpec("group1-shard5of5", "$BASE/group1-shard5of5", 1_769_472L,
            "72578c6cbe5af7994943c248d9baa63d8aee62d08e06f2e4588966d3a043fb4c"),
    )
    val TOTAL_BYTES: Long = FILES.sumOf { it.sizeBytes }
}

/**
 * On-demand store for the Magenta checkpoint: same `.part` + size + SHA-256 + atomic replace
 * logic as [TinyGrooveModelStore] (delegates to it), injectable fetcher for offline tests.
 */
class MagentaModelStore(
    val dir: File,
    val specs: List<ModelFileSpec> = MagentaManifest.FILES,
    fetch: ModelFetcher = defaultModelFetcher,
) {
    private val inner = TinyGrooveModelStore(dir, specs, fetch)
    val totalBytes: Long get() = inner.totalBytes
    fun ready(): Boolean = inner.ready()
    fun present(): Boolean = inner.present()
    fun presentBytes(): Long = inner.presentBytes()
    suspend fun ensure(
        progress: (done: Long, total: Long, file: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Long = inner.ensure(progress, cancelled)
}