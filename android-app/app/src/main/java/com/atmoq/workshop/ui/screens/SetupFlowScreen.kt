package com.atmoq.workshop.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.BleSetupStage
import com.atmoq.workshop.ui.theme.AtmoColors
import com.atmoq.workshop.ui.theme.GlassPrimaryButton
import com.atmoq.workshop.ui.theme.GlassSecondaryButton
import com.atmoq.workshop.ui.theme.GlassSwitchRow
import com.atmoq.workshop.ui.theme.LiquidGlassCard

@Composable
fun SetupFlowScreen(
    state: AtmoQUiState,
    isBluetoothEnabled: () -> Boolean,
    onSetStage: (BleSetupStage) -> Unit,
    onStartBleScan: () -> Unit,
    onStopBleScan: () -> Unit,
    onConnectBleDevice: (String) -> Unit,
    onConnectManualIp: (String, Int) -> Unit,
    onCompleteSetup: (
        host: String,
        port: Int,
        deviceName: String,
        useDivider: Boolean,
        notifications: Boolean,
        vibration: Boolean
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val requiredBlePerms = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    val blePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            onStartBleScan()
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val beginBluetoothScan = {
        val allGranted = requiredBlePerms.all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            onStartBleScan()
        } else {
            blePermLauncher.launch(requiredBlePerms)
        }
    }

    DisposableEffect(Unit) {
        onDispose { onStopBleScan() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        AnimatedContent(
            targetState = state.bleStage,
            transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(180)) },
            modifier = Modifier.align(Alignment.Center),
            label = "setupStage"
        ) { stage ->
            when (stage) {
                BleSetupStage.WELCOME -> WelcomeStage(
                    onStart = beginBluetoothScan,
                    onManualIp = { onSetStage(BleSetupStage.MANUAL_IP) }
                )

                BleSetupStage.SCANNING -> ScanningStage(
                    state = state,
                    bluetoothOn = isBluetoothEnabled(),
                    onOpenBluetoothSettings = {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    },
                    onRescan = beginBluetoothScan,
                    onSelectDevice = { onConnectBleDevice(it.address) },
                    onManualIp = {
                        onStopBleScan()
                        onSetStage(BleSetupStage.MANUAL_IP)
                    }
                )

                BleSetupStage.CONNECTING_BLE -> BusyStage(
                    title = "Pairing with AtmoQ…",
                    subtitle = "Establishing Bluetooth connection"
                )

                BleSetupStage.PERSONALIZE -> PersonalizeStage(
                    state = state,
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onFinish = { name, divider, notif, vib ->
                        val resolvedHost = state.bleProvisionStatus.ip.ifBlank { state.unoQHost }
                        val resolvedPort = state.bleProvisionStatus.port.takeIf { it > 0 } ?: 7000
                        onCompleteSetup(resolvedHost, resolvedPort, name, divider, notif, vib)
                    },
                    onBackToScan = beginBluetoothScan
                )

                BleSetupStage.MANUAL_IP -> ManualIpStage(
                    initialHost = state.unoQHost,
                    isBusy = state.isBleBusy,
                    error = state.bleError,
                    onConnect = onConnectManualIp,
                    onBackToBluetooth = beginBluetoothScan
                )
            }
        }
    }
}

@Composable
private fun WelcomeStage(
    onStart: () -> Unit,
    onManualIp: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LiquidGlassCard(
            cornerRadius = 34.dp,
            padding = 28.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFF6F7F9))
                        .border(1.dp, Color(0xFFECEEF3), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Air,
                        contentDescription = null,
                        tint = AtmoColors.Obsidian,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    text = "Set up AtmoQ",
                    style = MaterialTheme.typography.headlineLarge,
                    color = AtmoColors.TextPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Plug in your Arduino UNO Q monitor and keep your phone nearby to pair over Bluetooth.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AtmoColors.TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(26.dp))
                GlassPrimaryButton(
                    label = "Start Setup",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = onStart,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        TextButton(onClick = onManualIp) {
            Text(
                text = "Connect by IP instead",
                style = MaterialTheme.typography.labelMedium,
                color = AtmoColors.TextMuted
            )
        }
    }
}

@Composable
private fun ScanningStage(
    state: AtmoQUiState,
    bluetoothOn: Boolean,
    onOpenBluetoothSettings: () -> Unit,
    onRescan: () -> Unit,
    onSelectDevice: (com.atmoq.workshop.model.BleDiscoveredDevice) -> Unit,
    onManualIp: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radar")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1900, easing = LinearEasing), RepeatMode.Restart),
        label = "radarPulse"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LiquidGlassCard {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                    if (state.isBleBusy) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(
                                color = AtmoColors.Obsidian.copy(alpha = (1f - pulse) * 0.22f),
                                radius = size.minDimension * 0.48f * pulse,
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF111114).copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.BluetoothSearching,
                            contentDescription = null,
                            tint = AtmoColors.Obsidian,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (state.isBleBusy) "Looking for AtmoQ…" else "Select your device",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AtmoColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Make sure your UNO Q is powered on.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AtmoColors.TextSecondary
                )

                state.bleError?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelMedium,
                        color = AtmoColors.HazardRed,
                        textAlign = TextAlign.Center
                    )
                }

                if (!bluetoothOn) {
                    Spacer(Modifier.height(14.dp))
                    GlassPrimaryButton(
                        label = "Turn On Bluetooth",
                        onClick = onOpenBluetoothSettings,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (state.bleDevices.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    state.bleDevices.forEach { dev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFFF8F9FB))
                                .border(1.dp, Color(0xFFECEEF3), RoundedCornerShape(18.dp))
                                .clickable { onSelectDevice(dev) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = dev.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AtmoColors.TextPrimary
                                )
                                Text(
                                    text = "Tap to pair · Signal ${dev.rssi} dBm",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AtmoColors.TextMuted
                                )
                            }
                            Text(
                                text = "Pair",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = AtmoColors.ModerateBlue
                            )
                        }
                    }
                } else if (!state.isBleBusy) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "No AtmoQ monitor found nearby.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AtmoColors.TextMuted
                    )
                }

                Spacer(Modifier.height(14.dp))
                GlassSecondaryButton(
                    label = if (state.isBleBusy) "Scanning…" else "Scan Again",
                    icon = Icons.Rounded.Refresh,
                    onClick = onRescan,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onManualIp) {
            Text(
                text = "Connect by IP instead",
                style = MaterialTheme.typography.labelMedium,
                color = AtmoColors.TextMuted
            )
        }
    }
}

