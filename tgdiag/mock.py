"""Симулятор ELM327 и виртуального Tiguan 5N (2009): блоки TP2.0/KWP2000 + OBD-II двигателя."""

import math
import time

VIN = "WVGZZZ5NZ9W013868"

# Блоки виртуального автомобиля: (адрес, имя, коды [(16-битный код, статус)]).
TIGUAN_MODULES = [
    (0x01, "Двигатель (J623)", []),
    (0x02, "АКПП (J217)", []),
    (0x03, "ABS / ESP (J104)", []),
    (0x08, "Climatronic / отопитель (J255)", []),
    (0x09, "Бортовая сеть (J519)", []),
    (0x15, "Подушки безопасности (J234)", []),
    (0x16, "Рулевое колесо (J527)", []),
    (0x17, "Комбинация приборов (J285)", [(0x0232, 0x29)]),  # 00562: датчик G266, активна
    (0x19, "Гейтвей (J533)", []),
    (0x25, "Иммобилайзер (J334)", []),
    (0x2E, "Медиаплеер 3 (J650)", []),
    (0x36, "Сиденье водителя (J136)", []),
    (0x42, "Дверь водителя (J386)", []),
    (0x44, "Усилитель рулевого управления (J500)", []),
    (0x46, "Центральная система комфорта (J393)", []),
    (0x52, "Дверь переднего пассажира (J387)", []),
    (0x53, "Стояночный тормоз (J540)", []),
    (0x55, "Корректор фар (J431)", []),
    (0x56, "Магнитола (J503)", []),
    (0x62, "Дверь задняя левая (J388)", []),
    (0x65, "Контроль давления в шинах (J502)", []),
    (0x72, "Дверь задняя правая (J389)", []),
    (0x76, "Парктроник (J446)", []),
    (0x77, "Телефон (J412)", []),
]


class MockModule:
    """Один блок за шлюзом: канал TP2.0 + службы KWP2000."""

    def __init__(self, addr, name, dtcs=None):
        self.addr = addr
        self.name = name
        self.dtcs = list(dtcs or [])
        self.tx_id = None
        self.tx_seq = 0
        self.rx_seq = 0
        self.rx_buf = bytearray()
        self.rx_len = None
        self.pending = []

    def open_channel(self):
        self.tx_id = 0x740 + self.addr
        self.tx_seq = self.rx_seq = 0
        self.rx_buf = bytearray()
        self.rx_len = None
        self.pending = []
        low, high = self.tx_id & 0xFF, (self.tx_id >> 8) & 0x0F
        return bytes([0x00, 0xD0, 0x00, 0x03, low, high, 0x01])

    def close(self):
        self.tx_id = None
        self.pending = []

    def _queue_response(self, payload: bytes):
        body = len(payload).to_bytes(2, "big") + payload
        chunks = [body[i:i + 7] for i in range(0, len(body), 7)]
        for i, chunk in enumerate(chunks):
            last = i == len(chunks) - 1
            op = 1 if last else 2
            self.pending.append(bytes([(op << 4) | (self.tx_seq & 0x0F)]) + chunk)
            self.tx_seq = (self.tx_seq + 1) & 0x0F

    def _flush(self):
        frames = [(0x300, frame) for frame in self.pending]
        self.pending = []
        return frames

    def _kwp(self, message: bytes):
        sid = message[0]
        if sid == 0x18 and len(message) >= 2 and message[1] == 0x02:
            out = bytearray([0x58, len(self.dtcs)])
            for code, status in self.dtcs:
                out += code.to_bytes(2, "big") + bytes([status])
            return bytes(out)
        if sid == 0x14:
            self.dtcs.clear()
            return b"\x54"
        if sid == 0x10:
            return bytes([0x50]) + message[1:2]
        if sid == 0x3E:
            return b"\x7E"
        if sid == 0x1A:
            return bytes([0x7F, 0x1A, 0x12])
        return bytes([0x7F, sid, 0x11])

    def process(self, frame: bytes):
        op = frame[0]
        if op == 0xA0:
            return [(0x300, bytes.fromhex("A10F8AFF4AFF"))]
        if op == 0xA3:
            return [(0x300, bytes.fromhex("A10F8AFF4AFF"))] + self._flush()
        if op == 0xA8:
            self.tx_id = None
            return [(0x300, b"\xA8")]
        top = op >> 4
        if top in (0xB, 0x9):
            return []                       # ACK тестера
        if top not in (0, 1, 2, 3):
            return []
        seq = op & 0x0F
        if seq != self.rx_seq:
            if seq == (self.rx_seq - 1) & 0x0F:
                return [(0x300, bytes([0xB0 | self.rx_seq]))]
            return []
        self.rx_seq = (self.rx_seq + 1) & 0x0F
        chunk = frame[1:]
        if self.rx_len is None:
            if len(chunk) < 2:
                return []
            self.rx_len = int.from_bytes(chunk[:2], "big") & 0x7FFF
            chunk = chunk[2:]
        self.rx_buf += chunk
        out = []
        if not (top & 0x2):
            out.append((0x300, bytes([0xB0 | self.rx_seq])))
        if top & 0x1:
            message = bytes(self.rx_buf[:self.rx_len])
            self.rx_buf = bytearray()
            self.rx_len = None
            response = self._kwp(message)
            if response:
                self._queue_response(response)
                out += self._flush()
        return out


