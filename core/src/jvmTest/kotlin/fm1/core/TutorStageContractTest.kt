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
        // The dim uses the shared darker alpha (0.60) from TutorOverlay, not the old 0.36.
        assertTrue("TutorOverlay.DIM_ALPHA" in src, "the stage must use TutorOverlay.DIM_ALPHA")
        assertFalse("0.36f" in src, "the old light 0.36 dim must be gone")
        val shadowAlpha = Regex("tutorShadow\\s*=\\s*Shadow\\(Color\\.Black\\.copy\\(alpha = \\.([0-9]+)f\\)").find(src)
            ?.groupValues?.get(1)?.toFloatOrNull()
        assertTrue(shadowAlpha != null && shadowAlpha >= 0.9f, "text shadow must stay strong on the darker dim, was $shadowAlpha")
        val shadowBlur = Regex("blurRadius = ([0-9.]+)f").find(src)?.groupValues?.get(1)?.toFloatOrNull()
        assertTrue(shadowBlur != null && shadowBlur >= 8f, "text shadow blur: $shadowBlur")
        assertTrue("TutorOverlay.callout(" in src && "TutorOverlay.connector(" in src, "annotation + leader line geometry")
        assertTrue("quadraticBezierTo" in src || "quadraticTo" in src, "the leader line is drawn as a curve")
        assertFalse("Surface(" in src, "the tutor overlay must not use Material Surface cards")
        val material = Regex("\\b(Button|ElevatedButton|FilledTonalButton|OutlinedButton|TextButton|FilterChip|Surface|Card)\\(|BorderStroke|shadowElevation|MaterialTheme\\.colorScheme\\.surface\\.copy")
        assertFalse(material.containsMatchIn(src), "the tutor overlay still uses Material kit: ${material.find(src)?.value}")
        assertTrue("GhostButton(" in src && "GhostIcon(" in src, "minimal ghost controls")
        assertTrue("BasicText(" in src && "indication = null" in src, "text-only controls without Material ripple/fill")
    }

    @Test fun physicalTutorIsVisibleFromTutorUnitAndSettingsAndShowsDetection() {
        val tutor = appSource("TutorScreen.kt") ?: return
        val phys = appSource("TutorPhysical.kt") ?: return
        val unit = appSource("UnitScreens.kt") ?: return
        val stage = appSource("TutorEmulator.kt") ?: return
        val vm = appSource("CrateViewModel.kt") ?: return
        // Visible entry points: Tutor screen, My FM-1, Settings (TutorPhysicalPanel) and the overlay.
        assertTrue("TutorHardwarePanel(" in tutor, "Tutor screen must offer the physical FM-1 tutor")
        assertTrue("TutorHardwarePanel(" in unit, "My FM-1 must offer the physical FM-1 tutor")
        assertTrue("TutorHardwarePanel(" in phys && "TutorPhysicalPanel(" in phys, "shared hardware panel/entry")
        assertTrue("Тутор на FM-1" in phys, "the entry is labelled 'Тутор на FM-1'")
        assertTrue("ТУТОР НА FM-1" in stage, "the emulator overlay must offer the hardware tutor")
        assertTrue("TutorSettingsPanel(" in tutor, "Settings keeps the Tutor settings")
        // Shows the connected device and leads to TutorPhysicalStage.
        assertTrue("usbFm1Name" in vm && "tutorPhysicalDevice" in vm, "connected device name is in state")
        assertTrue("TutorPhysicalStage(" in tutor, "the entry leads to the physical stage")
        assertTrue("TutorFirmwareDetectionLine(" in phys, "UI shows detected firmware/version or hint")
        assertTrue("TutorFirmwareSelector(" in phys, "explicit firmware selector with default/hint")
        // Detection: SR HELLO probe + USB name heuristic auto-sets tutor_physical_firmware.
        assertTrue("Fm1FirmwareDetector.detect(" in vm, "connection probes the firmware")
        assertTrue("Loom8SysEx.srHello()" in (coreSource("FirmwareDetect.kt") ?: ""), "probe uses LOOM-8 SR HELLO")
        assertTrue("putString(\"tutor_physical_firmware\", firmware.id)" in vm, "detected firmware is saved")
    }

    @Test fun tutorButtonLabelDependsOnFirmwareNotHardcodedX0x() {
        val detail = appSource("DetailScreen.kt") ?: return
        assertFalse("learn x0x" in detail, "the Detail tutor button must not hardcode 'learn x0x'")
        assertTrue("Tutor.tutorLabel(" in detail, "the Detail tutor button follows the entry's firmware")
        assertTrue("fun tutorLabel(" in (coreSource("Tutor.kt") ?: ""), "labels live in core Tutor")
        assertFalse("Тутор LOOM-8" in detail && "Тутор x0x" in detail, "no per-firmware branches copied into the UI")
    }

    private fun coreSource(name: String): String? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "core/src/commonMain/kotlin/fm1/core/$name")
            if (f.isFile) return f.readText()
            dir = dir.parentFile
        }
        return null
    }

    @Test fun annotationShowsHumanCopyAndABareTextLinkOnly() {
        val src = appSource("TutorEmulator.kt") ?: return
        assertTrue("TutorOverlay.MANUAL_LABEL" in src, "the manual is a small text link")
        assertFalse("Text(src" in src, "the raw source URL must never be printed")
        assertTrue("TutorPipeline.narrate(" in src, "pipeline actions are shown as human Russian copy")
        assertFalse("TutorPipeline.describe(" in src, "raw emulator commands must not leak into the UI")
        assertFalse("play " in src.replace("playground", ""), "no raw 'play ...' command copy in the stage")
    }

    @Test fun emulatorScreensHaveASmallDrawOnlyDeviceBezel() {
        val bezel = appSource("EmuBezel.kt") ?: return
        // A bezel is pure drawing: a thin dark rim, a hairline chamfer and an amber accent, no card.
        assertTrue("Canvas(" in bezel, "the bezel is drawn, not a container")
        assertTrue("drawRoundRect(" in bezel && "Stroke(" in bezel, "the bezel needs a stroked housing rim")
        assertTrue("Brush.verticalGradient(" in bezel && "Brush.horizontalGradient(" in bezel, "soft inner shadow on every side")
        assertTrue("RoundedCornerShape(corner)" in bezel, "the bezel follows the screen's rounded corners")
        for (banned in listOf("pointerInput", "clickable", "consumeTouches", "Surface(", "Card(", "Button(")) {
            assertFalse(banned in bezel, "the bezel must not take touches or become a Material card: $banned")
        }
        // The rim stays small: at most 4 dp of housing and at most 8 dp of inner shadow.
        val rim = Regex("rim: Dp = ([0-9.]+)\\.dp").find(bezel)?.groupValues?.get(1)?.toFloatOrNull()
        val shade = Regex("shade: Dp = ([0-9.]+)\\.dp").find(bezel)?.groupValues?.get(1)?.toFloatOrNull()
        assertTrue(rim != null && rim in 1.5f..4f, "the bezel rim must be thin (1.5..4 dp), was $rim")
        assertTrue(shade != null && shade in 2f..8f, "the bezel shadow must be light (2..8 dp), was $shade")

        // Applied consistently on both emulator screens: Try it (Preview) and the Tutor stage.
        val preview = appSource("PreviewScreen.kt") ?: return
        assertTrue("EmuBezel(" in preview, "the Try it emulator screen needs the bezel")
        assertTrue("clip(RoundedCornerShape(16.dp))" in preview, "the Try it LCD keeps its clip and geometry")
        val tutor = appSource("TutorEmulator.kt") ?: return
        assertTrue(tutor.split("EmuBezel(").size - 1 >= 2, "the tutor stage needs the bezel on its LCD and around the whole screen")
        assertFalse(Regex("EmuBezel\\([^)]*pointerInput").containsMatchIn(tutor), "the tutor bezel must not take pointer input")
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