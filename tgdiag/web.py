"""Локальный веб-сервер и JSON API для интерфейса диагностики."""

import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from .transport import list_ports

UI_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ui.html")


class Handler(BaseHTTPRequestHandler):
    server_version = "TiguanDiag/0.1"

    def log_message(self, fmt, *args):
        pass

    def _json(self, code, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _body(self):
        length = int(self.headers.get("Content-Length") or 0)
        if not length:
            return {}
        raw = self.rfile.read(length)
        try:
            return json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return {}

    def do_GET(self):
        session = self.server.session
        path = self.path.split("?", 1)[0]
        try:
            if path in ("/", "/index.html"):
                with open(UI_FILE, "r", encoding="utf-8") as fh:
                    page = fh.read().encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(page)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(page)
            elif path == "/api/status":
                self._json(200, session.status())
            elif path == "/api/ports":
                self._json(200, {"ports": list_ports()})
            elif path == "/api/log":
                self._json(200, {"log": session.log_text()})
            else:
                self._json(404, {"error": "not found"})
        except Exception as exc:  # noqa: BLE001
            self._json(500, {"error": str(exc)})

    def do_POST(self):
        session = self.server.session
        path = self.path.split("?", 1)[0]
        body = self._body()
        try:
            if path == "/api/connect":
                self._json(200, session.connect(body.get("adapter", "mock")))
            elif path == "/api/disconnect":
                session.disconnect()
                self._json(200, session.status())
            elif path == "/api/scan":
                self._json(200, {"modules": session.scan(bool(body.get("deep")))})
            elif path == "/api/read_dtcs":
                addrs = [int(a) for a in body["addrs"]] if body.get("addrs") else None
                self._json(200, {"results": session.read_dtcs(addrs)})
            elif path == "/api/clear_dtcs":
                addrs = [int(a) for a in body["addrs"]] if body.get("addrs") else None
                self._json(200, {"results": session.clear_dtcs(addrs)})
            elif path == "/api/obd_poll":
                self._json(200, session.obd_poll())
            elif path == "/api/obd_dtcs":
                self._json(200, session.obd_dtcs())
            elif path == "/api/obd_clear":
                self._json(200, session.obd_clear())
            elif path == "/api/log/clear":
                session.clear_log()
                self._json(200, {"ok": True})
            else:
                self._json(404, {"error": "not found"})
        except Exception as exc:  # noqa: BLE001
            self._json(400, {"error": str(exc)})


def make_server(session, host="127.0.0.1", port=8765):
    httpd = ThreadingHTTPServer((host, port), Handler)
    httpd.session = session
    httpd.daemon_threads = True
    return httpd
