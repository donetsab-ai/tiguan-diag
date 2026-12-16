"""Службы KWP2000 (ISO 14230-3) поверх канала TP2.0: коды неисправностей, стирание, сессия."""


class KwpError(Exception):
    def __init__(self, text, nrc=None):
        super().__init__(text)
        self.nrc = nrc


NRC_TEXT = {
    0x10: "общий отказ",
    0x11: "служба не поддерживается",
    0x12: "подфункция не поддерживается",
    0x13: "неверная длина запроса",
    0x21: "блок занят, нужен повтор",
    0x22: "условия не выполнены",
    0x31: "запрос вне диапазона",
    0x33: "требуется доступ по паролю",
    0x78: "ответ будет позже",
}


def _negative(answer):
    nrc = answer[2] if len(answer) > 2 else None
    text = NRC_TEXT.get(nrc, f"код 0x{nrc:02X}" if nrc is not None else "нет кода")
    return KwpError(f"блок отказал: {text}", nrc)


def start_session(channel, level=0x89):
    """VAG-сессия KWP2000 (0x10 0x89). Не все блоки её требуют, но некоторые без неё не стирают коды."""
    answer = channel.request(bytes([0x10, level]))
    return bool(answer and answer[0] == 0x50)


def read_dtcs(channel):
    """Чтение кодов: 18 02 FF 00 -> 58 <кол-во> [код(2) статус(1)]..."""

    def attempt():
        answer = channel.request(bytes.fromhex("1802FF00"))
        if not answer:
            raise KwpError("пустой ответ")
        if answer[0] == 0x7F:
            raise _negative(answer)
        if answer[0] != 0x58:
            raise KwpError(f"неожиданный ответ 0x{answer[0]:02X}")
        count = answer[1] if len(answer) > 1 else 0
        body = answer[2:]
        records = []
        for offset in range(0, min(len(body) - 2, count * 3), 3):
            records.append((int.from_bytes(body[offset:offset + 2], "big"), body[offset + 2]))
        return records, count

    try:
        return attempt()
    except KwpError as first:
        if first.nrc is None:
            raise
        if start_session(channel):
            return attempt()
        raise


def clear_dtcs(channel):
    """Стирание кодов: 14 FF 00 -> 54. Если блок требует сессию — открываем и повторяем."""

    def attempt():
        answer = channel.request(bytes.fromhex("14FF00"))
        if answer and answer[0] == 0x54:
            return True
        if answer and answer[0] == 0x7F:
            raise _negative(answer)
        raise KwpError(f"неожиданный ответ на стирание: {answer.hex(' ').upper() if answer else 'пусто'}")

    try:
        attempt()
    except KwpError as first:
        if first.nrc is None:
            raise
        if start_session(channel):
            attempt()
        else:
            raise
    return True
