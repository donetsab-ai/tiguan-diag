"""Канал VAG TP 2.0 поверх сырых CAN-кадров ELM327 (диагностика PQ35: Tiguan 5N и др.)."""

import time

SETUP_ID = 0x200
TESTER_RX = 0x300
PARAMS = bytes.fromhex("A00F8AFF4AFF")
A1_LIKE = bytes.fromhex("A10F8AFF4AFF")


class Tp20Error(Exception):
    pass


def timing_ms(byte):
    units = (0.1, 1.0, 10.0, 100.0)[(byte >> 6) & 0x03]
    return units * (byte & 0x3F)


def split_message(payload: bytes, block_size: int):
    """KWP-сообщение -> список (op, chunk) по 7 байт; последний кадр блока просит ACK."""
    body = len(payload).to_bytes(2, "big") + payload
    chunks = [body[i:i + 7] for i in range(0, len(body), 7)]
    frames = []
    for i, chunk in enumerate(chunks):
        last = i == len(chunks) - 1
        block_end = (i + 1) % block_size == 0
        frames.append((1 if (last or block_end) else 0, chunk))
    return frames


class Tp20Channel:
    """Один канал TP2.0 до блока с логическим адресом dest (0x01 — двигатель, 0x17 — приборка...)."""

    def __init__(self, elm, dest, setup_ms=100, max_polls=40):
        self.elm = elm
        self.dest = dest
        self.setup_ms = setup_ms
        self.data_ms = 100
        self.max_polls = max_polls
        self.tx_id = None
        self.rx_id = None
        self.block_size = 15
        self.tx_seq = 0
        self.rx_seq = 0
        self._backlog = []
        self._last = 0.0
        self._closed = True

    # -- открытие / закрытие ------------------------------------------------
    def open(self):
        setup = bytes([self.dest, 0xC0, 0x00, 0x10, 0x00, 0x03, 0x01])
        frames = self.elm.raw_send(SETUP_ID, setup, self.setup_ms, rx_id=SETUP_ID + self.dest)
        answer = None
        refused = None
        for cid, data in frames:
            if cid != SETUP_ID + self.dest or len(data) < 7:
                continue
            if data[1] == 0xD0:
                answer = data
                break
            if 0xD6 <= data[1] <= 0xD8:
                refused = data
        if answer is None:
            if refused is not None:
                raise Tp20Error(f"блок 0x{self.dest:02X} отклонил канал ({refused.hex(' ').upper()})")
            raise Tp20Error("блок не ответил на запрос канала")
        rx = answer[2] | ((answer[3] & 0x0F) << 8)
        tx = answer[4] | ((answer[5] & 0x0F) << 8)
        if rx != TESTER_RX or (answer[3] >> 4) or (answer[5] >> 4):
            raise Tp20Error(f"неожиданные идентификаторы канала: {answer.hex(' ').upper()}")
        self.rx_id, self.tx_id = rx, tx
        self.tx_seq = self.rx_seq = 0
        self._backlog = []
        self._closed = False

        frames = self.elm.raw_send(tx, PARAMS, self.setup_ms, rx_id=TESTER_RX)
        a1 = next(
            (d for cid, d in frames if cid == TESTER_RX and d and d[0] == 0xA1 and len(d) >= 6),
            None,
        )
        if a1 is None:
            try:
                self.close()
            except Tp20Error:
                pass
            raise Tp20Error("блок не принял параметры канала")
        self.block_size = max(1, min(a1[1], 0x0F))
        t1 = timing_ms(a1[2]) if a1[2] != 0xFF else 0.0
        self.data_ms = int(max(60, min(150, t1 * 0.7))) if t1 else 100
        self._last = time.monotonic()
        return self

    def close(self):
        if self._closed or self.tx_id is None:
            return
        tx = self.tx_id
        self._closed = True
        self.tx_id = None
        try:
            self.elm.raw_send(tx, b"\xA8", 60, rx_id=TESTER_RX)
        except Exception:  # noqa: BLE001 - закрытие канала не должно ронять вызывающий код
            pass

    def __enter__(self):
        return self.open()

    def __exit__(self, *exc):
        self.close()

    # -- обмен ---------------------------------------------------------------
    def _send(self, frame, timeout_ms=None):
        self._last = time.monotonic()
        return self.elm.raw_send(self.tx_id, frame, timeout_ms or self.data_ms, rx_id=self.rx_id)

    def _keepalive(self):
        if self._closed:
            raise Tp20Error("канал закрыт")
        if time.monotonic() - self._last < 0.5:
            return
        for cid, data in self._send(b"\xA3"):
            if not data:
                continue
            if data[0] == 0xA8:
                self._closed = True
                raise Tp20Error("блок закрыл канал")
            if data[0] >> 4 in (0, 1, 2, 3):
                self._backlog.append((cid, data))

    def request(self, payload: bytes) -> bytes:
        """Отправить KWP-сообщение и вернуть ответ блока (целиком, без «response pending»)."""
        if self._closed:
            raise Tp20Error("канал закрыт")
        self._keepalive()
        frames = split_message(payload, self.block_size)
        received = []
        i = 0
        while i < len(frames):
            j = i
            while j < len(frames) - 1 and frames[j][0] != 1:
                j += 1
            received += self._transmit_block(frames[i:j + 1])
            i = j + 1
        message = self._receive(received)
        for _ in range(30):
            if len(message) >= 3 and message[0] == 0x7F and message[2] == 0x78:
                message = self._receive([])
            else:
                break
        return message

    def _transmit_block(self, block):
        start = self.tx_seq
        for _attempt in range(3):
            got = []
            for k, (op, chunk) in enumerate(block):
                frame = bytes([(op << 4) | ((start + k) & 0x0F)]) + chunk
                got += self._send(frame)
            self.tx_seq = (start + len(block)) & 0x0F
            acked = False
            extra = []

            def eat(frames):
                nonlocal acked
                for cid, data in frames:
                    if not data:
                        continue
                    if data[0] == 0xA8:
                        self._closed = True
                        raise Tp20Error("блок закрыл канал")
                    top = data[0] >> 4
                    if top in (0xB, 0x9):
                        if (data[0] & 0x0F) == self.tx_seq:
                            acked = True
                    elif top in (0, 1, 2, 3):
                        extra.append((cid, data))

            eat(got)
            if not acked and not extra:
                for _ in range(3):
                    eat(self._send(b"\xA3"))
                    if acked or extra:
                        break
            if acked or extra:
                return extra
        raise Tp20Error("блок не подтвердил приём запроса (нет ACK)")

    def _receive(self, frames):
        data = bytearray()
        length = None
        pending = self._backlog + list(frames)
        self._backlog = []
        polls = 0
        while True:
            while pending:
                _cid, frame = pending.pop(0)
                if not frame:
                    continue
                top = frame[0] >> 4
                if frame[0] == 0xA8:
                    self._closed = True
                    raise Tp20Error("блок закрыл канал")
                if top in (0xB, 0x9) or frame[0] in (0xA0, 0xA1, 0xA3):
                    continue
                if top > 3:
                    continue
                seq = frame[0] & 0x0F
                if seq != self.rx_seq:
                    if seq == (self.rx_seq - 1) & 0x0F:
                        # блок повторил кадр, не дождавшись ACK — подтверждаем ещё раз
                        if not (top & 0x2):
                            pending += self._send(bytes([0xB0 | self.rx_seq]))
                        continue
                    raise Tp20Error("сбой последовательности кадров ответа")
                self.rx_seq = (self.rx_seq + 1) & 0x0F
                chunk = frame[1:]
                if length is None:
                    if len(chunk) < 2:
                        raise Tp20Error("короткий первый кадр ответа")
                    length = int.from_bytes(chunk[:2], "big") & 0x7FFF
                    chunk = chunk[2:]
                data += chunk
                if not (top & 0x2):
                    pending += self._send(bytes([0xB0 | self.rx_seq]))
                if top & 0x1:
                    if length is None or len(data) < length:
                        raise Tp20Error("ответ оборван")
                    self._backlog = pending
                    return bytes(data[:length])
            polls += 1
            if polls > self.max_polls:
                raise Tp20Error("блок не прислал ответ")
            pending = self._send(b"\xA3")
