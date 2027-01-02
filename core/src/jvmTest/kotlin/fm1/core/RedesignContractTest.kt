package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Source contracts of the v0.8.0-beta.7 redesign: 4 tabs, gating, theme, local files, hub ratings. */
class RedesignContractTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate").canonicalFile
    private fun source(name: String): String = File(appDir, name).readText()

    @Test fun fourTabsOnly() {
        val vm = source("CrateViewModel.kt")
        val main = source("MainActivity.kt")
        val tabEnum = Regex("""enum class Tab\([^)]*\)\s*\{([^}]*)\}""").find(vm)?.groupValues?.get(1).orEmpty()
        assertTrue(tabEnum.contains("ASSISTANT(\"Assistant\")"), "Assistant tab")
        assertTrue(tabEnum.contains("MY_FM1(\"My FM1\")"), "My FM1 tab")
        assertTrue(tabEnum.contains("FW_HUB(\"FW Hub\")"), "FW Hub tab")
        assertTrue(tabEnum.contains("SETTINGS(\"Settings\")"), "Settings tab")
        for (old in listOf("DISCOVER(", "QUEUE(", "SCREEN(", "SAMPLES(", "MODELS(", "UNIT(")) {
            assertFalse(tabEnum.contains(old), "old tab $old is gone")
        }
        assertTrue(main.contains("Tab.ASSISTANT -> AssistantScreen(vm)"), "Assistant tab screen")
        assertTrue(main.contains("Tab.MY_FM1 -> MyFm1Screen(vm)"), "My FM1 tab screen")
        assertTrue(main.contains("Tab.FW_HUB -> FwHubScreen(vm, grid)"), "FW Hub tab screen")
        assertTrue(main.contains("Tab.SETTINGS -> SettingsScreen(vm)"), "Settings tab screen")
        assertFalse(main.contains("Tab.MODELS"), "no Models tab")
        assertFalse(main.contains("Tab.SAMPLES"), "no Samples tab")
        assertFalse(main.contains("Tab.DISCOVER"), "no Discover tab")
        // Settings gear removed from the Assistant top bar and Discover.
        assertFalse(source("AssistantScreen.kt").contains("Icons.Rounded.Settings"), "Assistant has no Settings gear")
        assertFalse(source("DiscoverScreen.kt").contains("Screen.Settings"), "Discover has no Settings entry")
    }

    @Test fun myFm1IsLoom8OnlyWithSectionsAndModes() {
        val unit = source("UnitScreens.kt")
        assertTrue(unit.contains("FM-1 · LOOM-8"), "device card is LOOM-8 only")
        assertFalse(unit.contains("LOOM8.let") || unit.contains("Fm1Firmware.X0X"), "no firmware/profile switcher in the device card")
        assertTrue(unit.contains("MyFm1Section.SAMPLES"), "Samples section")
        assertTrue(unit.contains("MyFm1Section.MODES"), "Modes section")
        assertTrue(unit.contains("MyFm1Section.BACKUPS"), "Backups section")
        assertTrue(unit.contains("BackupPanel(vm)"), "GitHub Gist / JSON backups live in My FM1 → Бэкапы")
        assertTrue(unit.contains("\"Bluetooth MIDI\""), "BLE connect lives in My FM1 → Режимы")
        assertTrue(unit.contains("ScreenScreen(vm, embedded = true)"), "screen mirror lives in Режимы")
        assertTrue(unit.contains("if (TUTOR_ENABLED) TutorHardwarePanel(vm, e)"), "Tutor panel gated")
        assertTrue(unit.contains("if (TUTOR_ENABLED) TutorSettingsPanel(vm)"), "Tutor settings gated")
    }

    @Test fun settingsAreGroupedSubScreensAndDarkByDefault() {
        val unit = source("UnitScreens.kt")
        val vm = source("CrateViewModel.kt")
        val theme = source("Theme.kt")
        for (s in listOf("SettingsSection.DEVICE", "SettingsSection.ASSISTANT", "SettingsSection.APPEARANCE", "SettingsSection.STORAGE", "SettingsSection.SOURCES", "SettingsSection.SYNC", "SettingsSection.ABOUT")) {
            assertTrue(unit.contains(s), "settings section $s exists")
        }
        assertTrue(unit.contains("Тёмная (по умолчанию)"), "dark is the default option")
        assertTrue(unit.contains("Material You"), "Material You is an option")
        assertTrue(vm.contains("getOrDefault(ThemeMode.DARK)"), "theme pref defaults to dark")
        assertTrue(vm.contains("putString(\"theme_mode\""), "theme is persisted")
        assertTrue(theme.contains("fun CrateTheme(mode: ThemeMode = ThemeMode.DARK, materialYou: Boolean = false"), "CrateTheme takes mode")
        assertTrue(theme.contains("materialYou && Build.VERSION.SDK_INT >= 31"), "dynamic colours only as an option")
        assertTrue(source("MainActivity.kt").contains("CrateTheme(vm.themeMode, vm.materialYou)"), "theme wired to state")
    }

    @Test fun deviceGatingAndLocalFileAndHubRatingsAreWired() {
        val vm = source("CrateViewModel.kt")
        val samples = source("SamplesScreen.kt")
        val models = source("ModelsScreen.kt")
        val detail = source("DetailScreen.kt")
        val list = source("ListScreens.kt")
        val local = source("LocalFileUi.kt")
        val hub = source("FwHubScreen.kt")
        val common = source("Common.kt")

        assertTrue(vm.contains("DeviceMatcher.capabilities("), "capabilities come from the core matcher")
        assertTrue(vm.contains("var deviceCaps by mutableStateOf"), "capabilities exposed to UI")
        assertTrue(samples.contains("caps.canWriteBank"), "bank read/write is gated by USB + LOOM-8")
        assertTrue(samples.contains("caps.canWriteKit"), "kit save is gated")
        assertTrue(samples.contains("Офлайн-подготовка работает"), "offline preparation is explained")
        assertTrue(models.contains("caps.canUseLcp"), "pattern apply is gated by LCP")
        assertTrue(detail.contains("HubPublicRating(vm, e, altId = canon.id)"), "public hub rating in Detail")
        assertTrue(detail.contains("LocalFileSection(vm, e)"), "attach local file in Detail")
        assertTrue(list.contains("LocalFileIcon(vm, e)"), "attach/install local file in the saved collection")
        assertTrue(local.contains("Прикрепить файл"), "attach button text")
        assertTrue(local.contains("Установить из файла"), "install-from-file button")
        assertTrue(local.contains("Заменить файл"), "replace-file button")
        assertTrue(local.contains("thefirmwarehub.com"), "rating source is labelled")
        assertTrue(vm.contains("fun loadPublicRatings(") && vm.contains("fun loadHubReviews("), "public ratings/reviews loaders")
        assertTrue(vm.contains("var localFirmware by mutableStateOf"), "local firmware state")
        assertTrue(hub.contains("FwHubSection.SAVED -> LibraryScreen(vm)"), "Saved section is the Library")
        assertTrue(hub.contains("FwHubSection.ACCOUNT ->"), "Account section")
        assertTrue(common.contains("thefirmwarehub.com"), "card shows the hub rating source")
        assertTrue(common.contains("vm.catalogRatings[e.id]"), "card shows the public hub rating")
    }
}