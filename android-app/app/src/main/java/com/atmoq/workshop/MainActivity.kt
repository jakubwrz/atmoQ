package com.atmoq.workshop

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.ui.screens.DashboardScreen
import com.atmoq.workshop.ui.screens.GraphsScreen
import com.atmoq.workshop.ui.screens.SettingsScreen
import com.atmoq.workshop.ui.screens.SetupFlowScreen
import com.atmoq.workshop.ui.theme.AtmoColors
import com.atmoq.workshop.ui.theme.AtmoQTheme
import com.atmoq.workshop.ui.theme.FloatingGlassTabBar
import com.atmoq.workshop.ui.theme.GlassTabItem
import com.atmoq.workshop.ui.theme.LiquidGlassBackdrop
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        setContent {
            AtmoQTheme {
                AtmoQRootApp()
            }
        }
    }
}

@Composable
private fun AtmoQRootApp(vm: AtmoQViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.ensureMonitorServiceState()
        }
    }

    val requestNotificationPermissionIfNeeded = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                vm.ensureMonitorServiceState()
            }
        } else {
            vm.ensureMonitorServiceState()
        }
    }

    LaunchedEffect(
        state.isPaired,
        state.notificationPrefs.backgroundMonitorEnabled,
        state.notificationPrefs.notificationsEnabled
    ) {
        if (state.isPaired) {
            val wantsNotifs = state.notificationPrefs.backgroundMonitorEnabled ||
                state.notificationPrefs.notificationsEnabled
            if (wantsNotifs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.ensureMonitorServiceState()
                }
            } else if (state.notificationPrefs.backgroundMonitorEnabled) {
                vm.ensureMonitorServiceState()
            }
        }
    }

    LaunchedEffect(state.toastMessage) {
        if (state.toastMessage != null) {
            delay(2400L)
            vm.consumeToast()
        }
    }

    val showSetup = !state.isPaired
    val backdropLevel = if (showSetup) SafetyLevel.OPTIMAL else state.telemetry.overallLevel

    val tabs = listOf(
        GlassTabItem("Now", Icons.Rounded.Speed),
        GlassTabItem("History", Icons.AutoMirrored.Rounded.ShowChart),
        GlassTabItem("Settings", Icons.Rounded.Tune)
    )

    LiquidGlassBackdrop(safetyLevel = backdropLevel) { backdropState ->
        Box(modifier = Modifier.fillMaxSize()) {
            // Pure white screen + scrolling cards recorded into contentLayer so ONLY
            // the floating bottom dock samples and frosts what passes underneath it.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White)
                    .drawWithContent {
                        backdropState.contentLayer.record {
                            drawRect(Color.White)
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(backdropState.contentLayer)
                    }
                    .statusBarsPadding()
            ) {
                AnimatedContent(
                    targetState = showSetup,
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(200)) },
                    label = "setupGate"
                ) { inSetup ->
                    if (inSetup) {
                        SetupFlowScreen(
                            state = state,
                            isBluetoothEnabled = { vm.isBluetoothEnabled() },
                            onSetStage = { vm.setSetupStage(it) },
                            onStartBleScan = { vm.startBleScan() },
                            onStopBleScan = { vm.stopBleScan() },
                            onConnectBleDevice = { vm.connectBleDevice(it) },
                            onConnectManualIp = { host, port ->
                                vm.connectByIpManual(host, port) { _, _ -> }
                            },
                            onCompleteSetup = { host, port, name, div, notif, vib ->
                                vm.completeSetup(host, port, name, div, notif, vib)
                            },
                            modifier = Modifier.navigationBarsPadding()
                        )
                    } else {
                        Crossfade(
                            targetState = selectedTab,
                            animationSpec = tween(durationMillis = 200),
                            label = "tabCrossfade"
                        ) { tab ->
                            when (tab) {
                                0 -> DashboardScreen(
                                    state = state,
                                    onAcknowledgeHazard = { vm.acknowledgeHazard() },
                                    onSnoozeBuzzer = { vm.snoozeBuzzer(5) }
                                )

                                1 -> GraphsScreen(
                                    state = state,
                                    onSelectRange = { range ->
                                        vm.hapticTick()
                                        vm.selectHistoryRange(range)
                                    }
                                )

                                else -> SettingsScreen(
                                    state = state,
                                    isLiveUpdatesApiSupported = vm.isLiveUpdatesApiSupported(),
                                    canPostPromotedLiveUpdates = { vm.canPostPromotedLiveUpdates() },
                                    onOpenLiveUpdatesSystemSettings = {
                                        runCatching {
                                            context.startActivity(vm.buildManageLiveUpdatesIntent())
                                        }
                                    },
                                    onUpdateNotificationPrefs = { vm.updateNotificationPrefs(it) },
                                    onRequestNotificationPermission = requestNotificationPermissionIfNeeded,
                                    onToggleBackgroundMonitor = { vm.setBackgroundMonitoring(it) },
                                    onTestPhoneVibration = { vm.testPhoneVibration(it) },
                                    onUpdateDeviceConfig = { vm.updateDeviceConfig(it) },
                                    onTestBuzzer = {
                                        vm.hapticTick()
                                        vm.testBuzzer()
                                    },
                                    onCalibrateAir = {
                                        vm.hapticTick()
                                        vm.calibrateAirBaseline()
                                    },
                                    onUnpairDevice = {
                                        vm.hapticTick()
                                        selectedTab = 0
                                        vm.unpairDevice()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (!showSetup) {
                // Clean solid white non-glass toast pill
                state.toastMessage?.let { msg ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 88.dp, start = 24.dp, end = 24.dp)
                            .shadow(6.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.08f))
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(1.dp, Color(0xFFE6E8EE), CircleShape)
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AtmoColors.Obsidian
                        )
                    }
                }

                // The ONLY Liquid Glass element: flat floating bottom dock
                FloatingGlassTabBar(
                    items = tabs,
                    selectedIndex = selectedTab,
                    onSelect = { idx ->
                        if (idx != selectedTab) {
                            vm.hapticTick()
                            selectedTab = idx
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                )
            }
        }
    }
}
