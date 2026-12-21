#!/usr/bin/env python3
"""
AtmoQ Native BlueZ BLE GATT Server for Arduino UNO Q (Debian Linux).

Uses Debian's native python3-dbus + PyGObject (GLib.MainLoop) directly against
org.bluez.GattManager1 and org.bluez.LEAdvertisingManager1.
Provides:
- Device pairing & status discovery (IP/port/name)
- Live 1 Hz sensor telemetry notifications over BLE (works even with no Wi-Fi!)
- Direct BLE control commands (config, buzzer test, snooze, clean-air calibration)
"""

from __future__ import annotations

import json
import subprocess
import threading
import traceback
from typing import Any, Dict, List

SERVICE_UUID = "7E400001-B5A3-F393-E0A9-E50E24DCCA9E"
CMD_CHAR_UUID = "7E400002-B5A3-F393-E0A9-E50E24DCCA9E"
STATUS_CHAR_UUID = "7E400003-B5A3-F393-E0A9-E50E24DCCA9E"
TELEMETRY_CHAR_UUID = "7E400005-B5A3-F393-E0A9-E50E24DCCA9E"
ADVERTISED_NAME = "AtmoQ"

BLUEZ_SERVICE = "org.bluez"
DBUS_OM_IFACE = "org.freedesktop.DBus.ObjectManager"
DBUS_PROP_IFACE = "org.freedesktop.DBus.Properties"
GATT_MANAGER_IFACE = "org.bluez.GattManager1"
LE_ADV_MANAGER_IFACE = "org.bluez.LEAdvertisingManager1"
GATT_SERVICE_IFACE = "org.bluez.GattService1"
GATT_CHAR_IFACE = "org.bluez.GattCharacteristic1"
LE_ADV_IFACE = "org.bluez.LEAdvertisement1"

try:
    import dbus  # type: ignore
    import dbus.exceptions  # type: ignore
    import dbus.mainloop.glib  # type: ignore
    import dbus.service  # type: ignore
    from gi.repository import GLib  # type: ignore

    HAS_DBUS_BLE = True
except ImportError:
    dbus = None  # type: ignore
    GLib = None  # type: ignore
    HAS_DBUS_BLE = False


def _ensure_bluetooth_powered() -> None:
    """Best-effort unblock & power on Bluetooth adapter before registering GATT/Advertising."""
    for cmd in (
        ["rfkill", "unblock", "bluetooth"],
        ["bluetoothctl", "power", "on"],
    ):
        try:
            subprocess.run(cmd, capture_output=True, text=True, timeout=5, check=False)
        except Exception:
            pass


