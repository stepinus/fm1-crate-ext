package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the Tutor stage's UX contract in the app source. Compose pointer-through cannot be
 * exercised in a JVM test without an instrumented device, so this checks the invariants that make
 * the overlay non-blocking, card-free and the two step modes real:
 * - nothing on the stage consumes touches across the screen (no full-screen consumeTouches);
 * - the overlay is a full-screen dim with an even-odd spotlight window, a transparent annotation
 *   (no Surface / Material Button / card) and a thin leader line;
 * - the pipeline and the owner's gestures are separate paths (TutorMatcher, reportPress/reportTurn);
 * - the "Выполнить за меня" action exists, copy shows no raw commands/URLs, fonts are bundled.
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
        assertTrue("TutorMatcher(" in src, "owner gestures must be matched against the step's ops")
        assertTrue("onUserPress" in src && "onUserTurn" in src, "user gestures must be reported separately from the pipeline")
        assertTrue("reportPress(id)" in src && "reportTurn(encoder, n)" in src, "only the on-screen controls report user input")
        assertTrue("Выполнить за меня" in src, "the step must offer the run-for-me action")
        // The pipeline writes straight to the emulator, never through the user-input callbacks.
        assertTrue("x.key(op.id, true)" in src && "x.turn(op.encoder, op.clicks)" in src)
    }

    @Test fun overlayIsDimWithSpotlightAndTransparentAnnotation() {
        val src = appSource("TutorEmulator.kt") ?: return
        assertTrue("PathFillType.EvenOdd" in src, "the dim needs an even-odd spotlight window")
        assertTrue("TutorDimAlpha" in src, "the whole screen must be dimmed")
        assertTrue("TutorOverlay.callout(" in src && "TutorOverlay.connector(" in src, "annotation + leader line geometry")
        assertTrue("quadraticBezierTo" in src || "quadraticTo" in src, "the leader line is drawn as a curve")
        assertFalse("Surface(" in src, "the tutor overlay must not use Material Surface cards")
        val material = Regex("\\b(Button|ElevatedButton|FilledTonalButton|OutlinedButton|TextButton|FilterChip|Surface|Card)\\(|BorderStroke|shadowElevation|MaterialTheme\\.colorScheme\\.surface\\.copy")
        assertFalse(material.containsMatchIn(src), "the tutor overlay still uses Material kit: ${material.find(src)?.value}")
        assertTrue("GhostButton(" in src && "GhostIcon(" in src, "minimal ghost controls")
        assertTrue("BasicText(" in src && "indication = null" in src, "text-only controls without Material ripple/fill")
    }

    @Test fun annotationShowsHumanCopyAndABareTextLinkOnly() {
        val src = appSource("TutorEmulator.kt") ?: return
        assertTrue("TutorOverlay.MANUAL_LABEL" in src, "the manual is a small text link")
        assertFalse("Text(src" in src, "the raw source URL must never be printed")
        assertTrue("TutorPipeline.narrate(" in src, "pipeline actions are shown as human Russian copy")
        assertFalse("TutorPipeline.describe(" in src, "raw emulator commands must not leak into the UI")
        assertFalse("play " in src.replace("playground", ""), "no raw 'play ...' command copy in the stage")
    }

    @Test fun tutorFontsAreBundledWithTheirLicences() {
        val theme = appSource("Theme.kt") ?: return
        assertTrue("Unbounded" in theme && "Onest" in theme, "the overlay uses the bundled Unbounded + Onest families")
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        var root: File? = null
        while (dir != null) {
            if (File(dir, "app/src/main/res/font").isDirectory) { root = dir; break }
            dir = dir.parentFile
        }
        val r = root ?: return
        assertTrue(File(r, "app/src/main/res/font/unbounded.ttf").isFile, "Unbounded font asset")
        assertTrue(File(r, "app/src/main/res/font/onest.ttf").isFile, "Onest font asset")
        assertTrue(File(r, "app/src/main/assets/licenses/OFL-Unbounded.txt").isFile, "Unbounded OFL licence")
        assertTrue(File(r, "app/src/main/assets/licenses/OFL-Onest.txt").isFile, "Onest OFL licence")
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