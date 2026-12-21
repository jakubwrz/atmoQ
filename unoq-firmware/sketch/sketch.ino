/*
 * AtmoQ Workshop Environment Monitor — Arduino UNO Q MCU Sketch (STM32U585 / Zephyr)
 *
 * Exact Hardware Pinout (JANALOG & JDIGITAL):
 * ---------------------------------------------------------------------------
 * Component           Component Pin   UNO Q Pin   Header & Setup
 * MiCS-5524 Gas       5V              5V          JANALOG (real 5V rail)
 * MiCS-5524 Gas       GND             GND         JANALOG (real ground)
 * MiCS-5524 Gas       Ao              A0          JANALOG (direct, or via 10k/20k divider)
 * MiCS-5524 Gas       En              None        Leave unconnected
 * GY-MAX4466 Mic      OUT             A3          JANALOG (analog input)
 * GY-MAX4466 Mic      GND             A4          JANALOG (OUTPUT, LOW)
 * GY-MAX4466 Mic      VCC             A5          JANALOG (OUTPUT, HIGH)
 * Active Piezo Buzzer Red (+)         D12         JDIGITAL (OUTPUT, HIGH / LOW)
 * Active Piezo Buzzer Black (-)       GND         JDIGITAL (next to AREF / D13)
 *
 * IMPORTANT HARDWARE NOTE:
 * Arduino UNO Q analog pins (A0..A5) operate at 3.3V logic and are NOT 5V tolerant.
 * Using a 10 kOhm (top) / 20 kOhm (bottom) voltage divider on MiCS-5524 Ao scales
 * 0..5V down to 0..3.33V safely. Keep useVoltageDivider = true when the divider is fitted.
 */

#include <Arduino_LED_Matrix.h>
#include <Arduino_RouterBridge.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

// --- Pin Definitions ---
const int PIN_GAS_AO  = A0;  // MiCS-5524 analog output
const int PIN_MIC_OUT = A3;  // GY-MAX4466 analog audio output
const int PIN_MIC_GND = A4;  // GY-MAX4466 virtual ground (OUTPUT, LOW)
const int PIN_MIC_VCC = A5;  // GY-MAX4466 virtual 3.3V supply (OUTPUT, HIGH)
const int PIN_BUZZER  = 12;  // Active piezo buzzer (+) on D12

// --- ADC & Reference Constants ---
const int   ADC_BITS = 12;
const float ADC_MAX  = 4095.0f;
const float VREF     = 3.3f;

// 10 kOhm / 20 kOhm divider: V_pin = V_sensor * (20 / (10 + 20)) = V_sensor * (2/3)
const float DIVIDER_SCALE = 1.5f;

// MiCS-5524 warm-up period (seconds)
const unsigned long WARMUP_MS = 45000UL;

// Acoustic reference voltage for ~55 dB SPL baseline calibration on MAX4466
const float MIC_VREF_SPL = 0.0018f;

// --- Configurable Thresholds & Settings ---
int   airWarnAqi      = 75;
int   airDangerAqi    = 120;
float noiseWarnDb     = 78.0f;
float noiseDangerDb   = 85.0f;

bool  useVoltageDivider = true;
float micCalOffsetDb    = 0.0f;

bool  buzzerEnabled     = true;
bool  buzzerOnWarning   = false;
bool  buzzerOnDanger    = true;

// --- Live Telemetry State ---
unsigned long bootMs            = 0;
unsigned long lastSampleMs      = 0;
unsigned long snoozeUntilMs     = 0;
unsigned long testBuzzerUntilMs = 0;

bool  warmingUp         = true;
int   warmupSecLeft     = 45;
bool  baselineCaptured  = false;
float gasBaselineV      = 0.42f;  // Typical clean-air voltage after warm-up

int   gasRaw            = 0;
float gasVoltage        = 0.0f;
int   airQualityIndex   = 18;
float vocPpm            = 0.5f;

