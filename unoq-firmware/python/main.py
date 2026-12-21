#!/usr/bin/env python3
"""
AtmoQ Workshop Environment Monitor — Arduino UNO Q Linux MPU Backend

Runs on the Qualcomm QRB2210 Debian Linux side of the Arduino UNO Q.
- Bridges real-time sensor readings from the STM32U585 MCU via Arduino_RouterBridge
- Serves REST API + Server-Sent Events (/api/stream) on port 7000 for the AtmoQ Android APK
- Responds to UDP discovery broadcasts on port 4210 (ATMOQ_DISCOVER)
- Provisions Wi-Fi networks & setup SoftAP via NetworkManager (nmcli)
- Supports `--mock` mode for desktop testing without hardware
"""

from __future__ import annotations

import argparse
import collections
import json
import math
import os
import queue
import random
import socket
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional
from urllib.parse import parse_qs, urlparse

from ble_provisioner import start_ble_background

# Optional Arduino App Lab / RouterBridge imports
try:
    from arduino.app_utils import App, Bridge  # type: ignore

    HAS_ARDUINO_BRIDGE = True
except ImportError:
    App = None
    Bridge = None
    HAS_ARDUINO_BRIDGE = False

try:
    import msgpack  # type: ignore

    HAS_MSGPACK = True
except ImportError:
    msgpack = None
    HAS_MSGPACK = False

VERSION = "1.0.0"
DEFAULT_HTTP_PORT = 7000
UDP_DISCOVERY_PORT = 4210
HOTSPOT_SSID = "AtmoQ-Setup"
HOTSPOT_PSK = "atmoqsetup"

DATA_DIR = Path(__file__).resolve().parent / "data"
CONFIG_FILE = DATA_DIR / "atmoq_config.json"
HISTORY_FILE = DATA_DIR / "atmoq_history.json"

DEFAULT_CONFIG: Dict[str, Any] = {
    "deviceName": "Workshop Main Bench",
    "airWarningAqi": 75,
    "airDangerAqi": 120,
    "noiseWarningDb": 78.0,
    "noiseDangerDb": 85.0,
    "useVoltageDivider": True,
    "micCalOffsetDb": 0.0,
    "buzzerEnabled": True,
    "buzzerOnWarning": False,
    "buzzerOnDanger": True,
}


def clamp(val: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, val))


def evaluate_air_level(aqi: int, warn_aqi: int, danger_aqi: int) -> int:
    if aqi >= danger_aqi:
        return 3
    if aqi >= warn_aqi:
        return 2
    if aqi >= int(warn_aqi * 0.65):
        return 1
    return 0


def evaluate_noise_level(db: float, warn_db: float, danger_db: float) -> int:
    if db >= danger_db:
        return 3
    if db >= warn_db:
        return 2
    if db >= (warn_db - 8.0):
        return 1
    return 0


