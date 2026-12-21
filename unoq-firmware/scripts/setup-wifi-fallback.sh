#!/usr/bin/env bash
# AtmoQ UNO Q Wi-Fi Fallback Helper
# Checks whether the UNO Q is connected to an existing Wi-Fi network.
# If offline after boot, starts the "AtmoQ-Setup" SoftAP (password: atmoqsetup)
# so the AtmoQ Android app can connect to 10.42.0.1:7000 and provision Wi-Fi.

set -euo pipefail

HOTSPOT_SSID="AtmoQ-Setup"
HOTSPOT_PSK="atmoqsetup"
IFACE="${1:-wlan0}"

sleep 8

if nmcli -t -f DEVICE,STATE dev status | grep -q "^${IFACE}:connected$"; then
  echo "[AtmoQ] ${IFACE} is already connected."
  exit 0
fi

echo "[AtmoQ] No active Wi-Fi on ${IFACE}; launching fallback SoftAP '${HOTSPOT_SSID}'..."
nmcli dev wifi hotspot ifname "${IFACE}" ssid "${HOTSPOT_SSID}" password "${HOTSPOT_PSK}" || true