float micRmsVoltage     = 0.0f;
float noiseDb           = 48.0f;
float peakNoiseDb       = 48.0f;
unsigned long peakHoldMs = 0;

// 0 = OPTIMAL, 1 = MODERATE, 2 = WARNING, 3 = DANGER
int   airLevel          = 0;
int   noiseLevel        = 0;
int   overallLevel      = 0;
bool  buzzerPinState    = false;

// --- 8x13 Onboard LED Matrix Pulse State ---
Arduino_LED_Matrix matrix;
uint8_t       matrixFrame[104];
float         ledPulsePhase    = 0.0f;
unsigned long lastLedUpdateMs  = 0;
int           lastLedBrightness = -1;

// --- Helper: Clamp float ---
static float clampf(float val, float lo, float hi) {
  if (val < lo) return lo;
  if (val > hi) return hi;
  return val;
}

// --- Sample MiCS-5524 Gas Sensor on A0 ---
static void sampleGasSensor() {
  long sum = 0;
  const int samples = 16;
  for (int i = 0; i < samples; i++) {
    sum += analogRead(PIN_GAS_AO);
    delayMicroseconds(150);
  }
  gasRaw = (int)(sum / samples);

  float pinVoltage = ((float)gasRaw / ADC_MAX) * VREF;
  float reconstructedV = useVoltageDivider ? (pinVoltage * DIVIDER_SCALE) : pinVoltage;
  gasVoltage = clampf(reconstructedV, 0.01f, 5.0f);

  unsigned long elapsed = millis() - bootMs;
  if (elapsed < WARMUP_MS) {
    warmingUp = true;
    warmupSecLeft = (int)((WARMUP_MS - elapsed + 999UL) / 1000UL);
  } else {
    warmingUp = false;
    warmupSecLeft = 0;
    if (!baselineCaptured) {
      gasBaselineV = clampf(gasVoltage, 0.15f, 2.5f);
      baselineCaptured = true;
    }
  }

  // MiCS-5524 output voltage increases as reducing/VOC gas concentration rises.
  // Compute relative elevation above clean-air baseline.
  float safeBase = (gasBaselineV > 0.08f) ? gasBaselineV : 0.35f;
  float ratio = gasVoltage / safeBase;

  // Gently adapt baseline downward if air is cleaner than stored baseline
  if (!warmingUp && gasVoltage < gasBaselineV && gasVoltage > 0.10f) {
    gasBaselineV = gasBaselineV * 0.995f + gasVoltage * 0.005f;
  }

  float deltaRatio = ratio - 1.0f;
  if (deltaRatio < 0.0f) deltaRatio = 0.0f;

  // Map clean air (~1.0x baseline -> ~15 AQI) up to heavy solvent/fume spike (~3.5x -> ~280 AQI)
  float computedAqi = 15.0f + deltaRatio * 110.0f + powf(deltaRatio, 1.6f) * 35.0f;
  airQualityIndex = (int)clampf(computedAqi, 5.0f, 500.0f);

  // Estimated CO/VOC equivalent ppm (informational workshop index)
  float computedPpm = 0.4f + powf(deltaRatio * 3.2f, 1.45f) * 8.5f;
  vocPpm = clampf(computedPpm, 0.2f, 500.0f);
}

