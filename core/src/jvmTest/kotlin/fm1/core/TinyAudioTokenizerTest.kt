package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Golden-vector test for the exact port of TinyAudio's Hugging Face fast tokenizer (Ettin):
 * all 12 prompts of `tokenizer_golden.json` must match ids and attention_mask to the id.
 */
class TinyAudioTokenizerTest {
    private val tokenizer: EttinBpeTokenizer by lazy {
        val text = javaClass.getResourceAsStream("/tinyaudio/tokenizer.json")!!.bufferedReader().readText()
        EttinBpeTokenizer.fromJson(text)
    }

    @Test fun goldenVectorsMatchToTheId() {
        val raw = javaClass.getResourceAsStream("/tinyaudio/tokenizer_golden.json")!!.bufferedReader().readText()
        val arr = Json.parseToJsonElement(raw).jsonArray
        assertEquals(12, arr.size, "expected 12 golden prompts")
        var checked = 0
        for (el in arr) {
            val o = el.jsonObject
            val prompt = o.getValue("prompt").jsonPrimitive.content
            val wantIds = o.getValue("ids").jsonArray.map { it.jsonPrimitive.int }
            val wantMask = o.getValue("attention_mask").jsonArray.map { it.jsonPrimitive.int }
            val got = tokenizer.encode(prompt)
            assertEquals(77, got.ids.size, "ids length for '$prompt'")
            assertEquals(wantMask, got.attentionMask.toList(), "attention mask for '$prompt'")
            assertEquals(wantIds, got.ids.toList(), "ids mismatch for '$prompt'\n got tokens=${got.tokens}\n want tokens=${o["tokens"]?.jsonArray?.map { it.jsonPrimitive.content }}")
            checked++
        }
        assertEquals(12, checked)
    }

    @Test fun emptyPromptIsClsSepAndPadding() {
        val e = tokenizer.encode("")
        assertEquals(50281, e.ids[0])
        assertEquals(50282, e.ids[1])
        for (i in 2 until 77) assertEquals(50283, e.ids[i])
        assertEquals(1, e.attentionMask[0])
        assertEquals(1, e.attentionMask[1])
        assertEquals(0, e.attentionMask[2])
    }

    @Test fun truncatesTo75ContentTokensAndHandlesSpecialTokens() {
        val long = (1..120).joinToString(" ") { "boom" }
        val e = tokenizer.encode(long)
        assertEquals(77, e.ids.size)
        assertEquals(50281, e.ids[0])
        assertEquals(50282, e.ids[76])
        assertTrue(e.attentionMask.all { it == 1 })
        val mask = tokenizer.encode("door [MASK] shut")
        assertTrue(mask.ids.contains(50284), "added [MASK] token is recognized: ${mask.ids.toList()}")
        val ws = tokenizer.encode("  multiple   spaces  here ")
        // Two-space runs map to added whitespace tokens (50276 = 2 spaces).
        assertTrue(ws.ids.contains(50276) || ws.ids.contains(50254) || ws.tokens.any { it.length > 1 && it.all { c -> c == ' ' } }, "whitespace added tokens: ${ws.tokens}")
    }
}

/** Manifest metadata and on-demand store for the 128.1 MB TinyAudio-MF export (fake network). */
class TinyAudioModelsTest {
    private fun dir(name: String): File = File("build/tmp/tinyaudio-models-$name-${System.nanoTime()}").apply { mkdirs() }

    @Test fun manifestHasThreeOnnxPlusTokenizerFilesAndHashes() {
        assertEquals("models/tinyaudio-mf2s", TinyAudioManifest.DIR)
        assertEquals("128.1 МБ", TinyAudioManifest.SIZE_LABEL)
        assertEquals(
            listOf("text_encoder.onnx", "meanflow_step.onnx", "vae_decode.onnx", "tokenizer.json", "tokenizer_config.json", "special_tokens_map.json", "pipeline.json"),
            TinyAudioManifest.FILES.map { it.name },
        )
        assertEquals(32_566_522L, TinyAudioManifest.FILES[0].sizeBytes)
        assertEquals(50_896_328L, TinyAudioManifest.FILES[1].sizeBytes)
        assertEquals(42_546_076L, TinyAudioManifest.FILES[2].sizeBytes)
        assertEquals(2_132_967L, TinyAudioManifest.FILES[3].sizeBytes)
        assertEquals(128_164_140L, TinyAudioManifest.TOTAL_BYTES)
        assertTrue(TinyAudioManifest.FILES[0].sha256.startsWith("cc0855f9"))
        assertTrue(TinyAudioManifest.FILES[1].sha256.startsWith("16a78173"))
        assertTrue(TinyAudioManifest.FILES[2].sha256.startsWith("a50a4245"))
        assertTrue(TinyAudioManifest.FILES[3].sha256.startsWith("9fd55248"))
        for (f in TinyAudioManifest.FILES) {
            assertTrue(f.url.startsWith("https://huggingface.co/emojiiii98/magekit-tinyaudio-mf-2s-webgpu-onnx/resolve/main/"), f.url)
            assertEquals(64, f.sha256.length)
            assertTrue(f.sizeBytes > 0)
        }
        assertEquals(88_200, TinyAudioManifest.AUDIO_SAMPLES)
        assertEquals(44_100, TinyAudioManifest.SAMPLE_RATE)
        assertEquals(87, TinyAudioManifest.LATENT_SEQ)
        assertEquals(64, TinyAudioManifest.LATENT_DIM)
        assertEquals(77, TinyAudioManifest.PROMPT_MAX_LENGTH)
    }

