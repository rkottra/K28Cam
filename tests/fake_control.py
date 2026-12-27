"""Az utánzott K28 vezérlő kapcsolata, a távkioldó kipróbálásához.

A gyári app kódjából kiolvasott üzeneteket követi, valódi kamerával nem összevetett.
"""

from __future__ import annotations

import socket
import socketserver
import struct
import threading
import time

CONTROL, VIDEO = 0xABCD, 0xBCDE
LOGIN, LOGIN_OK, PING, PONG = 0x110, 0x111, 0x112, 0x113
EVENT = 1638


class ControlHandler(socketserver.BaseRequestHandler):
    def setup(self) -> None:
        self.lock = threading.Lock()
        self.mode, self.recording = 0, False
        self.alive = True

    def send(self, kind: int, payload: bytes = b"") -> None:
        with self.lock:
            self.request.sendall(struct.pack(">HHI", CONTROL, len(payload), kind) + payload)

    def event(self, state: int, value: int = 0) -> None:
        self.send(EVENT, struct.pack("<3i", state, value, 0))

    def receive(self, count: int) -> bytes:
        data = b""
        while len(data) < count:
            part = self.request.recv(count - len(data))
            if not part:
                raise ConnectionError
            data += part
        return data

    def message(self) -> tuple[int, bytes]:
        magic, length, kind = struct.unpack(">HHI", self.receive(8))
        assert magic == CONTROL
        return kind, self.receive(length)

    def handle(self) -> None:
        try:
            kind, payload = self.message()
            if kind != LOGIN or payload[:5] != b"admin" or payload[64:69] != b"12345" or len(payload) != 129:
                return
            self.send(LOGIN_OK, payload)
            self.send(PING)
            # Videócsomag is érkezhet közben, ezt a kliensnek át kell ugrania.
            with self.lock:
                self.request.sendall(struct.pack(">HHHBB", VIDEO, 100, 1, 0, 0) + bytes(100))
            while True:
                self.answer(*self.message())
        except (ConnectionError, OSError):
            pass
        finally:
            self.alive = False

    def answer(self, kind: int, payload: bytes) -> None:
        value = struct.unpack_from("<i", payload, 4)[0] if len(payload) >= 8 else 0
        if kind == PING:
            self.send(PONG)
        elif kind == 1636:
            self.send(1637, struct.pack("<7i", self.mode, int(self.recording), 0, 76, 5400, 1234, 0))
        elif kind == 1607:
            self.send(1608, struct.pack("<4i", 60906, 45210, 0, 0))
        elif kind == 1613:
            self.mode = value
            self.send(1614, struct.pack("<3i", 0, value, 0))
        elif kind == 1632:
            self.send(1633, struct.pack("<3i", 0, 0, 0))
            threading.Timer(0.7, self.quietly, (self.event, 4)).start()
        elif kind == 1634:
            self.recording = value == 1
            self.send(1635, struct.pack("<3i", 0, value, 0))
            if self.recording:
                threading.Thread(target=self.quietly, args=(self.count,), daemon=True).start()
            else:
                threading.Timer(0.3, self.quietly, (self.event, 5)).start()

    def quietly(self, action, *args) -> None:
        try:
            action(*args)
        except OSError:
            pass

    def count(self) -> None:
        second = 0
        while self.recording and self.alive:
            self.event(6, second)
            time.sleep(1)
            second += 1


class ControlServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


def start_control(port: int = 6666, search_port: int = 21600) -> ControlServer:
    """A vezérlés csak a keresőüzenet után indul el, hogy a kliens az újrapróbálást is gyakorolja."""
    server = ControlServer(("127.0.0.1", port), ControlHandler, bind_and_activate=False)
    search = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    search.bind(("127.0.0.1", search_port))

    def wait() -> None:
        while True:
            data, _ = search.recvfrom(200)
            if len(data) == 80 and data[:8] == struct.pack(">HHI", CONTROL, 72, 0x114):
                break
        time.sleep(0.6)
        server.server_bind()
        server.server_activate()
        server.serve_forever()

    threading.Thread(target=wait, daemon=True).start()
    return server