// --- Sample GY-MAX4466 Microphone on A3 (powered by A4=LOW, A5=HIGH) ---
static void sampleMicrophone() {
  const unsigned long windowMs = 50UL;
  unsigned long startMs = millis();

  // Pass 1: capture samples into small buffer for accurate DC bias removal
  const int MAX_SAMPLES = 360;
  int buf[MAX_SAMPLES];
  int count = 0;
  long sum = 0;

  while ((millis() - startMs) < windowMs && count < MAX_SAMPLES) {
    int raw = analogRead(PIN_MIC_OUT);
    buf[count++] = raw;
    sum += raw;
    delayMicroseconds(120);
  }

  if (count <= 0) return;

  float meanRaw = (float)sum / (float)count;
  double sqSum = 0.0;
  for (int i = 0; i < count; i++) {
    float ac = (float)buf[i] - meanRaw;
    sqSum += (double)(ac * ac);
  }

  float rmsCounts = sqrtf((float)(sqSum / (double)count));
  micRmsVoltage = (rmsCounts / ADC_MAX) * VREF;

  // Convert RMS voltage to approximate dB SPL
  float safeRms = (micRmsVoltage > 0.00025f) ? micRmsVoltage : 0.00025f;
  float rawDb = 54.0f + 20.0f * log10f(safeRms / MIC_VREF_SPL) + micCalOffsetDb;
  rawDb = clampf(rawDb, 32.0f, 125.0f);

  // Fast attack, smooth release EMA for responsive yet readable gauge
  if (rawDb > noiseDb) {
    noiseDb = noiseDb * 0.45f + rawDb * 0.55f;
  } else {
    noiseDb = noiseDb * 0.78f + rawDb * 0.22f;
  }

  if (noiseDb >= peakNoiseDb || (millis() - peakHoldMs) > 6000UL) {
    if (noiseDb >= peakNoiseDb) {
      peakNoiseDb = noiseDb;
      peakHoldMs = millis();
    } else {
      peakNoiseDb = peakNoiseDb * 0.94f + noiseDb * 0.06f;
    }
  }
}

// --- Evaluate Healthy Workshop Norms ---
static void evaluateLevels() {
  if (airQualityIndex >= airDangerAqi) {
    airLevel = 3;
  } else if (airQualityIndex >= airWarnAqi) {
    airLevel = 2;
  } else if (airQualityIndex >= (int)(airWarnAqi * 0.65f)) {
    airLevel = 1;
  } else {
    airLevel = 0;
  }

  if (noiseDb >= noiseDangerDb) {
    noiseLevel = 3;
  } else if (noiseDb >= noiseWarnDb) {
    noiseLevel = 2;
  } else if (noiseDb >= (noiseWarnDb - 8.0f)) {
    noiseLevel = 1;
  } else {
    noiseLevel = 0;
  }

  overallLevel = (airLevel > noiseLevel) ? airLevel : noiseLevel;
}

// --- Non-Blocking Active Piezo Buzzer Controller on D12 ---
static void updateBuzzer() {
  unsigned long now = millis();

  // Manual test beep takes priority regardless of snooze
  if ((long)(testBuzzerUntilMs - now) > 0) {
    unsigned long elapsed = 900UL - (testBuzzerUntilMs - now);
    // Two crisp 150ms beeps
    bool on = (elapsed < 150UL) || (elapsed >= 300UL && elapsed < 450UL);
    buzzerPinState = on;
    digitalWrite(PIN_BUZZER, on ? HIGH : LOW);
    return;
  }

  bool snoozed = ((long)(snoozeUntilMs - now) > 0);
  if (!buzzerEnabled || snoozed) {
    buzzerPinState = false;
    digitalWrite(PIN_BUZZER, LOW);
    return;
  }

  bool triggerDanger = buzzerOnDanger && (overallLevel >= 3);
  bool triggerWarn   = buzzerOnWarning && (overallLevel == 2);

  if (triggerDanger) {
    // Urgent triple-beep cycle: 140ms ON, 90ms OFF x3, then 750ms pause (total 1440ms)
    unsigned long phase = now % 1440UL;
    bool on = (phase < 140UL) ||
              (phase >= 230UL && phase < 370UL) ||
              (phase >= 460UL && phase < 600UL);
    buzzerPinState = on;
    digitalWrite(PIN_BUZZER, on ? HIGH : LOW);
  } else if (triggerWarn) {
    // Warning double-chirp every 6 seconds
    unsigned long phase = now % 6000UL;
    bool on = (phase < 100UL) || (phase >= 200UL && phase < 300UL);
    buzzerPinState = on;
    digitalWrite(PIN_BUZZER, on ? HIGH : LOW);
  } else {
    buzzerPinState = false;
    digitalWrite(PIN_BUZZER, LOW);
  }
}

