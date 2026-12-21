package com.atmoq.workshop.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.atmoq.workshop.model.BleDiscoveredDevice
import com.atmoq.workshop.model.BleProvisionStatus
import com.atmoq.workshop.model.BleSetupStage
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.TelemetrySample
import com.atmoq.workshop.model.WifiNetwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class BleProvisioningManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val manager = context.getSystemService(BluetoothManager::class.java)
        manager?.adapter
    }

    private val _stage = MutableStateFlow(BleSetupStage.WELCOME)
    val stage: StateFlow<BleSetupStage> = _stage.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<BleDiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<BleDiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _provisionStatus = MutableStateFlow(BleProvisionStatus())
    val provisionStatus: StateFlow<BleProvisionStatus> = _provisionStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _telemetryFlow = MutableSharedFlow<TelemetrySample>(extraBufferCapacity = 16)
    val telemetryFlow: SharedFlow<TelemetrySample> = _telemetryFlow.asSharedFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val deviceMap = linkedMapOf<String, BleDiscoveredDevice>()
    private var activeGatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null
    private var telemetryChar: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private val opQueue = ArrayDeque<() -> Unit>()
    private var opInFlight = false

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    fun setStage(stage: BleSetupStage) {
        _errorMessage.value = null
        _stage.value = stage
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _errorMessage.value = "Turn on Bluetooth on your phone to find AtmoQ."
            _stage.value = BleSetupStage.SCANNING
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _errorMessage.value = "Bluetooth LE scanner unavailable on this device."
            _stage.value = BleSetupStage.SCANNING
            return
        }

        stopScan()
        deviceMap.clear()
        _discoveredDevices.value = emptyList()
        _errorMessage.value = null
        _stage.value = BleSetupStage.SCANNING
        _isBusy.value = true
        isScanning = true

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanner.startScan(null, settings, scanCallback)
        } catch (se: SecurityException) {
            isScanning = false
            _isBusy.value = false
            _errorMessage.value = "Bluetooth permission is required to scan nearby devices."
            return
        }

        scope.launch {
            delay(14_000L)
            if (isScanning) {
                stopScan()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!isScanning) return
        isScanning = false
        _isBusy.value = false
        runCatching {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            _isBusy.value = false
            _errorMessage.value = "Bluetooth scan failed (code $errorCode)."
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        val device = result.device ?: return
        val advertisedName = result.scanRecord?.deviceName ?: runCatching { device.name }.getOrNull()
        val hasServiceUuid = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
        val hasAtmoqName = advertisedName?.contains("atmoq", ignoreCase = true) == true
        if (!hasServiceUuid && !hasAtmoqName) return

        val entry = BleDiscoveredDevice(
            name = advertisedName?.takeIf { it.isNotBlank() } ?: "AtmoQ",
            address = device.address,
            rssi = result.rssi
        )
        deviceMap[device.address] = entry
        _discoveredDevices.value = deviceMap.values.sortedByDescending { it.rssi }
    }

    @SuppressLint("MissingPermission")
    fun connectToDevice(address: String) {
        stopScan()
        disconnect()

        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _errorMessage.value = "Enable Bluetooth first."
            return
        }

        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            _errorMessage.value = "Could not resolve Bluetooth device."
            return
        }

        _errorMessage.value = null
        _isBusy.value = true
        _stage.value = BleSetupStage.CONNECTING_BLE

        try {
            activeGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (se: SecurityException) {
            _isBusy.value = false
            _stage.value = BleSetupStage.SCANNING
            _errorMessage.value = "Bluetooth Connect permission is required."
        }
    }

    @SuppressLint("MissingPermission")
    fun ensureConnected(address: String) {
        if (address.isBlank()) return
        if (activeGatt != null && _isConnected.value) return

        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return

        disconnect()
        runCatching {
            activeGatt = device.connectGatt(context, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    fun sendDeviceConfig(name: String, useDivider: Boolean): Boolean {
        val payload = JSONObject()
            .put("cmd", "config")
            .put("name", name)
            .put("divider", useDivider)
            .toString()
        return sendCommandJson(payload, reportUiError = false)
    }

    fun sendFullConfig(cfg: DeviceConfig): Boolean {
        val payload = JSONObject()
            .put("cmd", "full_config")
            .put("deviceName", cfg.deviceName)
            .put("airWarningAqi", cfg.airWarningAqi)
            .put("airDangerAqi", cfg.airDangerAqi)
            .put("noiseWarningDb", cfg.noiseWarningDb.toDouble())
            .put("noiseDangerDb", cfg.noiseDangerDb.toDouble())
            .put("useVoltageDivider", cfg.useVoltageDivider)
            .put("micCalOffsetDb", cfg.micCalOffsetDb.toDouble())
            .put("buzzerEnabled", cfg.buzzerEnabled)
            .put("buzzerOnWarning", cfg.buzzerOnWarning)
            .put("buzzerOnDanger", cfg.buzzerOnDanger)
            .toString()
        return sendCommandJson(payload, reportUiError = false)
    }

    fun sendBuzzerTest(): Boolean =
        sendCommandJson(JSONObject().put("cmd", "buzzer_test").toString(), reportUiError = false)

    fun sendBuzzerSnooze(minutes: Int): Boolean =
        sendCommandJson(
            JSONObject().put("cmd", "buzzer_snooze").put("minutes", minutes).toString(),
            reportUiError = false
        )

    fun sendCalibrateAir(): Boolean =
        sendCommandJson(JSONObject().put("cmd", "calibrate_air").toString(), reportUiError = false)

    @SuppressLint("MissingPermission")
    fun disconnect() {
        opQueue.clear()
        opInFlight = false
        cmdChar = null
        statusChar = null
        telemetryChar = null
        _isConnected.value = false
        runCatching {
            activeGatt?.disconnect()
            activeGatt?.close()
        }
        activeGatt = null
    }

    private fun enqueueOp(block: () -> Unit) {
        opQueue.addLast(block)
        if (!opInFlight) {
            drainQueue()
        }
    }

    private fun finishOpAndNext() {
        opInFlight = false
        drainQueue()
    }

    private fun drainQueue() {
        if (opInFlight || opQueue.isEmpty()) return
        opInFlight = true
        val next = opQueue.removeFirst()
        next()
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        enqueueOp {
            val okSet = gatt.setCharacteristicNotification(characteristic, true)
            val cccd = characteristic.getDescriptor(CCCD_UUID)
            if (okSet && cccd != null) {
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
                if (!started) {
                    finishOpAndNext()
                }
            } else {
                finishOpAndNext()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendCommandJson(json: String, reportUiError: Boolean = true): Boolean {
        val gatt = activeGatt
        val ch = cmdChar
        if (gatt == null || ch == null || !_isConnected.value) {
            if (reportUiError) {
                _isBusy.value = false
                _errorMessage.value = "Bluetooth connection lost. Please reconnect."
            }
            return false
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        enqueueOp {
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    ch,
                    bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == 0
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(ch)
            }
            if (!started) {
                _isBusy.value = false
                finishOpAndNext()
            }
        }
        return true
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                val requestedMtu = runCatching { gatt.requestMtu(512) }.getOrDefault(false)
                if (!requestedMtu) {
                    gatt.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                scope.launch {
                    _isConnected.value = false
                    val currentStage = _stage.value
                    _isBusy.value = false
                    if (currentStage == BleSetupStage.CONNECTING_BLE) {
                        _errorMessage.value = "Disconnected from AtmoQ over Bluetooth (status $status)."
                        _stage.value = BleSetupStage.SCANNING
                        disconnect()
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            gatt.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch {
                    _isBusy.value = false
                    _errorMessage.value = "AtmoQ Bluetooth service discovery failed."
                    if (_stage.value == BleSetupStage.CONNECTING_BLE) {
                        _stage.value = BleSetupStage.SCANNING
                    }
                }
                return
            }

            val service = gatt.getService(SERVICE_UUID)
            if (service == null) {
                scope.launch {
                    _isBusy.value = false
                    _errorMessage.value = "This Bluetooth device is not running AtmoQ firmware."
                    if (_stage.value == BleSetupStage.CONNECTING_BLE) {
                        _stage.value = BleSetupStage.SCANNING
                    }
                    disconnect()
                }
                return
            }

            cmdChar = service.getCharacteristic(CMD_CHAR_UUID)
            statusChar = service.getCharacteristic(STATUS_CHAR_UUID)
            telemetryChar = service.getCharacteristic(TELEMETRY_CHAR_UUID)
            _isConnected.value = true

            statusChar?.let { enableNotifications(gatt, it) }
            telemetryChar?.let { enableNotifications(gatt, it) }

            scope.launch {
                sendCommandJson(JSONObject().put("cmd", "status").toString(), reportUiError = false)
                _isBusy.value = false
                if (_stage.value == BleSetupStage.CONNECTING_BLE) {
                    _stage.value = BleSetupStage.PERSONALIZE
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            scope.launch { finishOpAndNext() }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            scope.launch { finishOpAndNext() }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleCharacteristicValue(characteristic.uuid, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleCharacteristicValue(characteristic.uuid, value)
        }
    }

    private fun handleCharacteristicValue(uuid: UUID, value: ByteArray) {
        val text = String(value, Charsets.UTF_8)
        scope.launch {
            when (uuid) {
                STATUS_CHAR_UUID -> {
                    val parsed = parseBleStatus(text)
                    _provisionStatus.value = parsed
                    if (parsed.state == "error" && parsed.error.isNotBlank()) {
                        _errorMessage.value = parsed.error
                    }
                }

                TELEMETRY_CHAR_UUID -> {
                    runCatching { UnoQApiClient.parseTelemetryJson(text) }.onSuccess { sample ->
                        _telemetryFlow.tryEmit(sample)
                    }
                }
            }
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val CMD_CHAR_UUID: UUID = UUID.fromString("7E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val STATUS_CHAR_UUID: UUID = UUID.fromString("7E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val TELEMETRY_CHAR_UUID: UUID = UUID.fromString("7E400005-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun parseCompactWifiList(rawJson: String): List<WifiNetwork> {
            return runCatching {
                val arr = JSONArray(rawJson)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val ssid = obj.optString("s", "").trim()
                        if (ssid.isNotEmpty()) {
                            add(
                                WifiNetwork(
                                    ssid = ssid,
                                    signal = obj.optInt("r", 0),
                                    security = if (obj.optInt("l", 1) == 0) "Open" else "WPA2",
                                    inUse = false
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }

        fun parseBleStatus(rawJson: String): BleProvisionStatus {
            return runCatching {
                val obj = JSONObject(rawJson)
                BleProvisionStatus(
                    state = obj.optString("state", ""),
                    ip = obj.optString("ip", ""),
                    port = obj.optInt("port", 7000),
                    ssid = obj.optString("ssid", ""),
                    name = obj.optString("name", ""),
                    error = obj.optString("error", "")
                )
            }.getOrDefault(BleProvisionStatus())
        }
    }
}
