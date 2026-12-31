package com.openradio.twrmessenger.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.openradio.twrmessenger.ui.screens.ChatScreen
import com.openradio.twrmessenger.ui.screens.DeviceDiscoveryScreen
import com.openradio.twrmessenger.ui.screens.DeviceInfoScreen
import com.openradio.twrmessenger.ui.screens.NodeSettingsScreen
import com.openradio.twrmessenger.viewmodel.ChatViewModel
import kotlinx.coroutines.flow.collectLatest

enum class AppDestination(val label: String, val icon: ImageVector) {
    DEVICES("Devices", Icons.Filled.Search),
    CHAT("Chat", Icons.Filled.Email),
    INFO("Info", Icons.Filled.Info),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/** Single-Activity shell: four tabs (Devices, Chat [primary], Info, Settings) plus the snackbar host. */
@Composable
fun TwrMessengerApp(viewModel: ChatViewModel) {
    val snackbarHostState = remember { SnackbarHostState() }
    var destination by rememberSaveable { mutableStateOf(AppDestination.CHAT) }

    // Show the newest alert immediately; older queued alerts are skipped rather than shown late.
    LaunchedEffect(viewModel) {
        viewModel.alerts.collectLatest { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                withDismissAction = true,
                duration = SnackbarDuration.Short,
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppDestination.entries.forEach { item ->
                    NavigationBarItem(
                        selected = destination == item,
                        onClick = { destination = item },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (destination) {
                AppDestination.DEVICES -> DeviceDiscoveryScreen(
                    viewModel = viewModel,
                    onNavigateToChat = { destination = AppDestination.CHAT },
                )
                AppDestination.CHAT -> ChatScreen(viewModel = viewModel)
                AppDestination.INFO -> DeviceInfoScreen(viewModel = viewModel)
                AppDestination.SETTINGS -> NodeSettingsScreen(viewModel = viewModel)
            }
        }
    }
}