if HAS_DBUS_BLE:

    class InvalidArgsException(dbus.exceptions.DBusException):
        _dbus_error_name = "org.freedesktop.DBus.Error.InvalidArgs"

    class NotSupportedException(dbus.exceptions.DBusException):
        _dbus_error_name = "org.bluez.Error.NotSupported"

    class AtmoQAdvertisement(dbus.service.Object):
        PATH = "/com/atmoq/ble/adv0"

        def __init__(self, bus: Any) -> None:
            self.path = self.PATH
            super().__init__(bus, self.path)

        def get_properties(self) -> Dict[str, Any]:
            return {
                LE_ADV_IFACE: {
                    "Type": "peripheral",
                    "ServiceUUIDs": dbus.Array([SERVICE_UUID], signature="s"),
                    "LocalName": ADVERTISED_NAME,
                    "Includes": dbus.Array(["tx-power"], signature="s"),
                }
            }

        @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
        def GetAll(self, interface: str) -> Dict[str, Any]:
            if interface != LE_ADV_IFACE:
                raise InvalidArgsException()
            return self.get_properties()[LE_ADV_IFACE]

        @dbus.service.method(LE_ADV_IFACE, in_signature="", out_signature="")
        def Release(self) -> None:
            print("[AtmoQ BLE] Advertisement released", flush=True)

    class GattApplication(dbus.service.Object):
        PATH = "/com/atmoq/ble"

        def __init__(self, bus: Any) -> None:
            self.path = self.PATH
            self.services: List[Any] = []
            super().__init__(bus, self.path)

        def add_service(self, service: Any) -> None:
            self.services.append(service)

        @dbus.service.method(DBUS_OM_IFACE, out_signature="a{oa{sa{sv}}}")
        def GetManagedObjects(self) -> Dict[Any, Any]:
            response: Dict[Any, Any] = {}
            for service in self.services:
                response[dbus.ObjectPath(service.path)] = service.get_properties()
                for chrc in service.characteristics:
                    response[dbus.ObjectPath(chrc.path)] = chrc.get_properties()
            return response

    class AtmoQService(dbus.service.Object):
        def __init__(self, bus: Any, index: int = 0) -> None:
            self.path = f"/com/atmoq/ble/service{index}"
            self.uuid = SERVICE_UUID
            self.primary = True
            self.characteristics: List[Any] = []
            super().__init__(bus, self.path)

        def add_characteristic(self, chrc: Any) -> None:
            self.characteristics.append(chrc)

        def get_properties(self) -> Dict[str, Any]:
            return {
                GATT_SERVICE_IFACE: {
                    "UUID": dbus.String(self.uuid),
                    "Primary": dbus.Boolean(self.primary),
                    "Characteristics": dbus.Array(
                        [dbus.ObjectPath(c.path) for c in self.characteristics],
                        signature="o",
                    ),
                }
            }

        @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
        def GetAll(self, interface: str) -> Dict[str, Any]:
            if interface != GATT_SERVICE_IFACE:
                raise InvalidArgsException()
            return self.get_properties()[GATT_SERVICE_IFACE]

    class BaseCharacteristic(dbus.service.Object):
        def __init__(
            self, bus: Any, index: int, uuid: str, flags: List[str], service: AtmoQService
        ) -> None:
            self.path = f"{service.path}/char{index}"
            self.uuid = uuid
            self.flags = flags
            self.service = service
            self.notifying = False
            self.value = b""
            super().__init__(bus, self.path)

        def get_properties(self) -> Dict[str, Any]:
            return {
                GATT_CHAR_IFACE: {
                    "Service": dbus.ObjectPath(self.service.path),
                    "UUID": dbus.String(self.uuid),
                    "Flags": dbus.Array(self.flags, signature="s"),
                    "Descriptors": dbus.Array([], signature="o"),
                }
            }

        @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
        def GetAll(self, interface: str) -> Dict[str, Any]:
            if interface != GATT_CHAR_IFACE:
                raise InvalidArgsException()
            return self.get_properties()[GATT_CHAR_IFACE]

        @dbus.service.method(DBUS_PROP_IFACE, in_signature="ss", out_signature="v")
        def Get(self, interface: str, prop: str) -> Any:
            if interface != GATT_CHAR_IFACE:
                raise InvalidArgsException()
            props = self.get_properties()[GATT_CHAR_IFACE]
            if prop not in props:
                raise InvalidArgsException()
            return props[prop]

        @dbus.service.signal(DBUS_PROP_IFACE, signature="sa{sv}as")
        def PropertiesChanged(
            self, interface: str, changed: Dict[str, Any], invalidated: List[str]
        ) -> None:
            pass

        @dbus.service.method(GATT_CHAR_IFACE, in_signature="a{sv}", out_signature="ay")
        def ReadValue(self, options: Dict[str, Any]) -> Any:
            return dbus.Array([dbus.Byte(b) for b in self.value], signature="y")

        @dbus.service.method(GATT_CHAR_IFACE, in_signature="aya{sv}", out_signature="")
        def WriteValue(self, value: Any, options: Dict[str, Any]) -> None:
            raise NotSupportedException()

        @dbus.service.method(GATT_CHAR_IFACE, in_signature="", out_signature="")
        def StartNotify(self) -> None:
            self.notifying = True

        @dbus.service.method(GATT_CHAR_IFACE, in_signature="", out_signature="")
        def StopNotify(self) -> None:
            self.notifying = False

        def set_and_notify(self, data: bytes) -> None:
            def _emit() -> bool:
                self.value = data
                if self.notifying:
                    arr = dbus.Array([dbus.Byte(b) for b in data], signature="y")
                    self.PropertiesChanged(GATT_CHAR_IFACE, {"Value": arr}, [])
                return False

            GLib.idle_add(_emit)

    class CommandCharacteristic(BaseCharacteristic):
        def __init__(
            self,
            bus: Any,
            index: int,
            service: AtmoQService,
            runtime: Any,
            status_char: BaseCharacteristic,
        ) -> None:
            super().__init__(
                bus,
                index,
                CMD_CHAR_UUID,
                ["write", "write-without-response"],
                service,
            )
            self.runtime = runtime
            self.status_char = status_char

        def _publish_status(self, payload: dict) -> None:
            data = json.dumps(payload, separators=(",", ":")).encode("utf-8")
            self.status_char.set_and_notify(data)

        @dbus.service.method(GATT_CHAR_IFACE, in_signature="aya{sv}", out_signature="")
        def WriteValue(self, value: Any, options: Dict[str, Any]) -> None:
            raw = bytes(bytearray(value)).decode("utf-8", errors="replace").strip()
            threading.Thread(
                target=self._handle_command, args=(raw,), daemon=True
            ).start()

        def _handle_command(self, raw: str) -> None:
            try:
                msg = json.loads(raw)
            except Exception as exc:
                self._publish_status({"state": "error", "error": f"Invalid JSON: {exc}"})
                return

            cmd = str(msg.get("cmd", "")).lower()
            try:
                if cmd == "status":
                    wifi = self.runtime.wifi_manager.get_status()
                    cfg = self.runtime.config_store.get()
                    ip_val = wifi.get("ip", "")
                    if ip_val == "127.0.0.1":
                        ip_val = ""
                    self._publish_status(
                        {
                            "state": "connected" if ip_val else "ready",
                            "ip": ip_val,
                            "port": self.runtime.http_port,
                            "ssid": wifi.get("ssid", ""),
                            "name": cfg.get("deviceName", "AtmoQ"),
                        }
                    )

                elif cmd in ("config", "full_config"):
                    patch: Dict[str, Any] = {}
                    if "name" in msg:
                        patch["deviceName"] = str(msg["name"])
                    if "deviceName" in msg:
                        patch["deviceName"] = str(msg["deviceName"])
                    if "divider" in msg:
                        patch["useVoltageDivider"] = bool(msg["divider"])
                    for k in (
                        "airWarningAqi",
                        "airDangerAqi",
                        "noiseWarningDb",
                        "noiseDangerDb",
                        "useVoltageDivider",
                        "micCalOffsetDb",
                        "buzzerEnabled",
                        "buzzerOnWarning",
                        "buzzerOnDanger",
                    ):
                        if k in msg:
                            patch[k] = msg[k]
                    if patch:
                        updated = self.runtime.config_store.update(patch)
                        if hasattr(self.runtime.backend, "push_config"):
                            self.runtime.backend.push_config(updated)
                    self._publish_status({"state": "configured"})

                elif cmd == "buzzer_test":
                    self.runtime.backend.test_buzzer()
                    self._publish_status({"state": "buzzer_tested"})

                elif cmd == "buzzer_snooze":
                    minutes = int(msg.get("minutes", 5))
                    self.runtime.backend.snooze_buzzer(max(0, minutes * 60))
                    self._publish_status({"state": "buzzer_snoozed"})

                elif cmd == "calibrate_air":
                    self.runtime.backend.calibrate_air()
                    self._publish_status({"state": "air_calibrated"})

                else:
                    self._publish_status({"state": "error", "error": f"Unknown cmd: {cmd}"})
            except Exception as exc:
                self._publish_status({"state": "error", "error": str(exc)})


