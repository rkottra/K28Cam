"""Utánzott kamera TUTK-vezérléssel, a távkioldó kipróbálásához.

    python -m tests.fake_tutk --port 0 --style modern

A csomagok szerkezete a go2rtc projekt nyilvános leírását követi (MIT licenc, lásd THIRD_PARTY.md).
Az induláskor kiírja a portot, utána soronként azt, milyen parancsot kapott.
"""

from __future__ import annotations

import argparse
import socket
import struct
import threading
import time
from pathlib import Path

KEY = b"Charlie is the designer of P2P!!"
ORDER = {
    2: (1, 0),
    4: (2, 3, 0, 1),
    8: (7, 4, 3, 2, 1, 6, 5, 0),
    16: (11, 9, 8, 15, 13, 10, 12, 14, 2, 1, 5, 0, 6, 4, 7, 3),
}
LIVE = Path(__file__).parent / "data" / "elokep.h264"
UID = b"K28FAKE0000000000001"


def _rotate(block: bytes, shift) -> bytes:
    out = b""
    for i in range(0, 16, 4):
        value, bits = struct.unpack_from("<I", block, i)[0], shift(i) % 32
        out += struct.pack("<I", ((value << bits) | (value >> (32 - bits))) & 0xFFFFFFFF)
    return out


def _mix(block: bytes) -> bytes:
    return bytes(a ^ b for a, b in zip(block, KEY))


def _swap(block: bytes) -> bytes:
    order = ORDER.get(len(block))
    return bytes(block[i] for i in order) if order else block


def encode(data: bytes) -> bytes:
    end = len(data) // 16 * 16
    blocks = (data[i:i + 16] for i in range(0, end, 16))
    return b"".join(_rotate(_swap(_mix(_rotate(b, lambda i: -i - 1))), lambda i: -i - 3) for b in blocks) + _swap(_mix(data[end:]))


def decode(data: bytes) -> bytes:
    end = len(data) // 16 * 16
    blocks = (data[i:i + 16] for i in range(0, end, 16))
    return b"".join(_rotate(_mix(_swap(_rotate(b, lambda i: i + 3))), lambda i: i + 1) for b in blocks) + _mix(_swap(data[end:]))


