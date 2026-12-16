"""Высокоуровневые операции диагностики Tiguan 5N: TP2.0/KWP2000 + OBD-II."""

import threading
import time

from . import kwp, obd, vagcodes
from .elm import Elm327, ElmError
from .modules import MODULES, module_name
from .tp20 import Tp20Channel, Tp20Error
from .transport import TransportError, list_ports, open_transport


class DiagError(Exception):
    pass


class DiagSession:
    def __init__(self):
        self.lock = threading.RLock()
        self.elm = None
        self.spec = None
        self.adapter_desc = ""
        self.modules = []
        self.obd_supported = None
        self.obd_vin = None

    # -- соединение ----------------------------------------------------------
    def connect(self, spec):
        with self.lock:
            self.disconnect()
            transport = open_transport(spec)
            elm = Elm327(transport)
            try:
                elm.init()
            except Exception:  # noqa: BLE001
                transport.close()
                raise
            self.elm = elm
            self.spec = spec
            self.adapter_desc = transport.describe()
            self.modules = []
            self.obd_supported = None
            self.obd_vin = None
            return self.status()

    def disconnect(self):
        if self.elm is not None:
            try:
                self.elm.t.close()
            except Exception:  # noqa: BLE001
                pass
        self.elm = None
        self.spec = None
        self.adapter_desc = ""

    def _require(self):
        if self.elm is None:
            raise DiagError("Адаптер не подключён")
        return self.elm

    def _voltage(self):
        try:
            lines = self.elm.cmd("ATRV", timeout=1.0)
        except ElmError:
            return None
        for line in lines:
            digits = "".join(ch for ch in line if ch.isdigit() or ch in ".,")
            try:
                return float(digits.replace(",", "."))
            except ValueError:
                continue
        return None

    def status(self):
        with self.lock:
            info = {
                "connected": self.elm is not None,
                "adapter": self.adapter_desc,
                "spec": self.spec,
                "version": self.elm.version if self.elm else "",
                "voltage": None,
                "modules": self.modules,
            }
            if self.elm is not None:
                info["voltage"] = self._voltage()
            return info

    def log_text(self):
        return self.elm.log_text() if self.elm else ""

    def clear_log(self):
        if self.elm:
            self.elm.clear_log()

    # -- поиск блоков --------------------------------------------------------
    def scan(self, deep=False):
        elm = self._require()
        with self.lock:
            addrs = list(range(0x01, 0x80)) if deep else [addr for addr, _ in MODULES]
            found = []
            for addr in addrs:
                channel = Tp20Channel(elm, addr, setup_ms=60 if deep else 90)
                alive = False
                try:
                    channel.open()
                    alive = True
                except (Tp20Error, ElmError):
                    alive = False
                finally:
                    try:
                        channel.close()
                    except Exception:  # noqa: BLE001
                        pass
                if alive:
                    found.append({
                        "addr": addr,
                        "addr_hex": f"0x{addr:02X}",
                        "name": module_name(addr),
                    })
            self.modules = found
            return found

    # -- коды неисправностей -------------------------------------------------
    def _read_module_dtcs(self, elm, addr):
        item = {
            "addr": addr,
            "addr_hex": f"0x{addr:02X}",
            "name": module_name(addr),
            "dtcs": [],
            "count": 0,
            "truncated": False,
            "error": None,
        }
        channel = Tp20Channel(elm, addr)
        try:
            channel.open()
            records, count = kwp.read_dtcs(channel)
            item["count"] = count
            item["dtcs"] = [vagcodes.decode(code, status) for code, status in records]
            item["truncated"] = count > len(records)
        except (Tp20Error, kwp.KwpError, ElmError) as exc:
            item["error"] = str(exc)
        finally:
            try:
                channel.close()
            except Exception:  # noqa: BLE001
                pass
        return item

    def read_dtcs(self, addrs=None):
        elm = self._require()
        with self.lock:
            if addrs is None:
                if not self.modules:
                    self.scan()
                addrs = [m["addr"] for m in self.modules]
            return [self._read_module_dtcs(elm, addr) for addr in addrs]

    def clear_dtcs(self, addrs=None):
        elm = self._require()
        with self.lock:
            if addrs is None:
                if not self.modules:
                    self.scan()
                addrs = [m["addr"] for m in self.modules]
            results = []
            for addr in addrs:
                item = {
                    "addr": addr,
                    "addr_hex": f"0x{addr:02X}",
                    "name": module_name(addr),
                    "ok": False,
                    "error": None,
                    "remaining": [],
                    "remaining_error": None,
                }
                channel = Tp20Channel(elm, addr)
                try:
                    channel.open()
                    kwp.clear_dtcs(channel)
                    item["ok"] = True
                except (Tp20Error, kwp.KwpError, ElmError) as exc:
                    item["error"] = str(exc)
                finally:
                    try:
                        channel.close()
                    except Exception:  # noqa: BLE001
                        pass
                if item["ok"]:
                    time.sleep(0.15)
                    after = self._read_module_dtcs(elm, addr)
                    item["remaining"] = after["dtcs"]
                    item["remaining_error"] = after["error"]
                results.append(item)
            return results

    # -- OBD-II (блок двигателя) ---------------------------------------------
    def obd_poll(self):
        elm = self._require()
        with self.lock:
            if self.obd_supported is None:
                self.obd_supported = obd.read_supported_pids(elm)
            values = obd.read_live_values(elm, self.obd_supported)
            if self.obd_vin is None:
                try:
                    self.obd_vin = obd.read_vin(elm)
                except (ElmError, TransportError):
                    self.obd_vin = None
            return {
                "supported": self.obd_supported,
                "values": values,
                "vin": self.obd_vin,
            }

    def obd_dtcs(self):
        elm = self._require()
        with self.lock:
            return {
                "stored": obd.read_dtcs(elm, 0x03),
                "pending": obd.read_dtcs(elm, 0x07),
                "permanent": obd.read_dtcs(elm, 0x0A),
            }

    def obd_clear(self):
        elm = self._require()
        with self.lock:
            ok = obd.clear_dtcs(elm)
            stored = obd.read_dtcs(elm, 0x03)
            return {"ok": ok, "stored": stored}
