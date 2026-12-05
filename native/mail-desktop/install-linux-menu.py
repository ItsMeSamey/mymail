#!/usr/bin/env python3
"""Install the launcher and unmodified PNG layers from Email's shared ICO."""
import os
import struct
from pathlib import Path

APP = "app.smallthings.email"
SOURCE = Path(__file__).resolve().parent


def icons():
    ico = (SOURCE / "windows-resources/email.ico").read_bytes()
    reserved, kind, count = struct.unpack_from("<HHH", ico)
    if (reserved, kind) != (0, 1) or not count:
        raise ValueError("Invalid ICO directory")
    for n in range(count):
        w, h, _, _, _, _, length, offset = struct.unpack_from("<4B2H2I", ico, 6 + 16*n)
        size = w or 256
        png = ico[offset:offset + length]
        if (w != h or len(png) != length or png[:16] != b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR"
                or struct.unpack_from(">II", png, 16) != (size, size)):
            raise ValueError(f"Invalid {size}px ICO layer")
        yield Path(f"icons/hicolor/{size}x{size}/apps/{APP}.png"), png


if __name__ == "__main__":
    data = Path(os.environ.get("XDG_DATA_HOME", ""))
    if not data.is_absolute():
        data = Path.home() / ".local/share"
    entry = Path(f"{APP}.desktop")
    for path, contents in [*icons(), (Path("applications") / entry, (SOURCE / entry).read_bytes())]:
        target = data / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(contents)