class ConfigStore:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.lock = threading.Lock()
        self.data: Dict[str, Any] = dict(DEFAULT_CONFIG)
        self._load()

    def _load(self) -> None:
        try:
            if self.path.exists():
                loaded = json.loads(self.path.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    self.data.update(loaded)
        except Exception as exc:
            print(f"[AtmoQ] Warning: could not load config ({exc}), using defaults")

    def get(self) -> Dict[str, Any]:
        with self.lock:
            return dict(self.data)

    def update(self, patch: Dict[str, Any]) -> Dict[str, Any]:
        with self.lock:
            for key in DEFAULT_CONFIG:
                if key in patch:
                    self.data[key] = patch[key]
            # Keep warning <= danger sanity
            self.data["airWarningAqi"] = int(clamp(int(self.data["airWarningAqi"]), 20, 300))
            self.data["airDangerAqi"] = int(
                clamp(int(self.data["airDangerAqi"]), self.data["airWarningAqi"] + 10, 500)
            )
            self.data["noiseWarningDb"] = float(clamp(float(self.data["noiseWarningDb"]), 50.0, 110.0))
            self.data["noiseDangerDb"] = float(
                clamp(float(self.data["noiseDangerDb"]), self.data["noiseWarningDb"] + 2.0, 120.0)
            )
            self.data["micCalOffsetDb"] = float(clamp(float(self.data["micCalOffsetDb"]), -20.0, 20.0))
            self.data["useVoltageDivider"] = bool(self.data["useVoltageDivider"])
            self.data["buzzerEnabled"] = bool(self.data["buzzerEnabled"])
            self.data["buzzerOnWarning"] = bool(self.data["buzzerOnWarning"])
            self.data["buzzerOnDanger"] = bool(self.data["buzzerOnDanger"])
            self.data["deviceName"] = str(self.data["deviceName"])[:48] or "AtmoQ Workshop"

            self.path.parent.mkdir(parents=True, exist_ok=True)
            self.path.write_text(json.dumps(self.data, indent=2), encoding="utf-8")
            return dict(self.data)


class MockHardwareBackend:
    """Realistic workshop simulator used when `--mock` is passed or Bridge is absent."""

    def __init__(self, config_store: ConfigStore) -> None:
        self.config_store = config_store
        self.start_ts = time.time()
        self.phase = 0.0
        self.spike_mode = "none"  # none | air | noise | both
        self.spike_until = 0.0
        self.snooze_until = 0.0
        self.test_until = 0.0
        self.baseline_v = 0.42
        self.peak_db = 56.0
        self.lock = threading.Lock()

    def trigger_spike(self, mode: str, duration_sec: float = 15.0) -> None:
        with self.lock:
            self.spike_mode = mode
            self.spike_until = time.time() + duration_sec if mode != "none" else 0.0

    def snooze_buzzer(self, seconds: int) -> None:
        with self.lock:
            self.snooze_until = time.time() + seconds if seconds > 0 else 0.0

    def test_buzzer(self) -> None:
        with self.lock:
            self.test_until = time.time() + 1.2

    def calibrate_air(self) -> None:
        with self.lock:
            self.baseline_v = 0.41 + random.uniform(-0.02, 0.02)

    def read_telemetry(self) -> Dict[str, Any]:
        with self.lock:
            now = time.time()
            self.phase += 0.35
            if now > self.spike_until:
                self.spike_mode = "none"

            cfg = self.config_store.get()

            # Base clean workshop signal
            aqi = 22.0 + 6.0 * math.sin(self.phase * 0.27) + random.uniform(-2.0, 2.5)
            noise = 53.0 + 5.5 * math.sin(self.phase * 0.6) + random.uniform(-1.5, 2.2)

            if self.spike_mode in ("air", "both"):
                aqi += 135.0 + random.uniform(-8.0, 18.0)
            if self.spike_mode in ("noise", "both"):
                noise += 38.0 + random.uniform(-3.0, 6.0)

            aqi = int(clamp(aqi, 5, 500))
            noise = round(clamp(noise + float(cfg["micCalOffsetDb"]) * 0.25, 32.0, 125.0), 1)
            self.peak_db = max(noise, self.peak_db * 0.96 + noise * 0.04)

            voc_ppm = round(0.4 + ((aqi - 15) / 45.0) ** 1.4 if aqi > 15 else 0.4, 2)
            gas_v = round(self.baseline_v * (1.0 + max(0, aqi - 15) / 110.0), 3)
            pin_v = gas_v / 1.5 if cfg["useVoltageDivider"] else gas_v
            gas_raw = int(clamp((pin_v / 3.3) * 4095.0, 0, 4095))
            mic_rms = round(0.0018 * (10 ** ((noise - 54.0) / 20.0)), 4)

            air_lvl = evaluate_air_level(aqi, cfg["airWarningAqi"], cfg["airDangerAqi"])
            noise_lvl = evaluate_noise_level(noise, cfg["noiseWarningDb"], cfg["noiseDangerDb"])
            overall = max(air_lvl, noise_lvl)

            snooze_rem = max(0, int(self.snooze_until - now))
            buzzer_active = (now < self.test_until) or (
                cfg["buzzerEnabled"]
                and snooze_rem == 0
                and (
                    (cfg["buzzerOnDanger"] and overall >= 3)
                    or (cfg["buzzerOnWarning"] and overall == 2)
                )
            )
            warmup_rem = max(0, int(8 - (now - self.start_ts)))

            return {
                "timestampMs": int(now * 1000),
                "aqi": aqi,
                "vocPpm": voc_ppm,
                "gasRaw": gas_raw,
                "gasV": gas_v,
                "gasBaseV": round(self.baseline_v, 3),
                "noiseDb": noise,
                "peakDb": round(self.peak_db, 1),
                "micRmsV": mic_rms,
                "airLevel": air_lvl,
                "noiseLevel": noise_lvl,
                "overallLevel": overall,
                "buzzerActive": buzzer_active,
                "snoozeSec": snooze_rem,
                "warmingUp": warmup_rem > 0,
                "warmupSec": warmup_rem,
                "divider": bool(cfg["useVoltageDivider"]),
                "mock": True,
            }


class HardwareBridgeBackend:
    """Communicates with STM32U585 sketch.ino via Arduino_RouterBridge."""

    def __init__(self, config_store: ConfigStore) -> None:
        self.config_store = config_store
        self.push_config(config_store.get())

    def push_config(self, cfg: Dict[str, Any]) -> None:
        if not HAS_ARDUINO_BRIDGE or Bridge is None:
            return
        try:
            Bridge.call(
                "set_thresholds",
                int(cfg["airWarningAqi"]),
                int(cfg["airDangerAqi"]),
                int(round(float(cfg["noiseWarningDb"]) * 10)),
                int(round(float(cfg["noiseDangerDb"]) * 10)),
            )
            Bridge.call(
                "set_sensor_config",
                1 if cfg["useVoltageDivider"] else 0,
                int(round(float(cfg["micCalOffsetDb"]) * 10)),
            )
            Bridge.call(
                "set_buzzer_config",
                1 if cfg["buzzerEnabled"] else 0,
                1 if cfg["buzzerOnWarning"] else 0,
                1 if cfg["buzzerOnDanger"] else 0,
            )
        except Exception as exc:
            print(f"[AtmoQ] Bridge push_config warning: {exc}", flush=True)

    def snooze_buzzer(self, seconds: int) -> None:
        if HAS_ARDUINO_BRIDGE and Bridge is not None:
            Bridge.call("snooze_buzzer", int(seconds))

    def test_buzzer(self) -> None:
        if HAS_ARDUINO_BRIDGE and Bridge is not None:
            Bridge.call("test_buzzer")

    def calibrate_air(self) -> None:
        if HAS_ARDUINO_BRIDGE and Bridge is not None:
            Bridge.call("calibrate_air")

    def read_telemetry(self) -> Dict[str, Any]:
        raw_json = Bridge.call("get_telemetry_json")
        data = json.loads(raw_json) if isinstance(raw_json, str) else dict(raw_json)
        data["timestampMs"] = int(time.time() * 1000)
        data["mock"] = False
        return data


class UnixMsgpackBridgeBackend:
    """Direct MessagePack-RPC client over /var/run/arduino-router.sock for host systemd service."""

    def __init__(self, config_store: ConfigStore, socket_path: str) -> None:
        self.config_store = config_store
        self.socket_path = socket_path
        self.lock = threading.Lock()
        self.sock: Optional[socket.socket] = None
        self.unpacker: Any = None
        self.msg_id = 0
        self.push_config(config_store.get())

    def _ensure_connected(self) -> None:
        if self.sock is not None:
            return
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(3.0)
        s.connect(self.socket_path)
        self.sock = s
        self.unpacker = msgpack.Unpacker(raw=False)

    def _close(self) -> None:
        if self.sock is not None:
            try:
                self.sock.close()
            except Exception:
                pass
        self.sock = None
        self.unpacker = None

    def _call(self, method: str, *params: Any) -> Any:
        with self.lock:
            for attempt in range(2):
                try:
                    self._ensure_connected()
                    self.msg_id = (self.msg_id + 1) & 0x7FFFFFFF
                    req_id = self.msg_id
                    payload = msgpack.packb([0, req_id, method, list(params)], use_bin_type=True)
                    assert self.sock is not None
                    self.sock.sendall(payload)

                    while True:
                        chunk = self.sock.recv(4096)
                        if not chunk:
                            raise ConnectionError("arduino-router closed socket")
                        self.unpacker.feed(chunk)
                        for msg in self.unpacker:
                            if isinstance(msg, (list, tuple)) and len(msg) >= 4 and msg[0] == 1 and msg[1] == req_id:
                                err, res = msg[2], msg[3]
                                if err is not None:
                                    raise RuntimeError(f"RPC error: {err}")
                                return res
                except Exception:
                    self._close()
                    if attempt == 1:
                        raise

    def push_config(self, cfg: Dict[str, Any]) -> None:
        try:
            self._call(
                "set_thresholds",
                int(cfg["airWarningAqi"]),
                int(cfg["airDangerAqi"]),
                int(round(float(cfg["noiseWarningDb"]) * 10)),
                int(round(float(cfg["noiseDangerDb"]) * 10)),
            )
            self._call(
                "set_sensor_config",
                1 if cfg["useVoltageDivider"] else 0,
                int(round(float(cfg["micCalOffsetDb"]) * 10)),
            )
            self._call(
                "set_buzzer_config",
                1 if cfg["buzzerEnabled"] else 0,
                1 if cfg["buzzerOnWarning"] else 0,
                1 if cfg["buzzerOnDanger"] else 0,
            )
        except Exception as exc:
            print(f"[AtmoQ] UnixMsgpack push_config warning: {exc}", flush=True)

    def snooze_buzzer(self, seconds: int) -> None:
        self._call("snooze_buzzer", int(seconds))

    def test_buzzer(self) -> None:
        self._call("test_buzzer")

    def calibrate_air(self) -> None:
        self._call("calibrate_air")

    def read_telemetry(self) -> Dict[str, Any]:
        raw_json = self._call("get_telemetry_json")
        data = json.loads(raw_json) if isinstance(raw_json, str) else dict(raw_json)
        data["timestampMs"] = int(time.time() * 1000)
        data["mock"] = False
        return data


class WifiManager:
    """Manages UNO Q Wi-Fi status, scan, connect, and setup SoftAP using nmcli."""

    def __init__(self, mock_mode: bool) -> None:
        self.mock_mode = mock_mode
        self.mock_ssid = "Workshop-5G"
        self.mock_hotspot = False

    @staticmethod
    def _run(cmd: List[str], timeout: int = 15) -> subprocess.CompletedProcess[str]:
        return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=False)

    @staticmethod
    def _local_ip() -> str:
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.connect(("8.8.8.8", 80))
            ip = sock.getsockname()[0]
            sock.close()
            return ip
        except Exception:
            return "127.0.0.1"

    def get_status(self) -> Dict[str, Any]:
        hostname = socket.gethostname()
        if self.mock_mode:
            return {
                "connected": not self.mock_hotspot,
                "ssid": HOTSPOT_SSID if self.mock_hotspot else self.mock_ssid,
                "ip": "10.42.0.1" if self.mock_hotspot else self._local_ip(),
                "signal": 88,
                "hotspotActive": self.mock_hotspot,
                "hostname": hostname,
                "mock": True,
            }

        ssid = ""
        signal = 0
        hotspot_active = False
        ip = self._local_ip()

        try:
            res = self._run(["nmcli", "-t", "-f", "ACTIVE,SSID,SIGNAL", "dev", "wifi"])
            for line in res.stdout.splitlines():
                parts = line.split(":")
                if len(parts) >= 3 and parts[0] == "yes":
                    ssid = parts[1]
                    signal = int(parts[2]) if parts[2].isdigit() else 0
                    break

            con_res = self._run(["nmcli", "-t", "-f", "NAME,TYPE", "con", "show", "--active"])
            for line in con_res.stdout.splitlines():
                if HOTSPOT_SSID in line or "Hotspot" in line:
                    hotspot_active = True
        except Exception as exc:
            print(f"[AtmoQ] nmcli status warning: {exc}")

        return {
            "connected": bool(ssid),
            "ssid": ssid,
            "ip": ip,
            "signal": signal,
            "hotspotActive": hotspot_active,
            "hostname": hostname,
            "mock": False,
        }

    def scan_networks(self) -> List[Dict[str, Any]]:
        if self.mock_mode:
            return [
                {"ssid": self.mock_ssid, "signal": 88, "security": "WPA2", "inUse": not self.mock_hotspot},
                {"ssid": "Woodshop-IoT", "signal": 74, "security": "WPA2", "inUse": False},
                {"ssid": "Studio-Guest", "signal": 56, "security": "WPA2", "inUse": False},
                {"ssid": "OpenBench", "signal": 41, "security": "Open", "inUse": False},
            ]

        self._run(["nmcli", "dev", "wifi", "rescan"], timeout=10)
        res = self._run(["nmcli", "-t", "-f", "IN-USE,SSID,SIGNAL,SECURITY", "dev", "wifi", "list"])
        best_by_ssid: Dict[str, Dict[str, Any]] = {}

        for line in res.stdout.splitlines():
            parts = line.split(":")
            if len(parts) < 4:
                continue
            in_use = parts[0].strip() == "*"
            ssid = parts[1].strip()
            if not ssid:
                continue
            sig = int(parts[2]) if parts[2].strip().isdigit() else 0
            sec = parts[3].strip() or "Open"
            existing = best_by_ssid.get(ssid)
            if existing is None or sig > existing["signal"] or in_use:
                best_by_ssid[ssid] = {
                    "ssid": ssid,
                    "signal": sig,
                    "security": sec,
                    "inUse": in_use,
                }

        return sorted(best_by_ssid.values(), key=lambda x: (not x["inUse"], -x["signal"]))

    def connect(self, ssid: str, password: str) -> Dict[str, Any]:
        if not ssid.strip():
            return {"ok": False, "error": "SSID cannot be empty"}

        if self.mock_mode:
            self.mock_ssid = ssid.strip()
            self.mock_hotspot = False
            return {"ok": True, "message": f"Connected to {self.mock_ssid} (mock)", "status": self.get_status()}

        cmd = ["nmcli", "dev", "wifi", "connect", ssid.strip()]
        if password:
            cmd.extend(["password", password])

        res = self._run(cmd, timeout=25)
        if res.returncode != 0:
            err = (res.stderr or res.stdout or "Wi-Fi connection failed").strip()
            return {"ok": False, "error": err}

        return {"ok": True, "message": f"Connected to {ssid.strip()}", "status": self.get_status()}

    def toggle_hotspot(self, enable: Optional[bool] = None) -> Dict[str, Any]:
        if self.mock_mode:
            self.mock_hotspot = (not self.mock_hotspot) if enable is None else bool(enable)
            return {"ok": True, "status": self.get_status()}

        current = self.get_status()["hotspotActive"]
        target = (not current) if enable is None else bool(enable)

        if target:
            res = self._run(
                [
                    "nmcli",
                    "dev",
                    "wifi",
                    "hotspot",
                    "ifname",
                    "wlan0",
                    "ssid",
                    HOTSPOT_SSID,
                    "password",
                    HOTSPOT_PSK,
                ],
                timeout=15,
            )
            if res.returncode != 0:
                return {"ok": False, "error": (res.stderr or res.stdout).strip()}
        else:
            self._run(["nmcli", "con", "down", "Hotspot"], timeout=10)
            self._run(["nmcli", "con", "down", HOTSPOT_SSID], timeout=10)

        return {"ok": True, "status": self.get_status()}


