"""ESP8266 Flasher - core engine (no GUI code).

Everything that can be tested without a display lives here:
  * locating and validating a PlatformIO ESP8266 project
  * parsing ESP8266 image headers, filesystem images and companion image pairs
  * building firmware + filesystem with the bundled PlatformIO runtime
  * detecting the board and flashing with the bundled esptool
  * parsing esptool output (progress, verification, connection errors)
  * the build -> detect -> flash pipeline (execute_job)
"""

from __future__ import annotations

import codecs
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time

APP_NAME = "ESP8266 Flasher"
APP_VERSION = "1.1.0"

BAUD_CHOICES = ["Auto", "921600", "460800", "230400", "115200"]
AUTO_BAUDS = [921600, 460800, 230400, 115200]

DEFAULT_FS_OFFSET = 0x00300000
FLASH_MODES = ("qio", "qout", "dio", "dout")
FLASH_FREQS = ("40m", "26m", "20m", "80m")
FLASH_SIZES = {1: "1MB", 2: "2MB", 4: "4MB", 8: "8MB", 16: "16MB"}
FLASH_SIZE_BYTES = {
    "256KB": 256 * 1024,
    "512KB": 512 * 1024,
    "1MB": 1024 * 1024,
    "2MB": 2 * 1024 * 1024,
    "2MB-c1": 2 * 1024 * 1024,
    "4MB": 4 * 1024 * 1024,
    "4MB-c1": 4 * 1024 * 1024,
    "8MB": 8 * 1024 * 1024,
    "16MB": 16 * 1024 * 1024,
}
# Image-header flash-size nibble (esptool ESP8266ROM.FLASH_SIZES, shifted right by 4).
# Primary display names for flash sizes detected from the device.
SIZE_NAMES = {
    "256KB": "256KB", "512KB": "512KB", "1MB": "1MB", "2MB": "2MB", "2MB-c1": "2MB",
    "4MB": "4MB", "4MB-c1": "4MB", "8MB": "8MB", "16MB": "16MB",
}

ANSI_RE = re.compile(r"\x1b(?:\[[0-9;?]*[ -/]*[@-~]|\][^\x07]*(?:\x07|\x1b\\)|[@-Z\\-_])")


def strip_ansi(text):
    return ANSI_RE.sub("", text or "")


# ---------------------------------------------------------------------------
# Paths and child-process environment
# ---------------------------------------------------------------------------

def tool_root():
    """Folder that holds runtime/ and the exe.

    Frozen (PyInstaller): the folder containing the exe.
    Run from source (app/flasher_core.py): the parent of the app/ folder.
    """
    if getattr(sys, "frozen", False):
        return os.path.dirname(os.path.abspath(sys.executable))
    return os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def bundle_root():
    """Folder holding packed files when frozen (PyInstaller _MEIPASS).

    Run from source this is the tool folder (parent of app/).  A portable
    one-file build packs runtime/ inside the exe and extracts it to _MEIPASS.
    """
    if getattr(sys, "frozen", False):
        return getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(sys.executable)))
    return os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def runtime_dir():
    bundled = os.path.join(bundle_root(), "runtime")
    if os.path.isdir(bundled):
        return bundled
    return os.path.join(tool_root(), "runtime")


def runtime_path(*parts):
    return os.path.join(runtime_dir(), *parts)


def bundled_python_relpath():
    """Path of the bundled Python interpreter, relative to runtime/."""
    if os.name == "nt":
        return os.path.join("python", "python.exe")
    return os.path.join("python", "bin", "python3")


def python_exe():
    cand = runtime_path(bundled_python_relpath())
    return cand if os.path.isfile(cand) else sys.executable


def pio_home():
    return runtime_path("pio-home")


def offline_libs_root():
    return runtime_path("offline-libs")


def esptool_script():
    cand = runtime_path("pio-home", "packages", "tool-esptoolpy", "esptool.py")
    return cand if os.path.isfile(cand) else None


def host_platform_ok():
    return (
        os.path.isfile(runtime_path("pio-home", "platforms", "espressif8266", "platform.json"))
        and os.path.isdir(runtime_path("pio-home", "packages", "toolchain-xtensa"))
        and os.path.isdir(runtime_path("pio-home", "packages", "framework-arduinoespressif8266"))
    )


def no_window_flags():
    if os.name == "nt":
        return getattr(subprocess, "CREATE_NO_WINDOW", 0)
    return 0


def clean_env(extra=None):
    """Child environment: bundled runtime only, quiet, telemetry off."""
    env = dict(os.environ)
    for key in list(env):
        if key.upper().startswith("PYTHON") or key.upper().startswith("PLATFORMIO"):
            env.pop(key, None)
    env.update({
        "PYTHONNOUSERSITE": "1",
        "PYTHONIOENCODING": "utf-8",
        "PYTHONUTF8": "1",
        "PLATFORMIO_CORE_DIR": pio_home(),
        "PLATFORMIO_SETTING_ENABLE_TELEMETRY": "false",
        "PLATFORMIO_SETTING_CHECK_PLATFORMIO_INTERVAL": "4096",
        "PLATFORMIO_SETTING_CHECK_PRUNE_SYSTEM_THRESHOLD": "4096",
        "PLATFORMIO_NO_ANSI": "1",
        "PLATFORMIO_DISABLE_PROGRESSBAR": "true",
    })
    if extra:
        env.update(extra)
    return env


def run_hidden(cmd, cwd=None, env=None, timeout=30):
    """Run a short helper command with no console window; returns (rc, output)."""
    try:
        proc = subprocess.run(
            cmd, cwd=cwd, env=env, timeout=timeout,
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            creationflags=no_window_flags(),
        )
        return proc.returncode, proc.stdout.decode("utf-8", "replace")
    except Exception as exc:  # pragma: no cover - defensive
        return 1, str(exc)


def join_cmd(cmd):
    try:
        if os.name != "nt":
            import shlex
            return shlex.join([str(c) for c in cmd])
        return subprocess.list2cmdline([str(c) for c in cmd])
    except Exception:
        return " ".join(str(c) for c in cmd)


def kill_process_tree(pid):
    if os.name == "nt":
        try:
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(pid)],
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                creationflags=no_window_flags(), timeout=15,
            )
        except Exception:
            pass
    else:  # pragma: no cover
        # Children are started in their own session/process group (see run_process),
        # so signalling the group also stops compiler / esptool subprocesses.
        try:
            os.killpg(os.getpgid(pid), signal.SIGKILL)
        except OSError:
            try:
                os.kill(pid, signal.SIGKILL)
            except OSError:
                pass


def _popen_platform_kwargs():
    """Platform-specific Popen arguments (no console on Windows, own process group on POSIX)."""
    if os.name == "nt":
        return {"creationflags": no_window_flags()}
    return {"start_new_session": True}


def run_process(cmd, cwd, env, on_line, cancel_event=None):
    """Run a command, stream decoded lines to on_line(line), return (rc, cancelled).

    Output is read as bytes with an incremental UTF-8 decoder and split on CR/LF
    so carriage-return progress lines are delivered as they arrive.  A watcher
    thread kills the whole process tree when cancel_event is set.
    """
    if cancel_event is not None and cancel_event.is_set():
        return (-1, True)
    try:
        proc = subprocess.Popen(
            [str(c) for c in cmd], cwd=cwd, env=env,
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            **_popen_platform_kwargs(),
        )
    except OSError as exc:
        on_line("[launch error] %s" % exc)
        return (1, False)

    finished = threading.Event()

    def watcher():
        while not finished.wait(0.1):
            if cancel_event is not None and cancel_event.is_set():
                kill_process_tree(proc.pid)
                return

    if cancel_event is not None:
        threading.Thread(target=watcher, daemon=True).start()

    decoder = codecs.getincrementaldecoder("utf-8")("replace")

    def emit_lines(text):
        for part in re.split(r"\r\n|\r|\n", text):
            line = strip_ansi(part).rstrip()
            if line.strip():
                on_line(line)

    try:
        fd = proc.stdout.fileno()
        buf = ""
        while True:
            try:
                chunk = os.read(fd, 4096)
            except OSError:
                break
            if not chunk:
                break
            buf += decoder.decode(chunk)
            parts = re.split(r"\r\n|\r|\n", buf)
            buf = parts.pop()
            for part in parts:
                line = strip_ansi(part).rstrip()
                if line.strip():
                    on_line(line)
        buf += decoder.decode(b"", final=True)
        emit_lines(buf)
    finally:
        try:
            proc.stdout.close()
        except Exception:
            pass
        finished.set()
    try:
        rc = proc.wait(timeout=15)
    except Exception:  # pragma: no cover - defensive
        kill_process_tree(proc.pid)
        rc = 1
    cancelled = bool(cancel_event is not None and cancel_event.is_set())
    return (rc, cancelled)


# ---------------------------------------------------------------------------
# platformio.ini handling / project inspection
# ---------------------------------------------------------------------------

def _read_text(path):
    with open(path, "r", encoding="utf-8", errors="replace") as fh:
        return fh.read()


def parse_platformio_ini(text):
    """Small platformio.ini reader: sections, key=value, ';' comments, continuations."""
    sections = {}
    cur = None
    last_key = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith(";") or line.startswith("#"):
            continue
        if ";" in line:
            line = line.split(";", 1)[0].rstrip()
            if not line:
                continue
        if line.startswith("[") and line.endswith("]"):
            cur = line[1:-1].strip()
            sections.setdefault(cur, {})
            last_key = None
            continue
        if cur is None:
            continue
        if raw[:1] in (" ", "\t") and last_key is not None:
            sections[cur][last_key] = (sections[cur].get(last_key, "") + "\n" + line).strip()
            continue
        if "=" in line:
            key, val = line.split("=", 1)
            key = key.strip().lower()
            val = val.strip()
            sections[cur][key] = val
            last_key = key
    return sections


_INTERP_RE = re.compile(r"\$\{([A-Za-z0-9_.\-]+)\.([A-Za-z0-9_.\-]+)\}")


