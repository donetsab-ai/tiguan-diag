"""Запуск локального веб-интерфейса диагностики Tiguan 5N через ELM327.

Примеры:
    python app.py                              # демо-режим (симулятор), откроется браузер
    python app.py --adapter auto               # найти ELM327 на COM-порту (Bluetooth SPP / USB)
    python app.py --adapter com:COM5           # USB/Bluetooth ELM327 на COM-порту
    python app.py --adapter tcp:192.168.0.10:35000   # Wi-Fi ELM327
"""

import argparse
import sys
import threading
import webbrowser

from tgdiag.diag import DiagSession
from tgdiag.web import make_server


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass
    parser = argparse.ArgumentParser(description="Диагностика Tiguan 5N через ELM327")
    parser.add_argument("--host", default="127.0.0.1", help="адрес веб-сервера")
    parser.add_argument("--port", type=int, default=8765, help="порт веб-сервера")
    parser.add_argument("--adapter", default="mock",
                        help="mock | auto | com:COM5[@38400] | tcp:192.168.0.10:35000")
    parser.add_argument("--no-browser", action="store_true", help="не открывать браузер")
    args = parser.parse_args(argv)

    session = DiagSession()
    if args.adapter:
        try:
            session.connect(args.adapter)
            print(f"Подключено: {session.adapter_desc} ({session.elm.version or 'ELM327'})")
        except Exception as exc:  # noqa: BLE001
            print(f"Не удалось подключиться к {args.adapter}: {exc}")
            print("Откроется интерфейс — подключитесь из него.")

    httpd = make_server(session, args.host, args.port)
    url = f"http://{args.host}:{args.port}/"
    print(f"Интерфейс: {url}")
    print("Остановить: Ctrl+C или закрыть это окно")
    if not args.no_browser:
        threading.Timer(0.7, lambda: webbrowser.open(url)).start()
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()
        session.disconnect()


if __name__ == "__main__":
    main()
