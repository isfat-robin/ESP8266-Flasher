"""Build ESP8266-Flasher-Portable.exe - a single-file, fully self-contained flasher.

Usage (Windows, from anywhere, with normal desktop Python + PyInstaller + pyserial):
    python app\\build_portable.py

Unlike build_exe.py (which creates the classic ESP8266-Flasher.exe that needs the
adjacent runtime\\ folder), this script packs the ENTIRE runtime\\ folder and the
application icons inside one PyInstaller --onefile exe.  The resulting
ESP8266-Flasher-Portable.exe can be copied anywhere on Windows and started by
double-click with no other files beside it.

The classic ESP8266-Flasher.exe is left untouched.
"""

import os
import shutil
import subprocess
import sys
import tempfile


HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)
RUNTIME = os.path.join(TOOL, "runtime")
NAME = "ESP8266-Flasher-Portable"


def fail(message):
    print("ERROR: " + message)
    return 1


def main():
    try:
        import PyInstaller  # noqa: F401
    except ImportError:
        return fail("PyInstaller is missing. Install it first: python -m pip install pyinstaller")
    try:
        import serial  # noqa: F401
    except ImportError:
        return fail("pyserial is missing. Install it first: python -m pip install pyserial")

    for rel, kind in (
        ("python/python.exe", "file"),
        ("pio-home/packages/tool-esptoolpy/esptool.py", "file"),
        ("pio-home/platforms/espressif8266/platform.json", "file"),
        ("pio-home/packages/toolchain-xtensa", "dir"),
        ("pio-home/packages/framework-arduinoespressif8266", "dir"),
    ):
        path = os.path.join(RUNTIME, rel)
        ok = os.path.isdir(path) if kind == "dir" else os.path.isfile(path)
        if not ok:
            return fail("bundled runtime is incomplete, missing %s" % rel)

    work = tempfile.mkdtemp(prefix="esp8266-flasher-portable-build-")
    dist = os.path.join(work, "dist")
    build = os.path.join(work, "build")
    spec = os.path.join(work, "spec")
    os.makedirs(spec, exist_ok=True)
    sep = os.pathsep  # ";" on Windows

    cmd = [
        sys.executable, "-m", "PyInstaller",
        "--clean", "--noconfirm", "--onefile", "--windowed",
        "--name", NAME,
        "--icon", os.path.join(HERE, "icon.ico"),
        "--paths", HERE,
        "--hidden-import", "serial.tools.list_ports",
        "--collect-submodules", "serial",
        "--add-data", os.path.join(HERE, "icon.ico") + sep + ".",
        "--add-data", os.path.join(HERE, "icon.png") + sep + ".",
        # Pack the complete offline runtime (Python + PlatformIO + esptool + libraries).
        "--add-data", RUNTIME + sep + "runtime",
        "--distpath", dist,
        "--workpath", build,
        "--specpath", spec,
        os.path.join(HERE, "flasher_gui.py"),
    ]
    print("Building single-file portable exe. This packs ~410 MB of runtime data and can take several minutes...")
    print("Running:", " ".join(cmd))
    rc = subprocess.call(cmd, cwd=HERE)
    if rc != 0:
        print("PyInstaller failed with exit code", rc)
        print("Work folder kept for inspection:", work)
        return rc

    src = os.path.join(dist, NAME + ".exe")
    dst = os.path.join(TOOL, NAME + ".exe")
    if not os.path.isfile(src):
        print("Build finished but the exe was not found at", src)
        return 1
    if os.path.abspath(dst).lower() == os.path.join(TOOL, "ESP8266-Flasher.exe").lower():
        return fail("refusing to overwrite the classic ESP8266-Flasher.exe")
    try:
        shutil.copy2(src, dst)
    except PermissionError:
        print("Could not replace %s - close the running %s.exe and try again." % (dst, NAME))
        print("Work folder kept for inspection:", work)
        return 1
    print("Built:", dst)
    print("Size : %.1f MB" % (os.path.getsize(dst) / (1024.0 * 1024.0)))
    shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