class FakeTutk:
    def __init__(self, port: int = 32761, protocol: int = 23, password: str = "123456", style: str = "modern") -> None:
        self.search = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.search.bind(("127.0.0.1", port))
        # A valódi kamera is másik portról folytatja, mint amelyen a keresést fogadja.
        self.live = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.live.bind(("127.0.0.1", 0))
        self.port = self.search.getsockname()[1]
        self.protocol, self.password = protocol, password.encode()
        # A mínusz egy parancs, például a formázás. A 8-as mód a kamera általános beállításai.
        self.values = {mode: {"ml_record_resolution": 1, "ml_record_eis": 1, "ml_record_audio": 0} for mode in range(8)}
        self.values[0]["ml_device_motor"] = 0
        self.values[8] = {"ml_device_beep": 1, "ml_device_language": 1, "ml_device_format": -1}
        self.style, self.modern = style, style != "classic"
        self.lock = threading.RLock()
        self.sessions: dict = {}
        self.reset(None)

    def reset(self, client) -> None:
        self.client, self.logged_in = client, False
        self.ready_at, self.heard = time.monotonic() + 0.3, time.monotonic()
        self.wrong = 0
        self.sid = bytes(16)
        self.number, self.packets = -1, [0, 0]
        self.outbox: list[tuple[int, bytes]] = []
        self.chunks: dict[int, bytes] = {}
        self.sent_at = 0.0
        self.unanswered: dict[int, bytes] = {}
        self.seen: set[int] = set()
        self.dropped = False
        self.mode, self.recording, self.live_view = 0, False, False

    def start(self) -> None:
        for sock in (self.search, self.live):
            threading.Thread(target=self.listen, args=(sock,), daemon=True).start()
        threading.Thread(target=self.tick, daemon=True).start()

    # --- Hálózat ---

    def listen(self, sock: socket.socket) -> None:
        while True:
            data, client = sock.recvfrom(2048)
            with self.lock:
                self.handle(decode(data), client)

    def transmit(self, packet: bytes) -> None:
        self.live.sendto(encode(packet), self.client)

    def tick(self) -> None:
        """Másodpercenként életjelet kér, és ismétli a nyugtázatlan üzeneteket."""
        while True:
            time.sleep(1)
            with self.lock:
                if self.logged_in:
                    self.transmit(bytes([4, 2, self.protocol, 0x0A, 8, 0, 0, 0, 0x28, 4, 0x12, 0]) + bytes(12))
                    for packet in self.unanswered.values():
                        self.transmit(packet)

    def packet(self, channel: int, body: bytes) -> bytes:
        head = bytes([4, 2, self.protocol, 0x0A]) + struct.pack("<HH", 12 + len(body), self.packets[channel]) + bytes([8, 4, 0x12, 0])
        self.packets[channel] += 1
        return head + self.sid[:2] + bytes([channel]) + self.sid[3:] + body

    # --- Csatlakozás ---

    def handle(self, packet: bytes, client) -> None:
        if packet[:2] != b"\x04\x02":
            return
        if struct.unpack_from("<H", packet, 4)[0] != len(packet) - 16:
            raise ValueError("hibás hossz")
        kind = struct.unpack_from("<H", packet, 8)[0]
        if kind in (0x0601, 0x0603):
            stage, uid = packet[64], packet[16:36]
            if stage == 0 and uid == bytes(20) or stage == 1 and uid == UID:
                reply = bytearray(200)
                reply[:12] = bytes([4, 2, self.protocol, 2, 184, 0, 0, 0, 2, 6, 0x12, 0])
                reply[16:36] = UID
                reply[184:188] = bytes([9, 2, 1, 3])
                self.live.sendto(encode(bytes(reply)), client)
            elif stage == 2 and uid == UID:
                # Egyszerre egy kliens. Ha az előző nem köszönt el, a kamera fél percig foglalt.
                if self.logged_in and time.monotonic() - self.heard < 30:
                    print("foglalt", flush=True)
                else:
                    self.reset(client)
        elif kind == 0x0417 and client == self.client and packet[16:24] == self.sid[8:]:
            print("elköszönt", flush=True)
            self.reset(None)
        elif kind == 0x0407 and client == self.client:
            if time.monotonic() < self.ready_at:
                return
            self.heard = time.monotonic()
            self.sid = packet[12:28]
            self.session(packet[14], packet[28:])

    def session(self, channel: int, body: bytes) -> None:
        command = body[:2]
        if command == b"\x00\x00" and not self.modern or command == b"\x00\x20" and self.modern:
            user, password = body[24:281].rstrip(b"\0"), body[281:538].rstrip(b"\0")
            if user != b"admin" or password != self.password:
                print(f"hibás bejelentkezés: {user!r}", flush=True)
                return
            self.logged_in = True
            answer = b"\x00\x21" if self.modern else b"\x00\x14"
            self.transmit(self.packet(0, answer + bytes(18) + body[20:24] + bytes(32)))
            # A kamera a második csatornán maga is elindít egy kapcsolatot.
            self.transmit(self.packet(1, (b"\x00\x20" if self.modern else b"\x00\x00") + bytes(18) + b"abcd" + bytes(514) + body[-32:]))
            self.transmit(self.packet(1, b"\x00\x07\x08\x00" + bytes(16) + b"\x01\0\0\0" + bytes(12)))
        elif not self.logged_in:
            return
        elif self.style == "extended" and command == b"\x0c\x00" and body[16:18] == b"\x00\x70":
            number = struct.unpack_from("<H", body, 18)[0]
            self.transmit(self.packet(0, b"\x09\x00\x0c\x00" + bytes(20)))
            self.command(number, struct.unpack_from("<I", body, 36)[0], body[40:])
        elif command == b"\x00\x70":
            if self.style == "extended" or self.modern != (body[8:10] == b"\x00\x70"):
                return  # más formájú parancsot nem ért
            if self.unanswered and time.monotonic() - self.sent_at > 1:
                print("elakadt", flush=True)
                return  # a valódi kamera is elhallgat, ha nem kap nyugtát
            number = struct.unpack_from("<H", body, 4)[0]
            if not self.dropped:
                self.dropped = True  # az első parancs „elvész”, a kliensnek ismételnie kell
                return
            self.transmit(self.packet(0, b"\x00\x71\x08\x00" + body[4:6] + bytes(14) + body[20:24] + bytes(4 if self.modern else 0)))
            at = 28 if self.modern else 24
            self.command(number, struct.unpack_from("<I", body, at)[0], body[at + 4:])
        elif command == b"\x00\x71":
            self.unanswered.pop(struct.unpack_from("<H", body, 4)[0], None)
            self.next()
        elif command == b"\x09\x00":
            # A nyugta az utoljára megkapott üzenet sorszáma, 0xffff: még semmi.
            seen = struct.unpack_from("<H", body, 12)[0]
            for number in [n for n in self.unanswered if seen != 0xFFFF and n <= seen]:
                del self.unanswered[number]
            self.next()
            # A hiányzó képcsomagok sorszáma az utolsó hiánytalanhoz képest.
            complete, missing = struct.unpack_from("<H", body, 8)[0], struct.unpack_from("<H", body, 14)[0]
            for offset in struct.unpack_from(f"<{missing}H", body, 22):
                packet = self.chunks.get(complete + offset & 0xFFFF)
                if packet:
                    self.transmit(packet)

    # --- Vezérlés ---

    def command(self, number: int, kind: int, payload: bytes) -> None:
        if number not in self.seen:
            self.seen.add(number)
            print(f"parancs {kind} {payload.hex()}", flush=True)
            self.answer(kind, payload)

    def send(self, kind: int, payload: bytes) -> None:
        with self.lock:
            if not self.logged_in:
                return
            self.number += 1
            number, data = self.number, struct.pack("<I", kind) + payload
            if self.style == "extended":
                body = b"\x0c\x00\x0c\x00" + struct.pack("<I", number) + bytes(8) + b"\x00\x70" + struct.pack("<HIIII", number, 1, len(data), number, 0) + data
            elif self.modern:
                body = b"\x00\x70\x0b\x00" + struct.pack("<HHHHHHHHI", number, 0, 0x7000, number, 1, 0, len(data) + 4, 0, number) + bytes(4) + data
            else:
                body = b"\x00\x70\x08\x00" + struct.pack("<H", number) + bytes(10) + struct.pack("<HHI", len(data), 0, 77) + data
            self.outbox.append((number, self.packet(0, body)))
            self.next()

    def next(self) -> None:
        """Egyszerre egy üzenet van úton, a következő csak a nyugta után megy."""
        if self.outbox and not self.unanswered:
            number, packet = self.outbox.pop(0)
            self.unanswered[number], self.sent_at = packet, time.monotonic()
            self.transmit(packet)

    def event(self, state: int, value: int = 0) -> None:
        self.send(1638, struct.pack("<3i", state, value, 0))

    def answer(self, kind: int, payload: bytes) -> None:
        value = struct.unpack_from("<i", payload, 4)[0] if len(payload) >= 8 else 0
        if kind == 1636:
            self.send(1637, struct.pack("<7i", self.mode, int(self.recording), 0, 76, 5400, 1234, 0))
        elif kind == 1607:
            self.send(1608, struct.pack("<4i", 60906, 45210, 0, 0))
        elif kind == 1613:
            self.mode = value
            self.send(1614, struct.pack("<3i", 0, value, 0))
        elif kind in (1617, 1619):
            asked = struct.unpack_from("<i", payload)[0]
            pairs = [(value, index) for index, value in enumerate(self.values[asked].values())]
            head = struct.pack("<2i", asked, len(pairs))
            self.send(kind + 1, head + b"".join(struct.pack("<2i", *pair) for pair in pairs) + bytes(180))
        elif kind == 1615:
            key = payload[8:].rstrip(b"\0").decode()
            if key == "ml_device_language":
                self.send(1616, struct.pack("<3i", 0, 0, 0))  # válaszol, de nem veszi át
            elif key != "ml_record_eis" or value != 0:  # erre nem is válaszol
                self.values[struct.unpack_from("<i", payload)[0]][key] = value
                self.send(1616, struct.pack("<3i", 0, 0, 0))
        elif kind == 0x1FF:
            self.live_view = True
            threading.Thread(target=self.stream, args=(self.client,), daemon=True).start()
        elif kind == 0x2FF:
            self.live_view = False
        elif kind == 1632:
            self.send(1633, struct.pack("<3i", 0, 0, 0))
            threading.Timer(0.7, self.event, (4,)).start()
        elif kind == 1634:
            self.recording = value == 1
            self.send(1635, struct.pack("<3i", 0, value, 0))
            if self.recording:
                threading.Thread(target=self.count, args=(self.client,), daemon=True).start()
            else:
                threading.Timer(0.3, self.event, (5,)).start()

    def stream(self, client) -> None:
        """Másodpercenként 15 képkocka, minden 15. teljes. A nagyok több csomagban mennek."""
        # Minden képkocka előtt egy határoló van (09), ez a valódi kamera képében nincs benne.
        pictures = [part[1:] for part in LIVE.read_bytes().split(b"\0\0\0\1\x09")[1:]]
        number, chunk_number = 0, 0
        while self.live_view and self.client == client:
            image = pictures[number % len(pictures)]
            info = struct.pack("<HBBBBHII", 78, int(b"\0\0\1\x67" in image[:64]), 0, 1, 0, 0, 0, number * 66_667 & 0xFFFFFFFF)
            info += bytes(16) if self.style == "extended" else b""  # a K28 leírója 16 bájtos
            data = image + info
            parts = [data[i:i + 1024] for i in range(0, len(data), 1024)]
            with self.lock:
                for i, part in enumerate(parts):
                    if self.modern:
                        last = i == len(parts) - 1
                        body = struct.pack("<BBHHHHHHHHHII", 7, int(last), 11, chunk_number & 0xFFFF, 0, 7, chunk_number & 0xFFFF, len(parts), i, len(part), 0, number, number + 1) + part
                        packet = self.packet(0, body)
                        self.chunks[chunk_number & 0xFFFF] = packet
                        chunk_number += 1
                        if chunk_number % 23 == 1:
                            continue  # ez „elvész”, csak kérésre megy ki újra
                        self.transmit(packet)
                        continue
                    else:
                        body = struct.pack("<BBHHHIHHHHI", 1, 3, 8, number & 0xFFFF, 0, len(image), i, len(info), len(part), 0, 1) + part
                    self.transmit(self.packet(0, body))
            number += 1
            time.sleep(1 / 15)

    def count(self, client) -> None:
        second = 0
        while self.recording and self.client == client:
            self.event(6, second)
            time.sleep(0.25 if self.mode == 1 else 1)  # a lassított film ideje gyorsabban telik
            second += 1


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=32761)
    parser.add_argument("--protocol", type=int, default=23)
    parser.add_argument("--style", choices=("classic", "modern", "extended"), default="modern")
    parser.add_argument("--password", default="123456")
    options = parser.parse_args()
    camera = FakeTutk(options.port, options.protocol, options.password, options.style)
    camera.start()
    print(f"port {camera.port}", flush=True)
    while True:
        time.sleep(3600)


if __name__ == "__main__":
    main()
