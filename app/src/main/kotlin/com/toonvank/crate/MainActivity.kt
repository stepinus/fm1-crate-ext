@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import fm1.core.Flow

class MainActivity : ComponentActivity() {
    private val vm: CrateViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CrateTheme(vm.themeMode, vm.materialYou) { Root(vm) } }
        if (savedInstanceState == null) shared(intent)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); shared(intent) }
    private fun shared(i: Intent?) { when (i?.action) {
        Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.receive(it.take(100_000)) }
        // Stage 8: opt-in USB auto-reconnect on the attach intent already declared in the manifest.
        android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED -> vm.onUsbAttached()
    } }
}

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.ASSISTANT -> Icons.Rounded.ChatBubble
        Tab.MY_FM1 -> Icons.Rounded.Piano
        Tab.FW_HUB -> Icons.Rounded.Explore
        Tab.SETTINGS -> Icons.Rounded.Settings
    }

private fun badge(vm: CrateViewModel, t: Tab): String? = when (t) {
    Tab.MY_FM1 -> vm.updates.size
    Tab.FW_HUB -> vm.queue.size
    else -> 0
}.takeIf { it > 0 }?.toString()

@Composable
fun Root(vm: CrateViewModel) {
    val snack = remember { SnackbarHostState() }
    val grid = rememberLazyGridState()
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    // Asked for when there is something to show: the progress of an install.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val confirming = vm.flow is Flow.Confirm
    LaunchedEffect(confirming) { if (confirming && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    // Back: close the open screen, else the sub-section, else return to the main tab (My FM1).
    BackHandler(vm.stack.isNotEmpty() || vm.tab != Tab.MY_FM1 || vm.myFm1Section != MyFm1Section.HOME ||
        (vm.tab == Tab.FW_HUB && vm.fwHubSection != FwHubSection.CATALOG) ||
        (vm.tab == Tab.SETTINGS && vm.settingsSection != SettingsSection.LIST)) {
        when {
            vm.stack.isNotEmpty() -> vm.back()
            vm.tab == Tab.FW_HUB && vm.fwHubSection != FwHubSection.CATALOG -> vm.fwHubSection = FwHubSection.CATALOG
            vm.tab == Tab.SETTINGS && vm.settingsSection != SettingsSection.LIST -> vm.settingsSection = SettingsSection.LIST
            vm.tab == Tab.MY_FM1 && vm.myFm1Section != MyFm1Section.HOME -> vm.myFm1Section = MyFm1Section.HOME
            else -> vm.goTab(Tab.MY_FM1)
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(vm.stack.lastOrNull(), transitionSpec = { (fadeIn() + scaleIn(initialScale = .94f)) togetherWith fadeOut() }, label = "screen") { s ->
            when (s) {
                null -> Scaffold(bottomBar = {
                    ShortNavigationBar {
                        for (t in Tab.entries) ShortNavigationBarItem(
                            selected = vm.tab == t, onClick = { vm.goTab(t) },
                            icon = { BadgedBox({ badge(vm, t)?.let { Badge { Text(it) } } }) { Icon(t.icon, null) } },
                            label = { Text(t.label) },
                        )
                    }
                }) { pad ->
                    Box(Modifier.padding(bottom = pad.calculateBottomPadding())) {
                        when (vm.tab) {
                            Tab.ASSISTANT -> AssistantScreen(vm)
                            Tab.MY_FM1 -> MyFm1Screen(vm)
                            Tab.FW_HUB -> FwHubScreen(vm, grid)
                            Tab.SETTINGS -> SettingsScreen(vm)
                        }
                    }
                }
                is Screen.Detail -> DetailScreen(vm, s.id)
                is Screen.Preview -> PreviewScreen(vm, s)
                is Screen.Tutor -> if (TUTOR_ENABLED) { TutorScreen(vm, s.id) }
                Screen.Dig -> DigScreen(vm)
                Screen.Perform -> PerformScreen(vm)
            }
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding(), Alignment.BottomCenter) { SnackbarHost(snack) }
        vm.flow?.let { InstallScreen(vm, it) }
    }
}