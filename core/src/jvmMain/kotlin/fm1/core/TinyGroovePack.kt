package fm1.core

import kotlinx.coroutines.CancellationException
import java.io.File

/** One generated pad of a tinygroove drum pack. [ok] is false with an honest [error] on failure. */
data class PadResult(
    val category: String,
    val ok: Boolean,
    val file: File? = null,
    val sizeBytes: Long = 0,
    val frames: Int = 0,
    val error: String? = null,
)

/** Result of generating a whole pack: [pads] in requested order; failed pads never stop the rest. */
data class PackResult(
    val seed: Long,
    val dir: File,
    val pads: List<PadResult>,
    val okCount: Int = pads.count { it.ok },
    val totalBytes: Long = pads.sumOf { if (it.ok) it.sizeBytes else 0L },
    val cancelled: Boolean = false,
)

/**
 * Generates a 16-pad tinygroove drum pack through the existing [SampleGenerator] interface.
 *
 * Every pad is generated with the same global [seed] and knobs/tags, post-processed by [SampleWav]
 * (22.05 kHz mono 16-bit, trimmed, normalized, faded) and written into [outDir] as
 * `pack_<seed>_<category>.wav`. Existing files are never overwritten: a collision claims
 * `_2`, `_3`, ... instead. A failure on one pad is returned as `PadResult(ok = false, error = ...)`
 * and the remaining pads still run; coroutine cancellation is rethrown.
 */
object TinyGroovePack {
    fun packBaseName(seed: Long, category: String): String {
        val seedPart = if (seed < 0) "m${-seed}" else seed.toString()
        return "pack_${seedPart}_${category}"
    }

    suspend fun generatePack(
        generator: SampleGenerator,
        outDir: File,
        seed: Long,
        categories: List<String> = TinyGrooveCatalog.CATEGORIES,
        tags: List<String> = emptyList(),
        decay: Float? = null,
        brightness: Float? = null,
        pitch: Float? = null,
        progress: (done: Int, total: Int, category: String) -> Unit = { _, _, _ -> },
        onPad: (PadResult) -> Unit = {},
    ): PackResult {
        if (!outDir.isDirectory && !outDir.mkdirs()) {
            throw IllegalStateException("Samples inbox недоступен: не удалось создать папку ${outDir.path}")
        }
        val total = categories.size
        val pads = ArrayList<PadResult>(total)
        var done = 0
        var cancelled = false
        for (category in categories) {
            val result = try {
                val request = SampleGenerateRequest(
                    category = category,
                    tags = tags,
                    decay = decay,
                    brightness = brightness,
                    pitch = pitch,
                    seed = seed,
                )
                val res = generator.generate(request)
                if (!res.ok || res.samples.isEmpty()) {
                    val why = res.error?.take(400)?.ifBlank { null } ?: "генератор вернул пустой звук"
                    PadResult(category, ok = false, error = why)
                } else {
                    val processed = SampleWav.postProcess(res.samples, res.sampleRate)
                    if (processed == null) {
                        PadResult(category, ok = false, error = "генератор вернул пустой/бессмысленный звук (нет сигнала)")
                    } else {
                        val base = packBaseName(seed, category)
                        val file = SampleWav.writeNewWav(outDir, base, processed.wavBytes, noSuffixOnFirst = true)
                        PadResult(category, ok = true, file = file, sizeBytes = processed.wavBytes.size.toLong(), frames = processed.frames)
                    }
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Throwable) {
                PadResult(category, ok = false, error = "ошибка генератора tinygroove: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}")
            }
            pads += result
            done++
            progress(done, total, category)
            onPad(result)
        }
        return PackResult(seed = seed, dir = outDir, pads = pads, cancelled = cancelled)
    }
}