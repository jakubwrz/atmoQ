#!/usr/bin/env bash
# AtmoQ Arduino UNO Q Host Installer
# Installs native BlueZ D-Bus, PyGObject, NetworkManager & MessagePack dependencies
# and configures a systemd service so AtmoQ advertises over Bluetooth ("AtmoQ").

set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PYTHON_MAIN="${APP_DIR}/python/main.py"

echo "[AtmoQ] Installing BlueZ, NetworkManager, D-Bus & MessagePack dependencies..."
sudo apt-get update -y
sudo apt-get install -y bluez network-manager python3-dbus python3-gi python3-msgpack

if [ -f /etc/bluetooth/main.conf ]; then
  if ! grep -q "^Experimental = true" /etc/bluetooth/main.conf; then
    echo "[AtmoQ] Enabling BlueZ Experimental LE advertising..."
    sudo sed -i '/^\[General\]/a Experimental = true' /etc/bluetooth/main.conf || true
  fi
fi

sudo systemctl enable bluetooth
sudo systemctl restart bluetooth
sudo rfkill unblock bluetooth || true
sudo bluetoothctl power on || true

echo "[AtmoQ] Creating systemd unit /etc/systemd/system/atmoq.service..."
sudo tee /etc/systemd/system/atmoq.service >/dev/null <<EOF
[Unit]
Description=AtmoQ Workshop Monitor (BLE Provisioning + Telemetry API)
After=network.target bluetooth.service NetworkManager.service
Wants=bluetooth.service NetworkManager.service

[Service]
Type=simple
Environment=PYTHONUNBUFFERED=1
ExecStart=/usr/bin/python3 ${PYTHON_MAIN}
WorkingDirectory=${APP_DIR}/python
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
sudo systemctl enable atmoq.service
sudo systemctl restart atmoq.service

sleep 2
echo "[AtmoQ] Recent service logs:"
sudo journalctl -u atmoq.service -n 20 --no-pager || true
