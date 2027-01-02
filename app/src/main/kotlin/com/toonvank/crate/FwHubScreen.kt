package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fm1.core.HUB_URL

/**
 * The FW Hub tab: Catalog (Discover with search, filters, shelves, sorting), Saved collection
 * (the Library) and the hub account. Public ratings/reviews from thefirmwarehub.com are shown
 * on cards and in Detail; they are not GitHub stars.
 */
@Composable
fun FwHubScreen(vm: CrateViewModel, grid: LazyGridState) {
    LaunchedEffect(Unit) { vm.loadPublicRatings() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("FW Hub", style = MaterialTheme.typography.headlineMedium)
                Text(
                    when (vm.fwHubSection) {
                        FwHubSection.CATALOG -> "Каталог The Firmware Hub · рейтинг сообщества — thefirmwarehub.com"
                        FwHubSection.SAVED -> "Сохранённая коллекция · установка и локальные файлы"
                        FwHubSection.ACCOUNT -> "Аккаунт The Firmware Hub"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(vm.fwHubSection == FwHubSection.CATALOG, { vm.fwHubSection = FwHubSection.CATALOG }, { Text("Каталог") })
            FilterChip(vm.fwHubSection == FwHubSection.SAVED, { vm.fwHubSection = FwHubSection.SAVED }, { Text("Сохранённые" + if (vm.queue.isNotEmpty()) " (${vm.queue.size})" else "") })
            FilterChip(vm.fwHubSection == FwHubSection.ACCOUNT, { vm.fwHubSection = FwHubSection.ACCOUNT }, { Text("Аккаунт" + if (vm.hub.email != null) " ✓" else "") })
        }
        Box(Modifier.weight(1f)) {
            when (vm.fwHubSection) {
                FwHubSection.CATALOG -> DiscoverScreen(vm, grid)
                FwHubSection.SAVED -> LibraryScreen(vm)
                FwHubSection.ACCOUNT -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
                    HubPanel(vm)
                    Panel {
                        Text("Публичные рейтинги и отзывы", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Рейтинги и отзывы сообщества (The Firmware Hub) показываются в карточках и на странице прошивки без входа в аккаунт. " +
                                "Они не связаны с GitHub stars. Если хаб недоступен, рейтинги просто скрываются.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val c = androidx.compose.ui.platform.LocalContext.current
                        TextButton({ c.web("$HUB_URL") }, contentPadding = PaddingValues(0.dp)) { Text("thefirmwarehub.com") }
                    }
                }
            }
        }
    }
}
