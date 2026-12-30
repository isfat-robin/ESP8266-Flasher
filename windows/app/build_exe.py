"""Rebuild ESP8266-Flasher.exe (optional; a built exe is already included).

Usage (from anywhere):
    python app\\build_exe.py

Requires PyInstaller and pyserial in the Python that runs this script.
The spec, work and dist folders are created in the system temp folder so the
tool directory stays clean; only the finished exe is copied next to runtime\\.
"""

import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)


def main():
    try:
        import PyInstaller  # noqa: F401
    except ImportError:
        print("PyInstaller is missing. Install it first: python -m pip install pyinstaller")
        return 1

    work = tempfile.mkdtemp(prefix="esp8266-flasher-build-")
    dist = os.path.join(work, "dist")
    build = os.path.join(work, "build")
    spec = os.path.join(work, "spec")
    os.makedirs(spec, exist_ok=True)

    cmd = [
        sys.executable, "-m", "PyInstaller",
        "--clean", "--noconfirm", "--onefile", "--windowed",
        "--name", "ESP8266-Flasher",
        "--icon", os.path.join(HERE, "icon.ico"),
        "--paths", HERE,
        "--hidden-import", "serial.tools.list_ports",
        "--collect-submodules", "serial",
        "--distpath", dist,
        "--workpath", build,
        "--specpath", spec,
        os.path.join(HERE, "flasher_gui.py"),
    ]
    print("Running:", " ".join(cmd))
    rc = subprocess.call(cmd, cwd=HERE)
    if rc != 0:
        print("PyInstaller failed with exit code", rc)
        return rc

    src = os.path.join(dist, "ESP8266-Flasher.exe")
    dst = os.path.join(TOOL, "ESP8266-Flasher.exe")
    if not os.path.isfile(src):
        print("Build finished but the exe was not found at", src)
        return 1
    # The exe may be running right now; report a clear message instead of a traceback.
    try:
        shutil.copy2(src, dst)
    except PermissionError:
        print("Could not replace %s - close the running ESP8266-Flasher.exe and try again." % dst)
        return 1
    print("Built:", dst)
    print("Size : %.1f MB" % (os.path.getsize(dst) / (1024.0 * 1024.0)))
    shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