@Composable
private fun BusyStage(title: String, subtitle: String) {
    LiquidGlassCard(padding = 28.dp) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(
                color = AtmoColors.Obsidian,
                strokeWidth = 3.dp,
                modifier = Modifier.size(36.dp)
            )
            Spacer(Modifier.height(18.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = AtmoColors.TextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = AtmoColors.TextSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun PersonalizeStage(
    state: AtmoQUiState,
    onRequestNotificationPermission: () -> Unit,
    onFinish: (name: String, divider: Boolean, notifications: Boolean, vibration: Boolean) -> Unit,
    onBackToScan: () -> Unit
) {
    var name by remember(state.deviceConfig.deviceName) {
        mutableStateOf(state.deviceConfig.deviceName)
    }
    var useDivider by remember(state.deviceConfig.useVoltageDivider) {
        mutableStateOf(state.deviceConfig.useVoltageDivider)
    }
    var notifications by remember(state.notificationPrefs.notificationsEnabled) {
        mutableStateOf(state.notificationPrefs.notificationsEnabled)
    }
    var vibration by remember(state.notificationPrefs.vibrationEnabled) {
        mutableStateOf(state.notificationPrefs.vibrationEnabled)
    }

    LaunchedEffect(Unit) {
        if (notifications) {
            onRequestNotificationPermission()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LiquidGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(AtmoColors.SafeGreen.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AtmoColors.SafeGreen,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "AtmoQ Paired",
                        style = MaterialTheme.typography.headlineMedium,
                        color = AtmoColors.TextPrimary
                    )
                    val ipInfo = state.bleProvisionStatus.ip
                        .takeIf { it.isNotBlank() && it != "127.0.0.1" }
                        ?: state.unoQHost.takeIf { it.isNotBlank() }
                    Text(
                        text = if (ipInfo != null) "Paired · $ipInfo" else "Paired via Bluetooth",
                        style = MaterialTheme.typography.labelSmall,
                        color = AtmoColors.TextMuted
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Workshop Name") },
                singleLine = true,
                colors = lightFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(12.dp))
            GlassSwitchRow(
                title = "Hazard Notifications & Vibration",
                subtitle = "Vibrate phone when air or noise exceeds norms",
                checked = notifications && vibration
            ) { checked ->
                if (checked) onRequestNotificationPermission()
                notifications = checked
                vibration = checked
            }

            GlassSwitchRow(
                title = "A0 Voltage Divider (10 kΩ / 20 kΩ)",
                subtitle = "Enable if MiCS-5524 Ao uses a 3.3V divider",
                checked = useDivider
            ) { useDivider = it }

            Spacer(Modifier.height(18.dp))
            GlassPrimaryButton(
                label = "Done",
                onClick = { onFinish(name, useDivider, notifications, vibration) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onBackToScan) {
            Text("Choose a different device", color = AtmoColors.TextMuted)
        }
    }
}

@Composable
private fun ManualIpStage(
    initialHost: String,
    isBusy: Boolean,
    error: String?,
    onConnect: (String, Int) -> Unit,
    onBackToBluetooth: () -> Unit
) {
    var host by remember { mutableStateOf(initialHost) }
    var port by remember { mutableStateOf("7000") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LiquidGlassCard {
            Text(
                text = "Connect by IP",
                style = MaterialTheme.typography.headlineMedium,
                color = AtmoColors.TextPrimary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Enter your Arduino UNO Q address on your local network.",
                style = MaterialTheme.typography.bodyMedium,
                color = AtmoColors.TextSecondary
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("IP / Hostname") },
                    singleLine = true,
                    colors = lightFieldColors(),
                    modifier = Modifier.weight(2f)
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit) },
                    label = { Text("Port") },
                    singleLine = true,
                    colors = lightFieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(text = error, style = MaterialTheme.typography.labelSmall, color = AtmoColors.HazardRed)
            }
            Spacer(Modifier.height(16.dp))
            GlassPrimaryButton(
                label = if (isBusy) "Connecting…" else "Connect",
                enabled = !isBusy,
                onClick = { onConnect(host, port.toIntOrNull() ?: 7000) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onBackToBluetooth) {
            Text("Pair with Bluetooth instead", color = AtmoColors.TextMuted)
        }
    }
}

@Composable
private fun lightFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = AtmoColors.TextPrimary,
    unfocusedTextColor = AtmoColors.TextPrimary,
    focusedBorderColor = AtmoColors.Obsidian,
    unfocusedBorderColor = Color(0xFFD5DAE3),
    focusedLabelColor = AtmoColors.Obsidian,
    unfocusedLabelColor = AtmoColors.TextMuted,
    cursorColor = AtmoColors.Obsidian
)