class MockEngineObd:
    """Блок двигателя по универсальному OBD-II (SAE J1979)."""

    def __init__(self):
        self.dtcs = []
        self.start = time.monotonic()

    def handle(self, payload: bytes):
        if not payload:
            return None
        sid = payload[0]
        if sid == 0x01:
            return self._mode01(payload)
        if sid == 0x03:
            body = bytearray([0x43, len(self.dtcs)])
            for hi, lo in self.dtcs:
                body += bytes([hi, lo])
            return bytes(body)
        if sid == 0x07:
            return b"\x47\x00"
        if sid == 0x0A:
            return b"\x4A\x00"
        if sid == 0x04:
            self.dtcs.clear()
            return b"\x44"
        if sid == 0x09 and len(payload) > 1 and payload[1] == 0x02:
            return b"\x49\x02\x01" + VIN.encode("ascii")
        return None

    def _mode01(self, payload: bytes):
        pid = payload[1] if len(payload) > 1 else 0x00
        t = time.monotonic() - self.start
        if pid == 0x00:
            return bytes.fromhex("4100183F8001")
        if pid == 0x20:
            return bytes.fromhex("412000022001")
        if pid == 0x40:
            return bytes.fromhex("414040000010")
        table = {
            0x04: lambda: bytes([int(21 + 2 * math.sin(t))]),
            0x05: lambda: bytes([130]),
            0x0B: lambda: bytes([32]),
            0x0C: lambda: int(800 * 4).to_bytes(2, "big"),
            0x0D: lambda: bytes([0]),
            0x0E: lambda: bytes([int((8 + 64) * 2)]),
            0x0F: lambda: bytes([35 + 40]),
            0x10: lambda: int(3.2 * 100).to_bytes(2, "big"),
            0x11: lambda: bytes([int(14.5 * 255 / 100)]),
            0x2F: lambda: bytes([int(55 * 255 / 100)]),
            0x33: lambda: bytes([100]),
            0x42: lambda: int(14100).to_bytes(2, "big"),
            0x46: lambda: bytes([22 + 40]),
            0x5C: lambda: bytes([int((88 + 2 * math.sin(t / 3)) + 40)]),
            0x5E: lambda: int(0.9 * 20).to_bytes(2, "big"),
        }
        fn = table.get(pid)
        if fn is None:
            return None
        return bytes([0x41, pid]) + fn()


