"""Транспорт до адаптера ELM327: Wi-Fi (TCP), COM-порт (USB/Bluetooth) и заглушка."""

import re
import socket
import time

DEFAULT_TCP_HOST = "192.168.0.10"
DEFAULT_TCP_PORT = 35000
DEFAULT_BAUD = 38400


class TransportError(Exception):
    pass


class TcpTransport:
    kind = "wifi"

    def __init__(self, host, port, timeout=5.0):
        self.host = host
        self.port = int(port)
        try:
            self.sock = socket.create_connection((host, self.port), timeout=timeout)
        except OSError as exc:
            raise TransportError(f"Не удалось подключиться к {host}:{port}: {exc}") from exc
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.sock.settimeout(timeout)

    def write(self, data: bytes):
        try:
            self.sock.sendall(data)
        except OSError as exc:
            raise TransportError(f"Ошибка отправки: {exc}") from exc

    def read(self, timeout: float) -> bytes:
        self.sock.settimeout(timeout)
        try:
            return self.sock.recv(4096)
        except socket.timeout:
            return b""
        except OSError as exc:
            raise TransportError(f"Ошибка чтения: {exc}") from exc

    def drain(self):
        self.sock.settimeout(0.02)
        try:
            for _ in range(64):
                try:
                    chunk = self.sock.recv(4096)
                except socket.timeout:
                    break
                if not chunk:
                    break
        except OSError:
            pass

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass

    def describe(self):
        return f"Wi-Fi {self.host}:{self.port}"


class SerialTransport:
    kind = "serial"

    def __init__(self, port, baudrate=None, timeout=1.0, require_elm=False):
        try:
            import serial
        except ImportError as exc:
            raise TransportError("Нужен пакет pyserial: pip install pyserial") from exc
        self.port = port
        self.ser = None
        self.baudrate = None
        candidates = [int(baudrate)] if baudrate else [DEFAULT_BAUD, 115200, 9600]
        problems = []
        for baud in candidates:
            try:
                ser = serial.Serial(port, baud, timeout=0.1, write_timeout=3)
            except Exception as exc:  # noqa: BLE001 - порт может быть занят или отсутствовать
                problems.append(f"{baud}: {exc}")
                continue
            time.sleep(0.15)
            answer = b""
            try:
                ser.reset_input_buffer()
                ser.write(b"ATI\r")
                time.sleep(0.25)
                alive = ser.in_waiting
                answer = ser.read(alive if alive else 1)
            except Exception as exc:  # noqa: BLE001
                problems.append(f"{baud}: {exc}")
            text = answer.upper()
            good = (b"ELM" in text or b">" in answer) if require_elm else bool(text and (b">" in answer or b"ELM" in text or b"OK" in text))
            if good:
                self.ser = ser
                self.baudrate = baud
                break
            try:
                ser.close()
            except Exception:  # noqa: BLE001
                pass
        if self.ser is None:
            raise TransportError(
                f"Адаптер на {port} не ответил на ATI ({'; '.join(problems) or 'нет ответа'})"
            )

    def write(self, data: bytes):
        try:
            self.ser.write(data)
            self.ser.flush()
        except Exception as exc:  # noqa: BLE001
            raise TransportError(f"Ошибка записи в {self.port}: {exc}") from exc

    def read(self, timeout: float) -> bytes:
        try:
            self.ser.timeout = timeout
            waiting = self.ser.in_waiting
            return self.ser.read(waiting if waiting else 1)
        except Exception as exc:  # noqa: BLE001
            raise TransportError(f"Ошибка чтения из {self.port}: {exc}") from exc

    def drain(self):
        try:
            self.ser.reset_input_buffer()
        except Exception:  # noqa: BLE001
            pass

    def close(self):
        try:
            self.ser.close()
        except Exception:  # noqa: BLE001
            pass

    def describe(self):
        return f"{self.port} @ {self.baudrate}"


def parse_spec(spec: str) -> dict:
    spec = (spec or "").strip()
    if spec in ("", "demo", "mock"):
        return {"type": "mock"}
    if spec == "auto":
        return {"type": "auto"}
    if spec.startswith("tcp:"):
        body = spec[4:]
        host, _, port = body.rpartition(":")
        if not host or not port.isdigit():
            raise TransportError("Формат: tcp:192.168.0.10:35000")
        return {"type": "tcp", "host": host, "port": int(port)}
    if spec.startswith("com:"):
        body = spec[4:]
        baud = None
        if "@" in body:
            body, _, tail = body.partition("@")
            baud = int(tail)
        return {"type": "serial", "port": body, "baudrate": baud}
    raise TransportError(f"Неизвестный адаптер: {spec!r}")


_SERIAL_HINT = re.compile(r"ELM|OBD|V-LINK|VAG|CH340|CP210|FTDI|Bluetooth|HC-0|327", re.I)


def autodetect_serial():
    """Найти ELM327 на первом ответившем COM-порту (Bluetooth SPP обычно виден как COM)."""
    ports = list_ports()
    if not ports:
        raise TransportError("COM-порты не найдены: подключите ELM327 (USB или Bluetooth-спаривание)")
    ordered = sorted(ports, key=lambda p: 0 if _SERIAL_HINT.search(p["description"] + " " + p["hwid"]) else 1)
    problems = []
    for p in ordered:
        try:
            return SerialTransport(p["device"], require_elm=True)
        except TransportError as exc:
            problems.append(f"{p['device']}: {exc}")
    raise TransportError("ELM327 не найден ни на одном COM-порту (" + "; ".join(problems) + ")")


def open_transport(spec: str):
    params = parse_spec(spec)
    if params["type"] == "mock":
        from .mock import MockTransport
        return MockTransport()
    if params["type"] == "auto":
        return autodetect_serial()
    if params["type"] == "tcp":
        return TcpTransport(params["host"], params["port"])
    return SerialTransport(params["port"], params.get("baudrate"))


def list_ports():
    out = []
    try:
        from serial.tools import list_ports as lp
        for p in lp.comports():
            out.append({
                "device": p.device,
                "description": p.description or "",
                "hwid": p.hwid or "",
            })
    except Exception:  # noqa: BLE001
        pass
    return out
