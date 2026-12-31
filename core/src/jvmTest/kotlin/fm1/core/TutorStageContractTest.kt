package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the Tutor stage's UX contract in the app source. Compose pointer-through cannot be
 * exercised in a JVM test without an instrumented device, so this checks the invariants that make
 * the overlay non-blocking and the two step modes real:
 * - nothing on the stage consumes touches across the screen (no full-screen consumeTouches);
 * - the annotation is a small chip (TutorOverlay.tag) plus a translucent card, and the pipeline
 *   and the owner's gestures are separate paths (TutorMatcher, reportPress/reportTurn);
 * - the "Выполнить за меня" action exists and non-x0x firmware is gated.
 */
class TutorStageContractTest {
    private fun appSource(name: String): String? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/kotlin/com/toonvank/crate/$name")
            if (f.isFile) return f.readText()
            dir = dir.parentFile
        }
        return null
    }

    @Test fun stageOverlayIsPointerThroughAndOffersBothManualAndAutoModes() {
        val src = appSource("TutorEmulator.kt") ?: return
        assertFalse("consumeTouches" in src, "something on the tutor stage still swallows touches")
        assertFalse("pointerInput(Unit)" in src, "a full-screen pointerInput would block the emulator")
        assertTrue("TutorOverlay.tag(" in src, "the step needs a small annotation chip next to its control")
        assertTrue("TutorMatcher(" in src, "owner gestures must be matched against the step's ops")
        assertTrue("onUserPress" in src && "onUserTurn" in src, "user gestures must be reported separately from the pipeline")
        assertTrue("reportPress(id)" in src && "reportTurn(encoder, n)" in src, "only the on-screen controls report user input")
        assertTrue("Выполнить за меня" in src, "the step must offer the run-for-me action")
        assertTrue("copy(alpha = .86f)" in src, "the annotation card must stay translucent")
        // The pipeline writes straight to the emulator, never through the user-input callbacks.
        assertTrue("x.key(op.id, true)" in src && "x.turn(op.encoder, op.clicks)" in src)
    }

    @Test fun screenGatesTutorToX0xAndPicksAGoal() {
        val src = appSource("TutorScreen.kt") ?: return
        assertTrue("Tutor.X0X_ONLY" in src, "non-x0x firmware must show the x0x-only note")
        assertTrue("TutorGoalPicker" in src, "the owner must be able to pick LIVE / PRODUCTION / OTHER")
        assertTrue("TutorGoal.LIVE" in src && "TutorGoal.PRODUCTION" in src && "TutorGoal.OTHER" in src)
        assertTrue("loadBundledTutor" in src, "the main path starts the bundled JSON lesson")
    }

    @Test fun bundledTutorLessonsAreAssetsAndTheEngineLoadsThemWithoutNetwork() {
        val vm = appSource("CrateViewModel.kt") ?: return
        assertTrue("assets/tutor/" in appSource("TutorScreen.kt").orEmpty() || "assets/tutor" in appSource("TutorScreen.kt").orEmpty())
        assertTrue("tutor/x0x_live.json" in vm && "tutor/x0x_production.json" in vm && "tutor/x0x_tour.json" in vm,
            "LIVE, PRODUCTION and OTHER map to bundled JSON files")
        assertTrue("bundledTutor" in vm && "loadBundledTutor" in vm, "the engine loads bundled lessons as the main path")
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        var assets: File? = null
        while (dir != null) {
            val d = File(dir, "app/src/main/assets/tutor")
            if (d.isDirectory) { assets = d; break }
            dir = dir.parentFile
        }
        val a = assets ?: return
        for (name in listOf("x0x_live.json", "x0x_production.json", "x0x_tour.json")) {
            assertTrue(File(a, name).isFile, "$name is bundled in app assets")
        }
    }
}