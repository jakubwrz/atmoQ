# AtmoQ

Workshop air quality and noise monitor for **Arduino UNO Q** with a native Android companion app (BLE pairing, live telemetry, hazard alerts, and Honor Magic Capsule / Android Live Updates support).

## Structure

- `android-app/` — Android app (Kotlin / Jetpack Compose)
- `unoq-firmware/` — Arduino UNO Q MCU sketch (`sketch/`) and Linux MPU BLE + REST/SSE service (`python/`, `scripts/`)
- `dist/AtmoQ-debug.apk` — Ready-to-install Android APK

## Quick Start

- **Android:** Install `dist/AtmoQ-debug.apk` on Android 10+ and pair over Bluetooth (`AtmoQ`).
- **Arduino UNO Q:** Flash `unoq-firmware/sketch/sketch.ino` (`arduino:zephyr:unoq`) and run `unoq-firmware/scripts/install-unoq.sh` on the Linux side.
- **Build APK:** `cd android-app && ./gradlew assembleDebug`
