package fm1.core

import kotlinx.coroutines.CancellationException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Tinygroove (totomanov/tinygroove, MIT) v2 on-device drum generator vocabulary.
 *
 * The model has no text encoder: a prompt is a drum category (16) + up to 4 tags from the fixed
 * 172-word vocabulary (`meta.json` of the demo models) + three standardized knobs (decay,
 * brightness, pitch). The vocabulary is embedded so prompt parsing and tests work offline,
 * before the model is downloaded; the engine reads the exact same meta.json next to the ONNX
 * files for inference.
 */
object TinyGrooveCatalog {
    val CATEGORIES: List<String> = listOf(
        "bongo", "clap", "clave", "conga", "cowbell", "crash", "hat_closed", "hat_open",
        "kick", "ride", "rim", "shaker", "snap", "snare", "tambourine", "tom",
    )

    val TAGS: List<String> = listOf(
        "body:boxy", "body:deep sub body", "body:fast pitch drop", "body:fat", "body:hollow",
        "body:knocking mid punch", "body:resonant", "body:ringing", "body:round",
        "body:slow pitch sweep", "body:sub-heavy", "body:thick body", "body:thin body", "body:tubby",
        "genre:80s", "genre:90s", "genre:Chicago house", "genre:Detroit techno", "genre:French house",
        "genre:Italo disco", "genre:New York garage house", "genre:UK garage", "genre:acid house",
        "genre:afro house", "genre:classic Chicago house", "genre:deep house", "genre:disco",
        "genre:electro", "genre:hip-hop", "genre:house", "genre:jackin house", "genre:lo-fi house",
        "genre:microhouse", "genre:minimal techno", "genre:old-school", "genre:progressive house",
        "genre:soulful house", "genre:tech house", "genre:techno", "genre:tribal house",
        "genre:warehouse rave",
        "onomatopoeia:boom", "onomatopoeia:chick", "onomatopoeia:click", "onomatopoeia:crack",
        "onomatopoeia:knock", "onomatopoeia:ping", "onomatopoeia:tick",
        "performance:clap with snare layer", "performance:finger snap layer", "performance:half-open",
        "performance:hit hard", "performance:hit softly", "performance:layered flam",
        "performance:layered with top click", "performance:pedal hi-hat", "performance:rimshot",
        "performance:single hand clap", "performance:small 13 inch cymbals",
        "performance:small 18 inch bass drum", "performance:snare with clap layer",
        "performance:stick edge", "performance:stick tip", "performance:tightly closed",
        "performance:wide stereo layers",
        "pitch:deep", "pitch:high-pitched", "pitch:low-pitched", "pitch:tuned high", "pitch:tuned low",
        "processing:12-bit sampler crunch", "processing:analog warmth", "processing:bitcrushed",
        "processing:detuned", "processing:digital", "processing:distorted", "processing:gated",
        "processing:heavily compressed", "processing:hi-fi", "processing:high-pass filtered",
        "processing:layered", "processing:lo-fi", "processing:low-pass filtered",
        "processing:overdriven", "processing:pitched down", "processing:pitched up",
        "processing:resampled", "processing:sampled from vinyl", "processing:transient shaped",
        "size:gentle", "size:hard-hitting", "size:heavy", "size:huge", "size:massive", "size:soft",
        "size:subtle", "size:tiny", "size:weak",
        "source:CR-78", "source:FM synthesized", "source:LinnDrum", "source:MPC60",
        "source:Oberheim DMX", "source:SP-1200", "source:Simmons electronic", "source:TR-606",
        "source:TR-707", "source:TR-727", "source:TR-808", "source:TR-909", "source:acoustic",
        "source:analog drum machine", "source:breakbeat", "source:digital drum machine",
        "source:drum machine", "source:electronic", "source:live studio", "source:modular synth",
        "source:synthesized", "source:vintage drum machine",
        "tail:boomy", "tail:choked", "tail:damped", "tail:fast decay", "tail:gated tail",
        "tail:long", "tail:long tail", "tail:muted", "tail:noisy tail", "tail:ringing tail",
        "tail:short", "tail:slow decay", "tail:tight", "tail:very short",
        "texture:crackly", "texture:crunchy", "texture:dirty", "texture:dusty", "texture:fuzzy",
        "texture:gritty", "texture:noisy", "texture:polished", "texture:raw", "texture:trashy",
        "tone:airy", "tone:bassy", "tone:bright", "tone:dark", "tone:dull", "tone:glassy",
        "tone:harsh", "tone:mellow", "tone:metallic", "tone:midrangey", "tone:muffled", "tone:nasal",
        "tone:open", "tone:shimmering", "tone:sizzling", "tone:tinny",
        "transient:clicky", "transient:fast attack", "transient:felt beater",
        "transient:hard click transient", "transient:no click", "transient:punchy",
        "transient:rounded attack", "transient:sharp attack", "transient:slappy",
        "transient:slow attack", "transient:snappy", "transient:soft attack",
    )
}

/** One file of the on-device model: where it comes from and what it must hash to. */
data class ModelFileSpec(val name: String, val url: String, val sizeBytes: Long, val sha256: String)

/**
 * Tinygroove v2 (demo/models of github.com/totomanov/tinygroove, MIT): 13.6 MB, 1 flow step +
 * decoder, 1 s mono 44.1 kHz. Downloaded on demand into filesDir/models/tinygroove; never in the APK.
 */
object TinyGrooveManifest {
    const val DIR = "models/tinygroove"
    const val VERSION = "v2"
    const val SIZE_LABEL = "13.6 МБ"
    private const val BASE = "https://raw.githubusercontent.com/totomanov/tinygroove/main/demo/models"

