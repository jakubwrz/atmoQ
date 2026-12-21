package com.atmoq.workshop

import com.atmoq.workshop.alerts.AlertNotificationManager
import com.atmoq.workshop.data.BleProvisioningManager
import com.atmoq.workshop.data.UnoQApiClient
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.TelemetrySample
import com.atmoq.workshop.model.computeCleanlinessScore
import com.atmoq.workshop.model.estimateSafeNoiseExposure
import com.atmoq.workshop.model.evaluateAirLevel
import com.atmoq.workshop.model.evaluateNoiseLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtmoQModelsAndJsonTest {

    @Test
    fun airAndNoiseLimits_deriveWarningAutomatically() {
        val cfg = DeviceConfig()
            .withAirDangerLimit(140)
            .withNoiseDangerLimit(90f)
        assertEquals(140, cfg.airDangerAqi)
        assertEquals(98, cfg.airWarningAqi)
        assertEquals(90f, cfg.noiseDangerDb, 0.01f)
        assertEquals(83f, cfg.noiseWarningDb, 0.01f)

        assertEquals(SafetyLevel.OPTIMAL, evaluateAirLevel(25, cfg))
        assertEquals(SafetyLevel.WARNING, evaluateAirLevel(102, cfg))
        assertEquals(SafetyLevel.DANGER, evaluateAirLevel(145, cfg))

        assertEquals(SafetyLevel.OPTIMAL, evaluateNoiseLevel(55f, cfg))
        assertEquals(SafetyLevel.WARNING, evaluateNoiseLevel(84f, cfg))
        assertEquals(SafetyLevel.DANGER, evaluateNoiseLevel(92f, cfg))
    }

    @Test
    fun cleanlinessScore_andSafeNoiseExposure() {
        val cfg = DeviceConfig()
        val clean = TelemetrySample(airQualityIndex = 18, noiseDb = 48f)
        val hazard = TelemetrySample(airQualityIndex = 150, noiseDb = 95f)
        assertTrue(computeCleanlinessScore(clean, cfg) >= 85)
        assertTrue(computeCleanlinessScore(hazard, cfg) < 35)

        assertTrue(estimateSafeNoiseExposure(65f).contains("8h+"))
        assertTrue(estimateSafeNoiseExposure(85f).contains("8h"))
        assertTrue(estimateSafeNoiseExposure(88f).contains("4.0h"))
        assertTrue(estimateSafeNoiseExposure(106f).contains("m max"))
    }

    @Test
    fun bleCompactJsonParsing_parsesWifiListAndStatus() {
        val compactWifi = """[{"s":"Workshop-5G","r":88,"l":1},{"s":"OpenBench","r":42,"l":0}]"""
        val nets = BleProvisioningManager.parseCompactWifiList(compactWifi)
        assertEquals(2, nets.size)
        assertEquals("Workshop-5G", nets[0].ssid)
        assertEquals(88, nets[0].signal)
        assertEquals("WPA2", nets[0].security)
        assertEquals("Open", nets[1].security)

        val statusJson = """{"state":"connected","ip":"192.168.1.44","port":7000,"ssid":"Workshop-5G","name":"Bench 1"}"""
        val st = BleProvisioningManager.parseBleStatus(statusJson)
        assertEquals("connected", st.state)
        assertEquals("192.168.1.44", st.ip)
        assertEquals(7000, st.port)
        assertEquals("Workshop-5G", st.ssid)
    }

    @Test
    fun httpJsonParsing_parsesTelemetryAndHistory() {
        val telemetryJson = """
            {
              "timestampMs": 1700000000000,
              "aqi": 92,
              "vocPpm": 4.2,
              "gasRaw": 1120,
              "gasV": 1.35,
              "gasBaseV": 0.42,
              "noiseDb": 86.4,
              "peakDb": 89.1,
              "micRmsV": 0.045,
              "airLevel": 2,
              "noiseLevel": 3,
              "overallLevel": 3,
              "buzzerActive": true,
              "snoozeSec": 0,
              "warmingUp": false,
              "warmupSec": 0,
              "mock": false
            }
        """.trimIndent()
        val sample = UnoQApiClient.parseTelemetryJson(telemetryJson)
        assertEquals(92, sample.airQualityIndex)
        assertEquals(SafetyLevel.WARNING, sample.airLevel)
        assertEquals(SafetyLevel.DANGER, sample.noiseLevel)
        assertEquals(SafetyLevel.DANGER, sample.overallLevel)
        assertTrue(sample.buzzerActive)
        assertFalse(sample.isMock)

        val historyJson = """
            {"range":"10m","points":[{"timestampMs":1000,"aqi":25,"vocPpm":0.6,"noiseDb":52.1}]}
        """.trimIndent()
        val pts = UnoQApiClient.parseHistoryJson(historyJson)
        assertEquals(1, pts.size)
        assertEquals(25, pts[0].airQualityIndex)
    }

    @Test
    fun magicCapsuleChipText_staysCompactAndPrioritizesActiveHazard() {
        val idle = TelemetrySample()
        assertEquals("Live", AlertNotificationManager.formatCapsuleChipText(idle))

        val warmup = TelemetrySample(warmingUp = true)
        assertEquals("Warmup", AlertNotificationManager.formatCapsuleChipText(warmup))

        val clean = TelemetrySample(
            airQualityIndex = 24,
            noiseDb = 49.2f,
            airLevel = SafetyLevel.OPTIMAL,
            noiseLevel = SafetyLevel.OPTIMAL
        )
        val cleanChip = AlertNotificationManager.formatCapsuleChipText(clean)
        assertEquals("24 AQI", cleanChip)
        assertTrue(cleanChip.length <= 7)

        val loudShop = TelemetrySample(
            airQualityIndex = 32,
            noiseDb = 91.4f,
            airLevel = SafetyLevel.OPTIMAL,
            noiseLevel = SafetyLevel.DANGER,
            overallLevel = SafetyLevel.DANGER
        )
        val loudChip = AlertNotificationManager.formatCapsuleChipText(loudShop)
        assertEquals("91 dB", loudChip)
        assertTrue(loudChip.length <= 7)

        val smokyShop = TelemetrySample(
            airQualityIndex = 148,
            noiseDb = 89.0f,
            airLevel = SafetyLevel.DANGER,
            noiseLevel = SafetyLevel.DANGER,
            overallLevel = SafetyLevel.DANGER
        )
        val smokyChip = AlertNotificationManager.formatCapsuleChipText(smokyShop)
        assertEquals("148 AQI", smokyChip)
        assertTrue(smokyChip.length <= 7)
    }
}
