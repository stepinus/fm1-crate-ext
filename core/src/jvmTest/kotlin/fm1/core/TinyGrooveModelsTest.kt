package fm1.core

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Offline tests for the on-demand tinygroove model store: manifest metadata, size + SHA-256
 * verification, `.part` staging, atomic replace, no re-download of valid files, and failure or
 * cancellation leaving an already valid model intact. The network is injected as a fake fetcher.
 */
class TinyGrooveModelsTest {
    private fun dir(name: String): File = File("build/tmp/tinygroove-models-$name-${System.nanoTime()}").apply { mkdirs() }

    private val files = mapOf(
        "flow.onnx" to "FLOW-BYTES".toByteArray(),
        "decoder.onnx" to "DECODER-BYTES!".toByteArray(),
        "meta.json" to "{\"ok\":true}".toByteArray(),
    )
    private val specs = files.map { (n, b) -> ModelFileSpec(n, "https://example.test/$n", b.size.toLong(), sha256Hex(b)) }

    private class FakeFetcher(
        private val data: Map<String, ByteArray>,
        var failOn: String? = null,
        var corruptShaOn: String? = null,
        var wrongSizeOn: String? = null,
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
            val sha = if (name == corruptShaOn) "0".repeat(64) else sha256Hex(bytes)
            val n = if (name == wrongSizeOn) bytes.size.toLong() - 1 else bytes.size.toLong()
            return n to sha
        }
    }

    @Test fun manifestHasRealV2FilesAndGithubUrls() {
        assertEquals(listOf("flow.onnx", "decoder.onnx", "meta.json"), TinyGrooveManifest.FILES.map { it.name })
        assertEquals(8_991_824L + 5_177_675L + 7_211L, TinyGrooveManifest.TOTAL_BYTES)
        assertEquals(14_176_710L, TinyGrooveManifest.TOTAL_BYTES)
        for (f in TinyGrooveManifest.FILES) {
            assertTrue(f.url.startsWith("https://raw.githubusercontent.com/totomanov/tinygroove/"), f.url)
            assertTrue(f.name.endsWith(".onnx") || f.name == "meta.json")
            assertEquals(64, f.sha256.length)
            assertTrue(f.sizeBytes > 0)
        }
        assertFalse(TinyGrooveManifest.FILES.any { it.name.endsWith(".bin") })
    }

    @Test fun ensureDownloadsVerifiesAndReportsProgress() = runBlocking {
        val d = dir("ok")
        val fetch = FakeFetcher(files)
        val store = TinyGrooveModelStore(d, specs, fetch)
        assertFalse(store.ready())
        val progress = ArrayList<Pair<Long, Long>>()
        val total = store.ensure(progress = { done, all, _ -> progress += done to all })
        assertEquals(store.totalBytes, total)
        assertEquals(store.specs.size, fetch.calls)
        assertTrue(store.ready())
        assertTrue(store.present())
        assertEquals(store.totalBytes, store.presentBytes())
        for ((name, bytes) in files) assertTrue(File(d, name).readBytes().contentEquals(bytes), name)
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".part") }, "no .part left behind")
        assertEquals(total, progress.last().first)
        assertEquals(total, progress.last().second)
        assertFalse(store.ensure() != total, "second ensure returns total too")
        assertEquals(store.specs.size, fetch.calls, "valid files are not downloaded again")
    }

    @Test fun failureLeavesValidFilesIntactAndDeletesPart() = runBlocking {
        val d = dir("fail")
        // flow.onnx and meta.json are already valid; decoder.onnx is missing and its download fails.
        File(d, "flow.onnx").writeBytes(files["flow.onnx"]!!)
        File(d, "meta.json").writeBytes(files["meta.json"]!!)
        assertFalse(storeReady(d, specs))
        val fetch = FakeFetcher(files, failOn = "decoder.onnx")
        val store = TinyGrooveModelStore(d, specs, fetch)
        assertFailsWith<IllegalStateException> { store.ensure() }
        assertTrue(fetch.urls.none { it.endsWith("flow.onnx") || it.endsWith("meta.json") }, "valid files skipped")
        assertTrue(File(d, "flow.onnx").readBytes().contentEquals(files["flow.onnx"]!!), "existing valid file untouched")
        assertTrue(File(d, "meta.json").readBytes().contentEquals(files["meta.json"]!!), "existing valid file untouched")
        assertFalse(File(d, "decoder.onnx").exists(), "failed target never appears")
        assertFalse(File(d, "decoder.onnx.part").exists(), ".part cleaned up on failure")
        assertFalse(store.ready())
    }

    @Test fun checksumOrSizeMismatchRejectsDownload() = runBlocking {
        val d1 = dir("sha")
        val s1 = TinyGrooveModelStore(d1, listOf(specs[0]), FakeFetcher(files, corruptShaOn = "flow.onnx"))
        val e1 = assertFailsWith<IllegalStateException> { s1.ensure() }
        assertTrue(e1.message!!.contains("SHA-256"), e1.message)
        assertFalse(File(d1, "flow.onnx").exists())
        assertFalse(File(d1, "flow.onnx.part").exists())

        val d2 = dir("size")
        val s2 = TinyGrooveModelStore(d2, listOf(specs[0]), FakeFetcher(files, wrongSizeOn = "flow.onnx"))
        val e2 = assertFailsWith<IllegalStateException> { s2.ensure() }
        assertTrue(e2.message!!.contains("Размер"), e2.message)
        assertFalse(File(d2, "flow.onnx").exists())
        assertFalse(File(d2, "flow.onnx.part").exists())
        assertFalse(s2.ready())
    }

    @Test fun stalePartIsCleanedAndCancelAbortsWithoutPart() = runBlocking {
        val d = dir("cancel")
        File(d, "flow.onnx.part").writeBytes("garbage".toByteArray())
        val cancelFetch: ModelFetcher = { _, dest, _, progress ->
            dest.writeBytes(files["flow.onnx"]!!)
            progress(1, 2)
            progress(2, 2) // the store polls cancelled() here and aborts
            1L to sha256Hex(files["flow.onnx"]!!) // never reached: progress(2,2) aborts first
        }
        val store2 = TinyGrooveModelStore(d, listOf(specs[0]), cancelFetch)
        assertFailsWith<kotlinx.coroutines.CancellationException> { store2.ensure(cancelled = { true }) }
        assertFalse(File(d, "flow.onnx").exists(), "cancelled download never replaces the target")
        assertFalse(File(d, "flow.onnx.part").exists(), "partial file removed on cancel")
        assertFalse(store2.ready())

        // With cancellation off, a stale .part from previous run is cleaned and the file appears.
        File(d, "flow.onnx.part").writeBytes("stale".toByteArray())
        val fetch = FakeFetcher(files)
        val store = TinyGrooveModelStore(d, listOf(specs[0]), fetch)
        store.ensure()
        assertTrue(store.ready())
        assertFalse(File(d, "flow.onnx.part").exists())
        assertEquals(1, fetch.calls)
    }

    private fun storeReady(d: File, specs: List<ModelFileSpec>): Boolean = TinyGrooveModelStore(d, specs).ready()
}