class HistoryStore:
    """Maintains rolling 10m (1s), 1h (10s), and 8h (60s) history ring buffers."""

    def __init__(self, path: Path) -> None:
        self.path = path
        self.lock = threading.Lock()
        self.buf_10m: Deque[Dict[str, Any]] = collections.deque(maxlen=600)
        self.buf_1h: Deque[Dict[str, Any]] = collections.deque(maxlen=360)
        self.buf_8h: Deque[Dict[str, Any]] = collections.deque(maxlen=480)
        self._last_1h_ts = 0.0
        self._last_8h_ts = 0.0
        self._last_save_ts = 0.0
        self._load()

    def _load(self) -> None:
        try:
            if self.path.exists():
                raw = json.loads(self.path.read_text(encoding="utf-8"))
                for item in raw.get("10m", []):
                    self.buf_10m.append(item)
                for item in raw.get("1h", []):
                    self.buf_1h.append(item)
                for item in raw.get("8h", []):
                    self.buf_8h.append(item)
        except Exception as exc:
            print(f"[AtmoQ] Warning: could not restore history ({exc})")

    def seed_mock_history(self) -> None:
        if len(self.buf_10m) > 10:
            return
        now = time.time()
        for i in range(180, 0, -1):
            ts = int((now - i * 2) * 1000)
            aqi = int(22 + 5 * math.sin(i * 0.08) + random.uniform(-1, 2))
            db = round(52 + 4 * math.sin(i * 0.14) + random.uniform(-1, 2), 1)
            pt = {"timestampMs": ts, "aqi": aqi, "vocPpm": round(0.5 + aqi * 0.02, 2), "noiseDb": db}
            self.buf_10m.append(pt)
            if i % 5 == 0:
                self.buf_1h.append(pt)
            if i % 15 == 0:
                self.buf_8h.append(pt)

    def append(self, telemetry: Dict[str, Any]) -> None:
        now = time.time()
        pt = {
            "timestampMs": telemetry["timestampMs"],
            "aqi": telemetry["aqi"],
            "vocPpm": telemetry["vocPpm"],
            "noiseDb": telemetry["noiseDb"],
        }
        with self.lock:
            self.buf_10m.append(pt)
            if (now - self._last_1h_ts) >= 10.0:
                self._last_1h_ts = now
                self.buf_1h.append(pt)
            if (now - self._last_8h_ts) >= 60.0:
                self._last_8h_ts = now
                self.buf_8h.append(pt)

            if (now - self._last_save_ts) >= 60.0:
                self._last_save_ts = now
                self._save_locked()

    def _save_locked(self) -> None:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            payload = {
                "10m": list(self.buf_10m),
                "1h": list(self.buf_1h),
                "8h": list(self.buf_8h),
            }
            self.path.write_text(json.dumps(payload), encoding="utf-8")
        except Exception as exc:
            print(f"[AtmoQ] Warning: could not persist history ({exc})")

    def query(self, range_key: str) -> List[Dict[str, Any]]:
        with self.lock:
            if range_key == "1h":
                return list(self.buf_1h)
            if range_key == "8h":
                return list(self.buf_8h)
            return list(self.buf_10m)