def _find_adapter_path(bus: Any) -> str:
    om = dbus.Interface(bus.get_object(BLUEZ_SERVICE, "/"), DBUS_OM_IFACE)
    objects = om.GetManagedObjects()
    for path, ifaces in objects.items():
        if GATT_MANAGER_IFACE in ifaces and LE_ADV_MANAGER_IFACE in ifaces:
            return str(path)
    return "/org/bluez/hci0"


def _run_ble_server(runtime: Any) -> None:
    _ensure_bluetooth_powered()

    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()
    adapter_path = _find_adapter_path(bus)

    adapter_obj = bus.get_object(BLUEZ_SERVICE, adapter_path)
    adapter_props = dbus.Interface(adapter_obj, DBUS_PROP_IFACE)
    try:
        adapter_props.Set("org.bluez.Adapter1", "Powered", dbus.Boolean(1))
    except Exception:
        pass

    app = GattApplication(bus)
    service = AtmoQService(bus, 0)
    status_char = BaseCharacteristic(
        bus, 0, STATUS_CHAR_UUID, ["read", "notify"], service
    )
    status_char.value = b'{"state":"ready"}'

    telemetry_char = BaseCharacteristic(
        bus, 1, TELEMETRY_CHAR_UUID, ["read", "notify"], service
    )
    telemetry_char.value = b"{}"

    cmd_char = CommandCharacteristic(bus, 2, service, runtime, status_char)

    service.add_characteristic(status_char)
    service.add_characteristic(telemetry_char)
    service.add_characteristic(cmd_char)
    app.add_service(service)

    adv = AtmoQAdvertisement(bus)
    gatt_mgr = dbus.Interface(adapter_obj, GATT_MANAGER_IFACE)
    adv_mgr = dbus.Interface(adapter_obj, LE_ADV_MANAGER_IFACE)

    mainloop = GLib.MainLoop()

    def _on_gatt_ok() -> None:
        print("[AtmoQ BLE] GATT application registered", flush=True)

    def _on_gatt_err(err: Any) -> None:
        print(f"[AtmoQ BLE] Failed to register GATT application: {err}", flush=True)

    def _on_adv_ok() -> None:
        print(f"[AtmoQ BLE] Advertising as '{ADVERTISED_NAME}' ({SERVICE_UUID})", flush=True)

    def _on_adv_err(err: Any) -> None:
        print(f"[AtmoQ BLE] Failed to register advertisement: {err}", flush=True)

    gatt_mgr.RegisterApplication(
        dbus.ObjectPath(app.path),
        {},
        reply_handler=_on_gatt_ok,
        error_handler=_on_gatt_err,
    )
    adv_mgr.RegisterAdvertisement(
        dbus.ObjectPath(adv.path),
        {},
        reply_handler=_on_adv_ok,
        error_handler=_on_adv_err,
    )

    def _tick_ble() -> bool:
        if not runtime.running:
            mainloop.quit()
            return False
        if telemetry_char.notifying:
            try:
                with runtime.latest_lock:
                    sample = dict(runtime.latest_telemetry)
                payload = json.dumps(sample, separators=(",", ":")).encode("utf-8")
                telemetry_char.value = payload
                arr = dbus.Array([dbus.Byte(b) for b in payload], signature="y")
                telemetry_char.PropertiesChanged(GATT_CHAR_IFACE, {"Value": arr}, [])
            except Exception:
                pass
        return True

    GLib.timeout_add(1000, _tick_ble)

    try:
        mainloop.run()
    finally:
        try:
            adv_mgr.UnregisterAdvertisement(dbus.ObjectPath(adv.path))
        except Exception:
            pass


def start_ble_background(runtime: Any) -> None:
    """Starts the native BlueZ D-Bus BLE GATT server in a daemon thread."""
    if not HAS_DBUS_BLE:
        print(
            "[AtmoQ BLE] python3-dbus / python3-gi not installed; BLE pairing disabled. Run scripts/install-unoq.sh.",
            flush=True,
        )
        return

    def _runner() -> None:
        try:
            _run_ble_server(runtime)
        except Exception as exc:
            print(f"[AtmoQ BLE] Error: BLE server stopped ({exc})", flush=True)
            traceback.print_exc()

    threading.Thread(target=_runner, name="atmoq-ble", daemon=True).start()
