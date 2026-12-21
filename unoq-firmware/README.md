# AtmoQ Firmware & Linux MPU Backend (Arduino UNO Q)

This directory runs on the **Arduino UNO Q** (`STM32U585` MCU + `Qualcomm QRB2210` Debian Linux MPU).

## Hardware Wiring Pinout

| Component | Component Pin | UNO Q Pin | Header & Setup |
| :--- | :--- | :--- | :--- |
| **MiCS-5524 Gas Sensor** | `5V` | `5V` | `JANALOG` (real 5 V rail) |
| **MiCS-5524 Gas Sensor** | `GND` | `GND` | `JANALOG` (real ground) |
| **MiCS-5524 Gas Sensor** | `Ao` | `A0` | `JANALOG` (direct, or via 10 kΩ / 20 kΩ divider) |
| **MiCS-5524 Gas Sensor** | `En` | *None* | Leave unconnected |
| **GY-MAX4466 Mic** | `OUT` | `A3` | `JANALOG` (analog input) |
| **GY-MAX4466 Mic** | `GND` | `A4` | `JANALOG` (`OUTPUT`, `LOW`) |
| **GY-MAX4466 Mic** | `VCC` | `A5` | `JANALOG` (`OUTPUT`, `HIGH`) |
| **Active Piezo Buzzer** | `Red (+)` | `D12` | `JDIGITAL` (`OUTPUT`, `HIGH` / `LOW`) |
| **Active Piezo Buzzer** | `Black (-)` | `GND` | `JDIGITAL` (next to `AREF` / `D13`) |

> **3.3 V ADC Safety Note:** UNO Q analog inputs (`A0`–`A5`) are **3.3 V logic and not 5 V tolerant**. Using a `10 kΩ` / `20 kΩ` divider on `MiCS-5524 Ao` limits maximum pin voltage to `3.33 V`.

## Deploying to Arduino UNO Q (with Bluetooth Pairing)

1. Copy `unoq-firmware/` onto your UNO Q (e.g. `/home/arduino/atmoq-monitor/`).
2. Flash `sketch/sketch.ino` to the STM32U585 core (`arduino:zephyr:unoq`).
3. Run the host installer so Bluetooth GATT (`AtmoQ-Monitor`) and `nmcli` Wi-Fi provisioning run directly on boot:
   ```bash
   chmod +x scripts/install-unoq.sh
   ./scripts/install-unoq.sh
   ```
4. Open the **AtmoQ** Android app — it will discover `AtmoQ-Monitor` over Bluetooth, let you pick your workshop Wi-Fi network, and automatically switch to live Wi-Fi streaming.
