package fm1.core

import ai.koog.agents.core.tools.SimpleTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 1 safety: tool classes (read/reversible/destructive) over the whole registry, the
 * «План → Подтвердить» gate that no destructive tool can bypass, the auto-snapshot + «Откатить»,
 * and honest reachability/profile refusals (no false "готово").
 */
class ToolSafetyTest {
    private fun lcpState() = LcpState(
        available = true,
        hello = LcpReply.HelloReply(1, 1, 0, 47, 0x9F, 8, 32, 36, 5, 0, 10),
        selected = LcpReply.TrackSelected(10, 2, 2, 0, 0),
        transport = LcpReply.TransportState(10, 0, 0, 0, 0, 0, 0, 1280),
        scene = LcpReply.SceneState(10, 3, 0x7F, 0, 0, 0),
        sceneMask = 1,
        patterns = LcpReply.PatternState(10, listOf(1, 0, 2, 0, 0, 0, 0, 0), List(8) { Lcp.NONE_7 }, 1L),
        tracks = (0..7).associateWith { t -> LcpReply.TrackInfo(10, t, t + 1, 1, 0, 0, 0, 0, 0, 0, "T${t + 1}", 0) },
        params = mapOf(
            "2:4" to LcpParam(2, 4, Lcp.PF_AVAIL, 0, 127, 64, null, "K1", "64"),
            "2:0" to LcpParam(2, 0, Lcp.PF_AVAIL, 0, 4096, 2000, null, "MASTER", "2000"),
        ),
        rev = 10,
    )

    private fun gatedSet(dev: Stage1FakeDevice = Stage1FakeDevice(lcp = lcpState())): AssistantToolSet =
        AssistantToolSet(dev, gated = true, maxOps = 1000)