    private val files = mapOf(
        "text_encoder.onnx" to "ENCODER".toByteArray(),
        "meanflow_step.onnx" to "MEANFLOW-STEP".toByteArray(),
        "vae_decode.onnx" to "VAE".toByteArray(),
        "tokenizer.json" to "{\"ok\":true}".toByteArray(),
    )
    private val specs = files.map { (n, b) -> ModelFileSpec(n, "https://example.test/$n", b.size.toLong(), sha256Hex(b)) }

    private class FakeFetcher(
        private val data: Map<String, ByteArray>,
        var failOn: String? = null,
        var corruptOn: String? = null,
        var calls: Int = 0,
    ) : ModelFetcher {
        val urls = ArrayList<String>()
        override fun invoke(url: String, dest: File, maxBytes: Long, progress: (Long, Long?) -> Unit): Pair<Long, String> {
            calls++
            urls += url
            val name = url.substringAfterLast('/')
            val bytes = data[name] ?: error("no data for $url")
            dest.writeBytes(bytes)
            progress(bytes.size.toLong(), bytes.size.toLong())
            if (name == failOn) throw IllegalStateException("сеть отвалилась на $name")
            val sha = if (name == corruptOn) "0".repeat(64) else sha256Hex(bytes)
            return bytes.size.toLong() to sha
        }
    }

    @Test fun storeDownloadsVerifiesAndSkipsValidFiles() = runBlocking {
        val d = dir("ok")
        val fetch = FakeFetcher(files)
        val store = TinyAudioModelStore(d, specs, fetch)
        assertFalse(store.ready())
        val progress = ArrayList<Long>()
        val total = store.ensure(progress = { done, _, _ -> progress += done })
        assertEquals(store.totalBytes, total)
        assertEquals(specs.size, fetch.calls)
        assertTrue(store.ready())
        assertTrue(store.present())
        assertEquals(total, progress.last())
        for ((n, b) in files) assertTrue(File(d, n).readBytes().contentEquals(b), n)
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".part") })
        store.ensure()
        assertEquals(specs.size, fetch.calls, "valid files re-used")
    }

    @Test fun failureAndCancelLeaveNoCorruptTarget() = runBlocking {
        val d = dir("fail")
        File(d, "text_encoder.onnx").writeBytes(files["text_encoder.onnx"]!!)
        val fetch = FakeFetcher(files, failOn = "vae_decode.onnx")
        val store = TinyAudioModelStore(d, specs, fetch)
        kotlin.test.assertFailsWith<IllegalStateException> { store.ensure() }
        assertTrue(fetch.urls.none { it.endsWith("text_encoder.onnx") }, "valid file skipped")
        assertTrue(File(d, "text_encoder.onnx").readBytes().contentEquals(files["text_encoder.onnx"]!!))
        assertFalse(File(d, "vae_decode.onnx").exists())
        assertFalse(File(d, "vae_decode.onnx.part").exists())
        assertFalse(store.ready())

        val d2 = dir("sha")
        val bad = TinyAudioModelStore(d2, listOf(specs[0]), FakeFetcher(files, corruptOn = "text_encoder.onnx"))
        kotlin.test.assertFailsWith<IllegalStateException> { bad.ensure() }
        assertFalse(File(d2, "text_encoder.onnx").exists())

        val d3 = dir("cancel")
        val cancelFetch: ModelFetcher = { _, dest, _, progress ->
            dest.writeBytes(files["text_encoder.onnx"]!!)
            progress(1, 2)
            progress(2, 2)
            1L to sha256Hex(files["text_encoder.onnx"]!!)
        }
        val s3 = TinyAudioModelStore(d3, listOf(specs[0]), cancelFetch)
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> { s3.ensure(cancelled = { true }) }
        assertFalse(File(d3, "text_encoder.onnx").exists())
        assertFalse(File(d3, "text_encoder.onnx.part").exists())
    }
}