class MockElm:
    """Эмуляция AT-команд ELM327 и шины виртуального автомобиля."""

    def __init__(self):
        self.modules = {}
        self.engine = MockEngineObd()
        for addr, name, dtcs in TIGUAN_MODULES:
            self.modules[addr] = MockModule(addr, name, dtcs)
        self._tx_index = {}
        self.reset()

    def reset(self):
        self.echo = True
        self.spaces = True
        self.headers = True
        self.caf = 1
        self.v = 0
        self.sh = 0x7DF
        self.cra = None
        self.steps = 0x32
        self.adaptive = 0
        self._tx_index = {}
        for module in self.modules.values():
            module.close()

    # -- AT-команды ----------------------------------------------------------
    def _at(self, up: str):
        if up == "ATZ":
            self.reset()
            return "ELM327 v1.5"
        if up in ("ATI",):
            return "ELM327 v1.5"
        if up == "ATRV":
            return "14.2V"
        if up in ("ATE0", "ATE1"):
            self.echo = up.endswith("1")
            return "OK"
        if up in ("ATL0", "ATL1", "ATD0", "ATD1", "ATM0", "ATM1"):
            return "OK"
        if up in ("ATS0", "ATS1"):
            self.spaces = up.endswith("1")
            return "OK"
        if up in ("ATH0", "ATH1"):
            self.headers = up.endswith("1")
            return "OK"
        if up.startswith("ATSP"):
            return "OK" if up == "ATSP6" else "?"
        if up.startswith("ATST"):
            try:
                self.steps = int(up[4:6], 16)
            except ValueError:
                return "?"
            return "OK"
        if up in ("ATCAF0", "ATCAF1"):
            self.caf = int(up[-1])
            return "OK"
        if up in ("ATV0", "ATV1"):
            self.v = int(up[-1])
            return "OK"
        if up.startswith("ATAT"):
            return "OK"
        if up.startswith("ATSH"):
            try:
                self.sh = int(up[4:], 16)
            except ValueError:
                return "?"
            return "OK"
        if up.startswith("ATCRA"):
            try:
                self.cra = int(up[5:], 16)
            except ValueError:
                return "?"
            return "OK"
        if up.startswith("ATCM"):
            if up[4:].strip("0") == "":
                self.cra = None
            return "OK"
        if up.startswith("ATCF") or up.startswith("ATFCSH") or up.startswith("ATFCSD") \
                or up.startswith("ATFCSM"):
            return "OK"
        return "?"

    # -- форматирование ответа ----------------------------------------------
    def _format(self, frames):
        if self.cra is not None:
            frames = [f for f in frames if f[0] == self.cra]
        if not frames:
            return "NO DATA"
        lines = []
        for cid, data in frames:
            body = " ".join(f"{b:02X}" for b in data) if self.spaces else "".join(f"{b:02X}" for b in data)
            if self.headers:
                head = f"{cid:03X}"
                lines.append((head + " " + body) if self.spaces else (head + body))
            else:
                lines.append(body)
        return "\r".join(lines)

    def _iso_tp_frames(self, payload: bytes):
        if len(payload) <= 7:
            frame = bytes([len(payload)]) + payload
            frame = frame + b"\x00" * (8 - len(frame))
            return [frame]
        frames = []
        first = bytes([0x10 | ((len(payload) >> 8) & 0x0F), len(payload) & 0xFF]) + payload[:6]
        frames.append(first)
        rest = payload[6:]
        seq = 1
        while rest:
            chunk = rest[:7]
            frames.append(bytes([0x20 | (seq & 0x0F)]) + chunk + b"\x00" * (7 - len(chunk)))
            rest = rest[7:]
            seq += 1
        return frames

    # -- обработка команд ----------------------------------------------------
    def handle(self, text: str):
        command = text.strip()
        if not command:
            return ""
        if command.upper().startswith("AT"):
            up = command.upper().replace(" ", "")
            return self._at(up)
        if " " in command:
            try:
                data = bytes(int(p, 16) for p in command.split())
            except ValueError:
                return "?"
        else:
            try:
                data = bytes.fromhex(command)
            except ValueError:
                return "?"

        if self.caf == 1:
            response = self.engine.handle(data)
            if response is None:
                return "NO DATA"
            frames = [(0x7E8, raw) for raw in self._iso_tp_frames(response)]
            return self._format(frames)

        header = self.sh
        out = []
        if header == 0x200:
            if len(data) >= 7 and data[1] == 0xC0:
                dest = data[0]
                module = self.modules.get(dest)
                if module is not None:
                    if module.tx_id is not None:
                        self._tx_index.pop(module.tx_id, None)
                    response = module.open_channel()
                    self._tx_index[module.tx_id] = module
                    out.append((0x200 + dest, response))
        elif header in self._tx_index:
            module = self._tx_index[header]
            out += module.process(data)
            if module.tx_id is None:
                self._tx_index.pop(header, None)
        return self._format(out)


class MockTransport:
    """Транспорт поверх MockElm (для тестов и демо-режима интерфейса)."""

    kind = "mock"

    def __init__(self):
        self.elm = MockElm()
        self._buf = bytearray()

    def write(self, data: bytes):
        text = data.decode("ascii", errors="replace")
        for part in text.replace("\n", "\r").split("\r"):
            if not part.strip():
                continue
            response = self.elm.handle(part)
            if self.elm.echo:
                self._buf += part.encode("ascii") + b"\r"
            self._buf += response.encode("ascii") + b"\r\r>"

    def read(self, timeout: float) -> bytes:
        if not self._buf:
            return b""
        out = bytes(self._buf)
        self._buf.clear()
        return out

    def drain(self):
        self._buf.clear()

    def close(self):
        pass

    def describe(self):
        return "Демо-режим (симулятор Tiguan 5N)"