    @Test fun everyRegisteredToolIsClassifiedAndDestructiveSetIsKnown() {
        val set = AssistantToolSet(Stage1FakeDevice())
        val names = set.tools.map { it.name }.toSet()
        assertEquals(set.tools.size, names.size, "tool names are unique")
        assertTrue(names.containsAll(ToolSafety.DESTRUCTIVE), "destructive registry entries exist: missing ${ToolSafety.DESTRUCTIVE - names}")
        assertTrue(names.containsAll(ToolSafety.READ), "read registry entries exist: missing ${ToolSafety.READ - names}")
        assertTrue(names.containsAll(ToolSafety.REVERSIBLE), "reversible registry entries exist: missing ${ToolSafety.REVERSIBLE - names}")
        assertTrue((ToolSafety.READ intersect ToolSafety.REVERSIBLE).isEmpty(), "no tool is both read and reversible")
        assertTrue((ToolSafety.READ intersect ToolSafety.DESTRUCTIVE).isEmpty(), "no tool is both read and destructive")
        for (n in names) {
            assertNotNull(ToolSafety.classOf(n))
        }
        // Spot checks: the classes the roadmap names.
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_template_apply"))
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_bank_commit"))
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_lcp_pattern_clear"))
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_lcp_preset_step"))
        assertEquals(ToolClass.READ, ToolSafety.classOf("fm1_manual_read"))
        assertEquals(ToolClass.READ, ToolSafety.classOf("fm1_status"))
        assertEquals(ToolClass.REVERSIBLE, ToolSafety.classOf("fm1_button"))
        // Manual tools are read-only and repeat-exempt-safe: they never count as destructive.
        for (t in listOf("fm1_manual_outline", "fm1_manual_read", "fm1_manual_search")) {
            assertEquals(ToolClass.READ, ToolSafety.classOf(t))
            assertFalse(ToolSafety.wouldMutate(t, "{}"))
        }
        // Plan-only forms do not mutate; confirming forms do.
        assertFalse(ToolSafety.wouldMutate("fm1_template_apply", """{"template":"va-starter","confirm":false}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_template_apply", """{"template":"va-starter","confirm":true}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_bank_commit", """{"plan_id":"p1","confirm":false}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_bank_commit", """{"plan_id":"p1","confirm":true}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_lcp_project_save", """{"slot":2,"allowReplace":false}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_lcp_project_save", """{"slot":2,"allowReplace":true}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_lcp_pattern_clone", """{"trk":0,"src":0,"dst":1,"overwrite":false}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_lcp_pattern_clone", """{"trk":0,"src":0,"dst":1,"overwrite":true}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_lcp_pattern_clear", """{"trk":0,"pat":1}"""))
    }

    /**
     * Production gate: with `gated=true` (what AssistantAgent.runTurn always uses) every
     * destructive tool called with mutating args is held as a card and nothing runs.
     */
    @Test fun noDestructiveToolBypassesTheConfirmDialog() = runBlocking<Unit> {
        val set = gatedSet()
        val mutatingArgs = mapOf(
            "fm1_template_apply" to """{"template":"va-starter","confirm":true}""",
            "fm1_bank_commit" to """{"plan_id":"p1","confirm":true}""",
            "fm1_lcp_pattern_clear" to """{"trk":0,"pat":1}""",
            "fm1_lcp_pattern_clone" to """{"trk":0,"src":0,"dst":1,"overwrite":true}""",
            "fm1_lcp_clip_paste" to """{"kind":0,"src_trk":0,"src_pat":0,"dst_trk":0,"dst_pat":1}""",
            "fm1_lcp_scene_clear" to """{"scene":2}""",
            "fm1_lcp_scene_create" to """{"scene":2}""",
            "fm1_lcp_project_save" to """{"slot":2,"allowReplace":true}""",
            "fm1_lcp_project_load" to """{"slot":2,"allowDiscard":true}""",
            "fm1_lcp_song_edit_slot" to """{"slot":0,"scene":1}""",
            "fm1_lcp_song_action" to """{"action":"clear","confirm":true}""",
            "fm1_lcp_preset_step" to """{"dir":1}""",
            "fm1_lcp_menu_action" to """{"rowName":"SAVE TO","delta":0,"opt":-1}""",
            "fm1_lcp_confirm" to """{"yes":true}""",
            "fm1_midi_record_steps" to """{"trk":0,"confirm":true}""",
            "fm1_kit_build" to """{"name":"GenKit","slot":0,"count":11,"confirm":true}""",
            "shrub_arrangement" to """{"action":"record","bars":4,"confirm":true}""",
            "fm1_ai_append" to """{"trk":-1,"model":"drumsedge","bars":2,"confirm":true}""",
            "fm1_ai_develop" to """{"trk":0,"mode":"continuation","model":"drumsedge","bars":2,"confirm":true}""",
            "fm1_ai_assist" to """{"action":"start","trk":1,"model":"drumsedge","bars":2,"ahead":2,"confirm":true}""",
        )
        assertEquals(ToolSafety.DESTRUCTIVE, mutatingArgs.keys, "the test covers every destructive tool")
        for ((tool, args) in mutatingArgs) {
            assertTrue(ToolSafety.wouldMutate(tool, args), "$tool mutating args recognised")
            var ran = 0
            val out = set.track(tool, args) { ran++; "EXECUTED" }
            assertEquals(0, ran, "$tool must not run before confirmation")
            assertTrue(out.contains("\"confirm_required\":true"), "$tool returns the plan card")
            val card = set.pending ?: error("$tool: pending card recorded")
            assertEquals(tool, card.tool)
            assertTrue(card.targets.isNotEmpty(), "$tool: card lists affected targets")
            assertNotNull(card.snapshot, "$tool: auto-snapshot taken before the destructive call")
            val json = Json.parseToJsonElement(out).jsonObject
            assertEquals(tool, json["tool"]!!.jsonPrimitive.content)
            assertTrue(json["targets"]!!.jsonArray.isNotEmpty())
            set.dismissPending()
            assertNull(set.pending)
        }
        // Second identical attempt is also held (nothing slipped through as a repeat).
        var ran = 0
        set.track("fm1_lcp_pattern_clear", """{"trk":0,"pat":1}""") { ran++; "EXECUTED" }
        assertEquals(0, ran)
        assertNotNull(set.pending)

        // «Подтвердить» runs exactly the held call; the snapshot becomes the rollback point.
        val res = set.confirmPending()
        assertEquals("EXECUTED", res)
        assertEquals(1, ran)
        assertNull(set.pending)
        assertTrue(set.rollbackAvailable)
    }

    @Test fun nonMutatingAndReadCallsPassWithoutDialog() = runBlocking<Unit> {
        val set = gatedSet()
        assertEquals("OK", set.track("fm1_button", """{"button":"PLAY"}""") { "OK" })
        assertNull(set.pending)
        assertEquals("OK", set.track("fm1_manual_read", """{"manual_id":"loom8","section_id":"midi"}""") { "OK" })
        assertEquals("OK", set.track("fm1_lcp_pattern_clear", """{"trk":0,"pat":1}""") { "OK" }.let { out ->
            assertContains(out, "confirm_required")
            set.dismissPending()
            "OK"
        })
        // Plan-only destructive forms (confirm=false / overwrite=false) are not held.
        assertEquals("PLAN", set.track("fm1_template_apply", """{"template":"va-starter","confirm":false}""") { "PLAN" })
        assertNull(set.pending)
        // Ungated test sets exercise tools directly (no dialog) — production always uses gated=true.
        val raw = AssistantToolSet(Stage1FakeDevice())
        assertEquals("DIRECT", raw.track("fm1_lcp_pattern_clear", """{"trk":0,"pat":1}""") { "DIRECT" })
        val agent = listOf("src/jvmMain/kotlin/fm1/core/AssistantAgent.kt", "../core/src/jvmMain/kotlin/fm1/core/AssistantAgent.kt").map(::File).first { it.isFile }
        assertTrue(agent.readText().contains("gated = true"), "AssistantAgent always enables the destructive gate")
    }

    @Test fun destructiveLcpToolIsHeldThenRollbackRestoresTheSnapshot() = runBlocking<Unit> {
        val lcp = lcpState()
        val dev = Stage1FakeDevice(lcp = lcp)
        val set = gatedSet(dev)
        val out = set.lcpPatternClear.execute(Fm1LcpPatternClearArgs(trk = 0, pat = 1))
        assertContains(out, "confirm_required")
        assertFalse(dev.commands.any { it.first == Lcp.CMD_PATTERN_CLEAR }, "PATTERN_CLEAR not sent before confirm")
        val card = set.pending!!
        assertEquals(listOf("Паттерн P2 на треке T1 — все шаги стираются"), card.targets)
        assertContains(card.toJson(), "confirm_required")
        assertContains(card.snapshot!!.summary(), "сцена 4")
        assertContains(card.snapshot!!.summary(), "темп 128.0")

        val confirmed = set.confirmPending()
        assertContains(confirmed, "pattern cleared")
        assertTrue(dev.commands.any { it.first == Lcp.CMD_PATTERN_CLEAR })

        dev.commands.clear()
        val rolled = set.rollbackLast()
        assertContains(rolled, "Откат выполнен")
        assertContains(rolled, "шаги паттернов")  // honest limit of the snapshot
        val cmd = dev.commands.firstOrNull { it.first == Lcp.CMD_SCENE_SELECT }
        assertNotNull(cmd, "scene restored")
        assertEquals(3, cmd.second[0], "scene 4 back (0-based 3)")
        val tempo = dev.commands.firstOrNull { it.first == Lcp.CMD_TEMPO_SET }
        assertNotNull(tempo, "tempo restored")
        val track = dev.commands.firstOrNull { it.first == Lcp.CMD_SELECT_TRACK }
        assertNotNull(track, "selected track restored")
        assertEquals(2, track.second[0])
        assertTrue(dev.commands.any { it.first == Lcp.CMD_PATTERN_SELECT && it.second == listOf(0, 1) }, "T1 pattern restored")
        assertTrue(dev.commands.any { it.first == Lcp.CMD_PARAM_SET && it.second[0] == 2 && it.second[1] == 4 }, "K1 value restored")
        assertFalse(dev.commands.any { it.first == Lcp.CMD_PARAM_SET && it.second[1] == 0 }, "MASTER is never rewritten by rollback")
        assertFalse(set.rollbackAvailable, "snapshot is spent after one rollback")
        assertContains(set.rollbackLast(), "не было подтверждённых")
    }

    @Test fun rollbackIsHonestWhenLcpWasNotAvailable() = runBlocking<Unit> {
        val dev = Stage1FakeDevice(lcp = LcpState(available = false))
        val set = gatedSet(dev)
        set.track("fm1_lcp_pattern_clear", """{"trk":0,"pat":0}""") { error("must not run") }
        assertTrue(set.rollbackLast().contains("откат недоступен"))
        // Confirming a held call without LCP still records the snapshot; rollback says it cannot restore.
        assertNotNull(set.pending)
        set.confirmPending()
        val rolled = set.rollbackLast()
        assertContains(rolled, "Откат недоступен")
        assertContains(rolled, "LCP не был активен")
    }

    @Test fun reachabilityAndProfileRefuseHonestly() {
        val off = DeviceSnapshot(connected = false)
        assertContains(Reachability.check(off, Reachability.Need.ANY) ?: "", Reachability.NOT_FOUND)
        assertContains(Reachability.profileLine(off), "офлайн-подготовка")

        val stock = DeviceSnapshot(connected = true, firmware = "x0x", transport = "usb")
        assertContains(Reachability.check(stock, Reachability.Need.LOOM8_REMOTE) ?: "", Reachability.WRONG_PROFILE)
        assertContains(Reachability.check(stock, Reachability.Need.LCP) ?: "", Reachability.WRONG_PROFILE)

        val loomNoLcp = DeviceSnapshot(connected = true, firmware = "loom8", version = "0.46", transport = "usb", lcp = false, lcpReason = "no_hello_reply")
        assertContains(Reachability.check(loomNoLcp, Reachability.Need.LCP) ?: "", "LOOM-8 Control 0.47")
        assertNull(Reachability.check(loomNoLcp, Reachability.Need.LOOM8_REMOTE))
        assertContains(Reachability.profileLine(loomNoLcp), "без LCP")
        assertContains(Reachability.profileLine(loomNoLcp), "банк/restore: доступны")

        val ble = DeviceSnapshot(connected = true, firmware = "loom8", version = "0.47", transport = "ble", lcp = true)
        assertContains(Reachability.check(ble, Reachability.Need.USB_ONLY) ?: "", Reachability.NEEDS_USB)
        assertNull(Reachability.check(ble, Reachability.Need.LCP), "LCP works over BLE")
        assertContains(Reachability.profileLine(ble), "банк/restore: только USB")

        val usb = ble.copy(transport = "usb")
        assertNull(Reachability.check(usb, Reachability.Need.USB_ONLY))
        assertContains(Reachability.profileLine(usb), "LCP v1")
    }
}