// --- Compute 0.0..1.0 Environmental Severity Beyond Ideal Norms ---
static float computeEnvironmentSeverity() {
  if (overallLevel <= 0) {
    return 0.0f;
  }

  float airIdealMax = (float)airWarnAqi * 0.65f;
  float airMaxScale = (float)airDangerAqi * 1.35f;
  float airDenom    = (airMaxScale - airIdealMax > 1.0f) ? (airMaxScale - airIdealMax) : 1.0f;
  float airSev      = clampf(((float)airQualityIndex - airIdealMax) / airDenom, 0.0f, 1.0f);

  float noiseIdealMax = noiseWarnDb - 8.0f;
  float noiseMaxScale = noiseDangerDb + 12.0f;
  float noiseDenom    = (noiseMaxScale - noiseIdealMax > 1.0f) ? (noiseMaxScale - noiseIdealMax) : 1.0f;
  float noiseSev      = clampf((noiseDb - noiseIdealMax) / noiseDenom, 0.0f, 1.0f);

  return (airSev > noiseSev) ? airSev : noiseSev;
}

// --- Pulse Entire 8x13 LED Matrix Faster as Environment Worsens ---
static void updateLedMatrixPulse() {
  unsigned long now = millis();
  float dtSec = (float)(now - lastLedUpdateMs) / 1000.0f;
  lastLedUpdateMs = now;
  if (dtSec < 0.0f || dtSec > 0.15f) {
    dtSec = 0.01f;
  }

  int brightness = 0;
  if (overallLevel <= 0) {
    ledPulsePhase = 0.0f;
    brightness = 0;
  } else {
    float severity = computeEnvironmentSeverity();
    float freqHz = 0.45f + severity * severity * 4.05f;
    const float twoPi = 6.2831853f;
    ledPulsePhase += dtSec * freqHz * twoPi;
    while (ledPulsePhase >= twoPi) {
      ledPulsePhase -= twoPi;
    }
    float wave = 0.5f - 0.5f * cosf(ledPulsePhase);
    brightness = (int)lroundf(wave * 7.0f);
    if (brightness < 0) brightness = 0;
    if (brightness > 7) brightness = 7;
  }

  if (brightness != lastLedBrightness) {
    lastLedBrightness = brightness;
    memset(matrixFrame, (uint8_t)brightness, sizeof(matrixFrame));
    matrix.draw(matrixFrame);
  }
}

// --- Bridge RPC Methods Exposed to Linux MPU Python Backend ---

String get_telemetry_json() {
  unsigned long now = millis();
  long snoozeRemMs = (long)(snoozeUntilMs - now);
  int snoozeRemSec = (snoozeRemMs > 0) ? (int)((snoozeRemMs + 999L) / 1000L) : 0;

  char buf[384];
  snprintf(
    buf,
    sizeof(buf),
    "{\"aqi\":%d,\"vocPpm\":%.2f,\"gasRaw\":%d,\"gasV\":%.3f,\"gasBaseV\":%.3f,"
    "\"noiseDb\":%.1f,\"peakDb\":%.1f,\"micRmsV\":%.4f,"
    "\"airLevel\":%d,\"noiseLevel\":%d,\"overallLevel\":%d,"
    "\"buzzerActive\":%s,\"snoozeSec\":%d,\"warmingUp\":%s,\"warmupSec\":%d,"
    "\"divider\":%s}",
    airQualityIndex,
    (double)vocPpm,
    gasRaw,
    (double)gasVoltage,
    (double)gasBaselineV,
    (double)noiseDb,
    (double)peakNoiseDb,
    (double)micRmsVoltage,
    airLevel,
    noiseLevel,
    overallLevel,
    buzzerPinState ? "true" : "false",
    snoozeRemSec,
    warmingUp ? "true" : "false",
    warmupSecLeft,
    useVoltageDivider ? "true" : "false"
  );
  return String(buf);
}

