package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the LOOM-8 wiki embedded in the assistant system prompt: the essential sections are there,
 * every `fm1_*` tool it tells the model to call exists in the live registry, and the prompt stays
 * compact enough to send on every turn.
 */
class AssistantManualTest {
    private class NoopDevice : AssistantDevice {
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot()
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    private val registry: Set<String> by lazy { AssistantToolSet(NoopDevice()).tools.map { it.name }.toSet() }

    @Test fun manualMentionsOnlyRegisteredTools() {
        val mentioned = Regex("""\bfm1_[a-z0-9_]+""").findAll(AssistantManual.PROMPT).map { it.value }.toSet()
        assertTrue(mentioned.isNotEmpty(), "the manual must name concrete tools")
        val unknown = mentioned - registry
        assertTrue(unknown.isEmpty(), "manual names tools that do not exist: $unknown")
        // And the tool surface is still the expected 56 tools (12 base + 36 LCP + 8 bank).
        assertEquals(56, registry.size, "tool registry changed: ${registry.sorted()}")
    }

    @Test fun manualCoversPlatformLcpRecipeAndBankWorkflow() {
        val p = AssistantManual.PROMPT
        assertTrue(p.contains("Мануал LOOM-8"), "manual title")
        for (needle in listOf(
            "PAT LEN", "SCALE", "DIRECTION", "соло", "сцена", "16", "PID",
            "LOOM-8 Control (0.47)", "available:false", "не повторяй LCP-инструменты",
            "минимал техно", "4-on-floor", "kick", "hat", "clap",
            "fm1_lcp_status", "fm1_lcp_tempo", "fm1_lcp_drum_step_toggle", "fm1_lcp_transport",
            "fm1_lcp_track_steps", "fm1_lcp_menu_action", "fm1_lcp_confirm", "fm1_lcp_project_save",
            "fm1_bank_list_staged", "fm1_bank_plan_add_sample", "fm1_bank_commit", "fm1_bank_read",
            "confirm", "planId", "allowFactoryReplace", "factory",
            "не поддерживается", "SONG_STATE", "x0x", "fm1_button", "fm1_note",
        )) {
            assertTrue(p.contains(needle), "manual is missing: $needle")
        }
        assertFalse(p.contains("fm1_lcp_get_presets"), "unsupported preset tools must not be invented")
    }

    @Test fun manualIsIncludedInSystemPromptEvenWithCustomRules() {
        val session = ChatSession(id = "s", title = "t")
        val defaultPrompt = AssistantAgent.systemPrompt(AssistantSettings(), session)
        assertTrue(defaultPrompt.contains(AssistantManual.PROMPT), "built-in prompt carries the manual")
        assertTrue(defaultPrompt.contains(AssistantAgent.DEFAULT_SYSTEM.take(60)))
        val custom = AssistantAgent.systemPrompt(AssistantSettings(systemPrompt = "CUSTOM: будь краток"), session)
        assertTrue(custom.contains("CUSTOM: будь краток"))
        assertTrue(custom.contains(AssistantManual.PROMPT), "manual stays even with owner's custom prompt")
        assertFalse(custom.contains(AssistantAgent.DEFAULT_SYSTEM.take(40)))
    }

    @Test fun promptStaysCompact() {
        val total = AssistantAgent.DEFAULT_SYSTEM.length + AssistantManual.PROMPT.length
        assertTrue(AssistantManual.PROMPT.length in 4000..16000, "manual size ${AssistantManual.PROMPT.length} chars")
        assertTrue(total < 20000, "system prompt is $total chars; look at trimming before it grows further")
    }
}