def _raw_section(sections, name):
    if name in sections:
        return sections[name]
    for key in sections:
        if key.lower() == name.lower():
            return sections[key]
    return None


def interpolate(value, sections, depth=0):
    if not isinstance(value, str) or "${" not in value or depth > 8:
        return value

    def repl(match):
        sec_name, key = match.group(1), match.group(2).lower()
        if sec_name.lower() == "sysenv":
            return match.group(0)
        sec = _raw_section(sections, sec_name)
        if sec and key in sec:
            return interpolate(sec[key], sections, depth + 1)
        return match.group(0)

    return _INTERP_RE.sub(repl, value)


def list_project_envs(project):
    ini = os.path.join(project, "platformio.ini")
    if not os.path.isfile(ini):
        return []
    sections = parse_platformio_ini(_read_text(ini))
    return [name[4:] for name in sections if name[:4].lower() == "env:"]


def default_project_env(project, envs=None):
    envs = list(envs if envs is not None else list_project_envs(project))
    if not envs:
        return ""
    ini = os.path.join(project, "platformio.ini")
    try:
        sections = parse_platformio_ini(_read_text(ini))
        de = sections.get("platformio", {}).get("default_envs", "")
        for token in de.replace(",", " ").split():
            if token in envs:
                return token
    except OSError:
        pass
    return envs[0]


def resolve_env_section(sections, env):
    """Merge [env] + extends chain + [env:<env>] and interpolate values."""
    merged = {}
    seen = set()

    def apply(name, depth=0):
        if depth > 10:
            return
        sec = _raw_section(sections, name)
        if not sec:
            return
        key = name.lower()
        if key in seen:
            return
        seen.add(key)
        ext = sec.get("extends", "")
        for item in [x.strip() for x in ext.replace(",", " ").split() if x.strip()]:
            apply("env:" + item[4:] if item[:4].lower() == "env:" else item, depth + 1)
        for k, v in sec.items():
            if k != "extends":
                merged[k] = v

    if "env" in sections:
        merged.update(sections["env"])
    apply("env:" + env)
    return {k: interpolate(v, sections) for k, v in merged.items()}


def pio_fs_addr(value):
    """Convert an ld-script FS address to a flash offset (PlatformIO formula)."""
    if value < 0x40300000:
        return value & 0xFFFFF
    if value < 0x411FB000:
        return (value & 0xFFFFFF) - 0x200000
    return (value & 0xFFFFFF) + 0xE00000


def _shorten(text, limit=90):
    text = " ".join(str(text).split())
    return text if len(text) <= limit else text[: limit - 3] + "..."


# ---------------------------------------------------------------------------
# Arduino sketch folder support
# ---------------------------------------------------------------------------

def arduino_sketch_file(path):
    """Return the main .ino path when *path* is an Arduino sketch folder."""
    try:
        names = sorted(os.listdir(path))
    except OSError:
        return None
    sketches = [n for n in names if n.lower().endswith(".ino") and os.path.isfile(os.path.join(path, n))]
    if not sketches:
        return None
    folder = os.path.basename(os.path.normpath(path)).lower()
    for name in sketches:
        if name[:-4].lower() == folder:
            return os.path.join(path, name)
    return os.path.join(path, sketches[0])


def is_arduino_sketch_dir(path):
    return bool(path) and os.path.isdir(path) and arduino_sketch_file(path) is not None


def is_platformio_dir(path):
    return bool(path) and os.path.isdir(path) and os.path.isfile(os.path.join(path, "platformio.ini"))


def _iter_source_files(project):
    skip = {".pio", ".git", ".vscode", "data", "node_modules", "__pycache__"}
    exts = (".ino", ".h", ".hpp", ".c", ".cpp", ".cc")
    for root, dirs, files in os.walk(project):
        dirs[:] = [d for d in dirs if d not in skip]
        for name in files:
            if name.lower().endswith(exts):
                yield os.path.join(root, name)


def _arduino_json(project):
    for rel in (os.path.join(".vscode", "arduino.json"), "arduino.json"):
        path = os.path.join(project, rel)
        if os.path.isfile(path):
            try:
                data = json.loads(_read_text(path))
                if isinstance(data, dict):
                    return data
            except (OSError, ValueError):
                pass
    return {}