    val FILES: List<ModelFileSpec> = listOf(
        ModelFileSpec("flow.onnx", "$BASE/flow.onnx", 8_991_824L,
            "388aaec73db101336b48d3c708474d75f9d1780aed47304432c9c54c21155a75"),
        ModelFileSpec("decoder.onnx", "$BASE/decoder.onnx", 5_177_675L,
            "fe921c00dadd75e162ddea7f102f0ebbc33a0fed576a66e14327f6168486f0bd"),
        ModelFileSpec("meta.json", "$BASE/meta.json", 7_211L,
            "dd2cea50f7720c56cf67267545df93589249be37a3c2f087f68d024a1f48e196"),
    )
    val TOTAL_BYTES: Long = FILES.sumOf { it.sizeBytes }
}

/** Writes [url] to [dest] and returns (bytes written, sha256 hex); throws on error. */
typealias ModelFetcher = (url: String, dest: File, maxBytes: Long, progress: (Long, Long?) -> Unit) -> Pair<Long, String>

/** Real HTTP download through the shared checked fetcher (https only, redirect-safe, size capped). */
val defaultModelFetcher: ModelFetcher = { url, dest, maxBytes, progress -> fetchTo(url, dest, maxBytes, progress) }

/**
 * On-demand store for the tinygroove model files. Verifies size + SHA-256 of every file; downloads
 * to `<name>.part` and only atomically replaces the target after a full verified download, so a
 * failed/cancelled attempt never damages an already valid model. File logic is injectable via
 * [fetch] so tests stay offline.
 */
class TinyGrooveModelStore(
    val dir: File,
    val specs: List<ModelFileSpec> = TinyGrooveManifest.FILES,
    private val fetch: ModelFetcher = defaultModelFetcher,
) {
    val totalBytes: Long get() = specs.sumOf { it.sizeBytes }

    private fun valid(f: File, spec: ModelFileSpec): Boolean {
        if (!f.isFile || f.length() != spec.sizeBytes) return false
        return runCatching { sha256Hex(f.readBytes()).equals(spec.sha256, ignoreCase = true) }.getOrDefault(false)
    }

    /** True only when every file exists with the expected size and SHA-256. */
    fun ready(): Boolean = specs.all { valid(File(dir, it.name), it) }

    /** Cheap presence check (size only, no hashing) for UI state; [ready] is the full check. */
    fun present(): Boolean = specs.all { val f = File(dir, it.name); f.isFile && f.length() == it.sizeBytes }

    /** Bytes already present with the expected size (for progress display). */
    fun presentBytes(): Long = specs.filter { val f = File(dir, it.name); f.isFile && f.length() == it.sizeBytes }.sumOf { it.sizeBytes }

    /**
     * Downloads every missing/invalid file in order. Calls [progress] with cumulative done/total
     * bytes and the current file name; [cancelled] is polled while downloading (throwing aborts the
     * transfer and deletes the `.part` file). Throws on error, leaving valid files untouched.
     */
    suspend fun ensure(
        progress: (done: Long, total: Long, file: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Long {
        dir.mkdirs()
        // Clean stale partials from a previous crash/cancel.
        for (spec in specs) File(dir, "${spec.name}.part").delete()
        val total = totalBytes
        var done = 0L
        for (spec in specs) {
            val target = File(dir, spec.name)
            if (valid(target, spec)) {
                done += spec.sizeBytes
                progress(done, total, spec.name)
                continue
            }
            val part = File(dir, "${spec.name}.part")
            try {
                val (n, sha) = fetch(spec.url, part, spec.sizeBytes + 1L) { d, _ ->
                    if (cancelled()) throw CancellationException("Загрузка отменена")
                    progress((done + d.coerceIn(0L, spec.sizeBytes)).coerceAtMost(total), total, spec.name)
                }
                if (n != spec.sizeBytes) {
                    throw IllegalStateException("Размер ${spec.name} не совпал: ожидалось ${spec.sizeBytes} B, получено $n B")
                }
                if (!sha.equals(spec.sha256, ignoreCase = true)) {
                    throw IllegalStateException("SHA-256 ${spec.name} не совпал: ожидалось ${spec.sha256}, получено $sha")
                }
                if (!part.isFile || part.length() != spec.sizeBytes) {
                    throw IllegalStateException("Файл ${spec.name} не сохранился целиком")
                }
                try {
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: Throwable) {
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                done += spec.sizeBytes
                progress(done, total, spec.name)
            } catch (e: Throwable) {
                part.delete()
                throw e
            }
        }
        return total
    }
}

/** One drum generation request: category from [TinyGrooveCatalog.CATEGORIES], tags as full
 * `kind:value` strings from [TinyGrooveCatalog.TAGS], optional standardized knobs 0..1 (0.5 = mid). */
data class SampleGenerateRequest(
    val category: String,
    val tags: List<String> = emptyList(),
    val decay: Float? = null,
    val brightness: Float? = null,
    val pitch: Float? = null,
    val seed: Long = 0,
)

/**
 * Result of a sample generator. [samples] are mono floats in -1..1 at [sampleRate] Hz (1 s for
 * tinygroove). Failures are honest: [ok] is false and [error] explains what went wrong (e.g. the
 * model is not downloaded yet).
 */
data class SampleGenerateResult(
    val ok: Boolean,
    val samples: DoubleArray = DoubleArray(0),
    val sampleRate: Int = 44_100,
    val error: String? = null,
)

/** On-device sample generator implemented in the app (TinyGrooveEngine over ONNX Runtime Android). */
fun interface SampleGenerator {
    suspend fun generate(request: SampleGenerateRequest): SampleGenerateResult
}