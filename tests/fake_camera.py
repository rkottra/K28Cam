"""Helyi, kamerát utánzó HTTP-kiszolgáló. A tesztekhez nem kell valódi eszköz."""

from __future__ import annotations

import sqlite3
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BUILD_INFO = b'app_info = {\n    build_time = "2026-01-01 00:00:00",\n    version = "v0-teszt",\n}\n'
NET_CONFIG = b'config = {\n  producttype = "TESZT",\n  password = "nagyontitkos",\n  mac = "aa:bb:cc:dd:ee:ff",\n}\n'
PHOTO = "/mnt/extsd/DCIM/100MEDIA/IMG_0002.jpg"
VIDEO = "/mnt/extsd/DCIM/100MEDIA/VID_0001.mp4"


# Ugyanaz a szerkezet, mint a valódi K28 fájllistájában.
COLUMNS = (
    "id INTEGER PRIMARY KEY autoincrement, group_id INTEGER, file VARCHAR(128), "
    "mode INTEGER, type INTEGER, time INTEGER"
)
ROWS = ((0, 0, VIDEO, 0, 0, 12), (1, 0, PHOTO, 5, 1, 0))


def media_database(rows=ROWS, table="MediaFile100") -> bytes:
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "db"
        db = sqlite3.connect(path)
        db.execute(f"CREATE TABLE {table} ({COLUMNS})")
        db.executemany(f"INSERT INTO {table} VALUES (?, ?, ?, ?, ?, ?)", rows)
        db.commit()
        db.close()
        return path.read_bytes()


def default_files() -> dict[str, bytes]:
    # A magyar nyelvi fájl szándékosan hiányzik.
    return {
        "/usr/share/app/sdv/build_info.lua": BUILD_INFO,
        "/usr/share/app/sdv/net_config.lua": NET_CONFIG,
        "/usr/share/minigui/res/lang/setting_keys.xml": b'<keys><item key="ml_record"/></keys>',
        "/usr/share/minigui/res/lang/zh-EN.xml": b"<resources/>",
        "/tmp/data/.data/sqlite/sunxi.db": media_database(),
        "/file/media/" + PHOTO: b"\xff\xd8" + b"p" * 100_000,
        "/file/media/" + VIDEO: b"v" * 300_000,
    }


class FakeCamera:
    def __init__(self, files=None, missing_status=404, truncate=False, fail_first=0, port=0, ranges=False) -> None:
        self.files = default_files() if files is None else files
        self.requests: list[str] = []
        camera = self
        remaining = [fail_first]

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                camera.requests.append(self.path)
                if remaining[0] > 0:
                    remaining[0] -= 1
                    self.close_connection = True
                    return
                body = camera.files.get(self.path)
                if body is None:
                    status, body = missing_status, b"Error 404: Not Found\nError: File not found"
                else:
                    status = 200
                total = len(body)
                start = self.headers.get("Range", "").removeprefix("bytes=").removesuffix("-")
                if ranges and status == 200 and start.isdigit():
                    status = 206 if int(start) < total else 416
                    body = body[int(start):]
                self.send_response(status)
                if status == 206:
                    self.send_header("Content-Range", f"bytes {start}-{total - 1}/{total}")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body[: len(body) // 2] if truncate and len(body) > 50_000 else body)

            def log_message(self, *args):
                pass

        class Server(ThreadingHTTPServer):
            request_queue_size = 64  # az alapértelmezett 5 párhuzamos kéréseknél kevés

        self.server = Server(("127.0.0.1", port), Handler)
        self.port = self.server.server_address[1]

    def __enter__(self):
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return self

    def __exit__(self, *exc):
        self.server.shutdown()
        self.server.server_close()