class AtmoQRuntime:
    def __init__(self, mock_mode: bool, http_port: int) -> None:
        self.mock_mode = mock_mode
        self.http_port = http_port
        self.config_store = ConfigStore(CONFIG_FILE)
        self.history_store = HistoryStore(HISTORY_FILE)
        self.wifi_manager = WifiManager(mock_mode=mock_mode)

        router_sock = os.environ.get("APP_SOCKET", "unix:///var/run/arduino-router.sock")
        sock_path = router_sock.replace("unix://", "") if router_sock.startswith("unix://") else router_sock

        if mock_mode:
            self.backend: Any = MockHardwareBackend(self.config_store)
            self.backend_label = "MOCK SIMULATOR"
            self.history_store.seed_mock_history()
        elif HAS_ARDUINO_BRIDGE:
            self.backend = HardwareBridgeBackend(self.config_store)
            self.backend_label = "UNO Q ARDUINO BRIDGE"
        elif HAS_MSGPACK and os.path.exists(sock_path):
            self.backend = UnixMsgpackBridgeBackend(self.config_store, sock_path)
            self.backend_label = f"UNO Q ROUTER SOCKET ({sock_path})"
        else:
            print(
                f"[AtmoQ] Warning: MCU bridge unavailable ({sock_path}); using fallback telemetry while keeping real Wi-Fi & BLE active.",
                flush=True,
            )
            self.backend = MockHardwareBackend(self.config_store)
            self.backend_label = "FALLBACK TELEMETRY (REAL WIFI/BLE)"
            self.history_store.seed_mock_history()

        self.latest_lock = threading.Lock()
        try:
            self.latest_telemetry: Dict[str, Any] = self.backend.read_telemetry()
        except Exception as exc:
            print(f"[AtmoQ] Initial telemetry warning ({exc})", flush=True)
            self.latest_telemetry = {"timestampMs": int(time.time() * 1000), "aqi": 0, "vocPpm": 0.0, "noiseDb": 40.0, "airLevel": 0, "noiseLevel": 0, "overallLevel": 0, "mock": False}
        self.sse_clients_lock = threading.Lock()
        self.sse_clients: List[queue.Queue[str]] = []
        self.running = True

    def register_sse(self) -> queue.Queue[str]:
        q: queue.Queue[str] = queue.Queue(maxsize=16)
        with self.sse_clients_lock:
            self.sse_clients.append(q)
        return q

    def unregister_sse(self, q: queue.Queue[str]) -> None:
        with self.sse_clients_lock:
            if q in self.sse_clients:
                self.sse_clients.remove(q)

    def broadcast_sse(self, payload: Dict[str, Any]) -> None:
        msg = f"data: {json.dumps(payload)}\n\n"
        with self.sse_clients_lock:
            for q in list(self.sse_clients):
                try:
                    q.put_nowait(msg)
                except queue.Full:
                    try:
                        q.get_nowait()
                        q.put_nowait(msg)
                    except Exception:
                        pass

    def sampler_loop(self) -> None:
        while self.running:
            try:
                sample = self.backend.read_telemetry()
                with self.latest_lock:
                    self.latest_telemetry = sample
                self.history_store.append(sample)
                self.broadcast_sse(sample)
            except Exception as exc:
                print(f"[AtmoQ] Sampler error: {exc}")
            time.sleep(1.0)

    def udp_discovery_loop(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("0.0.0.0", UDP_DISCOVERY_PORT))
        except Exception as exc:
            print(f"[AtmoQ] UDP discovery bind warning on :{UDP_DISCOVERY_PORT}: {exc}")
            sock.close()
            return

        sock.settimeout(1.0)
        while self.running:
            try:
                data, addr = sock.recvfrom(1024)
                if b"ATMOQ_DISCOVER" in data:
                    wifi = self.wifi_manager.get_status()
                    cfg = self.config_store.get()
                    reply = json.dumps(
                        {
                            "name": cfg["deviceName"],
                            "board": "Arduino UNO Q",
                            "ip": wifi["ip"],
                            "port": self.http_port,
                            "ssid": wifi["ssid"],
                            "version": VERSION,
                            "mock": self.mock_mode,
                        }
                    ).encode("utf-8")
                    sock.sendto(reply, addr)
            except socket.timeout:
                continue
            except Exception as exc:
                print(f"[AtmoQ] UDP discovery error: {exc}")
        sock.close()


