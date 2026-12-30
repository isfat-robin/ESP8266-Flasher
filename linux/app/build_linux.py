"""Rebuild the Linux ESP8266-Flasher executable (optional; a built binary is included).

Usage (on Linux, from anywhere):
    runtime/python/bin/python3 app/build_linux.py

Requires PyInstaller in the bundled runtime Python:
    runtime/python/bin/python3 -m pip install pyinstaller

The spec, work and dist folders are created in the system temp folder so the
tool directory stays clean; only the finished ELF binary is copied next to
runtime/.
"""

import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)


def main():
    if os.name == "nt":
        print("build_linux.py builds the Linux binary and must be run on Linux.")
        return 1
    try:
        import PyInstaller  # noqa: F401
    except ImportError:
        print("PyInstaller is missing. Install it first:")
        print("  runtime/python/bin/python3 -m pip install pyinstaller")
        return 1

    work = tempfile.mkdtemp(prefix="esp8266-flasher-build-")
    dist = os.path.join(work, "dist")
    build = os.path.join(work, "build")
    spec = os.path.join(work, "spec")
    os.makedirs(spec, exist_ok=True)

    sep = os.pathsep  # ":" on Linux
    cmd = [
        sys.executable, "-m", "PyInstaller",
        "--clean", "--noconfirm", "--onefile", "--windowed",
        "--name", "ESP8266-Flasher",
        "--paths", HERE,
        "--hidden-import", "serial.tools.list_ports",
        "--collect-submodules", "serial",
        "--add-data", os.path.join(HERE, "icon.png") + sep + ".",
        "--add-data", os.path.join(HERE, "icon.ico") + sep + ".",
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

    src = os.path.join(dist, "ESP8266-Flasher")
    dst = os.path.join(TOOL, "ESP8266-Flasher")
    if not os.path.isfile(src):
        print("Build finished but the binary was not found at", src)
        return 1
    try:
        shutil.copy2(src, dst)
    except PermissionError:
        print("Could not replace %s - close the running ESP8266-Flasher and try again." % dst)
        return 1
    os.chmod(dst, 0o755)
    print("Built:", dst)
    print("Size : %.1f MB" % (os.path.getsize(dst) / (1024.0 * 1024.0)))
    shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
