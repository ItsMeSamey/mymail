#!/usr/bin/env python3
"""Install Email’s Linux launcher, icons and optionally a built executable."""
import argparse
import os
import shutil
import tempfile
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


def install_binary(binary, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with binary.open("rb") as source, tempfile.NamedTemporaryFile(
        dir=destination.parent, delete=False
    ) as output:
        try:
            shutil.copyfileobj(source, output)
            output.flush()
            os.fchmod(output.fileno(), 0o755)
            os.replace(output.name, destination)
        finally:
            Path(output.name).unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, help="install this built email executable")
    parser.add_argument("--prefix", type=Path, help="install under PREFIX/bin and PREFIX/share")
    args = parser.parse_args()
    if bool(args.binary) != bool(args.prefix):
        parser.error("--binary and --prefix must be used together")
    entry = Path(f"{APP}.desktop")
    launcher = (SOURCE / entry).read_bytes()
    layers = list(icons())
    if args.binary:
        if not args.binary.is_file() or not os.access(args.binary, os.X_OK):
            parser.error("--binary must name an executable file")
        prefix = args.prefix.resolve()
        executable = prefix / "bin/email"
        # Desktop Exec is not a shell command. Quote the executable, then
        # escape the resulting backslashes for desktop string decoding.
        path = str(executable)
        if any(ord(c) < 32 or c in "=%" for c in path):
            parser.error("desktop executable path cannot contain controls, '=' or '%'")
        quoted = "".join("\\" + c if c in '\\"$`' else c for c in path)
        quoted = quoted.replace("\\", "\\\\")
        launcher = launcher.replace(b"Exec=email\n", f'Exec="{quoted}"\n'.encode())
        install_binary(args.binary, executable)
        data = prefix / "share"
    else:
        data = Path(os.environ.get("XDG_DATA_HOME", ""))
        if not data.is_absolute():
            data = Path.home() / ".local/share"
    for path, contents in [*layers, (Path("applications") / entry, launcher)]:
        target = data / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(contents)