def _arduino_board(project):
    """Map an Arduino board id/config (.vscode/arduino.json) to a bundled PIO board."""
    boards_dir = runtime_path("pio-home", "platforms", "espressif8266", "boards")
    try:
        boards = {f[:-5].lower(): f[:-5] for f in os.listdir(boards_dir) if f.endswith(".json")}
    except OSError:
        boards = {}
    data = _arduino_json(project)
    raw_board = str(data.get("board") or "").strip()
    token = raw_board.split(":")[-1].strip().lower() if raw_board else ""
    aliases = {
        "": "nodemcuv2", "generic": "nodemcuv2", "esp8266generic": "nodemcuv2",
        "nodemcuv2": "nodemcuv2", "nodemcu": "nodemcu", "esp12e": "esp12e",
        "d1mini": "d1_mini", "d1mini_pro": "d1_mini_pro", "esp01_1m": "esp01_1m",
    }
    chosen = boards.get(token) or boards.get(aliases.get(token, ""), "") or boards.get("nodemcuv2", "nodemcuv2")
    config = {}
    for item in str(data.get("configuration") or "").split(","):
        if "=" in item:
            k, v = item.split("=", 1)
            config[k.strip()] = v.strip()

    arduino_build = {}
    try:
        arduino_build = (json.loads(_read_text(os.path.join(boards_dir, chosen + ".json"))).get("build") or {})
    except (OSError, ValueError):
        arduino_build = {}

    flash_mode = config.get("FlashMode", "").strip().lower()
    if flash_mode not in FLASH_MODES:
        flash_mode = str(arduino_build.get("flash_mode") or "dio").lower()
        if flash_mode not in FLASH_MODES:
            flash_mode = "dio"

    ld_dir = runtime_path("pio-home", "packages", "framework-arduinoespressif8266", "tools", "sdk", "ld")
    arduino_info = arduino_build.get("arduino") or {}
    ldscript = str(arduino_info.get("ldscript") or arduino_build.get("ldscript") or "").strip()
    max_size = 0
    eesz = config.get("eesz", "").strip().lower()
    build_note = ""
    if eesz and re.fullmatch(r"\d+[mk](?:\d+[mk]?)?", eesz):
        cand = "eagle.flash.%s.ld" % eesz
        cand_path = os.path.join(ld_dir, cand)
        if os.path.isfile(cand_path):
            keep = True
            try:
                data_bytes = 0
                data_dir = os.path.join(project, "data")
                for root, _dirs, files in os.walk(data_dir):
                    for name in files:
                        data_bytes += os.path.getsize(os.path.join(root, name))
                ld_text = _read_text(cand_path)
                m1 = re.search(r"_FS_start\s*=\s*(0x[0-9a-fA-F]+)", ld_text)
                m2 = re.search(r"_FS_end\s*=\s*(0x[0-9a-fA-F]+)", ld_text)
                if data_bytes and m1 and m2:
                    fs_capacity = int(m2.group(1), 16) - int(m1.group(1), 16)
                    # LittleFS needs room for metadata and directories. If the data/
                    # folder is clearly too large for the filesystem in the old
                    # Arduino config, keep the board default (larger) layout instead.
                    if fs_capacity > 0 and data_bytes > int(fs_capacity * 0.55):
                        keep = False
                        build_note = ("data/ folder (%d KB) does not fit the %d KB filesystem in the old "
                                      "Arduino configuration (%s); using the %s default layout instead." % (
                                          int(round(data_bytes / 1024.0)), int(fs_capacity // 1024), eesz, chosen))
            except OSError:
                keep = True
            if keep:
                ldscript = cand
                m = re.match(r"(\d+)([mk])", eesz)
                if m:
                    max_size = int(m.group(1)) * (1024 * 1024 if m.group(2) == "m" else 1024)
    upload_speed = config.get("baud", "").strip()
    if not upload_speed.isdigit() or int(upload_speed) <= 0:
        upload_speed = "921600"
    return {
        "board": chosen,
        "board_from_json": raw_board,
        "board_is_alias": bool(raw_board and raw_board.split(":")[-1].strip().lower() != chosen.lower()),
        "flash_mode": flash_mode,
        "ldscript": ldscript,
        "max_size": max_size,
        "upload_speed": upload_speed,
        "build_note": build_note,
    }


def build_arduino_manifest(project):
    """Create platformio.ini text for an Arduino sketch folder without one.

    Returns (ini_text, details). The caller writes this into a private build
    copy, so the user's sketch folder is never modified.
    """
    sketch = arduino_sketch_file(project)
    if not sketch:
        raise ValueError("No Arduino sketch (.ino) was found in the selected folder.")
    board = _arduino_board(project)
    uses_littlefs = False
    referenced = set()
    for path in _iter_source_files(project):
        try:
            with open(path, "r", encoding="utf-8", errors="replace") as fh:
                text = fh.read()
        except OSError:
            continue
        if not uses_littlefs and re.search(r"\bLittleFS\b", text):
            uses_littlefs = True
        for m in re.finditer(r'#\s*include\s*[<"]([^">]+)[">]', text):
            referenced.add(os.path.basename(m.group(1)))

    compat = []
    for header in ("StringSplitter.h", "dhcpserver.h"):
        if header in referenced and not os.path.isfile(os.path.join(project, header)):
            if os.path.isfile(runtime_path("arduino-compat", header)):
                compat.append(header)

    filesystem = "littlefs" if uses_littlefs else "spiffs"
    lines = [
        "; Generated automatically by ESP8266 Flasher for an Arduino sketch folder.",
        "; Written only into the private build copy - the selected folder is untouched.",
        "[platformio]",
        "src_dir = .",
        "default_envs = esp8266",
        "",
        "[env:esp8266]",
        "platform = espressif8266",
        "framework = arduino",
        "board = %s" % board["board"],
        "board_build.flash_mode = %s" % board["flash_mode"],
        "board_build.filesystem = %s" % filesystem,
        "upload_speed = %s" % board["upload_speed"],
        "monitor_speed = 115200",
    ]
    if board["ldscript"]:
        lines.append("board_build.ldscript = %s" % board["ldscript"])
    if board["max_size"]:
        lines.append("board_upload.maximum_size = %d" % board["max_size"])
    if compat:
        lines.append("build_flags = -Iesp8266flasher_compat")
    details = {
        "sketch": sketch,
        "compat_headers": compat,
        "board_from_json": board["board_from_json"],
        "board_is_alias": board["board_is_alias"],
        "build_note": board.get("build_note", ""),
    }
    return "\n".join(lines) + "\n", details


def project_selection_error(path):
    path = os.path.abspath(path) if path else path
    candidates = []
    if path and os.path.isdir(path):
        try:
            candidates = [os.path.join(path, d) for d in sorted(os.listdir(path))
                          if is_project_dir(os.path.join(path, d))]
        except OSError:
            candidates = []
    if len(candidates) > 1:
        return ("More than one project was found in:\n%s\n\nSelect one of these folders directly:\n%s" %
                (path, "\n".join("  - " + c for c in candidates)))
    return ("No platformio.ini or Arduino sketch (.ino) was found in:\n%s\n\n"
            "Select a PlatformIO project folder (with platformio.ini) or an Arduino sketch folder "
            "(with a .ino file and its source files). The folder itself or the folder that contains "
            "exactly one project is accepted." % path)


def inspect_project(project, env=None):
    """Return build/flash settings for a PlatformIO or Arduino ESP8266 project.

    Raises ValueError with a user-readable reason when the project is unsupported.
    """
    project = os.path.abspath(project)
    ini_path = os.path.join(project, "platformio.ini")
    generated_ini = ""
    arduino_details = {}
    if os.path.isfile(ini_path):
        sections = parse_platformio_ini(_read_text(ini_path))
        project_kind = "platformio"
    elif is_arduino_sketch_dir(project):
        generated_ini, arduino_details = build_arduino_manifest(project)
        sections = parse_platformio_ini(generated_ini)
        project_kind = "arduino"
    else:
        raise ValueError("platformio.ini and an Arduino .ino sketch were both missing from the selected folder.")
    envs = [name[4:] for name in sections if name[:4].lower() == "env:"]
    if not envs:
        raise ValueError("platformio.ini has no [env:...] section.")
    if not env:
        env = default_project_env(project, envs)
    chosen = None
    for name in envs:
        if name == env:
            chosen = name
            break
    if chosen is None:
        for name in envs:
            if name.lower() == str(env).lower():
                chosen = name
                break
    if chosen is None:
        raise ValueError("Environment '%s' was not found in platformio.ini. Available: %s" % (env, ", ".join(envs)))
    env = chosen
    sec = resolve_env_section(sections, env)

    platform_spec = sec.get("platform", "").strip()
    if platform_spec and "espressif8266" not in platform_spec.lower():
        raise ValueError("This tool bundles the ESP8266 platform only. The project asks for '%s'." % _shorten(platform_spec))
    framework = sec.get("framework", "").strip()
    if framework and "arduino" not in framework.lower():
        raise ValueError("Only ESP8266 Arduino projects are supported (framework = %s)." % _shorten(framework))

    board = sec.get("board", "").strip()
    if not board:
        raise ValueError("No board is set for env:%s in platformio.ini." % env)
    boards_dir = runtime_path("pio-home", "platforms", "espressif8266", "boards")
    board_json = os.path.join(boards_dir, board + ".json")
    if not os.path.isfile(board_json):
        available = []
        if os.path.isdir(boards_dir):
            available = sorted(f[:-5] for f in os.listdir(boards_dir) if f.endswith(".json"))
        hint = ", ".join(available[:10]) + (", ..." if len(available) > 10 else "")
        raise ValueError("Board '%s' is not an ESP8266 board in the bundled platform.%s" % (
            board, (" Supported boards include: " + hint) if hint else ""))
    try:
        data = json.loads(_read_text(board_json))
    except Exception as exc:
        raise ValueError("Could not read the board definition for '%s': %s" % (board, exc))
    build = data.get("build", {}) or {}
    upload = data.get("upload", {}) or {}

    # Flash mode
    flash_mode = str(sec.get("board_build.flash_mode") or build.get("flash_mode") or "dio").strip().lower()
    if flash_mode not in FLASH_MODES:
        flash_mode = "dio"

    # Linker script (defines the filesystem offset inside flash)
    arduino_info = build.get("arduino", {}) or {}
    ldscript = str(sec.get("board_build.ldscript") or arduino_info.get("ldscript") or build.get("ldscript") or "").strip()

    # Flash size: explicit override, board maximum_size, ldscript name, fallback 4MB
    mb = 0
    max_size_txt = str(sec.get("board_upload.maximum_size", "")).strip()
    max_size = 0
    if max_size_txt:
        try:
            max_size = int(max_size_txt.rstrip("uUlL"), 0)
        except ValueError:
            max_size = 0
    if not max_size:
        try:
            max_size = int(upload.get("maximum_size", 0) or 0)
        except (TypeError, ValueError):
            max_size = 0
    if max_size >= 1048576:
        guess = int(round(max_size / 1048576.0))
        if guess in FLASH_SIZES:
            mb = guess
    if not mb and ldscript:
        m = re.search(r"flash\.(\d+)m", ldscript)
        if m and int(m.group(1)) in FLASH_SIZES:
            mb = int(m.group(1))
    if not mb and ldscript:
        m = re.search(r"flash\.(\d+)m", ldscript.lower())
        if m and int(m.group(1)) in FLASH_SIZES:
            mb = int(m.group(1))
    if not mb:
        mb = 4
    flash_size = FLASH_SIZES[mb]

    # Filesystem offset and size from the ld script in the bundled framework
    fs_offset = (mb * 1024 * 1024) - (1024 * 1024) if mb >= 2 else max(0, mb * 1024 * 1024 - 0x10000)
    fs_size = 0
    ld_path = None
    if ldscript:
        cand = ldscript if os.path.isabs(ldscript) else os.path.join(project, ldscript)
        if os.path.isfile(cand):
            ld_path = cand
        else:
            ld_dir = runtime_path("pio-home", "packages", "framework-arduinoespressif8266", "tools", "sdk", "ld")
            cand = os.path.join(ld_dir, os.path.basename(ldscript))
            if os.path.isfile(cand):
                ld_path = cand
    if ld_path:
        try:
            text = _read_text(ld_path)
            m1 = re.search(r"_FS_start\s*=\s*(0x[0-9a-fA-F]+)", text)
            m2 = re.search(r"_FS_end\s*=\s*(0x[0-9a-fA-F]+)", text)
            if m1 and m2:
                start = pio_fs_addr(int(m1.group(1), 16))
                end = pio_fs_addr(int(m2.group(1), 16))
                if 0 < start < mb * 1024 * 1024 and end > start:
                    fs_offset = start
                    fs_size = end - start
        except OSError:
            pass
    if fs_offset <= 0 or fs_offset >= mb * 1024 * 1024:
        fs_offset = (mb * 1024 * 1024) - (1024 * 1024) if mb >= 2 else max(0x10000, mb * 1024 * 1024 - 0x10000)

    # Filesystem type / output binary name
    fs_type = str(sec.get("board_build.filesystem", "")).strip().lower()
    if "littlefs" in fs_type:
        filesystem, fs_bin = "littlefs", "littlefs.bin"
    elif "spiffs" in fs_type:
        filesystem, fs_bin = "spiffs", "spiffs.bin"
    else:
        filesystem, fs_bin = "spiffs", "spiffs.bin"

    # Upload speed (only used as the first Auto candidate)
    upload_speed = None
    for key in ("upload_speed", "board_upload.upload_speed"):
        txt = str(sec.get(key, "")).strip()
        if txt:
            try:
                val = int(txt)
                if val > 0:
                    upload_speed = val
                    break
            except ValueError:
                pass
    if upload_speed is None:
        try:
            val = int(upload.get("speed", 0) or 0)
            if val > 0:
                upload_speed = val
        except (TypeError, ValueError):
            pass

    has_data = os.path.isdir(os.path.join(project, "data"))
    board_name = str(data.get("name", board))
    if project_kind == "arduino" and arduino_details.get("board_is_alias"):
        board_name = "Generic ESP8266 (%s defaults)" % board_name

    return {
        "env": env,
        "envs": envs,
        "board": board,
        "board_name": board_name,
        "flash_size": flash_size,
        "flash_mode": flash_mode,
        "flash_freq": "40m",
        "fs_offset": int(fs_offset),
        "fs_size": int(fs_size),
        "filesystem": filesystem,
        "fs_bin": fs_bin,
        "upload_speed": upload_speed,
        "has_data": has_data,
        "ldscript": ldscript,
        "platform": "espressif8266",
        "framework": "arduino",
        "project_kind": project_kind,
        "generated_ini": generated_ini,
        "compat_headers": list(arduino_details.get("compat_headers") or []),
        "sketch": arduino_details.get("sketch") or "",
        "build_note": arduino_details.get("build_note") or "",
    }


def is_project_dir(path):
    return is_platformio_dir(path) or is_arduino_sketch_dir(path)


def _project_score(path):
    score = 0
    if is_platformio_dir(path):
        score += 100
    if os.path.isfile(os.path.join(path, ".vscode", "arduino.json")):
        score += 50
    if os.path.isdir(os.path.join(path, "data")):
        score += 20
    if os.path.isfile(os.path.join(path, os.path.basename(os.path.normpath(path)) + ".ino")):
        score += 15
    try:
        sources = 0
        for _ in _iter_source_files(path):
            sources += 1
            if sources >= 6:
                score += 10
                break
    except OSError:
        pass
    return score


def find_project_dir(path):
    """Accept a project/sketch folder or a folder that contains exactly one project.

    When several child folders are projects (for example a repository with the
    main sketch plus a small Reset_Sketch helper), the most complete project is
    chosen automatically (PlatformIO / .vscode/arduino.json / data/ / sources).
    """
    if not path or not os.path.isdir(path):
        return None
    path = os.path.abspath(path)
    if is_project_dir(path):
        return path
    try:
        subs = [os.path.join(path, d) for d in sorted(os.listdir(path)) if is_project_dir(os.path.join(path, d))]
    except OSError:
        return None
    if len(subs) == 1:
        return subs[0]
    if len(subs) > 1:
        ranked = sorted(((  _project_score(s), s) for s in subs), key=lambda item: (-item[0], item[1]))
        if ranked[0][0] > ranked[1][0]:
            return ranked[0][1]
    return None


# ---------------------------------------------------------------------------
# Image headers, BIN files, companion pairs, address validation
# ---------------------------------------------------------------------------

def parse_image_header(data):
    """Parse an ESP8266 firmware image header (first bytes of the .bin file)."""
    if not data or len(data) < 4 or data[0] != 0xE9:
        return None
    modes = {0: "qio", 1: "qout", 2: "dio", 3: "dout"}
    # High nibble of byte 3 is the flash size code used by esptool / elf2bin.
    sizes = {0: "256KB", 1: "512KB", 2: "1MB", 3: "2MB", 4: "4MB",
             5: "2MB", 6: "4MB", 8: "8MB", 9: "16MB"}
    freqs = {0: "40m", 1: "26m", 2: "20m", 0xF: "80m"}
    return {
        "magic": 0xE9,
        "segments": data[1],
        "mode": modes.get(data[2]),
        "size": sizes.get(data[3] >> 4),
        "freq": freqs.get(data[3] & 0x0F),
    }


def read_image_header_file(path):
    try:
        with open(path, "rb") as fh:
            return parse_image_header(fh.read(64))
    except OSError:
        return None


def read_image_info(path):
    """Describe a .bin file selected by the user."""
    size = os.path.getsize(path)
    with open(path, "rb") as fh:
        head = fh.read(64)
    header = parse_image_header(head)
    is_lfs = len(head) >= 16 and head[8:16] == b"littlefs"
    name = os.path.basename(path).lower()
    looks_fs = is_lfs or "littlefs" in name or "spiffs" in name
    if looks_fs:
        kind = "filesystem"
        if is_lfs or "littlefs" in name:
            fs_type = "littlefs"
        else:
            fs_type = "spiffs"
    elif header and header.get("mode"):
        kind = "firmware"
        fs_type = ""
    else:
        kind = "raw"
        fs_type = ""
    return {
        "path": os.path.abspath(path),
        "name": os.path.basename(path),
        "size": size,
        "header": header,
        "kind": kind,
        "filesystem_type": fs_type,
    }


def find_companion_pair(path):
    """If firmware.bin + littlefs/spiffs.bin sit next to the selected file, return the pair."""
    abs_path = os.path.abspath(path)
    directory = os.path.dirname(abs_path)
    sel = os.path.basename(abs_path).lower()
    if sel not in ("firmware.bin", "littlefs.bin", "spiffs.bin"):
        return None
    found = {}
    try:
        for name in os.listdir(directory):
            found.setdefault(name.lower(), os.path.join(directory, name))
    except OSError:
        return None
    fw = found.get("firmware.bin")
    fs = found.get("littlefs.bin") or found.get("spiffs.bin")
    if not fw or not fs:
        return None
    if not (os.path.isfile(fw) and os.path.isfile(fs)):
        return None
    if os.path.normcase(fw) == os.path.normcase(fs):
        return None
    return {"firmware": fw, "filesystem": fs, "fs_offset": DEFAULT_FS_OFFSET}


def parse_hex_addr(text):
    """Parse a flash address typed by the user (hex, optional 0x prefix)."""
    s = (text or "").strip().lower()
    if s.startswith("0x"):
        s = s[2:]
    if not s or not re.fullmatch(r"[0-9a-f]{1,8}", s):
        raise ValueError("Address must be a hexadecimal number such as 0x000000 or 0x300000.")
    return int(s, 16)


def format_addr(addr):
    return "0x%06X" % int(addr)


def size_name(num_bytes):
    num_bytes = int(num_bytes)
    for name in ("256KB", "512KB", "1MB", "2MB", "4MB", "8MB", "16MB"):
        if FLASH_SIZE_BYTES[name] == num_bytes:
            return name
    return str(num_bytes)


def validate_entries(entries, flash_bytes):
    """Return a list of human-readable problems; empty list means the plan is valid."""
    problems = []
    spans = []
    for entry in entries:
        label = entry.get("label") or "Image"
        name = entry.get("name") or os.path.basename(entry.get("path", "")) or label
        offset = int(entry.get("offset", 0))
        size = int(entry.get("size", 0))
        if size <= 0:
            problems.append("%s (%s) is empty." % (label, name))
            continue
        if offset < 0:
            problems.append("%s has a negative address." % label)
            continue
        if offset % 4:
            problems.append("%s address 0x%06X is not 4-byte aligned." % (label, offset))
        if offset + size > flash_bytes:
            problems.append("%s (%s bytes) at 0x%06X does not fit in %s flash (%s bytes)." % (
                name, format(size, ","), offset, size_name(flash_bytes), format(flash_bytes, ",")))
        spans.append((offset, offset + size, name))
    spans.sort()
    for (a0, a1, an), (b0, b1, bn) in zip(spans, spans[1:]):
        if b0 < a1:
            problems.append("%s at 0x%06X overlaps %s at 0x%06X." % (bn, b0, an, a0))
    return problems


def baud_candidates(selected, upload_speed=None):
    """Baud rates to try. Explicit choice -> one rate. Auto -> project speed then lower rates."""
    text = "" if selected is None else str(selected).strip()
    if text and text.lower() != "auto":
        try:
            return [int(text)]
        except ValueError:
            return [921600]
    first = None
    try:
        if upload_speed and int(upload_speed) in AUTO_BAUDS:
            first = int(upload_speed)
    except (TypeError, ValueError):
        first = None
    if first is None:
        first = AUTO_BAUDS[0]
    result = [first]
    for baud in AUTO_BAUDS:
        if baud <= first and baud not in result:
            result.append(baud)
    return result


# ---------------------------------------------------------------------------
# esptool command builders and output monitor
# ---------------------------------------------------------------------------

def flash_id_cmd(py, esptool, port, baud=115200):
    return [
        py, "-X", "utf8", "-u", esptool,
        "--chip", "esp8266", "--port", port, "--baud", str(baud),
        "--before", "default_reset", "--after", "hard_reset",
        "flash_id",
    ]


def write_flash_cmd(py, esptool, port, baud, entries, flash_mode, flash_freq, flash_size):
    cmd = [
        py, "-X", "utf8", "-u", esptool,
        "--chip", "esp8266", "--port", port, "--baud", str(baud),
        "--before", "default_reset", "--after", "hard_reset",
        "write_flash",
        "--flash_mode", flash_mode,
        "--flash_freq", flash_freq,
        "--flash_size", flash_size,
        "--verify",
    ]
    for entry in entries:
        cmd += ["0x%08x" % int(entry["offset"]), entry["path"]]
    return cmd


def erase_flash_cmd(py, esptool, port, baud=115200):
    """esptool command for a full chip erase (all flash memory -> 0xFF)."""
    return [
        py, "-X", "utf8", "-u", esptool,
        "--chip", "esp8266", "--port", port, "--baud", str(baud),
        "--before", "default_reset", "--after", "hard_reset",
        "erase_flash",
    ]


def pio_cmd(py, env, target=None):
    cmd = [py, "-X", "utf8", "-u", "-m", "platformio", "--no-ansi", "run", "-e", env]
    if target:
        cmd += ["-t", target]
    return cmd


def tag_for_line(line):
    """Colour tag for the Log tab."""
    s = (line or "").strip()
    if not s:
        return None
    if s.startswith("$ "):
        return "dim"
    low = s.lower()
    if any(k in low for k in ("failed", "fatal", "error", "exception", "traceback", "does not match", "verify failed")):
        return "err"
    if "warning" in low or "warn:" in low:
        return "warn"
    if any(k in low for k in ("hash of data verified", "verify ok", "digest matched", "[success]",
                              "successfully", "build complete", "chip erase completed successfully",
                              "erase completed successfully", "full flash erase complete")):
        return "ok"
    return None


class EsptoolMonitor:
    """Parses esptool output lines and tracks progress, verification and errors."""

    def __init__(self, entries=None):
        self.entries = []
        for entry in entries or []:
            self.entries.append({
                "label": entry.get("label") or "",
                "name": entry.get("name") or os.path.basename(entry.get("path", "")),
                "offset": int(entry.get("offset", 0)),
                "size": int(entry.get("size", 0)),
            })
        self.total = sum(e["size"] for e in self.entries)
        self.frac = [0.0] * len(self.entries)
        self.cur_idx = 0
        self.cur_pct = 0.0
        self.chip_seen = False
        self.chip = ""
        self.crystal = ""
        self.mac = ""
        self.flash_detected = ""
        self.manufacturer = ""
        self.device_id = ""
        self.connect_failed = False
        self.port_error = False
        self.verify_failed = False
        self.verify_ok = 0
        self.hashes_ok = 0
        self.fatal = ""
        self.errors = []
        self.lines = []
        self.verifying = False
        self.erase_started = False
        self.erase_done = False

    def overall(self):
        if self.total <= 0:
            return 0.0
        done = sum(self.entries[i]["size"] * self.frac[i] for i in range(len(self.entries)))
        return max(0.0, min(1.0, done / float(self.total)))

    def _entry_for_addr(self, addr):
        if not self.entries:
            return 0
        for i, entry in enumerate(self.entries):
            if entry["offset"] <= addr < entry["offset"] + max(1, entry["size"]):
                return i
        for i in range(len(self.entries) - 1, -1, -1):
            if self.entries[i]["offset"] <= addr:
                return i
        return 0

    def _set_progress(self, idx, pct, events):
        if not self.entries or idx < 0 or idx >= len(self.entries):
            return
        pct = max(0, min(100, int(pct)))
        if pct / 100.0 > self.frac[idx]:
            self.frac[idx] = pct / 100.0
        self.cur_idx = idx
        self.cur_pct = self.frac[idx] * 100.0
        events.append({"kind": "progress", "entry": idx, "file_pct": int(round(self.cur_pct)),
                       "overall": self.overall()})

    def feed(self, line):
        """Consume one output line; return a list of events (dicts)."""
        events = []
        s = strip_ansi(line or "").strip()
        if not s:
            return events
        self.lines.append(s)
        low = s.lower()

        m = re.match(r"^Chip is (.+)$", s)
        if m:
            self.chip_seen = True
            self.chip = m.group(1).strip()
            events.append({"kind": "device", "chip": self.chip})
            return events
        m = re.match(r"^Crystal is (.+)$", s)
        if m:
            self.crystal = m.group(1).strip()
            events.append({"kind": "device", "crystal": self.crystal})
            return events
        m = re.match(r"^MAC:\s*([0-9A-Fa-f:]+)", s)
        if m:
            self.mac = m.group(1)
            events.append({"kind": "device", "mac": self.mac})
            return events
        m = re.search(r"(?:Auto-)?[Dd]etected [Ff]lash size:\s*([0-9]+(?:KB|MB))", s)
        if m:
            self.flash_detected = m.group(1).upper()
            events.append({"kind": "device", "flash": self.flash_detected})
            return events
        m = re.match(r"^Manufacturer:\s*(\S+)", s)
        if m:
            self.manufacturer = m.group(1)
            events.append({"kind": "device", "manufacturer": self.manufacturer})
            return events
        m = re.match(r"^Device:\s*(\S+)", s)
        if m:
            self.device_id = m.group(1)
            events.append({"kind": "device", "device": self.device_id})
            return events

        if "erasing flash" in low:
            self.erase_started = True
            events.append({"kind": "erase_started"})
            return events
        if "chip erase completed successfully" in low or "erase completed successfully" in low:
            self.erase_done = True
            events.append({"kind": "erase_done"})
            return events

        if self.entries:
            m = re.search(r"Writing at 0x([0-9a-fA-F]+)\.\.\.\s*\((\d+)\s*%\)", s)
            if m:
                self._set_progress(self._entry_for_addr(int(m.group(1), 16)), int(m.group(2)), events)
                return events
            m = re.match(r"^Wrote (\d+) bytes(?: \(\d+ compressed\))? at 0x([0-9a-fA-F]+)", s)
            if m:
                idx = self._entry_for_addr(int(m.group(2), 16))
                self._set_progress(idx, 100, events)
                events.append({"kind": "wrote", "entry": idx, "bytes": int(m.group(1))})
                return events
            if "Hash of data verified" in s:
                self.hashes_ok += 1
                events.append({"kind": "hash_ok", "count": self.hashes_ok})
                return events
            if s.startswith("-- verify OK"):
                self.verify_ok += 1
                events.append({"kind": "verify_ok", "count": self.verify_ok})
                return events
            if "Verifying just-written flash" in s or re.match(r"^Verifying 0x[0-9a-fA-F]+", s):
                self.verifying = True
                events.append({"kind": "verifying"})
                return events
            if ("verify FAILED" in s or "does not match data in flash" in s
                    or "verify failed" in low or "md5 of file does not match" in low):
                self.verify_failed = True
                events.append({"kind": "verify_failed", "text": s})

        if ("could not open port" in low or "permissionerror" in low or "access is denied" in low
                or "serialexception" in low or "filenotfounderror" in low
                or "cannot find the file" in low or "port is busy" in low or "resource busy" in low):
            self.port_error = True
            self.errors.append(s)
            events.append({"kind": "error", "error": "port"})
            return events
        if ("failed to connect" in low or "timed out waiting for packet" in low) and not self.chip_seen:
            self.connect_failed = True
            self.errors.append(s)
            events.append({"kind": "error", "error": "connect"})
            return events
        if "a fatal error occurred:" in low:
            self.fatal = s.split(":", 1)[1].strip() if ":" in s else s
            if "timed out waiting" in low and not self.chip_seen:
                self.connect_failed = True
            self.errors.append(self.fatal)
            events.append({"kind": "error", "error": "fatal", "text": self.fatal})
            return events
        if any(k in low for k in ("invalid head of packet", "timed out waiting", "write timeout",
                                   "failed to write to target ram", "serial data stream stopped")):
            self.errors.append(s)
            events.append({"kind": "error", "error": "protocol", "text": s})
            return events
        return events

    def error_detail(self):
        if self.port_error:
            for line in reversed(self.errors):
                if any(k in line.lower() for k in ("could not open port", "permissionerror", "access is denied",
                                                    "filenotfounderror", "cannot find the file")):
                    return re.sub(r"^[A-Za-z_.]+(?:Error|Exception):\s*", "", line.strip())
            if self.errors:
                return self.errors[-1]
            return "The serial port could not be opened."
        if self.fatal:
            return self.fatal
        for line in reversed(self.errors):
            s = line.strip()
            if s.lower().startswith("a fatal error occurred:"):
                s = s.split(":", 1)[1].strip()
            if s:
                return s
        for line in reversed(self.lines[-10:]):
            low = line.lower()
            if any(k in low for k in ("error", "failed", "timeout", "timed out", "exception", "denied")):
                return line.strip()
        return ""


def _protocol_summary(mon):
    """Pick the most useful single-line description of a failed flash run."""
    detail = mon.error_detail()
    if "invalid head of packet" in detail.lower():
        return "Serial data was corrupted (invalid head of packet)"
    if "timed out waiting" in detail.lower():
        return "The board stopped responding (timed out waiting for packet)"
    return detail


# ---------------------------------------------------------------------------
# Reset pulse after flashing (same approach as scripts/reset_after_upload.py)
# ---------------------------------------------------------------------------

def reset_after_flash(port, log=None):
    """Pulse RTS on the serial port so the board leaves the bootloader and boots."""
    try:
        import serial
    except Exception as exc:  # pragma: no cover - defensive
        if log:
            log("Board restart pulse skipped (pyserial not available: %s). Press RST if the board does not start." % exc, "warn")
        return False
    if log:
        log("[reset] release FLASH button if still held - pulsing RTS on %s" % port, "dim")
    time.sleep(1.2)
    ser = None
    try:
        ser = serial.Serial()
        ser.port = port
        ser.baudrate = 115200
        ser.timeout = 0.2
        ser.dtr = False
        ser.rts = False
        ser.open()
        for _ in range(5):
            ser.dtr = False
            ser.rts = True
            time.sleep(0.15)
            ser.rts = False
            ser.dtr = False
            time.sleep(1.0)
        if log:
            log("[reset] RTS pulses sent on %s - board should be booting" % port, "dim")
        return True
    except Exception as exc:
        if log:
            log("[reset] could not pulse RTS on %s: %s (press RST manually if the board does not start)" % (port, exc), "warn")
        return False
    finally:
        if ser is not None:
            try:
                ser.close()
            except Exception:
                pass


# ---------------------------------------------------------------------------
# Build helpers
# ---------------------------------------------------------------------------

def user_data_dir():
    """Per-user folder for logs, sessions and temporary jobs.

    Windows keeps the historical %LOCALAPPDATA%\\ESP8266-Flasher location.
    Linux/macOS use the XDG state directory (~/.local/state/ESP8266-Flasher).
    """
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA") or os.environ.get("TEMP") or os.path.expanduser("~")
        return os.path.join(base, "ESP8266-Flasher")
    base = os.environ.get("XDG_STATE_HOME") or os.path.join(os.path.expanduser("~"), ".local", "state")
    return os.path.join(base, "ESP8266-Flasher")


def log_dir():
    d = os.path.join(user_data_dir(), "logs")
    try:
        os.makedirs(d, exist_ok=True)
    except OSError:
        d = os.path.expanduser("~")
    return d


def work_dir(project):
    tag = hashlib.sha1(os.path.abspath(project).lower().encode("utf-8")).hexdigest()[:8]
    name = re.sub(r"[^A-Za-z0-9_.-]+", "_", os.path.basename(os.path.abspath(project))) or "project"
    d = os.path.join(user_data_dir(), "work", "%s-%s" % (name, tag))
    os.makedirs(d, exist_ok=True)
    return d


def prepare_build_root(project, log=None, force_copy=False):
    """Build in the project folder when writable, otherwise in a private copy.

    Arduino-only sketch folders use a private copy (force_copy=True) so the
    generated platformio.ini and compatibility headers never touch the sketch.
    """
    if not force_copy:
        try:
            os.makedirs(os.path.join(project, ".pio"), exist_ok=True)
            probe = os.path.join(project, ".pio", ".esp8266flasher_write_test")
            with open(probe, "w", encoding="utf-8") as fh:
                fh.write("ok")
            os.remove(probe)
            return project
        except OSError:
            pass
    dst = work_dir(project)
    if log:
        if force_copy:
            log("Arduino sketch folder - building in a private copy: %s" % dst, "dim")
        else:
            log("Project folder is read-only - building in a local copy: %s" % dst, "warn")
    ignore = shutil.ignore_patterns(".pio", ".git", "__pycache__", "*.pyc")
    for name in os.listdir(project):
        if name in (".pio", ".git"):
            continue
        src = os.path.join(project, name)
        target = os.path.join(dst, name)
        try:
            if os.path.isdir(src):
                shutil.copytree(src, target, dirs_exist_ok=True, ignore=ignore)
            else:
                shutil.copy2(src, target)
        except OSError as exc:
            if log:
                log("Copy warning (%s): %s" % (name, exc), "warn")
    return dst


def seed_offline_libs(project, env, log=None):
    """Pre-seed .pio/libdeps/<env> with bundled libraries so builds work offline."""
    src = os.path.join(offline_libs_root(), env)
    if not os.path.isdir(src):
        return False
    dst = os.path.join(project, ".pio", "libdeps", env)
    try:
        names = os.listdir(src)
    except OSError:
        return False
    if names and os.path.isfile(os.path.join(dst, "integrity.dat")) and all(
            os.path.exists(os.path.join(dst, n)) for n in names):
        return False
    try:
        os.makedirs(dst, exist_ok=True)
        for name in names:
            s = os.path.join(src, name)
            d = os.path.join(dst, name)
            if os.path.isdir(s):
                shutil.copytree(s, d, dirs_exist_ok=True)
            else:
                shutil.copy2(s, d)
    except OSError as exc:
        if log:
            log("Could not restore bundled libraries: %s" % exc, "warn")
        return False
    if log:
        log("Offline library cache restored to .pio/libdeps/%s" % env, "dim")
    return True


def images_in_build(build_root, env, fs_bin=None):
    build_dir = os.path.join(build_root, ".pio", "build", env)
    fw = os.path.join(build_dir, "firmware.bin")
    fs = None
    candidates = []
    if fs_bin:
        candidates.append(fs_bin)
    for name in ("littlefs.bin", "spiffs.bin"):
        if name not in candidates:
            candidates.append(name)
    for name in candidates:
        cand = os.path.join(build_dir, name)
        if os.path.isfile(cand):
            fs = cand
            break
    return (fw if os.path.isfile(fw) else None), fs, build_dir


# ---------------------------------------------------------------------------
# Job pipeline
# ---------------------------------------------------------------------------

def _emit_device(ctx, dev, events):
    changed = False
    for ev in events:
        if ev.get("kind") == "device":
            for key, val in ev.items():
                if key != "kind" and val is not None:
                    dev[key] = val
                    changed = True
    if changed:
        ctx.emit("device", **dev)


def _emit_progress(ctx, mon, entries):
    if not entries:
        return
    idx = mon.cur_idx if 0 <= mon.cur_idx < len(entries) else 0
    name = entries[idx].get("name") or "firmware"
    overall = mon.overall()
    file_pct = int(round(mon.cur_pct))
    overall_pct = int(round(overall * 100))
    text = "Uploading %s... %d%% (overall %d%%)" % (name, file_pct, overall_pct)
    ctx.emit("progress", overall=overall, file_pct=file_pct, overall_pct=overall_pct,
             text=text, entry=idx, name=name)


def _build_project(job, ctx):
    """Build the project; returns (status, entries, info) with status ok|failed|cancelled."""
    cancel = ctx.cancel_event
    project = job.get("project")
    choice = job.get("choice", "full")
    try:
        info = inspect_project(project, job.get("env"))
    except ValueError as exc:
        ctx.emit("failed", stage="project", message=str(exc))
        return ("failed", None, None)
    env = info["env"]
    if not host_platform_ok():
        ctx.emit("failed", stage="setup",
                 message="The bundled PlatformIO ESP8266 platform is missing from the runtime folder. Re-extract the tool.")
        return ("failed", None, None)
    if choice == "filesystem" and not info["has_data"]:
        ctx.emit("failed", stage="project", message="This project has no data/ folder, so there is no filesystem image to build.")
        return ("failed", None, None)
    if choice == "full" and not info["has_data"]:
        ctx.log("No data/ folder in this project - building and flashing firmware only.", "warn")
        choice = "firmware"
    if choice not in ("full", "firmware", "filesystem"):
        choice = "full"

    ctx.emit("stage", text="Preparing the project...", indeterminate=True)
    generated_ini = info.get("generated_ini") or ""
    build_root = prepare_build_root(project, ctx.log, force_copy=bool(generated_ini))
    if generated_ini:
        try:
            with open(os.path.join(build_root, "platformio.ini"), "w", encoding="utf-8") as fh:
                fh.write(generated_ini)
        except OSError as exc:
            ctx.emit("failed", stage="build", message="Cannot write the generated build configuration: %s" % exc)
            return ("failed", None, None)
        compat_headers = info.get("compat_headers") or []
        if compat_headers:
            compat_dst = os.path.join(build_root, "esp8266flasher_compat")
            try:
                os.makedirs(compat_dst, exist_ok=True)
                for header in compat_headers:
                    shutil.copy2(runtime_path("arduino-compat", header), os.path.join(compat_dst, header))
            except OSError as exc:
                ctx.emit("failed", stage="build", message="Cannot prepare compatibility headers: %s" % exc)
                return ("failed", None, None)
        ctx.log("Arduino sketch detected - generated platformio.ini for env %s automatically." % env, "dim")
        if info.get("build_note"):
            ctx.log(info["build_note"], "warn")
        if compat_headers:
            ctx.log("Legacy compatibility headers added: %s" % ", ".join(compat_headers), "dim")
    if cancel.is_set():
        return ("cancelled", None, None)
    seed_offline_libs(build_root, env, ctx.log)
    build_dir = os.path.join(build_root, ".pio", "build", env)
    try:
        os.makedirs(build_dir, exist_ok=True)
    except OSError as exc:
        ctx.emit("failed", stage="build", message="Cannot create the build folder: %s" % exc)
        return ("failed", None, None)
    # Remove stale images so a failed build can never flash old binaries.
    for name in ("firmware.bin", "littlefs.bin", "spiffs.bin"):
        try:
            os.remove(os.path.join(build_dir, name))
        except OSError:
            pass

    ctx.log("", None)
    ctx.log("===== BUILD PROJECT (%s) =====" % env, "dim")
    ctx.log("Project: %s" % project, "dim")
    ctx.log("Board: %s (%s) | env: %s | flash: %s %s | filesystem: %s @ 0x%06X" % (
        info["board_name"], info["board"], env, info["flash_size"], info["flash_mode"],
        info["fs_bin"], info["fs_offset"]), "dim")
    ctx.log("Build folder: %s" % build_root, "dim")

    steps = [(None, "Building firmware from source... (the first build can take 1-2 minutes)")]
    if choice in ("full", "filesystem"):
        steps.append(("buildfs", "Building the filesystem image..."))
    py = python_exe()
    for target, text in steps:
        if cancel.is_set():
            return ("cancelled", None, None)
        ctx.emit("stage", text=text, indeterminate=True)
        cmd = pio_cmd(py, env, target)
        ctx.log("$ " + join_cmd(cmd), "dim")
        label = target or "build"
        rc, was_cancelled = ctx.run_command(cmd, build_root,
                                            lambda line, c=ctx: c.log(line, tag_for_line(line)), label)
        if cancel.is_set() or was_cancelled:
            return ("cancelled", None, None)
        if rc != 0:
            if target is None:
                msg = "Firmware build failed (exit code %s). The Log tab shows the compiler errors." % rc
            else:
                msg = "Filesystem build failed (exit code %s). The Log tab shows the details." % rc
            ctx.emit("failed", stage="build", message=msg)
            return ("failed", None, None)

    fw_path, fs_path, _ = images_in_build(build_root, env, info.get("fs_bin"))
    if choice in ("full", "firmware") and not fw_path:
        ctx.emit("failed", stage="build", message="The build finished but firmware.bin was not produced.")
        return ("failed", None, None)
    if choice in ("full", "filesystem") and not fs_path:
        ctx.emit("failed", stage="build", message="The build finished but the filesystem image was not produced.")
        return ("failed", None, None)

    entries = []
    if choice in ("full", "firmware"):
        entries.append({
            "label": "Firmware", "name": "firmware.bin", "path": os.path.abspath(fw_path),
            "offset": 0, "size": os.path.getsize(fw_path), "header": read_image_header_file(fw_path),
        })
    if choice in ("full", "filesystem"):
        entries.append({
            "label": "Filesystem", "name": os.path.basename(fs_path), "path": os.path.abspath(fs_path),
            "offset": int(info["fs_offset"]), "size": os.path.getsize(fs_path), "header": None,
        })
    ctx.emit("entries", entries=[dict(e) for e in entries])
    ctx.log("Built images: " + ", ".join("%s (%s bytes)" % (e["name"], format(e["size"], ",")) for e in entries), "ok")
    return ("ok", entries, info)


def _detect_board(ctx, port, py, esp):
    """Run esptool flash_id; on connect/port errors ask the user (retry loop).

    Returns (status, dev_dict) with status ok|failed|cancelled.
    """
    cancel = ctx.cancel_event
    attempt = 0
    dev = {}
    while True:
        if cancel.is_set():
            return ("cancelled", None)
        attempt += 1
        text = ("Detecting chip and flash size on %s..." % port) if attempt == 1 else ("Waiting for the board on %s..." % port)
        ctx.emit("stage", text=text, indeterminate=True)
        mon = EsptoolMonitor(None)
        cmd = flash_id_cmd(py, esp, port, 115200)
        ctx.log("", None)
        ctx.log("===== DETECT BOARD ON %s =====" % port, "dim")
        ctx.log("$ " + join_cmd(cmd), "dim")

        def on_line(line):
            ctx.log(line, tag_for_line(line))
            _emit_device(ctx, dev, mon.feed(line))

        rc, was_cancelled = ctx.run_command(cmd, ctx.workdir(), on_line, "detect")
        if cancel.is_set() or was_cancelled:
            return ("cancelled", None)
        if rc == 0 and mon.chip_seen:
            ctx.log("Board detected: %s%s%s" % (
                dev.get("chip", "ESP8266"),
                (" | flash %s" % dev["flash"]) if dev.get("flash") else "",
                (" | MAC %s" % dev["mac"]) if dev.get("mac") else ""), "ok")
            return ("ok", dev)

        if mon.port_error:
            detail = mon.error_detail()
            ctx.log("Serial port error: %s" % detail, "err")
            if ctx.ask_retry("port_busy", detail=detail, port=port) and not cancel.is_set():
                continue
            return ("cancelled", None)
        if mon.connect_failed or (not mon.chip_seen and any("failed to connect" in e.lower() for e in mon.errors)):
            detail = mon.error_detail()
            ctx.log("Connection failed: %s" % detail, "err")
            if ctx.ask_retry("connect", detail=detail, port=port) and not cancel.is_set():
                continue
            return ("cancelled", None)
        detail = mon.error_detail() or ("esptool exited with code %s" % rc)
        ctx.emit("failed", stage="detect", message="Could not detect the board: %s" % detail)
        return ("failed", None)


def execute_erase(job, ctx):
    """Erase the whole ESP8266 flash chip with esptool erase_flash, then restart.

    This wipes all flash memory (firmware, filesystem, settings) to 0xFF.
    Connection / busy-port problems use the same Retry prompt as flashing.
    """
    cancel = ctx.cancel_event
    port = job.get("port", "")
    py = python_exe()
    esp = esptool_script()
    if not esp:
        ctx.emit("failed", stage="setup", message="esptool.py is missing from the bundled runtime folder. Re-extract the tool.")
        return
    if cancel.is_set():
        ctx.emit("cancelled", message="Stopped by user.")
        return
    if not port:
        ctx.emit("failed", stage="setup", message="No serial port selected.")
        return

    baud = 115200
    dev = {}
    attempt = 0
    while True:
        if cancel.is_set():
            ctx.emit("cancelled", message="Stopped by user.")
            return
        attempt += 1
        text = ("Connecting to the board on %s to erase the full flash..." % port) if attempt == 1 \
            else ("Waiting for the board on %s..." % port)
        ctx.emit("stage", text=text, indeterminate=True)
        mon = EsptoolMonitor(None)
        cmd = erase_flash_cmd(py, esp, port, baud)
        ctx.log("", None)
        ctx.log("===== FULL FLASH ERASE ON %s AT %d BAUD (attempt %d) =====" % (port, baud, attempt), "dim")
        ctx.log("$ " + join_cmd(cmd), "dim")

        def on_line(line, _mon=mon):
            ctx.log(line, tag_for_line(line))
            evs = _mon.feed(line)
            _emit_device(ctx, dev, evs)
            for ev in evs:
                if ev.get("kind") == "erase_started":
                    ctx.emit("stage", text="Erasing full flash memory... this can take up to 2 minutes. Do not unplug the board.",
                             indeterminate=True)

        rc, was_cancelled = ctx.run_command(cmd, ctx.workdir(), on_line, "erase")
        if cancel.is_set() or was_cancelled:
            ctx.emit("cancelled", message="Stopped by user.")
            return

        if rc == 0 and mon.erase_done and not mon.fatal:
            ctx.log("Full flash erase complete: all flash memory has been erased (blank 0xFF).", "ok")
            ctx.emit("stage", text="Restarting the board...", indeterminate=True)
            try:
                ctx.reset_pulse(port, ctx.log)
            except Exception as exc:  # pragma: no cover - defensive
                ctx.log("Reset pulse failed: %s" % exc, "warn")
            ctx.emit("progress", overall=1.0, file_pct=100, overall_pct=100,
                     text="Full flash erase complete (100%)", entry=0, name="Full flash erase")
            ctx.emit("success", erase=True, baud=baud,
                     flash_size=dev.get("flash") or "", device=dict(dev))
            return

        # ---- Failure handling (same retry flow as detect/flash)
        if mon.port_error:
            detail = mon.error_detail()
            ctx.log("Serial port error: %s" % detail, "err")
            if ctx.ask_retry("port_busy", detail=detail, port=port) and not cancel.is_set():
                continue
            ctx.emit("cancelled", message="Stopped by user." if cancel.is_set() else "Cancelled while waiting for the serial port.")
            return
        if mon.connect_failed or (not mon.chip_seen and any("failed to connect" in e.lower() for e in mon.errors)):
            detail = mon.error_detail()
            ctx.log("Connection failed: %s" % detail, "err")
            if ctx.ask_retry("connect", detail=detail, port=port) and not cancel.is_set():
                continue
            ctx.emit("cancelled", message="Stopped by user." if cancel.is_set() else "Cancelled while waiting for the board.")
            return

        if rc == 0 and not mon.erase_done:
            desc = "esptool finished but did not report a completed chip erase."
        else:
            desc = _protocol_summary(mon) or ("esptool exited with code %s" % rc)
        ctx.emit("failed", stage="erase", message="Full flash erase failed: %s" % desc)
        return


def execute_job(job, ctx):
    """Run one complete flash job (build -> detect -> flash -> reset).

    ctx must provide:
      cancel_event (threading.Event)
      log(text, tag=None)
      emit(kind, **data)             events: stage, progress, device, entries, success, failed, cancelled
      run_command(cmd, cwd, on_line, label) -> (rc, cancelled)
      ask_retry(kind, detail, port) -> bool
      workdir() -> str
      reset_pulse(port, log) -> bool
    """
    cancel = ctx.cancel_event
    kind = job.get("kind", "bin")
    port = job.get("port", "")
    py = python_exe()
    esp = esptool_script()
    if not esp:
        ctx.emit("failed", stage="setup", message="esptool.py is missing from the bundled runtime folder. Re-extract the tool.")
        return
    if cancel.is_set():
        ctx.emit("cancelled", message="Stopped by user.")
        return
    if not port:
        ctx.emit("failed", stage="setup", message="No serial port selected.")
        return
    if kind == "erase":
        execute_erase(job, ctx)
        return

    entries = []
    info = {}
    if kind == "project":
        status, entries, info = _build_project(job, ctx)
        if status == "cancelled":
            ctx.emit("cancelled", message="Stopped by user.")
            return
        if status != "ok":
            return
        if cancel.is_set():
            ctx.emit("cancelled", message="Stopped by user.")
            return
    else:
        for src in job.get("entries", []):
            path = src.get("path", "")
            if not os.path.isfile(path):
                ctx.emit("failed", stage="flash", message="Image file not found: %s" % path)
                return
            hdr = src.get("header")
            if hdr is None and int(src.get("offset", 0)) == 0:
                hdr = read_image_header_file(path)
            entries.append({
                "label": src.get("label") or ("Firmware" if int(src.get("offset", 0)) == 0 else "Filesystem"),
                "name": os.path.basename(path), "path": os.path.abspath(path),
                "offset": int(src.get("offset", 0)), "size": os.path.getsize(path), "header": hdr,
            })
    if not entries:
        ctx.emit("failed", stage="setup", message="Nothing to flash.")
        return

    # ---- 1. Detect the board (chip, crystal, MAC, flash size)
    status, dev = _detect_board(ctx, port, py, esp)
    if status == "cancelled":
        ctx.emit("cancelled", message="Stopped by user." if cancel.is_set() else "Cancelled while waiting for the board.")
        return
    if status != "ok":
        return

    # ---- 2. Effective flash settings
    fw_entry = next((e for e in entries if e["offset"] == 0), None)
    header = (fw_entry or {}).get("header") or {}
    proj_flash = info.get("flash_size") or job.get("flash_size") or "4MB"
    dev_flash = (dev.get("flash") or "").upper()
    flash_size = ""
    if dev_flash in FLASH_SIZE_BYTES:
        flash_size = dev_flash
    elif header.get("size") in FLASH_SIZE_BYTES:
        flash_size = header["size"]
    elif proj_flash in FLASH_SIZE_BYTES:
        flash_size = proj_flash
    else:
        flash_size = "4MB"
    flash_mode = header.get("mode") or info.get("flash_mode") or job.get("flash_mode") or "dio"
    if flash_mode not in FLASH_MODES:
        flash_mode = "dio"
    flash_freq = header.get("freq") or info.get("flash_freq") or job.get("flash_freq") or "40m"
    if flash_freq not in FLASH_FREQS:
        flash_freq = "40m"

    ctx.log("Flash settings: spi_mode=%s freq=%s flash_size=%s (detected=%s)" % (
        flash_mode, flash_freq, flash_size, dev_flash or "n/a"), "dim")
    ctx.emit("plan", mode=flash_mode, freq=flash_freq, flash_size=flash_size, entries=[
        {"label": e["label"], "name": e["name"], "offset": e["offset"], "size": e["size"]} for e in entries])

    problems = validate_entries(entries, FLASH_SIZE_BYTES[flash_size])
    if problems:
        ctx.emit("failed", stage="flash", message=" ".join(problems))
        return

    # ---- 3. Write the images (with baud fallback / retry handling)
    candidates = baud_candidates(job.get("baud", "Auto"), job.get("upload_speed") or info.get("upload_speed"))
    auto = len(candidates) > 1 or str(job.get("baud", "Auto")).strip().lower() == "auto"
    idx = 0
    while idx < len(candidates):
        baud = candidates[idx]
        if cancel.is_set():
            ctx.emit("cancelled", message="Stopped by user.")
            return
        ctx.emit("stage", text="Connecting to the board on %s at %d baud..." % (port, baud), indeterminate=True)
        mon = EsptoolMonitor(entries)
        cmd = write_flash_cmd(py, esp, port, baud, entries, flash_mode, flash_freq, flash_size)
        ctx.log("", None)
        ctx.log("===== FLASH ON %s AT %d BAUD (attempt %d of %d) =====" % (port, baud, idx + 1, len(candidates)), "dim")
        ctx.log("$ " + join_cmd(cmd), "dim")

        def on_line(line, _mon=mon):
            ctx.log(line, tag_for_line(line))
            evs = _mon.feed(line)
            _emit_device(ctx, dev, evs)
            for ev in evs:
                kind_ev = ev.get("kind")
                if kind_ev == "progress":
                    _emit_progress(ctx, _mon, entries)
                elif kind_ev == "verifying":
                    ctx.emit("stage", text="Verifying the written flash (reading it back from the board)...",
                             indeterminate=False, progress=1.0)
                elif kind_ev == "verify_failed":
                    ctx.log("Verification problem reported by esptool.", "err")

        rc, was_cancelled = ctx.run_command(cmd, ctx.workdir(), on_line, "flash")
        if cancel.is_set() or was_cancelled:
            ctx.emit("cancelled", message="Stopped by user.")
            return

        success = (rc == 0 and not mon.verify_failed
                   and mon.hashes_ok >= len(entries) and mon.verify_ok >= len(entries))
        if success:
            _emit_progress(ctx, mon, entries) if mon.overall() < 0.999 else None
            ctx.emit("progress", overall=1.0, file_pct=100, overall_pct=100,
                     text="Uploading complete (overall 100%)", entry=len(entries) - 1, name=entries[-1]["name"])
            ctx.log("Flash written and verified: %d/%d hash checks, %d/%d read-back checks." % (
                mon.hashes_ok, len(entries), mon.verify_ok, len(entries)), "ok")
            ctx.emit("stage", text="Restarting the board...", indeterminate=True)
            try:
                ctx.reset_pulse(port, ctx.log)
            except Exception as exc:  # pragma: no cover - defensive
                ctx.log("Reset pulse failed: %s" % exc, "warn")
            ctx.emit("success", baud=baud, flash_size=flash_size, flash_mode=flash_mode, flash_freq=flash_freq,
                     entries=[{"label": e["label"], "name": e["name"], "offset": e["offset"], "size": e["size"]} for e in entries],
                     device=dict(dev))
            return

        # ---- Failure handling
        if mon.port_error:
            detail = mon.error_detail()
            ctx.log("Serial port error: %s" % detail, "err")
            if ctx.ask_retry("port_busy", detail=detail, port=port) and not cancel.is_set():
                continue
            ctx.emit("cancelled", message="Stopped by user." if cancel.is_set() else "Cancelled while waiting for the serial port.")
            return
        if mon.connect_failed:
            detail = mon.error_detail()
            ctx.log("Connection failed: %s" % detail, "err")
            if ctx.ask_retry("connect", detail=detail, port=port) and not cancel.is_set():
                continue
            ctx.emit("cancelled", message="Stopped by user." if cancel.is_set() else "Cancelled while waiting for the board.")
            return

        if mon.verify_failed:
            desc = "Verification failed: the data read back from flash does not match the file."
        else:
            desc = _protocol_summary(mon) or ("esptool exited with code %s" % rc)

        if auto and idx + 1 < len(candidates):
            next_baud = candidates[idx + 1]
            ctx.log("Upload at %d baud failed: %s" % (baud, desc), "warn")
            ctx.log("Retrying the upload at %d baud..." % next_baud, "warn")
            idx += 1
            continue

        if auto and len(candidates) > 1:
            message = "Flash failed at every baud rate (%s). Last error: %s" % (
                ", ".join(str(b) for b in candidates), desc)
        elif auto:
            message = "Flash failed: %s" % desc
        else:
            message = "Flash failed at %d baud: %s" % (baud, desc)
            if baud > 115200:
                message += " Try Auto or 115200 baud."
        ctx.emit("failed", stage="flash", message=message)
        return


# ---------------------------------------------------------------------------
# Runtime self test (no GUI, writes a JSON report file)
# ---------------------------------------------------------------------------

def run_selftest(report_path, project=None):
    checks = []

    def add(name, ok, detail=""):
        checks.append({"name": name, "ok": bool(ok), "detail": str(detail)[:400]})

    root = tool_root()
    add("tool_root", os.path.isdir(root), root)
    add("runtime_dir", os.path.isdir(runtime_dir()), runtime_dir())
    py = python_exe()
    add("bundled_python", os.path.isfile(runtime_path(bundled_python_relpath())), py)
    rc, out = run_hidden([py, "-c", "import sys, platformio, serial; print(sys.version.split()[0], platformio.__version__, serial.__version__)"],
                         env=clean_env(), timeout=120)
    add("bundled_python_imports", rc == 0 and len(out.strip().split()) >= 3, "rc=%s %s" % (rc, out.strip().splitlines()[-1] if out.strip() else ""))
    esp = esptool_script()
    add("esptool", bool(esp), esp or "missing")
    if esp:
        rc, out = run_hidden([py, "-X", "utf8", esp, "-h"], env=clean_env(), timeout=60)
        first = out.strip().splitlines()[0] if out.strip() else ""
        add("esptool_cli", rc == 0 and "esptool" in out.lower(), first)
        rc, out = run_hidden([py, "-X", "utf8", esp, "erase_flash", "-h"], env=clean_env(), timeout=60)
        add("esptool_erase_flash", rc == 0 and "erase_flash" in out, (out.strip().splitlines()[0] if out.strip() else ""))
    add("platform_espressif8266", os.path.isfile(runtime_path("pio-home", "platforms", "espressif8266", "platform.json")),
        runtime_path("pio-home", "platforms", "espressif8266"))
    add("framework_arduino", os.path.isdir(runtime_path("pio-home", "packages", "framework-arduinoespressif8266")), "")
    add("toolchain_xtensa", os.path.isdir(runtime_path("pio-home", "packages", "toolchain-xtensa")), "")
    add("mklittlefs", os.path.isdir(runtime_path("pio-home", "packages", "tool-mklittlefs")), "")
    add("host_platform_ok", host_platform_ok(), "")
    add("offline_libs", os.path.isfile(os.path.join(offline_libs_root(), "nodemcuv2", "integrity.dat")),
        os.path.join(offline_libs_root(), "nodemcuv2"))
    try:
        import serial
        add("pyserial_in_exe", True, getattr(serial, "__version__", "?"))
    except Exception as exc:
        add("pyserial_in_exe", False, str(exc))
    try:
        ports = list_ports()
        add("serial_ports", True, ", ".join("%s (%s)" % (p["device"], p["description"]) for p in ports) or "none")
    except Exception as exc:
        add("serial_ports", False, str(exc))

    target = project or os.path.join(os.path.dirname(root), "FAMHOTSPOT-GitHub")
    if is_project_dir(target):
        try:
            info = inspect_project(target)
            ok = info.get("env") and info.get("fs_offset") and info.get("flash_size")
            add("project_inspection", bool(ok), "kind=%s env=%s board=%s flash=%s mode=%s fs_offset=0x%06X fs_bin=%s upload_speed=%s" % (
                info.get("project_kind"), info.get("env"), info.get("board"), info.get("flash_size"), info.get("flash_mode"),
                info.get("fs_offset", 0), info.get("fs_bin"), info.get("upload_speed")))
        except Exception as exc:
            add("project_inspection", False, str(exc))
    add("arduino_compat_headers",
        os.path.isfile(runtime_path("arduino-compat", "StringSplitter.h"))
        and os.path.isfile(runtime_path("arduino-compat", "dhcpserver.h")),
        runtime_path("arduino-compat"))
    add("offline_build_expected_files", os.path.isdir(runtime_path("pio-home", "packages", "tool-mklittlefs")), "")

    report = {
        "app": APP_NAME,
        "version": APP_VERSION,
        "frozen": bool(getattr(sys, "frozen", False)),
        "tool_root": root,
        "platform": sys.platform,
        "python": sys.version,
        "ok": all(c["ok"] for c in checks),
        "checks": checks,
    }
    try:
        parent = os.path.dirname(os.path.abspath(report_path))
        if parent and not os.path.isdir(parent):
            os.makedirs(parent, exist_ok=True)
        with open(report_path, "w", encoding="utf-8") as fh:
            json.dump(report, fh, indent=2)
    except Exception:
        pass
    return 0 if report["ok"] else 1


# ---------------------------------------------------------------------------
# Serial ports and the GUI job context
# ---------------------------------------------------------------------------

USB_HINTS = ("CH340", "CH341", "CH343", "CH910", "CP210", "FTDI", "FT232", "USB-SERIAL", "USB SERIAL",
             "SILABS", "PL2303", "USB JTAG", "ESP8266", "ESP32")
USB_VIDS = ("VID:PID=1A86", "VID:PID=10C4", "VID:PID=0403", "VID:PID=067B", "VID:PID=303A")


def list_ports():
    """Serial ports sorted best-first: real USB-serial adapters, then others, system ports last."""
    result = []
    try:
        from serial.tools import list_ports as lp
        for port in lp.comports():
            desc = (port.description or "").strip()
            hwid = (port.hwid or "").upper()
            text = (desc + " " + hwid).upper()
            score = 0
            if any(k in text for k in USB_HINTS):
                score += 10
            if "USB VID:PID=" in hwid:
                score += 10
            if any(v in hwid for v in USB_VIDS):
                score += 5
            if "VID:PID=1A86:7523" in hwid or "VID:PID=10C4:EA60" in hwid:
                score += 5
            if "INTEL" in text or "AMT" in text or "PCI\\" in hwid:
                score -= 20
            if "BTHENUM" in hwid or "BLUETOOTH" in text or "BTHMODEM" in hwid:
                score -= 10
            if os.name != "nt" and re.match(r"^/dev/ttyS\d+$", port.device or "") and "USB" not in hwid:
                # Legacy built-in serial ports on Linux are never an ESP8266 board.
                score -= 20
            vid_pid = ""
            if getattr(port, "vid", None) is not None and getattr(port, "pid", None) is not None:
                vid_pid = "USB VID:PID=%04X:%04X" % (port.vid, port.pid)
            result.append({
                "device": port.device,
                "description": desc or port.device,
                "hwid": port.hwid or "",
                "vid_pid": vid_pid,
                "usb": score > 0,
                "system": score < 0,
                "score": score,
            })
    except Exception:
        pass
    result.sort(key=lambda r: (-r["score"], r["device"]))
    return result


def pick_port(ports):
    if not ports:
        return ""
    for port in ports:
        if port["score"] > 0:
            return port["device"]
    for port in ports:
        if port["score"] >= 0:
            return port["device"]
    return ports[0]["device"]


class ProcessJobContext:
    """Base job context used by the GUI worker thread (overridden methods push events)."""

    def __init__(self):
        self.cancel_event = threading.Event()

    def workdir(self):
        d = os.path.join(user_data_dir(), "session")
        try:
            os.makedirs(d, exist_ok=True)
        except OSError:
            d = os.path.expanduser("~")
        return d

    def run_command(self, cmd, cwd, on_line, label):
        return run_process(cmd, cwd, clean_env(), on_line, self.cancel_event)

    def reset_pulse(self, port, log):
        return reset_after_flash(port, log)
