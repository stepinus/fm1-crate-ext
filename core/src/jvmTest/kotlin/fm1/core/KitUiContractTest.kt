package fm1.core

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source-level contract for the «Make a kit» block (official Samples page kit.js):
 * the SamplesScreen has the block with start-from / name / 11 keys / K1..K8 / save, state lives in
 * AssistantManager (not in remember), the manager commits the changed bank BEFORE KIT_PUT and reads
 * the kit back with KIT_GET, and the kit data/NOTICE/README/CHANGELOG are wired.
 */
class KitUiContractTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate")
    private fun app(name: String): String {
        val f = File(appDir, name)
        assertTrue(f.isFile, "expected app source ${f.path}")
        return f.readText()
    }

    @Test fun makeAKitBlockSaveFlowAndDocsAreWired() {
        val screen = app("SamplesScreen.kt")
        val manager = app("AssistantManager.kt")

        // UI block exists with all required pieces.
        assertTrue(screen.contains("Make a kit"), "the «Make a kit» block exists in SamplesScreen")
        assertTrue(screen.contains("Make a kit (свой кит K1..K8)"), "block title names K1..K8")
        assertTrue(screen.contains("Start from"), "start-from picker")
        assertTrue(screen.contains("Имя кита (ASCII, ≤11)"), "name field ≤11 ASCII")
        assertTrue(screen.contains("Клавиша "), "11 black keys rendered in a loop")
        assertTrue(screen.contains("for (k in 0 until kl.keyCount)"), "keys loop over the layout key count (11)")
        assertTrue(screen.contains("user "), "own sample choices from the draft (user N)")
        assertTrue(screen.contains("\"m\$m\"") && screen.contains("\"f\$s\"") && screen.contains("\"u\$i\""), "model/factory/user option ids")
        assertTrue(screen.contains("if (m != kl.sampleModel)"), "sample model is not offered as a drum model (kit.js filter)")
        assertTrue(screen.contains("K\${i + 1}") && screen.contains("On the FM-1, save to (K1..K8)"), "K1..K8 slot picker")
        assertTrue(screen.contains("Сохранить кит") && screen.contains("kitSave()"), "save button calls kitSave()")
        assertTrue(screen.contains("kitRefresh()") && screen.contains("kitSetFrom") && screen.contains("kitSetName"))
        assertTrue(screen.contains("kitSetKeyModel") && screen.contains("kitSetKeyFactory") && screen.contains("kitSetKeyUser") && screen.contains("kitSetSlot"))
        assertTrue((screen.contains("KIT_NAMES") && screen.contains("kitGet")) || screen.contains("kitRefresh"), "kit names/get wired")
        assertTrue(screen.contains("Readback: "), "readback shown")
        assertTrue(screen.contains("Изменения банка будут записаны ПЕРВЫМИ"), "UI warns that the bank commits first")
        // state lives in the manager, not in remember
        assertTrue(screen.contains("st.kitLayout") && screen.contains("st.kitKeys") && screen.contains("st.kitName") && screen.contains("st.kitSlot"))
        assertFalse(Regex("""remember\s*\{[^}]*\bkit(Name|Keys|Layout|Slot|Base)\b""").containsMatchIn(screen), "no kit state in remember")
        assertTrue(
            manager.contains("val kitLayout: KitLayout? = null") &&
                manager.contains("val kitKeys: List<KitKeyChoice>") &&
                manager.contains("val kitName: String = \"My kit\"") &&
                manager.contains("val kitSlot: Int = 0"),
            "kit state fields in AssistantUiState",
        )

        // Manager: kitdata.json from assets; KIT_NAMES/KIT_GET via KitClient; KitSaver validates first,
        // then commits the changed bank BEFORE kitPut.
        assertTrue(manager.contains("assets.open(\"samples/kitdata.json\")"), "kitdata.json loaded from assets")
        assertTrue(manager.contains("KitLayout.parse("), "layout parsed from kitdata.json")
        assertTrue(manager.contains("KitClient(controller, layout).kitNames()"), "KIT_NAMES read")
        assertTrue(manager.contains("KitClient(controller, layout).kitGet(slot)"), "KIT_GET for start-from user kits")
        val save = manager.substringAfter("fun kitSave()").substringBefore("\n    // ---- temporary Models lab")
        val iPlan = save.indexOf("planFromDraft(draft)")
        val iCommit = save.indexOf("session.commit(plan.planId, confirm = true)")
        val iPut = save.indexOf("kitClient.kitPut(slot, img)")
        val iGet = save.indexOf("kitClient.kitGet(slot)")
        val iSaver = save.indexOf("KitSaver(")
        assertTrue(iSaver in 0 until iPut, "kitSave uses KitSaver")
        assertTrue(iPlan in 0 until iCommit && iCommit < iPut, "bank plan+commit come before KIT_PUT")
        assertTrue(iPut < iGet, "KIT_PUT then KIT_GET readback")
        assertTrue(save.contains("kitPut") && save.contains("kitGet") && save.contains("kitNames()"), "put/get/names in kitSave")
        assertTrue(manager.contains("kitRcText(res.rc)"), "LOOM-8's rc shown as text")
        assertTrue(manager.contains("host reads KIT_NAMES") || manager.contains("KIT_NAMES"), "KIT_NAMES documented")

        // Core constants and protocol (samples.c values).
        val bankKt = File("../core/src/commonMain/kotlin/fm1/core/SampleBank.kt").readText()
        assertTrue(bankKt.contains("const val CMD_KIT_PUT = 31"), "CMD_KIT_PUT = 31")
        assertTrue(bankKt.contains("const val CMD_KIT_GET = 33"), "CMD_KIT_GET = 33")
        assertTrue(bankKt.contains("const val CMD_KIT_NAMES = 34"), "CMD_KIT_NAMES = 34")

        // Bundled kitdata.json is the official 14 123-byte file.
        val kitdata = File("../app/src/main/assets/samples/kitdata.json")
        assertTrue(kitdata.isFile, "samples/kitdata.json bundled in assets")
        val bytes = kitdata.readBytes()
        assertEquals(14123, bytes.size, "official kitdata.json size")
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("d942d3b190e017b2562e40b7d81b379d689f6680b16b797c4d3f226c9196767f", sha)

        // NOTICE / README / CHANGELOG attribution.
        val notice = File("../NOTICE.md").readText()
        assertTrue(notice.contains("app/src/main/assets/samples/kitdata.json") && notice.contains("14 123 B"), "NOTICE lists kitdata.json + size")
        assertTrue(notice.contains("kit.js") && notice.contains("MPL-2.0"), "NOTICE attributes kit.js (MPL-2.0)")
        assertTrue(notice.contains("d942d3b190e017b2562e40b7d81b379d689f6680b16b797c4d3f226c9196767f"), "NOTICE has kitdata SHA-256")
        assertTrue(File("../README.md").readText().contains("Make a kit"), "README mentions Make a kit")
        assertTrue(File("../CHANGELOG.md").readText().contains("Make a kit"), "CHANGELOG Unreleased mentions Make a kit")
    }
}