def make_handler(runtime: AtmoQRuntime):
    class AtmoQHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: Any) -> None:
            return  # Keep stdout clean

        def _send_json(self, code: int, payload: Any) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type")
            self.end_headers()
            self.wfile.write(body)

        def _read_json_body(self) -> Dict[str, Any]:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0:
                return {}
            raw = self.rfile.read(length)
            return json.loads(raw.decode("utf-8"))

        def do_OPTIONS(self) -> None:
            self.send_response(204)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type")
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path

            if path == "/api/health":
                cfg = runtime.config_store.get()
                self._send_json(
                    200,
                    {
                        "status": "ok",
                        "board": "Arduino UNO Q",
                        "deviceName": cfg["deviceName"],
                        "version": VERSION,
                        "mock": runtime.mock_mode,
                    },
                )
            elif path == "/api/telemetry":
                with runtime.latest_lock:
                    sample = dict(runtime.latest_telemetry)
                self._send_json(200, sample)
            elif path == "/api/history":
                qs = parse_qs(parsed.query)
                range_key = qs.get("range", ["10m"])[0]
                self._send_json(200, {"range": range_key, "points": runtime.history_store.query(range_key)})
            elif path == "/api/config":
                self._send_json(200, runtime.config_store.get())
            elif path == "/api/wifi/status":
                self._send_json(200, runtime.wifi_manager.get_status())
            elif path == "/api/wifi/scan":
                networks = runtime.wifi_manager.scan_networks()
                self._send_json(200, {"networks": networks})
            elif path == "/api/stream":
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "keep-alive")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()

                q = runtime.register_sse()
                try:
                    with runtime.latest_lock:
                        initial = f"data: {json.dumps(runtime.latest_telemetry)}\n\n"
                    self.wfile.write(initial.encode("utf-8"))
                    self.wfile.flush()

                    while runtime.running:
                        try:
                            chunk = q.get(timeout=5.0)
                            self.wfile.write(chunk.encode("utf-8"))
                            self.wfile.flush()
                        except queue.Empty:
                            self.wfile.write(b": keepalive\n\n")
                            self.wfile.flush()
                except Exception:
                    pass
                finally:
                    runtime.unregister_sse(q)
            else:
                self._send_json(404, {"error": f"Unknown endpoint: {path}"})

        def do_PUT(self) -> None:
            parsed = urlparse(self.path)
            if parsed.path == "/api/config":
                try:
                    patch = self._read_json_body()
                    updated = runtime.config_store.update(patch)
                    if hasattr(runtime.backend, "push_config"):
                        runtime.backend.push_config(updated)
                    self._send_json(200, updated)
                except Exception as exc:
                    self._send_json(400, {"error": str(exc)})
            else:
                self._send_json(404, {"error": f"Unknown PUT endpoint: {parsed.path}"})

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            try:
                body = self._read_json_body()
            except Exception as exc:
                self._send_json(400, {"error": f"Invalid JSON body: {exc}"})
                return

            if path == "/api/wifi/connect":
                result = runtime.wifi_manager.connect(
                    str(body.get("ssid", "")), str(body.get("password", ""))
                )
                self._send_json(200 if result.get("ok") else 400, result)
            elif path == "/api/wifi/hotspot":
                enable = body.get("enable")
                result = runtime.wifi_manager.toggle_hotspot(enable)
                self._send_json(200 if result.get("ok") else 400, result)
            elif path == "/api/buzzer/test":
                runtime.backend.test_buzzer()
                self._send_json(200, {"ok": True, "message": "Piezo buzzer test triggered"})
            elif path == "/api/buzzer/snooze":
                minutes = int(body.get("minutes", 5))
                seconds = max(0, minutes * 60)
                runtime.backend.snooze_buzzer(seconds)
                self._send_json(200, {"ok": True, "snoozeSec": seconds})
            elif path == "/api/calibrate/air":
                runtime.backend.calibrate_air()
                self._send_json(200, {"ok": True, "message": "MiCS-5524 clean-air baseline updated"})
            elif path == "/api/mock/spike" and runtime.mock_mode:
                mode = str(body.get("mode", "both"))
                duration = float(body.get("durationSec", 15))
                runtime.backend.trigger_spike(mode, duration)
                self._send_json(200, {"ok": True, "mode": mode})
            else:
                self._send_json(404, {"error": f"Unknown POST endpoint: {path}"})

    return AtmoQHandler


