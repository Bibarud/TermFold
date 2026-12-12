"""Build the self-contained ARM64 Debian fixture used in the installation shot."""
import io
import subprocess
import sys
import tarfile
from pathlib import Path
import cv2 as cv
import numpy as np

work = Path(".work")
work.mkdir(exist_ok=True)
exe = work / "tf-orbit"
subprocess.run([sys.executable, "-m", "ziglang", "cc", "-target", "aarch64-linux-gnu.2.17",
                "-O3", "-s", str(Path(__file__).with_name("orbit.c")), "-ldl", "-lm", "-o", exe], check=True)
control = b"""Package: termfold-orbit
Version: 1.0
Architecture: arm64
Maintainer: TermFold <Bibarud@users.noreply.github.com>
Depends: libc6, libx11-6
Description: Orbit animated X11 graphics demo
"""
desktop = b"""[Desktop Entry]
Type=Application
Name=Orbit
Exec=tf-orbit
Icon=tf-orbit
Terminal=false
"""
# The demo's emblem is a projection of its golden wire rings.
icon = np.zeros((256, 256, 4), np.uint8)
for i in range(12):
    cv.ellipse(icon, (128, 128), (117, 53), i*15, 0, 360, (35+i*10, 124+i*10, 255, 255), 5, cv.LINE_AA)

def archive(entries):
    out = io.BytesIO()
    with tarfile.open(fileobj=out, mode="w:xz") as tar:
        for name, data, mode in entries:
            entry = tarfile.TarInfo("./" + name)
            entry.mode = mode
            entry.size = len(data)
            tar.addfile(entry, io.BytesIO(data))
    return out.getvalue()

parts = [("debian-binary", b"2.0\n"), ("control.tar.xz", archive([("control", control, 0o644)])),
         ("data.tar.xz", archive([("usr/bin/tf-orbit", exe.read_bytes(), 0o755),
            ("usr/share/applications/tf-orbit.desktop", desktop, 0o644),
            ("usr/share/pixmaps/tf-orbit.png", cv.imencode(".png", icon)[1].tobytes(), 0o644)]))]
with (work / "termfold-orbit_arm64.deb").open("wb") as dest:
    dest.write(b"!<arch>\n")
    for name, payload in parts:
        dest.write(f"{name:<16}{0:<12}{0:<6}{0:<6}{100644:<8}{len(payload):<10}`\n".encode())
        dest.write(payload)
        if len(payload) % 2:
            dest.write(b"\n")
