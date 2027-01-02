package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Contract for the hidden Tutor feature: the master switch is off, and every UI entrance
 * (detail card button, My FM-1 hardware panel, Settings panel, Screen.Tutor route) is
 * behind it. Code, lessons and stored data stay in place so it can be brought back.
 */
class TutorHiddenTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate")
    private fun app(name: String): String = File(appDir, name).readText()

    @Test fun tutorIsDisabledByTheMasterFlag() {
        val common = app("Common.kt")
        assertTrue(common.contains("const val TUTOR_ENABLED = false"), "TUTOR_ENABLED must be false")
        assertFalse(common.contains("const val TUTOR_ENABLED = true"), "the UI switch must stay off")
    }

    @Test fun detailCardTutorButtonIsBehindTheFlag() {
        val detail = app("DetailScreen.kt")
        val flag = detail.indexOf("if (TUTOR_ENABLED)")
        val button = detail.indexOf("vm.openTutor(canon)")
        assertTrue(flag >= 0, "DetailScreen guards the tutor block with TUTOR_ENABLED")
        assertTrue(button > flag, "the tutor button sits inside the guarded block")
        // The only call into openTutor from a screen is the guarded detail card.
        val callers = appDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "kt" && it.name != "CrateViewModel.kt" }
            .filter { it.readText().contains("openTutor(") }
            .map { it.name }
        assertEquals(listOf("DetailScreen.kt"), callers, "only the guarded detail card calls openTutor")
    }

    @Test fun myFm1AndSettingsPanelsAreBehindTheFlag() {
        val unit = app("UnitScreens.kt")
        assertTrue(unit.contains("if (TUTOR_ENABLED) TutorHardwarePanel(vm, e)"), "My FM-1 hardware panel hidden")
        assertTrue(unit.contains("if (TUTOR_ENABLED) TutorSettingsPanel(vm)"), "Settings tutor panel hidden")
        assertFalse(Regex("(?m)^\\s*TutorHardwarePanel\\(").containsMatchIn(unit), "no unguarded hardware panel")
        assertFalse(Regex("(?m)^\\s*TutorSettingsPanel\\(").containsMatchIn(unit), "no unguarded settings panel")
    }

    @Test fun screenTutorRouteAndViewModelOpenersAreGuarded() {
        assertTrue(
            app("MainActivity.kt").contains("is Screen.Tutor -> if (TUTOR_ENABLED) { TutorScreen(vm, s.id) }"),
            "Screen.Tutor does not render TutorScreen while disabled",
        )
        val vm = app("CrateViewModel.kt")
        assertTrue(vm.contains("fun openTutor(e: CatalogEntry) {\n        if (!TUTOR_ENABLED) return"), "openTutor exits when disabled")
        assertTrue(vm.contains("fun startPhysicalTutor(e: CatalogEntry? = tutorEntry) {\n        if (!TUTOR_ENABLED) return"), "startPhysicalTutor exits when disabled")
    }

    @Test fun assistantCopyDoesNotPointAtHiddenTutorSettings() {
        val assistant = app("AssistantScreen.kt")
        assertFalse(assistant.contains("настройки Tutor"), "assistant hint must not mention Tutor settings")
        assertFalse(assistant.contains("из настроек Tutor"), "assistant panel must not mention Tutor settings")
    }

    @Test fun readmeDocumentsTheHiddenTutor() {
        val readme = File("../README.md").readText()
        assertTrue(readme.contains("Tutor (скрыт из интерфейса"), "README says Tutor is hidden")
        assertTrue(readme.contains("TUTOR_ENABLED = false"), "README names the flag")
    }
}