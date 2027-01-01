package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TinyAudioModelTest {
    @Test fun manifestListsSevenFilesWithPinnedSizesAndSha() {
        val names = TinyAudioManifest.FILES.map { it.name }.toSet()
        assertEquals(setOf("text_encoder.onnx", "meanflow_step.onnx", "vae_decode.onnx", "tokenizer.json", "tokenizer_config.json", "special_tokens_map.json", "pipeline.json"), names)
        assertTrue(TinyAudioManifest.FILES.all { it.url.startsWith("https://huggingface.co/emojiiii98/magekit-tinyaudio-mf-2s-webgpu-onnx/resolve/main/") })
        assertTrue(TinyAudioManifest.FILES.all { it.sha256.length == 64 })
        assertEquals(TinyAudioManifest.FILES.sumOf { it.sizeBytes }, TinyAudioManifest.TOTAL_BYTES)
        assertEquals(32_566_522L, TinyAudioManifest.FILES.first { it.name == "text_encoder.onnx" }.sizeBytes)
        assertEquals(50_896_328L, TinyAudioManifest.FILES.first { it.name == "meanflow_step.onnx" }.sizeBytes)
        assertEquals(42_546_076L, TinyAudioManifest.FILES.first { it.name == "vae_decode.onnx" }.sizeBytes)
        assertEquals(2_132_967L, TinyAudioManifest.FILES.first { it.name == "tokenizer.json" }.sizeBytes)
        assertTrue(TinyAudioManifest.FILES.first { it.name == "text_encoder.onnx" }.sha256.startsWith("cc0855f9"))
        assertTrue(TinyAudioManifest.FILES.first { it.name == "meanflow_step.onnx" }.sha256.startsWith("16a78173"))
        assertTrue(TinyAudioManifest.FILES.first { it.name == "vae_decode.onnx" }.sha256.startsWith("a50a4245"))
        assertTrue(TinyAudioManifest.FILES.first { it.name == "tokenizer.json" }.sha256.startsWith("9fd55248"))
        assertEquals("models/tinyaudio-mf2s", TinyAudioManifest.DIR)
    }

    @Test fun storeIsNotReadyInEmptyDirAndRejectsPartialFiles() {
        val d = File("build/tmp/tinyaudio-model-test-${System.nanoTime()}").apply { mkdirs() }
        val noNet: ModelFetcher = { _, _, _, _ -> error("no network expected") }
        val store = TinyAudioModelStore(d, TinyAudioManifest.FILES, noNet)
        assertFalse(store.ready())
        // Simulate files present with wrong bytes (size mismatch) -> never ready.
        TinyAudioManifest.FILES.forEach { File(d, it.name).writeBytes(ByteArray(3)) }
        assertFalse(store.ready())
        assertEquals(TinyAudioManifest.FILES.sumOf { it.sizeBytes }, store.totalBytes)
    }
}