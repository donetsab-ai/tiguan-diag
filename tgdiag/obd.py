"""Универсальные службы OBD-II (SAE J1979) через ELM327 с автоформатированием ISO-TP."""


def iso_tp_message(frames):
    """Собрать сообщение из кадров [(can_id, data)] с PCI-байтами (режим CAF1)."""
    source = None
    first_len = None
    single = None
    data = bytearray()
    for cid, raw in frames:
        if not raw:
            continue
        if source is None:
            source = cid
        elif cid != source:
            continue
        kind = raw[0] >> 4
        if kind == 0:
            single = bytes(raw[1:1 + (raw[0] & 0x0F)])
        elif kind == 1 and len(raw) >= 2:
            first_len = ((raw[0] & 0x0F) << 8) | raw[1]
            data += raw[2:]
        elif kind == 2:
            data += raw[1:]
    if single is not None:
        return single
    if first_len is not None:
        return bytes(data[:first_len])
    return None


def query(elm, payload: bytes, timeout_ms=250):
    return iso_tp_message(elm.obd_request(payload, timeout_ms=timeout_ms))


def _pct(a):
    return a * 100.0 / 255.0


def _trim(a):
    return (a - 128) * 100.0 / 128.0


def _word(d):
    return (d[0] << 8) | d[1]


PID_INFO = {
    0x04: ("load", "Нагрузка на двигатель", "%", lambda d: _pct(d[0])),
    0x05: ("coolant", "Температура охлаждающей жидкости", "°C", lambda d: d[0] - 40),
    0x06: ("stft1", "Краткосрочная коррекция топлива, банк 1", "%", lambda d: round(_trim(d[0]), 1)),
    0x07: ("ltft1", "Долгосрочная коррекция топлива, банк 1", "%", lambda d: round(_trim(d[0]), 1)),
    0x08: ("stft2", "Краткосрочная коррекция топлива, банк 2", "%", lambda d: round(_trim(d[0]), 1)),
    0x09: ("ltft2", "Долгосрочная коррекция топлива, банк 2", "%", lambda d: round(_trim(d[0]), 1)),
    0x0A: ("fuel_p", "Давление топлива", "кПа", lambda d: d[0] * 3),
    0x0B: ("map", "Давление во впускном коллекторе", "кПа", lambda d: d[0]),
    0x0C: ("rpm", "Обороты двигателя", "об/мин", lambda d: _word(d) / 4.0),
    0x0D: ("speed", "Скорость автомобиля", "км/ч", lambda d: d[0]),
    0x0E: ("timing", "Опережение зажигания", "°", lambda d: d[0] / 2.0 - 64),
    0x0F: ("iat", "Температура воздуха на впуске", "°C", lambda d: d[0] - 40),
    0x10: ("maf", "Массовый расход воздуха", "г/с", lambda d: _word(d) / 100.0),
    0x11: ("throttle", "Положение дроссельной заслонки", "%", lambda d: _pct(d[0])),
    0x1F: ("runtime", "Время работы двигателя", "с", _word),
    0x21: ("mil_dist", "Пробег с горящим Check Engine", "км", _word),
    0x2F: ("fuel_level", "Уровень топлива", "%", lambda d: _pct(d[0])),
    0x33: ("baro", "Атмосферное давление", "кПа", lambda d: d[0]),
    0x42: ("vbat", "Напряжение бортовой сети", "В", lambda d: _word(d) / 1000.0),
    0x46: ("ambient", "Температура окружающего воздуха", "°C", lambda d: d[0] - 40),
    0x5C: ("oil_temp", "Температура масла в двигателе", "°C", lambda d: d[0] - 40),
    0x5E: ("fuel_rate", "Расход топлива", "л/ч", lambda d: _word(d) / 20.0),
}


def read_supported_pids(elm):
    pids = set()
    base = 0x00
    for _ in range(8):
        response = query(elm, bytes([0x01, base]))
        if not response or response[0] != 0x41 or len(response) < 6:
            break
        bitmap = int.from_bytes(response[2:6], "big")
        if bitmap == 0:
            break
        for i in range(32):
            if bitmap & (1 << (31 - i)):
                pids.add(base + 1 + i)
        if not (bitmap & 1):
            break
        base += 0x20
    return sorted(pids)


def read_live_values(elm, supported):
    values = []
    for pid in supported:
        info = PID_INFO.get(pid)
        if info is None:
            continue
        response = query(elm, bytes([0x01, pid]))
        if not response or response[0] != 0x41 or len(response) < 2 or response[1] != pid:
            continue
        key, title, unit, decoder = info
        try:
            value = float(decoder(response[2:]))
        except (IndexError, TypeError, ValueError):
            continue
        values.append({
            "pid": pid,
            "key": key,
            "title": title,
            "unit": unit,
            "value": round(value, 1),
        })
    return values


def sae_code(hi, lo):
    return "PCBU"[hi >> 6] + str((hi >> 4) & 3) + f"{hi & 0x0F:X}{lo:02X}"


def read_dtcs(elm, mode=0x03):
    """Коды двигателя по OBD-II: режимы 03 (сохранённые), 07 (ожидающие), 0A (постоянные)."""
    response = query(elm, bytes([mode]))
    if not response or response[0] == 0x7F or response[0] != mode + 0x40:
        return []
    body = bytes(response[1:])
    records = body
    if body and body[0] == (len(body) - 1) // 2:
        records = body[1:]              # на CAN ответ содержит счётчик кодов
    codes = []
    for i in range(0, len(records) - 1, 2):
        hi, lo = records[i], records[i + 1]
        if hi == 0 and lo == 0:
            continue
        codes.append(sae_code(hi, lo))
    return codes


def clear_dtcs(elm):
    """Режим 04: стереть коды блока двигателя (то же, что делает Torque)."""
    response = query(elm, bytes([0x04]))
    return bool(response and response[0] == 0x44)


def read_vin(elm):
    response = query(elm, bytes([0x09, 0x02]), timeout_ms=600)
    if not response or response[0] != 0x49 or response[1] != 0x02:
        return None
    raw = response[3:]                 # 49 02 01 <17 символов VIN>
    text = "".join(chr(b) for b in raw if 32 <= b < 127)
    return text if len(text) >= 11 else None