void set_thresholds(int aWarn, int aDanger, int nWarnX10, int nDangerX10) {
  if (aWarn >= 20 && aWarn <= 300) airWarnAqi = aWarn;
  if (aDanger > airWarnAqi && aDanger <= 500) airDangerAqi = aDanger;
  float nw = (float)nWarnX10 / 10.0f;
  float nd = (float)nDangerX10 / 10.0f;
  if (nw >= 50.0f && nw <= 110.0f) noiseWarnDb = nw;
  if (nd > noiseWarnDb && nd <= 120.0f) noiseDangerDb = nd;
  evaluateLevels();
}

void set_sensor_config(int useDividerInt, int micCalOffsetX10) {
  useVoltageDivider = (useDividerInt != 0);
  micCalOffsetDb = clampf((float)micCalOffsetX10 / 10.0f, -20.0f, 20.0f);
}

void set_buzzer_config(int enabledInt, int onWarnInt, int onDangerInt) {
  buzzerEnabled   = (enabledInt != 0);
  buzzerOnWarning = (onWarnInt != 0);
  buzzerOnDanger  = (onDangerInt != 0);
}

void snooze_buzzer(int seconds) {
  if (seconds <= 0) {
    snoozeUntilMs = 0;
  } else {
    snoozeUntilMs = millis() + ((unsigned long)seconds * 1000UL);
  }
}

void test_buzzer() {
  testBuzzerUntilMs = millis() + 900UL;
}

void calibrate_air() {
  if (gasVoltage > 0.10f) {
    gasBaselineV = clampf(gasVoltage, 0.15f, 3.0f);
    baselineCaptured = true;
  }
}

void setup() {
  // 1. Power the GY-MAX4466 microphone via JANALOG GPIO pins first
  pinMode(PIN_MIC_GND, OUTPUT);
  digitalWrite(PIN_MIC_GND, LOW);

  pinMode(PIN_MIC_VCC, OUTPUT);
  digitalWrite(PIN_MIC_VCC, HIGH);

  // 2. Configure active piezo buzzer on JDIGITAL D12 (silenced initially)
  pinMode(PIN_BUZZER, OUTPUT);
  digitalWrite(PIN_BUZZER, LOW);

  // 3. Configure ADC resolution (12-bit: 0..4095 @ 3.3V)
  analogReadResolution(ADC_BITS);
  pinMode(PIN_GAS_AO, INPUT);
  pinMode(PIN_MIC_OUT, INPUT);

  // 4. Initialize onboard 8x13 LED matrix (3-bit grayscale: 0..7)
  matrix.begin();
  matrix.setGrayscaleBits(3);
  memset(matrixFrame, 0, sizeof(matrixFrame));
  matrix.draw(matrixFrame);
  lastLedUpdateMs = millis();

  // Allow MAX4466 DC bias capacitor to settle
  delay(60);
  bootMs = millis();

  // 4. Start RouterBridge RPC to Qualcomm Linux MPU
  Bridge.begin();
  Bridge.provide("get_telemetry_json", get_telemetry_json);
  Bridge.provide("set_thresholds", set_thresholds);
  Bridge.provide("set_sensor_config", set_sensor_config);
  Bridge.provide("set_buzzer_config", set_buzzer_config);
  Bridge.provide("snooze_buzzer", snooze_buzzer);
  Bridge.provide("test_buzzer", test_buzzer);
  Bridge.provide("calibrate_air", calibrate_air);

  // Perform initial read
  sampleGasSensor();
  sampleMicrophone();
  evaluateLevels();
}

void loop() {
  unsigned long now = millis();

  // Sample sensors every ~250ms (4 Hz) for snappy noise & gas tracking
  if ((now - lastSampleMs) >= 250UL) {
    lastSampleMs = now;
    sampleGasSensor();
    sampleMicrophone();
    evaluateLevels();
  }

  // Update autonomous piezo buzzer and 8x13 LED matrix pulse continuously
  updateBuzzer();
  updateLedMatrixPulse();
  delay(10);
}
