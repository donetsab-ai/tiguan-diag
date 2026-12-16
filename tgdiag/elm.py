"""Слой AT-команд ELM327: инициализация, настройки, сырые кадры CAN, журнал обмена."""

import time

from .transport import TransportError

MAX_LOG = 6000


class ElmError(Exception):
    pass


def parse_frames(lines):
    """Строки ответа адаптера ('219 00 D0 00 03 B9 04 01') -> [(can_id, bytes)]."""
    frames = []
    for line in lines:
        up = line.upper().strip()
        if not up or up == "NO DATA":
            continue
        parts = up.split()
        if len(parts) < 2:
            continue
        head = parts[0]
        if len(head) != 3:
            continue
        try:
            can_id = int(head, 16)
            data = bytes(int(p, 16) for p in parts[1:] if len(p) == 2)
        except ValueError:
            continue
        if data:
            frames.append((can_id, data))
    return frames


class Elm327:
    def __init__(self, transport):
        self.t = transport
        self.log = []
        self.settings = {}
        self.version = ""
        self._empty_streak = 0
        self._recoveries = 0
        self.cra_supported = True

    # -- журнал -------------------------------------------------------------
    def _log(self, direction, text):
        self.log.append(f"{direction} {text}")
        if len(self.log) > MAX_LOG:
            del self.log[: len(self.log) - MAX_LOG]

    def log_text(self):
        return "\n".join(self.log)

    def clear_log(self):
        self.log.clear()

    # -- низкий уровень -----------------------------------------------------
    def cmd(self, text, timeout=1.2):
        """Отправить команду, дождаться приглашения '>', вернуть строки ответа."""
        is_at = text.upper().startswith("AT")
        self._log(">>", text)
        try:
            self.t.drain()
            self.t.write((text + "\r").encode("ascii"))
            buf = bytearray()
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                chunk = self.t.read(0.05)
                if chunk:
                    buf += chunk
                    if b">" in buf:
                        break
            if not buf and not is_at:
                # дешёвые клоны иногда отвечают с задержкой
                deadline = time.monotonic() + 1.2
                while time.monotonic() < deadline:
                    chunk = self.t.read(0.05)
                    if chunk:
                        buf += chunk
                        if b">" in buf:
                            break
        except TransportError as exc:
            raise ElmError(str(exc)) from exc

        raw = buf.decode("ascii", errors="replace")
        clean = raw.replace(">", " ").replace("\r", " ").replace("\n", " ").strip()
        self._log("<<", clean if clean else "(нет ответа)")

        lines = []
        for line in raw.replace(">", "\n").replace("\r", "\n").split("\n"):
            line = line.strip()
            if not line:
                continue
            if line.upper() == text.strip().upper():
                continue                    # эхо команды
            if line.upper().startswith("SEARCHING"):
                continue
            lines.append(line)

        if not raw and not is_at:
            self._empty_streak += 1
            if self._empty_streak >= 3:
                self._empty_streak = 0
                self.recover()
        elif raw:
            self._empty_streak = 0
        return lines

    # -- инициализация ------------------------------------------------------
    def init(self):
        lines = self.cmd("ATZ", timeout=3.0)
        time.sleep(0.3)
        self.settings.clear()
        self._empty_streak = 0
        self._recoveries = 0
        self.cra_supported = True
        self.version = next(
            (ln for ln in lines if "ELM" in ln.upper() or "OBD" in ln.upper()), "")
        self._init_sequence()

    def _init_sequence(self):
        for command in ("ATE0", "ATL0", "ATS1", "ATH1", "ATD0", "ATM0"):
            try:
                self.cmd(command, timeout=1.0)
            except ElmError:
                pass
        answer = self.cmd("ATSP6", timeout=1.0)
        if not any("OK" in ln.upper() for ln in answer):
            raise ElmError(f"Адаптер не принял ATSP6 (CAN 11 бит, 500 кбит/с): {answer}")

    def recover(self):
        """Перезапуск адаптера после череды пустых ответов (дешёвые клоны «захлёбываются»)."""
        if self._recoveries >= 8:
            raise ElmError("Адаптер перестал отвечать (перезапуск не помог)")
        self._recoveries += 1
        self._log("--", "адаптер перезапускается")
        try:
            self.t.drain()
            self.t.write(b"ATZ\r")
            time.sleep(1.0)
            self.t.drain()
        except TransportError:
            pass
        self.settings.clear()
        self._init_sequence()

    # -- настройки с отслеживанием состояния --------------------------------
    def _set(self, key, command):
        if self.settings.get(key) == command:
            return True
        lines = self.cmd(command, timeout=1.0)
        ok = any("OK" in ln.upper() for ln in lines)
        if not ok and key == "cra":
            self.cra_supported = False
        self.settings[key] = command
        return ok

    def _timeout(self, timeout_ms):
        steps = max(1, min(0xFF, int(round(timeout_ms / 4.0))))
        self._set("st", f"ATST{steps:02X}")

    def set_filter(self, can_id):
        """Ожидать ответы только с указанного CAN ID (или со всех, если None)."""
        if can_id is None:
            if self.settings.get("cra") == "ALL":
                return
            self.cmd("ATCF000", timeout=1.0)
            self.cmd("ATCM000", timeout=1.0)
            self.settings["cra"] = "ALL"
            return
        want = f"ATCRA{can_id:03X}"
        if self.settings.get("cra") == want:
            return
        ok = self._set("cra", want)
        if not ok:
            # клоны без ATCRA: задаём фильтр и маску напрямую
            self.cmd(f"ATCF{can_id:03X}", timeout=1.0)
            self.cmd("ATCM7FF", timeout=1.0)

    # -- сырые кадры CAN (для VAG TP2.0) ------------------------------------
    def raw_send(self, header_id, frame: bytes, timeout_ms=100, rx_id=None):
        """Отправить кадр без автоформатирования, вернуть принятые кадры [(id, data)]."""
        self._set("caf", "ATCAF0")
        self._set("v", "ATV1")
        self._set("at", "ATAT0")
        self._set("fcsm", "ATFCSM0")
        self._set("sh", f"ATSH{header_id:03X}")
        self.set_filter(rx_id)
        self._timeout(timeout_ms)
        text = frame.hex(" ").upper()
        lines = self.cmd(text, timeout=max(1.0, timeout_ms / 1000.0 + 0.9))
        return parse_frames(lines)

    # -- стандартный OBD-II (ISO-TP, автоформатирование) --------------------
    def obd_request(self, payload: bytes, timeout_ms=250):
        """Запрос к блоку двигателя (0x7E0/0x7E8) через ISO 15765-4."""
        self._set("caf", "ATCAF1")
        self._set("v", "ATV0")
        self._set("at", "ATAT0")
        self._set("sh", "ATSH7E0")
        self.set_filter(0x7E8)
        self._set("fcsh", "ATFCSH7E0")
        self._set("fcsd", "ATFCSD300000")
        self._set("fcsm", "ATFCSM1")
        self._timeout(timeout_ms)
        lines = self.cmd(payload.hex().upper(), timeout=max(1.0, timeout_ms / 1000.0 + 1.5))
        return parse_frames(lines)
