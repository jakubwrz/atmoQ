package com.atmoq.workshop.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.NotificationPrefs
import com.atmoq.workshop.model.VibrationPattern
import com.atmoq.workshop.ui.theme.AtmoColors
import com.atmoq.workshop.ui.theme.GlassSecondaryButton
import com.atmoq.workshop.ui.theme.GlassSegmentedControl
import com.atmoq.workshop.ui.theme.GlassSliderRow
import com.atmoq.workshop.ui.theme.GlassSwitchRow
import com.atmoq.workshop.ui.theme.LiquidGlassCard
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: AtmoQUiState,
    isLiveUpdatesApiSupported: Boolean,
    canPostPromotedLiveUpdates: () -> Boolean,
    onOpenLiveUpdatesSystemSettings: () -> Unit,
    onUpdateNotificationPrefs: (NotificationPrefs) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleBackgroundMonitor: (Boolean) -> Unit,
    onTestPhoneVibration: (VibrationPattern) -> Unit,
    onUpdateDeviceConfig: (DeviceConfig) -> Unit,
    onTestBuzzer: () -> Unit,
    onCalibrateAir: () -> Unit,
    onUnpairDevice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val prefs = state.notificationPrefs
    val cfg = state.deviceConfig
    val patterns = VibrationPattern.entries
    val lifecycleOwner = LocalLifecycleOwner.current
    var capsuleAllowed by remember { mutableStateOf(canPostPromotedLiveUpdates()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                capsuleAllowed = canPostPromotedLiveUpdates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var airLimit by remember(cfg.airDangerAqi) { mutableIntStateOf(cfg.airDangerAqi) }
    var noiseLimit by remember(cfg.noiseDangerDb) { mutableFloatStateOf(cfg.noiseDangerDb) }
    var nameInput by remember(cfg.deviceName) { mutableStateOf(cfg.deviceName) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineLarge,
                color = AtmoColors.TextPrimary
            )
        }

        // Alerts & Vibration
        item {
            LiquidGlassCard {
                Text(
                    text = "Alerts & Vibration",
                    style = MaterialTheme.typography.titleLarge,
                    color = AtmoColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))

                GlassSwitchRow(
                    title = "Notifications",
                    subtitle = "Warn when air or noise exceeds norms",
                    checked = prefs.notificationsEnabled
                ) { enabled ->
                    if (enabled) onRequestNotificationPermission()
                    onUpdateNotificationPrefs(prefs.copy(notificationsEnabled = enabled))
                }

                GlassSwitchRow(
                    title = "Phone Vibration",
                    subtitle = "Vibrate on hazard",
                    checked = prefs.vibrationEnabled
                ) { enabled ->
                    onUpdateNotificationPrefs(prefs.copy(vibrationEnabled = enabled))
                }

                Spacer(Modifier.height(6.dp))
                GlassSegmentedControl(
                    options = patterns.map { it.label },
                    selectedIndex = patterns.indexOf(prefs.vibrationPattern).coerceAtLeast(0),
                    onSelect = { idx ->
                        onUpdateNotificationPrefs(prefs.copy(vibrationPattern = patterns[idx]))
                    }
                )
                Spacer(Modifier.height(8.dp))

                GlassSwitchRow(
                    title = "Magic Capsule & Live Updates",
                    subtitle = "Live AQI & dB pill in Honor Magic Capsule and status bar",
                    checked = prefs.backgroundMonitorEnabled
                ) { enabled ->
                    if (enabled) onRequestNotificationPermission()
                    onToggleBackgroundMonitor(enabled)
                    capsuleAllowed = canPostPromotedLiveUpdates()
                }

                if (prefs.backgroundMonitorEnabled && isLiveUpdatesApiSupported && !capsuleAllowed) {
                    Spacer(Modifier.height(6.dp))
                    GlassSecondaryButton(
                        label = "Allow Live Capsule in System Settings",
                        icon = Icons.Rounded.NotificationsActive,
                        onClick = onOpenLiveUpdatesSystemSettings,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                }

                GlassSwitchRow(
                    title = "UNO Q Buzzer (D12)",
                    subtitle = "Sound hardware alarm on hazard",
                    checked = cfg.buzzerEnabled
                ) { enabled ->
                    onUpdateDeviceConfig(cfg.copy(buzzerEnabled = enabled))
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassSecondaryButton(
                        label = "Test Vibration",
                        icon = Icons.Rounded.Vibration,
                        onClick = { onTestPhoneVibration(prefs.vibrationPattern) },
                        modifier = Modifier.weight(1f)
                    )
                    GlassSecondaryButton(
                        label = "Test Buzzer",
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        onClick = onTestBuzzer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Healthy Norms
        item {
            LiquidGlassCard {
                Text(
                    text = "Healthy Norms",
                    style = MaterialTheme.typography.titleLarge,
                    color = AtmoColors.TextPrimary
                )
                Spacer(Modifier.height(8.dp))

                GlassSliderRow(
                    title = "Air Limit",
                    valueLabel = "$airLimit AQI",
                    value = airLimit.toFloat(),
                    valueRange = 60f..250f,
                    onValueChange = { airLimit = it.roundToInt() },
                    onValueChangeFinished = {
                        onUpdateDeviceConfig(cfg.withAirDangerLimit(airLimit))
                    }
                )

                GlassSliderRow(
                    title = "Noise Limit",
                    valueLabel = "${noiseLimit.roundToInt()} dB",
                    value = noiseLimit,
                    valueRange = 75f..100f,
                    onValueChange = { noiseLimit = it.roundToInt().toFloat() },
                    onValueChangeFinished = {
                        onUpdateDeviceConfig(cfg.withNoiseDangerLimit(noiseLimit))
                    }
                )
            }
        }

        // Device
        item {
            LiquidGlassCard {
                Text(
                    text = "Arduino UNO Q",
                    style = MaterialTheme.typography.titleLarge,
                    color = AtmoColors.TextPrimary
                )
                Spacer(Modifier.height(6.dp))
                val deviceSubtitle = buildList {
                    if (state.isBleConnected) add("Bluetooth connected")
                    else if (!state.pairedBleAddress.isNullOrBlank()) add("Bluetooth paired")
                    if (state.unoQHost.isNotBlank()) add("${state.unoQHost}:${state.unoQPort}")
                }.joinToString(" · ").ifBlank { "Paired" }

                Text(
                    text = deviceSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = AtmoColors.TextMuted
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Workshop Name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = AtmoColors.TextPrimary,
                            unfocusedTextColor = AtmoColors.TextPrimary,
                            focusedBorderColor = AtmoColors.Obsidian,
                            unfocusedBorderColor = Color(0xFFD5DAE3),
                            focusedLabelColor = AtmoColors.Obsidian,
                            unfocusedLabelColor = AtmoColors.TextMuted
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    if (nameInput.trim() != cfg.deviceName && nameInput.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        GlassSecondaryButton(
                            label = "Save",
                            onClick = { onUpdateDeviceConfig(cfg.copy(deviceName = nameInput.trim())) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                GlassSwitchRow(
                    title = "A0 Voltage Divider (10 kΩ / 20 kΩ)",
                    subtitle = "Scale divided MiCS-5524 output",
                    checked = cfg.useVoltageDivider
                ) { checked ->
                    onUpdateDeviceConfig(cfg.copy(useVoltageDivider = checked))
                }

                Spacer(Modifier.height(10.dp))
                GlassSecondaryButton(
                    label = "Calibrate Clean Air (A0)",
                    icon = Icons.Rounded.Tune,
                    onClick = onCalibrateAir,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = AtmoColors.Hairline)
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TextButton(onClick = onUnpairDevice) {
                        Text(
                            text = "Unpair Arduino UNO Q",
                            style = MaterialTheme.typography.labelMedium,
                            color = AtmoColors.HazardRed
                        )
                    }
                }
            }
        }
    }
}