def main() -> None:
    parser = argparse.ArgumentParser(description="AtmoQ UNO Q MPU Server")
    parser.add_argument("--port", type=int, default=DEFAULT_HTTP_PORT, help="HTTP listen port (default 7000)")
    parser.add_argument("--mock", action="store_true", help="Run with simulated sensors & Wi-Fi")
    parser.add_argument("--no-ble", action="store_true", help="Disable BlueZ BLE GATT provisioning")
    args = parser.parse_args()

    runtime = AtmoQRuntime(mock_mode=args.mock, http_port=args.port)
    print(f"[AtmoQ] Starting {runtime.backend_label} on 0.0.0.0:{args.port} (UDP discovery :{UDP_DISCOVERY_PORT})", flush=True)

    threading.Thread(target=runtime.sampler_loop, name="atmoq-sampler", daemon=True).start()
    threading.Thread(target=runtime.udp_discovery_loop, name="atmoq-udp", daemon=True).start()
    if not args.no_ble and not args.mock:
        start_ble_background(runtime)

    server = ThreadingHTTPServer(("0.0.0.0", args.port), make_handler(runtime))
    threading.Thread(target=server.serve_forever, name="atmoq-http", daemon=True).start()

    try:
        if not runtime.mock_mode and App is not None:
            App.run()
        else:
            while True:
                time.sleep(1.0)
    except KeyboardInterrupt:
        print("\n[AtmoQ] Shutting down...")
    finally:
        runtime.running = False
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    main()
