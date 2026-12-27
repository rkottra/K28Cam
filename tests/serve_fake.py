"""Utánzott K28 az androidos app kipróbálásához.

    python -m pip install pillow
    python -m tests.serve_fake

Az Android-emulátorból a 10.0.2.2:8082 címen érhető el.
"""

from __future__ import annotations

import io
import time
from pathlib import Path

from PIL import Image, ImageDraw

from .fake_camera import FakeCamera, default_files, media_database
from .fake_tutk import FakeTutk

FOLDER = "/mnt/extsd/DCIM/100MEDIA/"
DATA = Path(__file__).parent / "data"
THUMBS = "/mnt/extsd/DCIM/.thumb/"
COLORS = ("#2f6f8f", "#c46a3b", "#5b7f3a", "#7a4e8a", "#b5903a", "#3d6b63", "#94434f")


def jpeg(number: int, size: tuple[int, int], embedded: bytes | None = None) -> bytes:
    image = Image.new("RGB", size, COLORS[number % len(COLORS)])
    draw = ImageDraw.Draw(image)
    w, h = size
    draw.ellipse((w * 0.62, h * 0.12, w * 0.8, h * 0.12 + w * 0.18), fill="#f3dfa6")
    draw.polygon([(0, h), (w * 0.35, h * 0.4), (w * 0.7, h)], fill="#23312e")
    draw.polygon([(w * 0.4, h), (w * 0.75, h * 0.55), (w, h)], fill="#31443f")
    out = io.BytesIO()
    image.save(out, "JPEG", quality=88, **({"exif": exif_with(embedded)} if embedded else {}))
    return out.getvalue()


def exif_with(thumbnail: bytes) -> bytes:
    """Legkisebb EXIF-blokk, amelyben csak egy beágyazott bélyegkép van."""
    def entry(tag: int, kind: int, value: int) -> bytes:
        return tag.to_bytes(2, "little") + kind.to_bytes(2, "little") + (1).to_bytes(4, "little") + value.to_bytes(4, "little")

    # Az első blokkban csak a tájolás van, a másodikban a bélyegkép.
    first = (1).to_bytes(2, "little") + entry(0x0112, 3, 1) + (26).to_bytes(4, "little")
    start = 26 + 2 + 3 * 12 + 4
    second = (3).to_bytes(2, "little") + entry(0x0103, 3, 6) + entry(0x0201, 4, start) \
        + entry(0x0202, 4, len(thumbnail)) + (0).to_bytes(4, "little")
    return b"Exif\x00\x00II*\x00" + (8).to_bytes(4, "little") + first + second + thumbnail


def with_gap(video: bytes, size: int) -> bytes:
    """Üres részt tesz a videó tartalomjegyzéke elé, mintha hosszú lenne. A lejátszónak így a végére kell ugrania."""
    at = video.rindex(b"moov") - 4
    return video[:at] + size.to_bytes(4, "big") + b"free" + bytes(size - 8) + video[at:]


def camera_files() -> dict[str, bytes]:
    files = default_files()
    language = "/usr/share/minigui/res/lang/"
    files[language + "setting_keys.xml"] = (
        '<resources><string-array name="record_normal_setting_keys"><item>ml_record_resolution</item><item>ml_record_eis</item><item>ml_record_audio</item><item>ml_device_motor</item></string-array>'
        '<string-array name="system_setting_keys"><item>ml_device_beep</item><item>ml_device_language</item><item>ml_device_format</item></string-array></resources>'
    ).encode()
    files[language + "zh-EN.xml"] = (
        '<resources><string name="ml_record_resolution">Resolution</string><string-array name="ml_record_resolution"><item>5K</item><item>4K</item><item>1080P</item></string-array>'
        '<string name="ml_record_eis">EIS</string><string-array name="ml_record_eis"><item>Off</item><item>On</item></string-array>'
        '<string name="ml_record_audio">Sound</string><string-array name="ml_record_audio"><item>OFF</item><item>ON</item></string-array>'
        '<string name="ml_device_beep">keytone</string><string-array name="ml_device_beep"><item>High</item><item>Middle</item></string-array></resources>'
    ).encode()
    rows = []
    for number in range(7):
        name = f"ANMP{number:04d}"
        small = jpeg(number, (320, 180))
        # Az utolsó kettőnek nincs külön bélyegképe, csak a fotóba ágyazott.
        if number < 5:
            files["/file/media/" + THUMBS + name + ".jpg"] = small
        files["/file/media/" + FOLDER + name + ".jpg"] = jpeg(number, (3840, 2160), small)
        rows.append((number, 0, FOLDER + name + ".jpg", 5, 1, 0))
    # Az eredeti videók lilák, az előnézetek zöldek. A 8-as lassított felvétel, a 9-esnek nincs előnézete.
    video = with_gap((DATA / "video.mp4").read_bytes(), 3_000_000)
    for number, mode in ((7, 0), (8, 1), (9, 0)):
        name = f"VID_{number:04d}"
        files["/file/media/" + FOLDER + name + ".mp4"] = video
        if number != 9:
            files["/file/media/" + THUMBS + name + ".sec"] = (DATA / "elonezet.mp4").read_bytes()
        files["/file/media/" + THUMBS + name + ".thm"] = jpeg(3, (320, 180))
        rows.append((number, 0, FOLDER + name + ".mp4", mode, 0, 20))
    files["/tmp/data/.data/sqlite/sunxi.db"] = media_database(rows)
    return files


if __name__ == "__main__":
    files = camera_files()
    FakeTutk().start()
    # A 8083-as kamera nem tud a fájl közepétől küldeni.
    with FakeCamera(files, port=8082, ranges=True) as camera, FakeCamera(files, port=8083) as simple:
        print(f"Utánzott kamerák: 127.0.0.1:{camera.port} és :{simple.port}", flush=True)
        while True:
            time.sleep(3600)
