"""Utánzott K28 az androidos app kipróbálásához.

    python -m pip install pillow
    python -m tests.serve_fake

Az Android-emulátorból a 10.0.2.2:8082 címen érhető el.
"""

from __future__ import annotations

import io
import time

from PIL import Image, ImageDraw

from .fake_camera import FakeCamera, default_files, media_database

FOLDER = "/mnt/extsd/DCIM/100MEDIA/"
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


def camera_files() -> dict[str, bytes]:
    files = default_files()
    rows = []
    for number in range(7):
        name = f"ANMP{number:04d}"
        small = jpeg(number, (320, 180))
        # Az utolsó kettőnek nincs külön bélyegképe, csak a fotóba ágyazott.
        if number < 5:
            files["/file/media/" + THUMBS + name + "a.thm"] = small
        files["/file/media/" + FOLDER + name + ".jpg"] = jpeg(number, (3840, 2160), small)
        rows.append((number, 0, FOLDER + name + ".jpg", 5, 1, 0))
    files["/file/media/" + FOLDER + "VID_0007.mp4"] = b"\x00\x00\x00\x18ftypmp42" + b"\x00" * 6_000_000
    files["/file/media/" + THUMBS + "VID_0007.thm"] = jpeg(3, (320, 180))
    rows.append((7, 0, FOLDER + "VID_0007.mp4", 0, 0, 12))
    files["/tmp/data/.data/sqlite/sunxi.db"] = media_database(rows)
    return files


if __name__ == "__main__":
    with FakeCamera(camera_files(), port=8082) as camera:
        print(f"Utánzott kamera: 127.0.0.1:{camera.port}", flush=True)
        while True:
            time.sleep(3600)
