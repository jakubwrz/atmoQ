package com.atmoq.workshop.data

import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.DiscoveredDevice
import com.atmoq.workshop.model.HistoryPoint
import com.atmoq.workshop.model.HistoryRange
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.TelemetrySample
import com.atmoq.workshop.model.WifiNetwork
import com.atmoq.workshop.model.WifiStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

class UnoQApiClient {

    fun buildBaseUrl(host: String, port: Int): String {
        val cleanHost = host.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        return "http://$cleanHost:$port"
    }

    suspend fun discoverDevices(timeoutMs: Int = 1800): List<DiscoveredDevice> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, DiscoveredDevice>()
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 450
            val msg = "ATMOQ_DISCOVER".toByteArray(Charsets.UTF_8)
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            socket.send(DatagramPacket(msg, msg.size, broadcastAddr, 4210))

            // Also probe UNO Q fallback SoftAP IP directly in case broadcast is blocked
            runCatching {
                val apAddr = InetAddress.getByName("10.42.0.1")
                socket.send(DatagramPacket(msg, msg.size, apAddr, 4210))
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val jsonStr = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val obj = JSONObject(jsonStr)
                    val ip = obj.optString("ip", pkt.address.hostAddress ?: "")
                    val port = obj.optInt("port", 7000)
                    if (ip.isNotBlank()) {
                        found["$ip:$port"] = DiscoveredDevice(
                            name = obj.optString("name", "AtmoQ UNO Q"),
                            ip = ip,
                            port = port,
                            ssid = obj.optString("ssid", ""),
                            board = obj.optString("board", "Arduino UNO Q")
                        )
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline
                }
            }
        } catch (_: Exception) {
            // Network may be unreachable; return whatever was discovered
        } finally {
            socket.close()
        }
        found.values.toList()
    }

    suspend fun getHealth(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = request("GET", "$baseUrl/api/health", timeoutMs = 3500)
            val obj = JSONObject(raw)
            obj.optString("deviceName", "Arduino UNO Q")
        }
    }

    suspend fun getTelemetry(baseUrl: String): Result<TelemetrySample> = withContext(Dispatchers.IO) {
        runCatching {
            parseTelemetryJson(request("GET", "$baseUrl/api/telemetry", timeoutMs = 3500))
        }
    }

    fun streamTelemetry(baseUrl: String): Flow<TelemetrySample> = flow {
        val conn = (URL("$baseUrl/api/stream").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 10000
            setRequestProperty("Accept", "text/event-stream")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}")
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("data:")) {
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isNotEmpty()) {
                            emit(parseTelemetryJson(payload))
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    suspend fun getHistory(baseUrl: String, range: HistoryRange): Result<List<HistoryPoint>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = request("GET", "$baseUrl/api/history?range=${range.apiKey}", timeoutMs = 4500)
                parseHistoryJson(raw)
            }
        }

    suspend fun getConfig(baseUrl: String): Result<DeviceConfig> = withContext(Dispatchers.IO) {
        runCatching {
            parseConfigJson(request("GET", "$baseUrl/api/config", timeoutMs = 3500))
        }
    }

    suspend fun updateConfig(baseUrl: String, cfg: DeviceConfig): Result<DeviceConfig> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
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
                parseConfigJson(request("PUT", "$baseUrl/api/config", body = body, timeoutMs = 4000))
            }
        }

    suspend fun getWifiStatus(baseUrl: String): Result<WifiStatus> = withContext(Dispatchers.IO) {
        runCatching {
            parseWifiStatusJson(request("GET", "$baseUrl/api/wifi/status", timeoutMs = 4000))
        }
    }

    suspend fun scanWifi(baseUrl: String): Result<List<WifiNetwork>> = withContext(Dispatchers.IO) {
        runCatching {
            parseWifiScanJson(request("GET", "$baseUrl/api/wifi/scan", timeoutMs = 15000))
        }
    }

    suspend fun connectWifi(baseUrl: String, ssid: String, password: String): Result<WifiStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("ssid", ssid)
                    .put("password", password)
                    .toString()
                val raw = request("POST", "$baseUrl/api/wifi/connect", body = body, timeoutMs = 26000)
                val obj = JSONObject(raw)
                if (!obj.optBoolean("ok", false)) {
                    error(obj.optString("error", "Wi-Fi connection failed"))
                }
                parseWifiStatusJson(obj.optJSONObject("status")?.toString() ?: "{}")
            }
        }

    suspend fun toggleHotspot(baseUrl: String, enable: Boolean? = null): Result<WifiStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bodyObj = JSONObject()
                if (enable != null) bodyObj.put("enable", enable)
                val raw = request("POST", "$baseUrl/api/wifi/hotspot", body = bodyObj.toString(), timeoutMs = 15000)
                val obj = JSONObject(raw)
                if (!obj.optBoolean("ok", false)) {
                    error(obj.optString("error", "Hotspot toggle failed"))
                }
                parseWifiStatusJson(obj.optJSONObject("status")?.toString() ?: "{}")
            }
        }

    suspend fun testBuzzer(baseUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            request("POST", "$baseUrl/api/buzzer/test", body = "{}", timeoutMs = 3500)
            Unit
        }
    }

    suspend fun snoozeBuzzer(baseUrl: String, minutes: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("minutes", minutes).toString()
            request("POST", "$baseUrl/api/buzzer/snooze", body = body, timeoutMs = 3500)
            Unit
        }
    }

    suspend fun calibrateAir(baseUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            request("POST", "$baseUrl/api/calibrate/air", body = "{}", timeoutMs = 3500)
            Unit
        }
    }

    private fun request(
        method: String,
        urlString: String,
        body: String? = null,
        timeoutMs: Int = 5000
    ): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (body != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body)
                    writer.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errMsg = runCatching { JSONObject(text).optString("error") }.getOrNull()
                error(errMsg?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun parseTelemetryJson(raw: String): TelemetrySample {
            val obj = JSONObject(raw)
            return TelemetrySample(
                timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                airQualityIndex = obj.optInt("aqi", 0),
                vocPpm = obj.optDouble("vocPpm", 0.0).toFloat(),
                gasRaw = obj.optInt("gasRaw", 0),
                gasVoltage = obj.optDouble("gasV", 0.0).toFloat(),
                gasBaselineVoltage = obj.optDouble("gasBaseV", 0.42).toFloat(),
                noiseDb = obj.optDouble("noiseDb", 45.0).toFloat(),
                peakNoiseDb = obj.optDouble("peakDb", 45.0).toFloat(),
                micRmsVoltage = obj.optDouble("micRmsV", 0.0).toFloat(),
                airLevel = SafetyLevel.fromInt(obj.optInt("airLevel", 0)),
                noiseLevel = SafetyLevel.fromInt(obj.optInt("noiseLevel", 0)),
                overallLevel = SafetyLevel.fromInt(obj.optInt("overallLevel", 0)),
                buzzerActive = obj.optBoolean("buzzerActive", false),
                buzzerSnoozedSec = obj.optInt("snoozeSec", 0),
                warmingUp = obj.optBoolean("warmingUp", false),
                warmupSecRemaining = obj.optInt("warmupSec", 0),
                isMock = obj.optBoolean("mock", false)
            )
        }

        fun parseHistoryJson(raw: String): List<HistoryPoint> {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("points") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    add(
                        HistoryPoint(
                            timestampMs = p.optLong("timestampMs", 0L),
                            airQualityIndex = p.optInt("aqi", 0),
                            vocPpm = p.optDouble("vocPpm", 0.0).toFloat(),
                            noiseDb = p.optDouble("noiseDb", 45.0).toFloat()
                        )
                    )
                }
            }
        }

        fun parseConfigJson(raw: String): DeviceConfig {
            val obj = JSONObject(raw)
            return DeviceConfig(
                deviceName = obj.optString("deviceName", "Workshop Main Bench"),
                airWarningAqi = obj.optInt("airWarningAqi", 75),
                airDangerAqi = obj.optInt("airDangerAqi", 120),
                noiseWarningDb = obj.optDouble("noiseWarningDb", 78.0).toFloat(),
                noiseDangerDb = obj.optDouble("noiseDangerDb", 85.0).toFloat(),
                useVoltageDivider = obj.optBoolean("useVoltageDivider", true),
                micCalOffsetDb = obj.optDouble("micCalOffsetDb", 0.0).toFloat(),
                buzzerEnabled = obj.optBoolean("buzzerEnabled", true),
                buzzerOnWarning = obj.optBoolean("buzzerOnWarning", false),
                buzzerOnDanger = obj.optBoolean("buzzerOnDanger", true)
            )
        }

        fun parseWifiStatusJson(raw: String): WifiStatus {
            val obj = JSONObject(raw)
            return WifiStatus(
                connected = obj.optBoolean("connected", false),
                ssid = obj.optString("ssid", ""),
                ip = obj.optString("ip", ""),
                signal = obj.optInt("signal", 0),
                hotspotActive = obj.optBoolean("hotspotActive", false),
                hostname = obj.optString("hostname", "unoq")
            )
        }

        fun parseWifiScanJson(raw: String): List<WifiNetwork> {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("networks") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val n = arr.getJSONObject(i)
                    add(
                        WifiNetwork(
                            ssid = n.optString("ssid", ""),
                            signal = n.optInt("signal", 0),
                            security = n.optString("security", "WPA2"),
                            inUse = n.optBoolean("inUse", false)
                        )
                    )
                }
            }
        }
    }
}
