"""ESP8266 Flasher - Tk GUI (English only).

Workflow:
  1. Select what to flash: a PlatformIO project folder or a .bin file.
  2. Select the serial port (auto-detected) and baud rate (Auto by default).
  3. Press FLASH. The bundled PlatformIO builds the project offline and the
     bundled esptool writes + verifies the images, then restarts the board.

The tool folder next to the exe carries runtime/ (Python, PlatformIO, ESP8266
platform/toolchain, esptool); nothing has to be installed on the PC.
"""

import json
import os
import queue
import re
import subprocess
import sys
import tempfile
import threading
import time
import traceback
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

import flasher_core as core

APP_NAME = "ESP8266 Flasher"
APP_VERSION = core.APP_VERSION

# Colours / fonts
THEMES = {
    "light": {
        "BG": "#eef2f7", "CARD": "#ffffff", "BORDER": "#dbe3ec",
        "ACCENT": "#2563eb", "ACCENT_DARK": "#1d4ed8", "ACCENT_SOFT": "#e0edff",
        "GREEN": "#16a34a", "GREEN_ACTIVE": "#17913f", "GREEN_OFF": "#9fd3b3",
        "RED": "#dc2626", "RED_ACTIVE": "#b91c1c",
        "GOOD": "#15803d", "BAD": "#b91c1c", "WARN": "#b45309",
        "TEXT": "#111827", "MUTED": "#64748b",
        "HEADER_BG": "#0f1b2d", "HEADER_FG": "#f8fafc", "HEADER_MUTED": "#a8bdd6",
        "HEADER_BTN_BG": "#1c2c44", "HEADER_BTN_ACTIVE": "#273a56",
        "ON_ACCENT": "#ffffff", "FLASH_DISABLED_FG": "#eef3fb",
        "INPUT_BG": "#f8fafc", "BTN_BG": "#eef1f5", "BTN_ACTIVE": "#e2e6ec",
        "TAB_BG": "#dde5ef", "TAB_ACTIVE": "#e8eef6", "TAB_FG": "#475569",
        "PROGRESS_TROUGH": "#e2e8f0", "SCROLL_BG": "#cbd5e1", "DISABLED_FG": "#a3adb8",
        "PILL_BLUE": "#e0edff", "PILL_OK": "#dafbe1", "PILL_BAD": "#ffebe9",
        "PILL_WARN": "#fff8c5", "PILL_NEUTRAL": "#eaeef2",
        "HELP_WARN_BG": "#fff8c5", "HELP_WARN_FG": "#7d4e00",
        "HELP_OK_BG": "#dafbe1", "HELP_OK_FG": "#116329",
        "HELP_BAD_BG": "#ffebe9", "HELP_BAD_FG": "#a40e26",
        "LOG_BG": "#0b1220", "LOG_FG": "#d7e2f0", "LOG_DIM": "#8b9bb0",
        "LOG_BTN_BG": "#1c2940", "LOG_BTN_FG": "#d7e2f0", "LOG_BTN_ACTIVE": "#2b3d5c",
        "LOG_PATH_FG": "#7d91aa", "LOG_SEL_BG": "#264f78",
        "LOG_ERR": "#ff7b72", "LOG_WARN": "#e3b341", "LOG_OK": "#3fb950",
    },
    "dark": {
        "BG": "#0d1421", "CARD": "#151f2e", "BORDER": "#26344a",
        "ACCENT": "#4c8dff", "ACCENT_DARK": "#3b78e7", "ACCENT_SOFT": "#1d3254",
        "GREEN": "#1f9d55", "GREEN_ACTIVE": "#188447", "GREEN_OFF": "#2b5a42",
        "RED": "#e5484d", "RED_ACTIVE": "#c93a3f",
        "GOOD": "#4ade80", "BAD": "#f87171", "WARN": "#fbbf24",
        "TEXT": "#e6edf5", "MUTED": "#8fa3bd",
        "HEADER_BG": "#0a101b", "HEADER_FG": "#f8fafc", "HEADER_MUTED": "#8fa3bd",
        "HEADER_BTN_BG": "#16243a", "HEADER_BTN_ACTIVE": "#22344f",
        "ON_ACCENT": "#ffffff", "FLASH_DISABLED_FG": "#8fb3a1",
        "INPUT_BG": "#0f1928", "BTN_BG": "#1e2c40", "BTN_ACTIVE": "#2a3c56",
        "TAB_BG": "#162233", "TAB_ACTIVE": "#1e2c40", "TAB_FG": "#8fa3bd",
        "PROGRESS_TROUGH": "#243247", "SCROLL_BG": "#33445e", "DISABLED_FG": "#5b6f8a",
        "PILL_BLUE": "#1d3254", "PILL_OK": "#123524", "PILL_BAD": "#3b1c1e",
        "PILL_WARN": "#3a2c12", "PILL_NEUTRAL": "#223047",
        "HELP_WARN_BG": "#3a2c12", "HELP_WARN_FG": "#fbd38d",
        "HELP_OK_BG": "#123524", "HELP_OK_FG": "#86efac",
        "HELP_BAD_BG": "#3b1c1e", "HELP_BAD_FG": "#fca5a5",
        "LOG_BG": "#080e18", "LOG_FG": "#d7e2f0", "LOG_DIM": "#7f93ad",
        "LOG_BTN_BG": "#162233", "LOG_BTN_FG": "#d7e2f0", "LOG_BTN_ACTIVE": "#24344c",
        "LOG_PATH_FG": "#7d91aa", "LOG_SEL_BG": "#2a4a7a",
        "LOG_ERR": "#ff7b72", "LOG_WARN": "#e3b341", "LOG_OK": "#3fb950",
    },
}
if os.name == "nt":
    FONT = "Segoe UI"
    MONO = ("Consolas", 9)
else:
    FONT = "DejaVu Sans"
    MONO = ("DejaVu Sans Mono", 9)
THEME_NAME = "light"


def _load_theme(name):
    """Copy the palette tokens of the chosen theme into module globals."""
    global THEME_NAME
    THEME_NAME = name if name in THEMES else "light"
    merged = dict(THEMES["light"])
    merged.update(THEMES[THEME_NAME])
    globals().update(merged)
    return THEME_NAME


def _remap_color(old, target_name):
    """Translate a colour from either palette to the same token in the target palette."""
    if not old:
        return old
    old_l = str(old).strip().lower()
    target = THEMES.get(target_name, THEMES["light"])
    for theme_name in ("light", "dark"):
        for key, val in THEMES[theme_name].items():
            if str(val).lower() == old_l:
                return target.get(key, old)
    return old


_load_theme("light")

FLASH_HELP_CONNECT = (
    "The board did not answer. Hold the FLASH (GPIO0) button, press RST once while holding it, "
    "then click Retry and release FLASH when the upload starts."
)
FLASH_HELP_PORT = (
    "The serial port could not be opened. Close any serial monitor using the port, replug the USB cable, "
    "then click Retry."
)
WIPE_NOTE = (
    "Filesystem will be overwritten: settings, vouchers and pages on the board will be replaced. "
    "Back up first via /admin/api/backup if the firmware provides it."
)


def resource_dir():
    if getattr(sys, "frozen", False):
        return getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(sys.executable)))
    return os.path.dirname(os.path.abspath(__file__))


def settings_path():
    return os.path.join(core.tool_root(), "settings.json")


def user_settings_path():
    """Fallback settings file when the tool folder is read-only (e.g. installed in /opt)."""
    if os.name == "nt":
        base = os.environ.get("APPDATA") or os.path.expanduser("~")
        return os.path.join(base, "ESP8266-Flasher", "settings.json")
    base = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.path.expanduser("~"), ".config")
    return os.path.join(base, "esp8266-flasher", "settings.json")


def load_settings():
    defaults = {"mode": "folder", "last_folder": "", "last_bin_dir": "", "last_port": "", "last_baud": "Auto", "theme": "light"}
    data = None
    for path in (settings_path(), user_settings_path()):
        try:
            with open(path, "r", encoding="utf-8") as fh:
                data = json.load(fh)
            if isinstance(data, dict):
                break
        except Exception:
            data = None
    if isinstance(data, dict):
        for key, val in data.items():
            if key in defaults and isinstance(val, (str, int, float)):
                defaults[key] = val
    if defaults["mode"] not in ("folder", "bin"):
        defaults["mode"] = "folder"
    if defaults["last_baud"] not in core.BAUD_CHOICES:
        defaults["last_baud"] = "Auto"
    if defaults["theme"] not in THEMES:
        defaults["theme"] = "light"
    return defaults


def human_size(num):
    try:
        num = int(num)
    except (TypeError, ValueError):
        return str(num)
    return format(num, ",") + " bytes"


class GuiJobContext(core.ProcessJobContext):
    """Job context for the GUI worker thread: everything goes through the queue."""

    def __init__(self, q):
        super().__init__()
        self.q = q

    def log(self, text, tag=None):
        self.q.put(("log", text, tag))

    def emit(self, kind, **data):
        self.q.put(("event", kind, data))

    def ask_retry(self, kind, detail="", port=""):
        req = {"kind": kind, "detail": detail, "port": port, "reply": None, "event": threading.Event()}
        self.q.put(("ask_retry", req))
        while not req["event"].wait(0.1):
            if self.cancel_event.is_set():
                return False
        return bool(req["reply"]) and not self.cancel_event.is_set()


class FlasherApp(tk.Tk):
    def __init__(self, preset_path=None):
        super().__init__()
        self.title("%s %s" % (APP_NAME, APP_VERSION))
        self.configure(bg=BG)
        self.minsize(760, 520)
        self._center(900, 700)
        self._set_window_icon()

        self.settings = load_settings()
        self.q = queue.Queue()
        self.ctx = None
        self.worker = None
        self.busy = False
        self._active_port = ""

        self.device = {}
        self.device_port = ""
        self.ports = []
        self._port_display = []

        self.mode = tk.StringVar(value="folder")
        self.source_path = tk.StringVar(value="")
        self.port_var = tk.StringVar(value="")
        self.baud_var = tk.StringVar(value=self.settings.get("last_baud", "Auto"))
        self.env_var = tk.StringVar(value="")
        self.fw_on_var = tk.BooleanVar(value=True)
        self.fs_on_var = tk.BooleanVar(value=True)
        self.fw_addr_var = tk.StringVar(value="0x000000")
        self.fs_addr_var = tk.StringVar(value="0x300000")

        self.project = None
        self.info = None
        self.envs = []
        self.fw_bin = None
        self.fs_bin = None
        self.built_entries = []

        self.env_combo = None
        self.full_btn = None
        self.fw_toggle = None
        self.fs_toggle = None
        self.fw_addr_combo = None
        self.fs_addr_combo = None
        self.fw_choose_btn = None
        self.fw_clear_btn = None
        self.fs_choose_btn = None
        self.fs_clear_btn = None
        self.bin_plan_label = None
        self.choice_desc = None

        self.log_file = None
        self.log_path = ""
        self._log_lines = []
        self._help = None
        self._busy_mode = "flash"
        self._in_pump = False
        self._rebuilding = False
        self.theme_name = _load_theme(self.settings.get("theme", "light"))
        self._badge_state = ("Ready", ACCENT, ACCENT_SOFT)

        self._build_style()
        self._build_ui()
        self._open_log_file()
        self._append_log("ESP8266 Flasher %s" % APP_VERSION, "dim")
        self._append_log("Runtime: %s" % core.python_exe(), "dim")
        self._append_log("PlatformIO home: %s" % core.pio_home(), "dim")
        self._append_log("", None)

        self.fw_addr_var.trace_add("write", self._on_addr_write)
        self.fs_addr_var.trace_add("write", self._on_addr_write)
        self._update_mode_buttons()
        self._refresh_ports(initial=True)
        self._render_options()
        self._update_warnings()
        self._validate()
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self.report_callback_exception = self._tk_exception
        self.after(50, self._pump)
        if preset_path:
            self.after(120, lambda: self._apply_preset(preset_path))

    # -- window helpers ---------------------------------------------------
    def _set_window_icon(self):
        try:
            if os.name == "nt":
                self.iconbitmap(default=os.path.join(resource_dir(), "icon.ico"))
            else:
                png = os.path.join(resource_dir(), "icon.png")
                if os.path.isfile(png):
                    self._icon_img = tk.PhotoImage(file=png)
                    self.iconphoto(True, self._icon_img)
        except Exception:
            pass

    def _center(self, width, height):
        try:
            sw = self.winfo_screenwidth()
            sh = self.winfo_screenheight()
            w = min(width, sw - 24)
            h = min(height, sh - 70)
            w = max(760, w)
            h = max(520, h)
            x = max(0, (sw - w) // 2)
            y = max(0, (sh - h) // 3)
            self.geometry("%dx%d+%d+%d" % (w, h, x, y))
        except Exception:
            self.geometry("%dx%d" % (width, height))

    def _build_style(self):
        style = ttk.Style(self)
        try:
            style.theme_use("clam")
        except Exception:
            pass
        style.configure(".", font=(FONT, 9), background=BG, foreground=TEXT)
        style.configure("TNotebook", background=BG, borderwidth=0, tabmargins=(0, 0, 0, 0))
        style.configure("TNotebook.Tab", font=(FONT, 9, "bold"), padding=(16, 5), background=TAB_BG,
                        foreground=TAB_FG, borderwidth=0)
        style.map("TNotebook.Tab",
                  background=[("selected", CARD), ("active", TAB_ACTIVE)],
                  foreground=[("selected", ACCENT), ("active", TEXT)])
        style.configure("TCombobox", padding=3, arrowsize=13, fieldbackground=INPUT_BG, background=BTN_BG,
                        bordercolor=BORDER, lightcolor=BORDER, darkcolor=BORDER, arrowcolor=MUTED)
        style.map("TCombobox",
                  fieldbackground=[("readonly", INPUT_BG), ("disabled", BG)],
                  foreground=[("readonly", TEXT), ("disabled", DISABLED_FG)],
                  selectbackground=[("readonly", INPUT_BG)],
                  selectforeground=[("readonly", TEXT)],
                  bordercolor=[("focus", ACCENT)])
        style.configure("Horizontal.TProgressbar", troughcolor=PROGRESS_TROUGH, background=ACCENT,
                        bordercolor=PROGRESS_TROUGH, lightcolor=ACCENT, darkcolor=ACCENT, thickness=16)
        style.configure("Vertical.TScrollbar", background=SCROLL_BG, troughcolor=BG, bordercolor=BG,
                        arrowcolor=MUTED, lightcolor=SCROLL_BG, darkcolor=SCROLL_BG)
        # Tk's own file dialog (used on Linux/X11) draws its file list with
        # canvas background/foreground taken from the Treeview style and its
        # selection from TEntry. Without these, a dark app theme leaves white
        # text on a white file list (clam's default Treeview background).
        style.configure("Treeview", background=INPUT_BG, fieldbackground=INPUT_BG, foreground=TEXT,
                        bordercolor=BORDER, lightcolor=BORDER, darkcolor=BORDER)
        style.map("Treeview",
                  background=[("selected", ACCENT)],
                  foreground=[("selected", ON_ACCENT)])
        style.configure("TEntry", fieldbackground=INPUT_BG, foreground=TEXT, insertcolor=TEXT,
                        selectbackground=ACCENT, selectforeground=ON_ACCENT,
                        bordercolor=BORDER, lightcolor=BORDER, darkcolor=BORDER)
        style.map("TEntry",
                  fieldbackground=[("readonly", INPUT_BG), ("disabled", BG)],
                  foreground=[("disabled", DISABLED_FG)],
                  selectbackground=[("readonly", ACCENT)],
                  selectforeground=[("readonly", ON_ACCENT)])

    def _card(self, parent):
        return tk.Frame(parent, bg=CARD, highlightbackground=BORDER, highlightthickness=1)

    def _flat_btn(self, parent, text, command, bold=False, padx=12, pady=5, size=10, bg=None):
        return tk.Button(parent, text=text, command=command, font=(FONT, size, "bold" if bold else "normal"),
                         bg=bg or BTN_BG, fg=TEXT, relief="flat", bd=0, highlightthickness=0, padx=padx, pady=pady,
                         cursor="hand2", activebackground=BTN_ACTIVE, activeforeground=TEXT,
                         disabledforeground=DISABLED_FG)

    def _step_chip(self, parent, number, title):
        chip = tk.Label(parent, text=number, font=(FONT, 8, "bold"), bg=ACCENT, fg=ON_ACCENT, width=2, pady=2)
        chip.pack(side="left")
        tk.Label(parent, text=title, font=(FONT, 10, "bold"), bg=CARD, fg=TEXT).pack(side="left", padx=(8, 0))

    def _theme_button_text(self):
        return "\u2600  Light" if self.theme_name == "dark" else "\u263e  Dark"

    # -- UI ---------------------------------------------------------------
    def _build_ui(self):
        header = tk.Frame(self, bg=HEADER_BG)
        header.pack(fill="x")
        hpad = tk.Frame(header, bg=HEADER_BG)
        hpad.pack(fill="x", padx=18, pady=(7, 6))
        hrow = tk.Frame(hpad, bg=HEADER_BG)
        hrow.pack(fill="x")
        tk.Label(hrow, text="ESP8266 Flasher", font=(FONT, 15, "bold"), bg=HEADER_BG, fg=HEADER_FG).pack(side="left")
        tk.Label(hrow, text="v%s" % APP_VERSION, font=(FONT, 8), bg=HEADER_BG, fg=HEADER_MUTED).pack(side="left", anchor="s", padx=(8, 0), pady=(0, 3))
        self.badge = tk.Label(hrow, text="Ready", font=(FONT, 8, "bold"), bg=ACCENT_SOFT, fg=ACCENT, padx=12, pady=3)
        self.badge.pack(side="right")
        self.theme_btn = tk.Button(hrow, text=self._theme_button_text(), command=self._toggle_theme,
                                   font=(FONT, 8, "bold"), bg=HEADER_BTN_BG, fg=HEADER_FG,
                                   activebackground=HEADER_BTN_ACTIVE, activeforeground=ON_ACCENT,
                                   relief="flat", bd=0, highlightthickness=0, padx=10, pady=3, cursor="hand2")
        self.theme_btn.pack(side="right", padx=(0, 8))
        self.status_line = tk.Label(hpad, text="Select a project folder or a .bin file, choose the port, then press FLASH.",
                                    font=(FONT, 9), bg=HEADER_BG, fg=HEADER_MUTED, anchor="w")
        self.status_line.pack(fill="x", pady=(3, 0))

        self.nb = ttk.Notebook(self)
        self.nb.pack(fill="both", expand=True, padx=14, pady=(6, 8))
        self.tab_flash = tk.Frame(self.nb, bg=BG)
        self.tab_log = tk.Frame(self.nb, bg=LOG_BG)
        self.nb.add(self.tab_flash, text="Flash")
        self.nb.add(self.tab_log, text="Log")

        # Flash tab: sections 1-3 scroll if the screen is small, section 4 (FLASH) stays pinned at the bottom
        outer = tk.Frame(self.tab_flash, bg=BG)
        self.flash_canvas = tk.Canvas(outer, bg=BG, highlightthickness=0, bd=0)
        vsb = ttk.Scrollbar(outer, orient="vertical", command=self.flash_canvas.yview)
        self.flash_canvas.configure(yscrollcommand=vsb.set)
        vsb.pack(side="right", fill="y")
        self.flash_canvas.pack(side="left", fill="both", expand=True)
        self.flash_inner = tk.Frame(self.flash_canvas, bg=BG)
        self._canvas_window = self.flash_canvas.create_window((0, 0), window=self.flash_inner, anchor="nw")
        self.flash_inner.bind("<Configure>", lambda e: self.flash_canvas.configure(scrollregion=self.flash_canvas.bbox("all")))
        self.flash_canvas.bind("<Configure>", lambda e: self.flash_canvas.itemconfigure(self._canvas_window, width=e.width))
        self.bind_all("<MouseWheel>", self._on_mousewheel)
        # X11 / Linux sends buttons 4 and 5 for wheel up/down instead of <MouseWheel>.
        self.bind_all("<Button-4>", self._on_mousewheel)
        self.bind_all("<Button-5>", self._on_mousewheel)

        self._build_flash_tab()
        outer.pack(side="top", fill="both", expand=True)
        self._build_log_tab()
        self.nb.bind("<<NotebookTabChanged>>", self._on_tab_changed)

    def _on_tab_changed(self, event=None):
        try:
            if self.nb.index(self.nb.select()) == 0:
                self.flash_canvas.yview_moveto(0.0)
        except Exception:
            pass

    def _on_mousewheel(self, event):
        try:
            if self.nb.index(self.nb.select()) != 0:
                return
            widget = self.winfo_containing(event.x_root, event.y_root)
            if widget is not None and str(widget).startswith(str(self.flash_canvas)):
                if getattr(event, "num", None) == 4:
                    steps = -1
                elif getattr(event, "num", None) == 5:
                    steps = 1
                else:
                    delta = getattr(event, "delta", 0) or 0
                    steps = int(-delta / 120) if abs(delta) >= 120 else (-1 if delta > 0 else 1)
                self.flash_canvas.yview_scroll(steps, "units")
        except Exception:
            pass

    def _build_flash_tab(self):
        inner = self.flash_inner

        # ---- 1 Source ---------------------------------------------------
        c1 = self._card(inner)
        c1.pack(fill="x", padx=14, pady=(5, 0))
        head = tk.Frame(c1, bg=CARD)
        head.pack(fill="x", padx=12, pady=(5, 0))
        self._step_chip(head, "1", "Select what to flash")
        self.mode_hint = tk.Label(head, text="", font=(FONT, 8), bg=CARD, fg=MUTED)
        self.mode_hint.pack(side="right")
        row = tk.Frame(c1, bg=CARD)
        row.pack(fill="x", padx=12, pady=(3, 0))
        self.folder_btn = self._flat_btn(row, "Select Project Folder", self._select_folder, bold=True, size=9, padx=12, pady=4)
        self.folder_btn.pack(side="left")
        self.deselect_folder_btn = self._flat_btn(row, "Deselect Folder", self._deselect_folder, bold=True, size=9,
                                                  padx=10, pady=4)
        self.deselect_folder_btn.pack(side="left", padx=(6, 0))
        self.path_entry = tk.Entry(row, textvariable=self.source_path, font=(FONT, 9), relief="solid", bd=1,
                                   highlightthickness=0, state="readonly", readonlybackground=INPUT_BG, fg=TEXT)
        self.path_entry.pack(side="left", fill="x", expand=True, padx=(8, 0), ipady=4)

        binrow = tk.Frame(c1, bg=CARD)
        binrow.pack(fill="x", padx=12, pady=(4, 0))
        tk.Label(binrow, text="Single BIN files:", bg=CARD, fg=MUTED, font=(FONT, 8)).pack(side="left", padx=(0, 6))
        self.bin_btn = self._flat_btn(binrow, "Select BIN File", self._select_bin, bold=True, size=9, padx=10, pady=4)
        self.bin_btn.pack(side="left")
        self.fw_top_btn = self._flat_btn(binrow, "Firmware.bin...", lambda: self._choose_bin_slot(False),
                                         bold=True, size=9, padx=10, pady=4)
        self.fw_top_btn.pack(side="left", padx=(6, 0))
        self.fs_top_btn = self._flat_btn(binrow, "LittleFS/SPIFFS.bin...", lambda: self._choose_bin_slot(True),
                                         bold=True, size=9, padx=10, pady=4)
        self.fs_top_btn.pack(side="left", padx=(6, 0))
        self.bin_mode_note = tk.Label(binrow, text="", bg=CARD, fg=MUTED, font=(FONT, 8))
        self.bin_mode_note.pack(side="left", padx=(8, 0))

        self.info_label = tk.Label(c1, text="No source selected. Choose a project folder (PlatformIO or Arduino sketch) or a .bin file.",
                                   bg=CARD, fg=MUTED, font=(FONT, 9), anchor="w", justify="left", wraplength=700)
        self.info_label.pack(fill="x", padx=12, pady=(3, 5))

        # ---- 2 Connection ----------------------------------------------
        c2 = self._card(inner)
        c2.pack(fill="x", padx=14, pady=(5, 0))
        head2 = tk.Frame(c2, bg=CARD)
        head2.pack(fill="x", padx=12, pady=(5, 0))
        self._step_chip(head2, "2", "Connection")
        drow = tk.Frame(c2, bg=CARD)
        drow.pack(fill="x", padx=12, pady=(3, 0))
        tk.Label(drow, text="Port", bg=CARD, fg=MUTED, font=(FONT, 9)).pack(side="left", padx=(0, 6))
        self.port_combo = ttk.Combobox(drow, textvariable=self.port_var, state="readonly", font=(FONT, 9), width=35)
        self.port_combo.pack(side="left")
        self.port_combo.bind("<<ComboboxSelected>>", self._on_port_changed)
        self.refresh_btn = self._flat_btn(drow, "Refresh", self._refresh_ports, bold=True, size=9, padx=9, pady=4)
        self.refresh_btn.pack(side="left", padx=(6, 0))
        tk.Label(drow, text="Baud", bg=CARD, fg=MUTED, font=(FONT, 9)).pack(side="left", padx=(12, 6))
        self.baud_combo = ttk.Combobox(drow, textvariable=self.baud_var, state="readonly", values=core.BAUD_CHOICES,
                                       font=(FONT, 9), width=7)
        self.baud_combo.pack(side="left")
        self.baud_combo.bind("<<ComboboxSelected>>", self._on_baud_changed)
        self.detect_btn = self._flat_btn(drow, "Detect Device", self._detect_clicked, bold=True, size=9, padx=9, pady=4)
        self.detect_btn.pack(side="left", padx=(6, 0))
        self.hw_label = tk.Label(c2, text="", bg=CARD, fg=MUTED, font=(FONT, 9), anchor="w", justify="left", wraplength=700)
        self.hw_label.pack(fill="x", padx=12, pady=(3, 5))

        # ---- 3 Flash options -------------------------------------------
        c3 = self._card(inner)
        c3.pack(fill="x", padx=14, pady=(5, 6))
        head3 = tk.Frame(c3, bg=CARD)
        head3.pack(fill="x", padx=12, pady=(5, 0))
        self._step_chip(head3, "3", "Flash options")
        self.options_frame = tk.Frame(c3, bg=CARD)
        self.options_frame.pack(fill="x", padx=12, pady=(3, 0))
        self.warn_label = tk.Label(c3, text="", bg=CARD, fg=WARN, font=(FONT, 9, "bold"), anchor="w", justify="left", wraplength=700)
        self.warn_label.pack(fill="x", padx=12, pady=(2, 5))

        # ---- 4 Flash + progress (pinned below the scroll area, always visible)
        c4 = self._card(self.tab_flash)
        c4.pack(side="bottom", fill="x", padx=14, pady=(4, 8))
        top = tk.Frame(c4, bg=CARD)
        top.pack(fill="x", padx=12, pady=(7, 0))
        self.flash_btn = tk.Button(top, text="FLASH", command=self._start_flash, font=(FONT, 12, "bold"),
                                   bg=GREEN_OFF, fg=ON_ACCENT, activebackground=GREEN_ACTIVE, activeforeground=ON_ACCENT,
                                   disabledforeground=FLASH_DISABLED_FG, relief="flat", bd=0, highlightthickness=0,
                                   padx=34, pady=9, cursor="hand2", state="disabled")
        self.flash_btn.pack(side="left")
        self.erase_btn = tk.Button(top, text="ERASE FLASH", command=self._start_erase, font=(FONT, 10, "bold"),
                                   bg=BTN_BG, fg=RED, activebackground=BTN_ACTIVE, activeforeground=RED_ACTIVE,
                                   disabledforeground=DISABLED_FG, relief="flat", bd=0, highlightthickness=0,
                                   padx=16, pady=9, cursor="hand2", state="disabled")
        self.erase_btn.pack(side="left", padx=(8, 0))
        right = tk.Frame(top, bg=CARD)
        right.pack(side="left", fill="x", expand=True, padx=(14, 0))
        prog_row = tk.Frame(right, bg=CARD)
        prog_row.pack(fill="x")
        self.progress = ttk.Progressbar(prog_row, mode="determinate", maximum=100.0, value=0)
        self.progress.pack(side="left", fill="x", expand=True)
        self.percent_label = tk.Label(prog_row, text="", bg=CARD, fg=ACCENT, font=(FONT, 10, "bold"), width=5, anchor="e")
        self.percent_label.pack(side="left", padx=(8, 0))
        self.stage_label = tk.Label(right, text="Idle - nothing flashed yet.", bg=CARD, fg=TEXT, font=(FONT, 9),
                                    anchor="w", justify="left", wraplength=560)
        self.stage_label.pack(fill="x", pady=(4, 0))
        self.help_banner = tk.Label(c4, text="", bg=HELP_WARN_BG, fg=HELP_WARN_FG, font=(FONT, 9, "bold"),
                                    anchor="w", justify="left", wraplength=700, padx=10, pady=7)
        self.hint_label = tk.Label(c4, text="", bg=CARD, fg=MUTED, font=(FONT, 8), anchor="w",
                                   justify="left", wraplength=700)
        self.hint_label.pack(fill="x", padx=12, pady=(3, 5))

    def _build_log_tab(self):
        bar = tk.Frame(self.tab_log, bg=LOG_BG)
        bar.pack(fill="x", padx=10, pady=(8, 2))
        for text, cmd in (("Copy Log", self._copy_log), ("Clear Log", self._clear_log), ("Open Log Folder", self._open_log_folder)):
            tk.Button(bar, text=text, command=cmd, font=(FONT, 8, "bold"), bg=LOG_BTN_BG, fg=LOG_BTN_FG, relief="flat", bd=0,
                      highlightthickness=0, padx=10, pady=4, cursor="hand2", activebackground=LOG_BTN_ACTIVE,
                      activeforeground=ON_ACCENT).pack(side="left", padx=(0, 6))
        self.log_path_label = tk.Label(self.tab_log, text="", bg=LOG_BG, fg=LOG_PATH_FG, font=(FONT, 8), anchor="w",
                                       justify="left", wraplength=760)
        self.log_path_label.pack(fill="x", padx=12, pady=(0, 5))

        body = tk.Frame(self.tab_log, bg=LOG_BG)
        body.pack(fill="both", expand=True, padx=10, pady=(0, 10))
        sb = tk.Scrollbar(body, orient="vertical", command=self._log_yview, bg=LOG_BTN_BG, troughcolor=LOG_BG,
                          activebackground=LOG_BTN_ACTIVE, bd=0, relief="flat", highlightthickness=0, width=10)
        sb.pack(side="right", fill="y")
        self.log_text = tk.Text(body, font=MONO, bg=LOG_BG, fg=LOG_FG, insertbackground=LOG_FG,
                                selectbackground=LOG_SEL_BG, relief="flat", bd=0, highlightthickness=0, wrap="word",
                                padx=10, pady=8, height=8, yscrollcommand=sb.set)
        self.log_text.pack(side="left", fill="both", expand=True)
        sb.config(command=self.log_text.yview)
        self.log_text.tag_configure("err", foreground=LOG_ERR)
        self.log_text.tag_configure("warn", foreground=LOG_WARN)
        self.log_text.tag_configure("ok", foreground=LOG_OK)
        self.log_text.tag_configure("dim", foreground=LOG_DIM)
        self.log_text.configure(state="disabled")

    def _log_yview(self, *args):
        # Keep the log pinned to the newest line when the user has not scrolled up.
        try:
            top, bottom = self.log_text.yview()
            self.log_text.yview(*args)
        except Exception:
            pass

    # -- logging ----------------------------------------------------------
    def _open_log_file(self):
        try:
            stamp = time.strftime("%Y%m%d-%H%M%S")
            self.log_path = os.path.join(core.log_dir(), "flash-%s.log" % stamp)
            self.log_file = open(self.log_path, "a", encoding="utf-8")
            self.log_path_label.configure(text="Log file: %s" % self.log_path)
            self._append_log("Session log file: %s" % self.log_path, "dim")
        except Exception:
            self.log_file = None
            self.log_path = ""
            self.log_path_label.configure(text="Log file: (not available)")

    def _append_log(self, text, tag=None):
        text = "" if text is None else str(text)
        self._log_lines.append((text, tag))
        self.log_text.configure(state="normal")
        self.log_text.insert("end", text + "\n", tag or ())
        self.log_text.see("end")
        self.log_text.configure(state="disabled")
        if self.log_file is not None:
            try:
                self.log_file.write(text + "\n")
                self.log_file.flush()
            except Exception:
                pass

    def _copy_log(self):
        try:
            self.clipboard_clear()
            self.clipboard_append(self.log_text.get("1.0", "end-1c"))
            self.status_line.configure(text="Log copied to the clipboard.")
            self.badge.configure(text="Copied", fg=ACCENT, bg=PILL_BLUE)
            self._badge_state = ("Copied", ACCENT, PILL_BLUE)
            self.after(1500, lambda: self._restore_badge_after_copy())
        except Exception as exc:
            self.status_line.configure(text="Could not copy the log: %s" % exc)

    def _restore_badge_after_copy(self):
        if not self.busy and self.badge.cget("text") == "Copied":
            self.badge.configure(text="Ready", fg=ACCENT, bg=PILL_BLUE)
            self._badge_state = ("Ready", ACCENT, PILL_BLUE)

    def _clear_log(self):
        self._log_lines = []
        self.log_text.configure(state="normal")
        self.log_text.delete("1.0", "end")
        self.log_text.configure(state="disabled")

    def _open_log_folder(self):
        try:
            folder = core.log_dir()
            if os.name == "nt":
                os.startfile(folder)
            else:  # pragma: no cover
                opener = "open" if sys.platform == "darwin" else "xdg-open"
                try:
                    subprocess.Popen([opener, folder], stdin=subprocess.DEVNULL,
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    self.status_line.configure(text="Opened log folder: %s" % folder)
                except Exception:
                    self.status_line.configure(text="Log folder: %s" % folder)
        except Exception as exc:
            self.status_line.configure(text="Could not open the log folder: %s" % exc)

    def _tk_exception(self, exc, val, tb):
        text = "".join(traceback.format_exception(exc, val, tb))
        try:
            self._append_log(text, "err")
            self.nb.select(self.tab_log)
            self.status_line.configure(text="Internal error - see the Log tab.")
        except Exception:
            pass
        try:
            if self.log_file is not None:
                self.log_file.write(text + "\n")
                self.log_file.flush()
        except Exception:
            pass

    # -- theme (light / dark) ---------------------------------------------
    def _toggle_theme(self):
        if getattr(self, "_rebuilding", False):
            return
        new_name = "dark" if self.theme_name == "light" else "light"
        self.theme_name = _load_theme(new_name)
        self.settings["theme"] = self.theme_name
        self._save_settings()
        self._rebuild_ui()
        self._append_log("Theme switched to %s." % self.theme_name, "dim")

    def _remap(self, color):
        return _remap_color(color, self.theme_name)

    def _rebuild_ui(self):
        """Recreate all widgets with the current palette, keeping the visible state."""
        self._rebuilding = True
        try:
            tab_idx = 0
            try:
                tab_idx = self.nb.index(self.nb.select())
            except Exception:
                pass
            stage_text = self.stage_label.cget("text")
            stage_fg = self._remap(self.stage_label.cget("fg"))
            status_text = self.status_line.cget("text")
            percent_text = self.percent_label.cget("text")
            hint_text = self.hint_label.cget("text")
            hint_fg = self._remap(self.hint_label.cget("fg"))
            info_text = self.info_label.cget("text")
            info_fg = self._remap(self.info_label.cget("fg"))
            p_mode = str(self.progress.cget("mode"))
            p_val = float(self.progress.cget("value"))
            log_label = self.log_path_label.cget("text")
            badge = (self.badge.cget("text"), self._remap(self.badge.cget("fg")), self._remap(self.badge.cget("bg")))
            help_state = self._help
            saved_lines = list(self._log_lines)
            busy = self.busy

            for child in self.winfo_children():
                child.destroy()
            self.configure(bg=BG)
            self.env_combo = None
            self.full_btn = None
            self.fw_toggle = None
            self.fs_toggle = None
            self.fw_addr_combo = None
            self.fs_addr_combo = None
            self.fw_choose_btn = None
            self.fw_clear_btn = None
            self.fs_choose_btn = None
            self.fs_clear_btn = None
            self.bin_plan_label = None
            self.choice_desc = None
            self._build_style()
            self._build_ui()

            # restore the log text without touching the log file
            self.log_text.configure(state="normal")
            self.log_text.delete("1.0", "end")
            for text, tag in saved_lines:
                self.log_text.insert("end", text + "\n", tag or ())
            self.log_text.see("end")
            self.log_text.configure(state="disabled")
            self.log_path_label.configure(text=log_label)
            try:
                self.nb.select(tab_idx)
            except Exception:
                pass
            self.badge.configure(text=badge[0], fg=badge[1], bg=badge[2])
            self._badge_state = badge
            self.stage_label.configure(text=stage_text, fg=stage_fg)
            self.status_line.configure(text=status_text)
            self.percent_label.configure(text=percent_text)
            self.hint_label.configure(text=hint_text, fg=hint_fg)
            self.info_label.configure(text=info_text, fg=info_fg)
            self._update_mode_buttons()
            self._render_options()
            self._update_warnings()
            self._update_hw_label()
            if p_mode == "indeterminate":
                self.progress.configure(mode="indeterminate", value=p_val)
                try:
                    self.progress.start(14)
                except Exception:
                    pass
            else:
                self.progress.configure(mode="determinate", value=p_val)
            self._set_busy(busy, self._busy_mode)
            if help_state:
                self._show_help(help_state[0], help_state[1])
            self.update_idletasks()
        finally:
            self._rebuilding = False

    # -- output helpers ---------------------------------------------------
    def _set_badge(self, text, fg, bg):
        self._badge_state = (text, fg, bg)
        try:
            self.badge.configure(text=text, fg=fg, bg=bg)
        except Exception:
            pass

    def _show_help(self, text, tone="warn"):
        self._help = (text, tone) if text else None
        if text:
            if tone == "good":
                self.help_banner.configure(text=text, bg=HELP_OK_BG, fg=HELP_OK_FG)
            elif tone == "bad":
                self.help_banner.configure(text=text, bg=HELP_BAD_BG, fg=HELP_BAD_FG)
            else:
                self.help_banner.configure(text=text, bg=HELP_WARN_BG, fg=HELP_WARN_FG)
            self.help_banner.pack(fill="x", padx=12, pady=(8, 0), after=self.flash_btn.master)
        else:
            try:
                self.help_banner.pack_forget()
            except tk.TclError:
                pass

    def _set_stage_text(self, text, fg=TEXT):
        self.stage_label.configure(text=text, fg=fg)
        self.status_line.configure(text=text)

    def _progress_indeterminate(self, text=None):
        if str(self.progress.cget("mode")) != "indeterminate":
            self.progress.stop()
            self.progress.configure(mode="indeterminate")
            try:
                self.progress.start(14)
            except Exception:
                pass
        self.percent_label.configure(text="")
        if text:
            self._set_stage_text(text, ACCENT)

    def _progress_determinate(self, value=None, text=None, pct_text=None):
        if str(self.progress.cget("mode")) != "determinate":
            self.progress.stop()
            self.progress.configure(mode="determinate")
        if value is not None:
            value = max(0.0, min(100.0, float(value)))
            self.progress.configure(value=value)
        if pct_text is not None:
            self.percent_label.configure(text=pct_text)
        if text is not None:
            self.stage_label.configure(text=text)

    def _progress_reset(self):
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="")
        self.stage_label.configure(text="Idle - nothing flashed yet.", fg=TEXT)

    # -- source selection -------------------------------------------------
    def _apply_preset(self, path):
        try:
            if os.path.isdir(path):
                proj = core.find_project_dir(path)
                if proj:
                    self._apply_folder(proj)
                else:
                    messagebox.showerror(APP_NAME, core.project_selection_error(path), parent=self)
            elif os.path.isfile(path) and path.lower().endswith(".bin"):
                self._apply_bin(path)
            else:
                messagebox.showerror(APP_NAME, "Unsupported item:\n%s\n\nDrop a project folder or a .bin file onto the program." % path, parent=self)
        except Exception as exc:
            self._append_log("Could not open %s: %s" % (path, exc), "err")

    def _select_folder(self):
        if self.busy:
            return
        start = self.settings.get("last_folder") or ""
        if start and not os.path.isdir(start):
            start = os.path.dirname(start)
        path = filedialog.askdirectory(parent=self, title="Select a project (PlatformIO or Arduino sketch folder)",
                                       initialdir=start if start and os.path.isdir(start) else None)
        if not path:
            return
        path = os.path.normpath(path)
        proj = core.find_project_dir(path)
        if not proj:
            messagebox.showerror(APP_NAME, core.project_selection_error(path), parent=self)
            return
        self._apply_folder(proj)

    def _select_bin(self):
        if self.busy:
            return
        start = self.settings.get("last_bin_dir") or ""
        if start and not os.path.isdir(start):
            start = ""
        path = filedialog.askopenfilename(parent=self, title="Select a firmware or filesystem image (.bin)",
                                          initialdir=start or None,
                                          filetypes=[("Firmware images", "*.bin"), ("All files", "*.*")])
        if not path:
            return
        self._apply_bin(path)

    def _choose_bin_slot(self, fs):
        if self.busy:
            return
        start = self.settings.get("last_bin_dir") or ""
        if start and not os.path.isdir(start):
            start = ""
        title = "Select the LittleFS / SPIFFS filesystem image (.bin)" if fs else "Select the firmware image (.bin)"
        path = filedialog.askopenfilename(parent=self, title=title, initialdir=start or None,
                                          filetypes=[("Firmware images", "*.bin"), ("All files", "*.*")])
        if not path:
            return
        self._apply_bin_from(path, fs)

    def _clear_bin_slot(self, fs):
        if self.busy:
            return
        if fs:
            self.fs_bin = None
            self.fs_addr_var.set("0x%06X" % core.DEFAULT_FS_OFFSET)
            self._append_log("Filesystem image removed from the selection (the file on disk was not deleted).", "dim")
        else:
            self.fw_bin = None
            self.fw_addr_var.set("0x000000")
            self._append_log("Firmware image removed from the selection (the file on disk was not deleted).", "dim")
        self._refresh_bin_summary()
        self._render_options()
        self._update_warnings()
        self._validate()

    def _clear_project_state(self):
        self.project = None
        self.info = None
        self.envs = []

    def _clear_source_state(self):
        self._clear_project_state()
        self.fw_bin = None
        self.fs_bin = None
        self.built_entries = []

    def _folder_locked(self):
        """True while a project folder is selected: single BIN controls are disabled."""
        return self.mode.get() == "folder" and self.project is not None

    def _deselect_folder(self):
        if self.busy:
            return
        if not self.project and self.mode.get() != "folder":
            return
        self._clear_project_state()
        self.built_entries = []
        self.mode.set("bin")
        if self.fw_bin or self.fs_bin:
            self._refresh_bin_summary()
        else:
            self.source_path.set("")
            self.info_label.configure(
                text="No source selected. Choose a project folder (PlatformIO or Arduino sketch) or a .bin file.",
                fg=MUTED)
        self._update_mode_buttons()
        self._render_options()
        self._update_warnings()
        self._update_hw_label()
        self._validate()
        self._append_log("", None)
        if self.fw_bin or self.fs_bin:
            self._append_log("Project folder deselected - previous single BIN file selection is active again.", "dim")
        else:
            self._append_log("Project folder deselected - single BIN file mode is active.", "dim")

    def _update_mode_buttons(self):
        folder_mode = self.mode.get() == "folder"
        has_project = self._folder_locked()
        busy = self.busy

        def style(btn, active, enabled):
            if btn is None:
                return
            try:
                bg = ACCENT if active else BTN_BG
                btn.configure(
                    state="normal" if enabled else "disabled",
                    bg=bg,
                    fg=ON_ACCENT if active else (TEXT if enabled else DISABLED_FG),
                    activebackground=ACCENT_DARK if active else BTN_ACTIVE,
                    activeforeground=ON_ACCENT if active else TEXT,
                    disabledforeground=DISABLED_FG,
                    cursor="hand2" if enabled else "arrow")
            except tk.TclError:
                pass

        style(self.folder_btn, folder_mode, not busy)
        style(self.deselect_folder_btn, False, has_project and not busy)
        bin_enabled = (not busy) and (not has_project)
        style(self.bin_btn, (not folder_mode) and bin_enabled, bin_enabled)
        style(self.fw_top_btn, False, bin_enabled)
        style(self.fs_top_btn, False, bin_enabled)

        if folder_mode:
            if has_project:
                hint = "Building from the project folder - single BIN files are disabled."
            else:
                hint = "Choose a project folder, or pick single .bin files below."
        else:
            hint = "Flashes selected .bin files: Firmware.bin, LittleFS/SPIFFS, or both (Full Program)."
        try:
            self.mode_hint.configure(text=hint)
        except tk.TclError:
            pass
        try:
            if has_project:
                note = "disabled while a project folder is selected"
                note_fg = DISABLED_FG
            else:
                note = "pick Firmware.bin, LittleFS/SPIFFS, or both"
                note_fg = MUTED
            self.bin_mode_note.configure(text=note, fg=note_fg)
        except tk.TclError:
            pass

    @staticmethod
    def _freq_display(freq):
        if not freq:
            return "unknown"
        return ("%sMHz" % freq[:-1]) if str(freq).lower().endswith("m") else str(freq)

    def _describe_bin(self, binf):
        hdr = binf.get("header") or {}
        if binf["kind"] == "filesystem":
            kind = "LittleFS filesystem image" if binf["filesystem_type"] == "littlefs" else "SPIFFS filesystem image"
            return "%s | %s | flash offset 0x%06X" % (kind, human_size(binf["size"]), core.DEFAULT_FS_OFFSET)
        if hdr.get("mode"):
            return "ESP8266 firmware image | SPI mode %s | header flash %s, %s | %s" % (
                hdr.get("mode"), hdr.get("size") or "unknown", self._freq_display(hdr.get("freq")), human_size(binf["size"]))
        return "Raw binary (no ESP8266 image header) | %s | SPI settings are taken from the board" % human_size(binf["size"])

    def _apply_folder(self, proj, env=None):
        proj = os.path.abspath(proj)
        try:
            info = core.inspect_project(proj, env)
        except ValueError as exc:
            # Keep whatever was selected before; a failed folder pick changes nothing.
            self._append_log("Project not supported (%s): %s" % (proj, exc), "err")
            messagebox.showerror(APP_NAME, str(exc), parent=self)
            return False
        same_project = (self.project == proj and env is not None)
        prev_fw = bool(self.fw_on_var.get()) if same_project else True
        prev_fs = bool(self.fs_on_var.get()) if same_project else True
        # Selecting a project folder leaves any single BIN files in place, but
        # disabled/dormant until the folder is deselected. Files on disk are
        # never touched.
        self._clear_project_state()
        self.built_entries = []
        self.mode.set("folder")
        self.project = proj
        self.info = info
        self.envs = list(info.get("envs") or [info["env"]])
        self.env_var.set(info["env"])
        has_data = bool(info["has_data"])
        # Selecting a project folder turns Full Program on by default
        # (Firmware.bin and LittleFS/SPIFFS both ON). Without data/ only firmware exists.
        self.fw_on_var.set(prev_fw)
        self.fs_on_var.set(prev_fs)
        self.source_path.set(proj)
        fs_name = "LittleFS" if info["filesystem"] == "littlefs" else "SPIFFS"
        if has_data:
            fs_txt = "%s @ 0x%06X (%d KB)" % (fs_name, info["fs_offset"], round(info["fs_size"] / 1024.0))
        else:
            fs_txt = "no data/ folder (firmware only)"
        kind_txt = "Arduino sketch | " if info.get("generated_ini") else ""
        self.info_label.configure(text="%s%s | env %s | flash %s %s | %s" % (
            kind_txt, info["board_name"], info["env"], info["flash_size"], info["flash_mode"], fs_txt), fg=MUTED)
        self._update_mode_buttons()
        self._render_options()
        self._update_warnings()
        self._update_hw_label()
        self._validate()
        self._append_log("", None)
        self._append_log("Project selected: %s" % proj)
        self._append_log("  Board: %s (%s) | env: %s | flash: %s (%s) | filesystem: %s @ 0x%06X | auto baud: %s" % (
            info["board_name"], info["board"], info["env"], info["flash_size"], info["flash_mode"],
            info["fs_bin"], info["fs_offset"], info["upload_speed"] or "default"), "dim")
        if has_data:
            self._append_log("  Full Program selected: Firmware.bin + %s are ON by default." % fs_name, "dim")
        else:
            self._append_log("  Firmware.bin selected: no data/ folder, so the filesystem option is unavailable.", "dim")
        if info.get("generated_ini"):
            self._append_log("  No platformio.ini found - an Arduino build configuration is generated automatically.", "dim")
            if info.get("build_note"):
                self._append_log("  " + info["build_note"], "warn")
            if info.get("compat_headers"):
                self._append_log("  Legacy compatibility headers: %s" % ", ".join(info["compat_headers"]), "dim")
        dormant = []
        if self.fw_bin is not None:
            dormant.append("Firmware.bin: %s" % self.fw_bin["name"])
        if self.fs_bin is not None:
            dormant.append("LittleFS/SPIFFS: %s" % self.fs_bin["name"])
        if dormant:
            self._append_log("  Single BIN files kept but disabled while the project folder is selected: %s. "
                             "Deselect the folder to use them (files on disk were not touched)." % "; ".join(dormant),
                             "dim")
        self.settings["last_folder"] = proj
        self._save_settings()
        return True

    def _refresh_bin_summary(self):
        if self.mode.get() != "bin":
            return
        if not self.fw_bin and not self.fs_bin:
            self.source_path.set("")
            self.info_label.configure(
                text="No source selected. Choose a project folder (PlatformIO or Arduino sketch) or a .bin file.",
                fg=MUTED)
            return
        names = []
        descs = []
        if self.fw_bin:
            names.append(self.fw_bin["name"])
            descs.append("Firmware: %s (%s)" % (self.fw_bin["name"], human_size(self.fw_bin["size"])))
        if self.fs_bin:
            names.append(self.fs_bin["name"])
            descs.append("Filesystem: %s (%s)" % (self.fs_bin["name"], human_size(self.fs_bin["size"])))
        self.source_path.set("  +  ".join(names))
        if self.fw_bin and self.fs_bin:
            self.info_label.configure(text="Full Program selected: " + " + ".join(descs), fg=MUTED)
        else:
            self.info_label.configure(text=descs[0] + " selected", fg=MUTED)

    def _apply_bin(self, path):
        try:
            binf = core.read_image_info(path)
        except OSError as exc:
            self._append_log("Cannot read %s: %s" % (path, exc), "err")
            messagebox.showerror(APP_NAME, "Cannot read the selected file:\n%s\n\n%s" % (path, exc), parent=self)
            return False
        return self._store_bin(path, binf, binf["kind"] == "filesystem")

    def _apply_bin_from(self, path, fs):
        try:
            binf = core.read_image_info(path)
        except OSError as exc:
            self._append_log("Cannot read %s: %s" % (path, exc), "err")
            messagebox.showerror(APP_NAME, "Cannot read the selected file:\n%s\n\n%s" % (path, exc), parent=self)
            return False
        return self._store_bin(path, binf, bool(fs))

    def _store_bin(self, path, binf, slot_fs):
        path = os.path.abspath(path)
        self.mode.set("bin")
        self._clear_project_state()
        self.built_entries = []
        if slot_fs:
            self.fs_bin = binf
            self.fs_on_var.set(True)
        else:
            self.fw_bin = binf
            self.fw_on_var.set(True)
        # Picking a file for one slot never changes the other option's switch:
        # Firmware.bin and LittleFS/SPIFFS stay independently selectable.
        if not slot_fs:
            self.fw_addr_var.set("0x000000")
        else:
            self.fs_addr_var.set("0x%06X" % core.DEFAULT_FS_OFFSET)

        # Bring in a companion firmware/filesystem sitting next to the selected
        # file, but never overwrite a slot the user already chose explicitly.
        pair = core.find_companion_pair(path)
        companion_added = None
        if pair:
            other_is_fs = not slot_fs
            other_empty = (self.fs_bin is None) if other_is_fs else (self.fw_bin is None)
            if other_empty:
                other_path = pair["filesystem"] if other_is_fs else pair["firmware"]
                try:
                    other = core.read_image_info(other_path)
                except OSError:
                    other = None
                if other is not None:
                    companion_added = other
                    if other_is_fs:
                        self.fs_bin = other
                        self.fs_addr_var.set("0x%06X" % int(pair["fs_offset"]))
                    else:
                        self.fw_bin = other
                        self.fw_addr_var.set("0x000000")
            elif slot_fs:
                self.fs_addr_var.set("0x%06X" % int(pair["fs_offset"]))

        self._refresh_bin_summary()
        self._update_mode_buttons()
        self._render_options()
        self._update_warnings()
        self._validate()
        self._update_hw_label()
        self._append_log("", None)
        kind = "Filesystem" if slot_fs else "Firmware"
        self._append_log("%s BIN selected: %s" % (kind, path))
        self._append_log("  " + self._describe_bin(binf), "dim")
        if companion_added is not None:
            self._append_log("  Companion %s added automatically: %s" % (
                "filesystem" if not slot_fs else "firmware", companion_added["name"]), "dim")
        self.settings["last_bin_dir"] = os.path.dirname(path)
        self._save_settings()
        return True

    def _save_settings(self):
        if self.project:
            self.settings["last_folder"] = self.project
        self.settings["mode"] = self.mode.get()
        self.settings["last_port"] = self._selected_port() or self.settings.get("last_port", "")
        self.settings["last_baud"] = self.baud_var.get() if self.baud_var.get() in core.BAUD_CHOICES else "Auto"
        self.settings["theme"] = getattr(self, "theme_name", "light")
        written = False
        for path in (settings_path(), user_settings_path()):
            tmp = path + ".tmp"
            try:
                folder = os.path.dirname(path)
                if folder and not os.path.isdir(folder):
                    os.makedirs(folder, exist_ok=True)
                with open(tmp, "w", encoding="utf-8") as fh:
                    json.dump(self.settings, fh, indent=2)
                os.replace(tmp, path)
                written = True
                break
            except OSError:
                try:
                    if os.path.exists(tmp):
                        os.remove(tmp)
                except OSError:
                    pass
        return written

    # -- flash options rendering -----------------------------------------
    def _fs_option_label(self):
        if self.mode.get() == "folder" and self.info:
            return "LittleFS" if self.info["filesystem"] == "littlefs" else "SPIFFS"
        return "LittleFS / SPIFFS"

    def _full_program_active(self):
        if not (self.fw_on_var.get() and self.fs_on_var.get()):
            return False
        if self.mode.get() == "folder":
            return bool(self.info and self.info["has_data"])
        return True

    def _project_choice(self):
        if self.mode.get() != "folder" or not self.info:
            return None
        fw = bool(self.fw_on_var.get())
        fs = bool(self.fs_on_var.get()) and bool(self.info["has_data"])
        if fw and fs:
            return "full"
        if fw:
            return "firmware"
        if fs:
            return "filesystem"
        return None

    def _render_options(self):
        for child in self.options_frame.winfo_children():
            child.destroy()
        self.env_combo = None
        self.full_btn = None
        self.fw_toggle = None
        self.fs_toggle = None
        self.fw_addr_combo = None
        self.fs_addr_combo = None
        self.fw_choose_btn = None
        self.fw_clear_btn = None
        self.fs_choose_btn = None
        self.fs_clear_btn = None
        self.bin_plan_label = None
        self.choice_desc = None
        if self.mode.get() == "folder":
            self._render_project_options()
        else:
            self._render_bin_options()
        self._set_option_states()
        self._update_bin_plan()

    def _build_content_row(self):
        row = tk.Frame(self.options_frame, bg=CARD)
        row.pack(fill="x", pady=(0, 2))
        self.full_btn = tk.Button(
            row, text="Full Program", command=self._full_program_clicked, font=(FONT, 9, "bold"),
            relief="flat", bd=0, highlightthickness=0, padx=12, pady=4, cursor="hand2")
        self.full_btn.pack(side="left", padx=(0, 8))
        self.fw_toggle = tk.Checkbutton(
            row, text="Firmware.bin", variable=self.fw_on_var, command=self._content_changed,
            indicatoron=False, bg=BTN_BG, fg=TEXT, selectcolor=BTN_BG,
            activebackground=BTN_ACTIVE, activeforeground=TEXT, disabledforeground=DISABLED_FG,
            font=(FONT, 9, "bold"), relief="flat", bd=0, highlightthickness=0,
            padx=12, pady=4, cursor="hand2")
        self.fw_toggle.pack(side="left", padx=(0, 6))
        self.fs_toggle = tk.Checkbutton(
            row, text=self._fs_option_label(), variable=self.fs_on_var, command=self._content_changed,
            indicatoron=False, bg=BTN_BG, fg=TEXT, selectcolor=BTN_BG,
            activebackground=BTN_ACTIVE, activeforeground=TEXT, disabledforeground=DISABLED_FG,
            font=(FONT, 9, "bold"), relief="flat", bd=0, highlightthickness=0,
            padx=12, pady=4, cursor="hand2")
        self.fs_toggle.pack(side="left", padx=(0, 6))
        return row

    def _render_project_options(self):
        info = self.info
        if info is None:
            tk.Label(self.options_frame, text="Select a project folder to see the flash options.", bg=CARD, fg=MUTED,
                     font=(FONT, 9)).pack(anchor="w")
            return
        if len(self.envs) > 1:
            erow = tk.Frame(self.options_frame, bg=CARD)
            erow.pack(fill="x", pady=(0, 5))
            tk.Label(erow, text="Environment", bg=CARD, fg=MUTED, font=(FONT, 9)).pack(side="left")
            self.env_combo = ttk.Combobox(erow, textvariable=self.env_var, state="readonly", values=self.envs,
                                          font=(FONT, 9), width=22)
            self.env_combo.pack(side="left", padx=(8, 0))
            self.env_combo.bind("<<ComboboxSelected>>", self._on_env_changed)
            tk.Label(erow, text="the project defines more than one environment", bg=CARD, fg=MUTED,
                     font=(FONT, 8)).pack(side="left", padx=(8, 0))
        self._build_content_row()
        self.choice_desc = tk.Label(self.options_frame, text="", bg=CARD, fg=MUTED, font=(FONT, 8), anchor="w",
                                    justify="left", wraplength=700)
        self.choice_desc.pack(fill="x", pady=(3, 0))
        # Previously selected single BIN files stay in place but are disabled
        # (dormant) while the project folder is selected. They never touch the
        # files on disk; Remove only clears the selection in this app.
        if self.fw_bin is not None or self.fs_bin is not None:
            tk.Frame(self.options_frame, bg=BORDER, height=1).pack(fill="x", pady=(8, 0))
            tk.Label(self.options_frame,
                     text="Single BIN files are saved but disabled while a project folder is selected. "
                          "Deselect the folder to use them again. Remove only clears the selection here - "
                          "the file on disk is never deleted.",
                     bg=CARD, fg=MUTED, font=(FONT, 8), anchor="w", justify="left", wraplength=700).pack(
                fill="x", pady=(5, 0))
            for slot_fs in (False, True):
                binf = self.fs_bin if slot_fs else self.fw_bin
                if binf is None:
                    continue
                drow = tk.Frame(self.options_frame, bg=CARD)
                drow.pack(fill="x", pady=(4, 0))
                tk.Label(drow, text=("LittleFS / SPIFFS" if slot_fs else "Firmware.bin"), bg=CARD,
                         fg=DISABLED_FG, font=(FONT, 9, "bold")).pack(side="left")
                tk.Label(drow, text="%s (%s) - disabled" % (binf["name"], human_size(binf["size"])), bg=CARD,
                         fg=DISABLED_FG, font=(FONT, 9), anchor="w").pack(side="left", padx=(8, 0))
                clear_btn = self._flat_btn(drow, "Remove", (lambda f=slot_fs: self._clear_bin_slot(f)),
                                           bold=False, size=8, padx=9, pady=3, bg=BTN_BG)
                clear_btn.pack(side="right")
                if slot_fs:
                    self.fs_clear_btn = clear_btn
                else:
                    self.fw_clear_btn = clear_btn

    def _render_bin_options(self):
        self._build_content_row()
        for slot_fs in (False, True):
            binf = self.fs_bin if slot_fs else self.fw_bin
            title = "LittleFS / SPIFFS" if slot_fs else "Firmware.bin"
            row = tk.Frame(self.options_frame, bg=CARD)
            row.pack(fill="x", pady=(6, 0))
            tk.Label(row, text=title, bg=CARD, fg=TEXT, font=(FONT, 9, "bold")).pack(side="left")
            if binf is not None:
                tk.Label(row, text="%s (%s)" % (binf["name"], human_size(binf["size"])), bg=CARD, fg=MUTED,
                         font=(FONT, 9), anchor="w").pack(side="left", padx=(8, 0))
            else:
                tk.Label(row, text="No file selected", bg=CARD, fg=MUTED, font=(FONT, 9)).pack(side="left", padx=(8, 0))
            choose_btn = self._flat_btn(row, "Choose Filesystem .bin..." if slot_fs else "Choose Firmware .bin...",
                                        (lambda f=slot_fs: self._choose_bin_slot(f)),
                                        bold=True, size=8, padx=9, pady=3)
            choose_btn.pack(side="right")
            clear_btn = None
            if binf is not None:
                clear_btn = self._flat_btn(row, "Remove", (lambda f=slot_fs: self._clear_bin_slot(f)),
                                           bold=False, size=8, padx=9, pady=3, bg=BTN_BG)
                clear_btn.pack(side="right", padx=(0, 6))

            if binf is not None:
                desc_text = self._describe_bin(binf)
            elif slot_fs:
                desc_text = "Select a LittleFS/SPIFFS image to flash a filesystem without rebuilding firmware."
            else:
                desc_text = "Select a firmware image (.bin) to flash it."
            tk.Label(self.options_frame, text=desc_text, bg=CARD, fg=MUTED, font=(FONT, 8), anchor="w",
                     justify="left", wraplength=700).pack(fill="x", pady=(1, 0))

            addr_row = tk.Frame(self.options_frame, bg=CARD)
            addr_row.pack(fill="x", pady=(2, 0))
            addr_var = self.fs_addr_var if slot_fs else self.fw_addr_var
            tk.Label(addr_row, text=("Filesystem address (hex)" if slot_fs else "Firmware address (hex)"),
                     bg=CARD, fg=MUTED, font=(FONT, 8)).pack(side="left")
            addr_combo = ttk.Combobox(addr_row, textvariable=addr_var,
                                      values=["0x000000", "0x300000", "0x100000", "0x200000"],
                                      font=(FONT, 9), width=11)
            addr_combo.pack(side="left", padx=(6, 0))
            tk.Label(addr_row,
                     text=("0x300000 is the default for 4MB flash" if slot_fs else "0x000000 is the normal firmware address"),
                     bg=CARD, fg=MUTED, font=(FONT, 8)).pack(side="left", padx=(8, 0))

            if slot_fs:
                self.fs_choose_btn = choose_btn
                self.fs_clear_btn = clear_btn
                self.fs_addr_combo = addr_combo
            else:
                self.fw_choose_btn = choose_btn
                self.fw_clear_btn = clear_btn
                self.fw_addr_combo = addr_combo

        self.bin_plan_label = tk.Label(self.options_frame, text="", bg=CARD, fg=MUTED, font=(FONT, 8), anchor="w",
                                       justify="left", wraplength=700)
        self.bin_plan_label.pack(fill="x", pady=(5, 0))

    def _update_bin_plan(self):
        label = getattr(self, "bin_plan_label", None)
        if label is None or self.mode.get() != "bin":
            return
        try:
            if not label.winfo_exists():
                return
        except tk.TclError:
            return
        fw_on = bool(self.fw_on_var.get())
        fs_on = bool(self.fs_on_var.get())
        parts = []
        notes = []
        problems = []
        active_fw = fw_on and self.fw_bin is not None
        active_fs = fs_on and self.fs_bin is not None
        if active_fw:
            try:
                addr = core.parse_hex_addr(self.fw_addr_var.get())
            except ValueError as exc:
                problems.append(str(exc))
            else:
                parts.append("%s -> %s" % (self.fw_bin["name"], core.format_addr(addr)))
        if active_fs:
            try:
                addr = core.parse_hex_addr(self.fs_addr_var.get())
            except ValueError as exc:
                if str(exc) not in problems:
                    problems.append(str(exc))
            else:
                parts.append("%s -> %s" % (self.fs_bin["name"], core.format_addr(addr)))
        if problems:
            label.configure(text="Address is not valid. Use hex like 0x000000 or 0x300000.", fg=BAD)
            return
        if not fw_on and not fs_on:
            label.configure(text="Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.", fg=BAD)
            return
        if not parts:
            label.configure(text="Choose a firmware .bin and/or a filesystem .bin to flash.", fg=BAD)
            return
        if fw_on and self.fw_bin is None:
            notes.append("Firmware.bin is on but no firmware file is selected - skipped.")
        if fs_on and self.fs_bin is None:
            notes.append("LittleFS/SPIFFS is on but no filesystem file is selected - skipped.")
        if self.fw_bin is not None and not fw_on:
            notes.append("Firmware image is loaded but turned off - skipped.")
        if self.fs_bin is not None and not fs_on:
            notes.append("Filesystem image is loaded but turned off - skipped.")
        if active_fw and active_fs:
            kind_txt = "Full Program"
        elif active_fw:
            kind_txt = "firmware only"
        else:
            kind_txt = "filesystem only"
        text = "Will flash: %s (%s)" % (", ".join(parts), kind_txt)
        if notes:
            text += " | " + " ".join(notes)
        label.configure(text=text, fg=(GOOD if not notes else MUTED))

    def _set_option_states(self):
        busy = self.busy
        mode_folder = self.mode.get() == "folder"
        has_data = bool(self.info and self.info["has_data"])
        fs_available = not mode_folder or has_data
        fw_on = bool(self.fw_on_var.get())
        fs_on = bool(self.fs_on_var.get()) and fs_available
        full_active = fw_on and fs_on and fs_available

        def paint_check(btn, on, enabled):
            if btn is None:
                return
            try:
                bg = ACCENT if on else BTN_BG
                btn.configure(
                    state="disabled" if (busy or not enabled) else "normal",
                    bg=bg, selectcolor=bg,
                    fg=ON_ACCENT if on else (DISABLED_FG if not enabled else TEXT),
                    activebackground=ACCENT_DARK if on else BTN_ACTIVE,
                    activeforeground=ON_ACCENT if on else TEXT,
                    cursor="arrow" if (busy or not enabled) else "hand2")
            except tk.TclError:
                pass

        if self.full_btn is not None:
            try:
                enabled = (not busy) and fs_available
                bg = ACCENT if full_active else BTN_BG
                fg = ON_ACCENT if full_active else (DISABLED_FG if not has_data else TEXT)
                self.full_btn.configure(
                    state="normal" if enabled else "disabled",
                    bg=bg, fg=fg, disabledforeground=fg,
                    activebackground=ACCENT_DARK if full_active else BTN_ACTIVE,
                    activeforeground=ON_ACCENT if full_active else TEXT,
                    cursor="hand2" if enabled else "arrow")
            except tk.TclError:
                pass
        if self.fs_toggle is not None:
            try:
                self.fs_toggle.configure(text=self._fs_option_label())
            except tk.TclError:
                pass
        paint_check(self.fw_toggle, fw_on, True)
        paint_check(self.fs_toggle, fs_on, fs_available)

        if self.env_combo is not None:
            try:
                self.env_combo.configure(state="disabled" if busy else "readonly")
            except tk.TclError:
                pass
        for combo, slot, on in ((self.fw_addr_combo, self.fw_bin, fw_on),
                                (self.fs_addr_combo, self.fs_bin, fs_on)):
            if combo is not None:
                try:
                    combo.configure(state="disabled" if (busy or slot is None or not on) else "normal")
                except tk.TclError:
                    pass
        for btn, present in ((self.fw_choose_btn, True), (self.fs_choose_btn, True),
                             (self.fw_clear_btn, self.fw_bin is not None),
                             (self.fs_clear_btn, self.fs_bin is not None)):
            if btn is not None:
                try:
                    btn.configure(state="disabled" if (busy or not present) else "normal")
                except tk.TclError:
                    pass

        if mode_folder and self.choice_desc is not None and self.info is not None:
            fs_name = "LittleFS" if self.info["filesystem"] == "littlefs" else "SPIFFS"
            if fw_on and fs_on:
                desc = ("Full Program: build and flash firmware + %s from data/. Settings, vouchers and "
                        "pages on the board are replaced." % fs_name)
                fg = MUTED
            elif fs_on:
                desc = ("%s only: build and flash only the %s image from data/. Firmware on the board is kept; "
                        "filesystem contents are replaced." % (fs_name, fs_name))
                fg = MUTED
            elif fw_on:
                if has_data:
                    desc = ("Firmware.bin only: build and flash firmware. The existing %s filesystem and "
                            "settings on the board are kept." % fs_name)
                else:
                    desc = ("Firmware.bin only: no data/ folder in this project, so %s is unavailable and "
                            "Full Program is disabled." % fs_name)
                fg = MUTED
            else:
                if has_data:
                    desc = "Turn on Firmware.bin or %s to choose what to build and flash." % fs_name
                else:
                    desc = "Turn on Firmware.bin to flash; this project has no data/ folder for %s." % fs_name
                fg = BAD
            try:
                self.choice_desc.configure(text=desc, fg=fg)
            except tk.TclError:
                pass

    def _on_env_changed(self, event=None):
        if self.busy or not self.project:
            return
        env = self.env_var.get()
        if self.info is not None and env == self.info["env"]:
            return
        self._append_log("Switching build environment to %s..." % env, "dim")
        self._apply_folder(self.project, env=env)

    def _full_program_clicked(self):
        if self.busy:
            return
        if self.mode.get() == "folder" and not (self.info and self.info["has_data"]):
            return
        self.fw_on_var.set(True)
        self.fs_on_var.set(True)
        self._content_changed()

    def _content_changed(self):
        if self.busy:
            return
        self._set_option_states()
        self._update_bin_plan()
        self._update_warnings()
        self._validate()

    def _on_addr_write(self, *args):
        if self.busy or self.mode.get() != "bin":
            return
        self._update_bin_plan()
        self._update_warnings()
        self._validate()

    def _update_warnings(self):
        text = ""
        if self.mode.get() == "folder" and self.info is not None:
            fw_on = bool(self.fw_on_var.get())
            fs_on = bool(self.fs_on_var.get()) and bool(self.info["has_data"])
            fs_name = "LittleFS" if self.info["filesystem"] == "littlefs" else "SPIFFS"
            if fs_on and fw_on:
                text = "Full Program (firmware + %s): %s" % (fs_name, WIPE_NOTE)
            elif fs_on:
                text = "%s only: Firmware on the board is kept; %s" % (fs_name, WIPE_NOTE)
        elif self.mode.get() == "bin":
            fw_on = bool(self.fw_on_var.get())
            fs_on = bool(self.fs_on_var.get())
            active_fw = fw_on and self.fw_bin is not None
            active_fs = fs_on and self.fs_bin is not None
            raw_note = ""
            if active_fw and self.fw_bin["kind"] == "raw":
                raw_note = "Raw binary: no ESP8266 image header was found - make sure the address is correct."
            elif active_fw and self.fw_bin["kind"] == "filesystem":
                raw_note = "The image in the Firmware.bin slot looks like a filesystem, not firmware - check the file and address."
            if active_fs and active_fw:
                text = "Full Program (firmware + filesystem): " + WIPE_NOTE
                if raw_note:
                    text = raw_note + " " + text
            elif active_fs:
                text = WIPE_NOTE
            elif raw_note:
                text = raw_note
        try:
            self.warn_label.configure(text=text)
        except tk.TclError:
            pass

    # -- ports / device info ---------------------------------------------
    def _refresh_ports(self, initial=False):
        if self.busy and not initial:
            return
        current = self._selected_port()
        self.ports = core.list_ports()
        displays = []
        for p in self.ports:
            desc = re.sub(r"\s*\(COM\d+\)\s*$", "", p["description"]) or p["description"]
            text = "%s - %s" % (p["device"], desc)
            if p["system"]:
                text += "  [system port]"
            displays.append(text)
        self._port_display = displays
        self.port_combo.configure(values=displays)
        chosen = ""
        if current and any(p["device"] == current for p in self.ports):
            chosen = current
        elif self.settings.get("last_port") and any(p["device"] == self.settings["last_port"] for p in self.ports):
            chosen = self.settings["last_port"]
        else:
            chosen = core.pick_port(self.ports)
        picked = ""
        for text, p in zip(displays, self.ports):
            if p["device"] == chosen:
                picked = text
                break
        self.port_var.set(picked)
        if self.device_port and self._selected_port() != self.device_port:
            self.device = {}
            self.device_port = ""
        self._update_hw_label()
        if not initial:
            self._append_log("Serial ports refreshed: " + (", ".join(p["device"] for p in self.ports) or "none found"), "dim")
        self._validate()

    def _selected_port(self):
        text = self.port_var.get() or ""
        return text.split(" - ", 1)[0].strip() if text else ""

    def _on_port_changed(self, event=None):
        if self.busy:
            return
        port = self._selected_port()
        if self.device_port and port != self.device_port:
            self.device = {}
            self.device_port = ""
        self._update_hw_label()
        self._update_warnings()
        self._validate()
        self._save_settings()

    def _on_baud_changed(self, event=None):
        if self.busy:
            return
        self._save_settings()
        self._append_log("Baud rate set to %s." % self.baud_var.get(), "dim")

    def _update_hw_label(self):
        port = self._selected_port()
        fg = MUTED
        if not self.ports:
            text = "No serial ports found. Plug the board in with a data USB cable and press Refresh."
            fg = WARN
        elif not port:
            text = "Select the serial port of the board."
        else:
            info = next((p for p in self.ports if p["device"] == port), None)
            desc = re.sub(r"\s*\(COM\d+\)\s*$", "", info["description"]) if info else ""
            if info and info["system"]:
                text = ("Selected %s looks like a system port, not a USB-serial board: %s. "
                        "Connect the ESP8266 board via USB and press Refresh." % (port, desc))
                fg = BAD
            else:
                dev = self.device if self.device_port == port else {}
                detected = []
                if dev.get("chip"):
                    detected.append(dev["chip"])
                if dev.get("crystal"):
                    detected.append("crystal " + dev["crystal"])
                if dev.get("flash"):
                    detected.append("flash " + dev["flash"])
                if dev.get("mac"):
                    detected.append("MAC " + dev["mac"])
                if detected:
                    text = "%s | Detected: %s" % (port, ", ".join(detected))
                    fg = GOOD
                    if self.mode.get() == "folder" and self.info and dev.get("flash") and dev["flash"] != self.info["flash_size"]:
                        text += " | Note: board reports %s flash, project is configured for %s." % (dev["flash"], self.info["flash_size"])
                        fg = WARN
                    elif self.mode.get() == "bin":
                        for slot in (self.fw_bin, self.fs_bin):
                            hdr = (slot or {}).get("header") or {}
                            if hdr.get("size") and dev.get("flash") and hdr["size"] != dev["flash"]:
                                text += " | Note: image header says %s, board reports %s flash." % (hdr["size"], dev["flash"])
                                fg = WARN
                                break
                else:
                    text = "Selected %s: %s" % (port, desc)
                    if info and info.get("vid_pid"):
                        text += " (%s)" % info["vid_pid"]
        try:
            self.hw_label.configure(text=text, fg=fg)
        except tk.TclError:
            pass

    # -- validation -------------------------------------------------------
    def _bin_entries(self):
        """Return (entries, error_message, wipe_flag) for the active BIN selection."""
        fw_on = bool(self.fw_on_var.get())
        fs_on = bool(self.fs_on_var.get())
        if not fw_on and not fs_on:
            return [], "Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.", False
        entries = []
        wipe = False
        if fw_on and self.fw_bin is not None:
            b = self.fw_bin
            try:
                addr = core.parse_hex_addr(self.fw_addr_var.get())
            except ValueError as exc:
                return [], "Firmware address: %s" % exc, False
            hdr = b.get("header") if b["kind"] == "firmware" else None
            label = "Filesystem" if b["kind"] == "filesystem" else ("Firmware" if b["kind"] == "firmware" else "Image")
            entries.append({"label": label, "name": b["name"], "path": b["path"], "offset": addr,
                            "size": b["size"], "header": hdr})
            if b["kind"] == "filesystem":
                wipe = True
        if fs_on and self.fs_bin is not None:
            b = self.fs_bin
            try:
                addr = core.parse_hex_addr(self.fs_addr_var.get())
            except ValueError as exc:
                return [], "Filesystem address: %s" % exc, False
            entries.append({"label": "Filesystem", "name": b["name"], "path": b["path"], "offset": addr,
                            "size": b["size"], "header": None})
            wipe = True
        if not entries:
            return [], "Choose a firmware .bin and/or a filesystem .bin to flash.", False
        return entries, None, wipe

    def _validate(self):
        if self.busy:
            try:
                self.hint_label.configure(text="Working...", fg=MUTED)
            except tk.TclError:
                pass
            return False
        ok = False
        hint = ""
        hint_fg = MUTED
        port = self._selected_port()
        port_ok = any(p["device"] == port for p in self.ports) if port else False
        if self.mode.get() == "folder":
            fs_name = "LittleFS" if (self.info and self.info["filesystem"] == "littlefs") else "SPIFFS"
            choice = self._project_choice()
            if not (self.project and self.info):
                hint = "Select a project folder first."
            elif not choice:
                hint = "Turn on Firmware.bin or %s to choose what to build and flash." % fs_name
                hint_fg = BAD
            elif not port_ok:
                hint = "Select the serial port of the board."
            else:
                ok = True
                if choice == "full":
                    hint = "Ready: build + flash firmware and %s (Full Program)" % fs_name
                elif choice == "filesystem":
                    hint = "Ready: build + flash %s only (firmware is kept, settings are erased)" % fs_name
                else:
                    hint = "Ready: build + flash firmware only (filesystem is kept)"
        else:
            entries, err, wipe = self._bin_entries()
            if err:
                hint = err
                hint_fg = BAD
            elif not port_ok:
                hint = "Select the serial port of the board."
            else:
                problems = core.validate_entries(entries, 16 * 1024 * 1024)
                if problems:
                    hint = problems[0]
                    hint_fg = BAD
                else:
                    ok = True
                    labels = [e["label"] for e in entries]
                    if "Filesystem" in labels and ("Firmware" in labels or "Image" in labels):
                        hint = "Ready: flash firmware + filesystem (Full Program)"
                    elif "Filesystem" in labels:
                        hint = "Ready: flash filesystem only (firmware is kept, settings are erased)"
                    elif "Firmware" in labels:
                        hint = "Ready: flash firmware only (filesystem is kept)"
                    else:
                        hint = "Ready: flash image to %s" % core.format_addr(entries[0]["offset"])
        try:
            self.hint_label.configure(text=hint, fg=hint_fg)
            self.flash_btn.configure(state="normal" if ok else "disabled", bg=GREEN if ok else GREEN_OFF,
                                     activebackground=GREEN_ACTIVE, text="FLASH", command=self._start_flash)
            can_erase = bool(port_ok) and not self.busy
            self.erase_btn.configure(state="normal" if can_erase else "disabled",
                                     bg=PILL_BAD if can_erase else BTN_BG,
                                     fg=RED if can_erase else DISABLED_FG,
                                     activebackground=BTN_ACTIVE, activeforeground=RED_ACTIVE,
                                     cursor="hand2" if can_erase else "arrow")
        except tk.TclError:
            pass
        return ok

    # -- busy state -------------------------------------------------------
    def _set_busy(self, busy, mode="flash"):
        self.busy = busy
        state = "disabled" if busy else "normal"
        for btn in (self.refresh_btn, self.detect_btn):
            try:
                btn.configure(state=state)
            except tk.TclError:
                pass
        self._update_mode_buttons()
        try:
            self.port_combo.configure(state="disabled" if busy else "readonly")
            self.baud_combo.configure(state="disabled" if busy else "readonly")
        except tk.TclError:
            pass
        self._set_option_states()
        if busy:
            try:
                self.flash_btn.configure(state="normal", text="STOP", bg=RED, activebackground=RED_ACTIVE,
                                         activeforeground=ON_ACCENT, command=self._stop_flash)
                self.erase_btn.configure(state="disabled", bg=BTN_BG, fg=DISABLED_FG, cursor="arrow")
                self.hint_label.configure(text="Click STOP to cancel the running job.", fg=MUTED)
            except tk.TclError:
                pass
        else:
            # _validate() restores the FLASH button (text, colour, command, enabled state)
            self._validate()

    def _launch_worker(self, target, job=None, mode="flash"):
        self.ctx = GuiJobContext(self.q)
        self._terminal_seen = False
        self._busy_mode = mode
        self._set_busy(True, mode)
        badge_text = "Detecting" if mode == "detect" else ("Erasing" if mode == "erase" else "Working")
        self._set_badge(badge_text, ACCENT, PILL_BLUE)
        self.worker = threading.Thread(target=target, args=(self.ctx, job), daemon=True)
        self.worker.start()

    def _stop_flash(self):
        if not self.busy or self.ctx is None:
            return
        ctx = self.ctx
        if not ctx.cancel_event.is_set():
            ctx.cancel_event.set()
            self._append_log("STOP requested - cancelling the current step...", "warn")
            self._show_help("")
            self._set_badge("Stopping", WARN, PILL_WARN)
            try:
                self._set_stage_text("Stopping... waiting for the current step to end.", WARN)
            except tk.TclError:
                pass

    # -- confirm + start --------------------------------------------------
    def _confirmation_text(self, kind, choice, entries, port, baud):
        lines = []
        if kind == "project":
            fs_name = "LittleFS" if self.info["filesystem"] == "littlefs" else "SPIFFS"
            lines.append("Build the project from source and flash it to the board?")
            lines.append("")
            lines.append("Project: %s" % self.project)
            lines.append("Board: %s  |  environment: %s" % (self.info["board_name"], self.info["env"]))
            if choice == "full":
                lines.append("Action: Full Program - build + flash firmware AND %s" % fs_name)
            elif choice == "filesystem":
                lines.append("Action: build + flash %s only (firmware on the board is kept)" % fs_name)
            else:
                lines.append("Action: build + flash firmware only (filesystem is kept)")
            lines.append("Port: %s  |  baud: %s" % (port, baud))
            lines.append("")
            if choice in ("full", "filesystem") and self.info["has_data"]:
                lines.append("WARNING: the filesystem will be overwritten. Settings, vouchers and uploaded pages on the")
                lines.append("board are replaced by the files in the project's data/ folder. If the firmware has")
                lines.append("/admin/api/backup, download a backup first and restore it afterwards.")
            else:
                lines.append("The existing filesystem and settings on the board are kept.")
        else:
            lines.append("Flash the selected image to the board?")
            lines.append("")
            for e in entries:
                lines.append("  %s: %s (%s) -> %s" % (e["label"], e["name"], format(e["size"], ","), core.format_addr(e["offset"])))
            lines.append("")
            lines.append("Port: %s  |  baud: %s" % (port, baud))
            labels = [e["label"] for e in entries]
            lines.append("")
            if "Filesystem" in labels:
                lines.append("WARNING: the filesystem will be overwritten. Settings, vouchers and uploaded pages on the")
                lines.append("board will be replaced. If the firmware has /admin/api/backup, download a backup first")
                lines.append("and restore it afterwards.")
            else:
                lines.append("The filesystem and settings on the board are kept (firmware only).")
        return "\n".join(lines)

    def _start_flash(self):
        if self.busy:
            return
        if not self._validate():
            return
        port = self._selected_port()
        baud = self.baud_var.get()
        if self.mode.get() == "folder":
            if not (self.project and self.info):
                return
            kind = "project"
            choice = self._project_choice()
            if not choice:
                messagebox.showerror(APP_NAME, "Turn on Firmware.bin or %s to choose what to build and flash." % self._fs_option_label(), parent=self)
                return
            env = self.info["env"]
            entries = None
        else:
            kind = "bin"
            choice = None
            env = None
            entries, err, wipe = self._bin_entries()
            if err:
                messagebox.showerror(APP_NAME, err, parent=self)
                return
            if not self._validate():
                return
        if not messagebox.askyesno("Confirm flash", self._confirmation_text(kind, choice, entries, port, baud), parent=self):
            self._append_log("Flash cancelled at the confirmation prompt.", "dim")
            return

        job = {"kind": kind, "port": port, "baud": baud}
        if kind == "project":
            job.update({"project": self.project, "env": env, "choice": choice})
        else:
            job["entries"] = entries

        self._active_port = port
        if self.device_port != port:
            self.device = {}
        self.device_port = port
        self.built_entries = []
        self.nb.select(self.tab_flash)
        self._show_help("")
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="0%")
        self._set_stage_text("Starting...", ACCENT)
        self._append_log("", None)
        if kind == "project":
            self._append_log("FLASH requested: project %s (env %s, option %s) on %s, baud %s" % (self.project, env, choice, port, baud), "dim")
        else:
            self._append_log("FLASH requested: %s on %s, baud %s" % (
                ", ".join("%s@%s" % (e["name"], core.format_addr(e["offset"])) for e in entries), port, baud), "dim")
        self._launch_worker(self._job_worker, job=job, mode="flash")

    def _start_erase(self):
        if self.busy:
            return
        port = self._selected_port()
        info = next((p for p in self.ports if p["device"] == port), None)
        if not port or info is None:
            messagebox.showinfo(APP_NAME, "Select the serial port of the board first (or press Refresh after plugging the board in).", parent=self)
            return
        if info.get("system"):
            if not messagebox.askyesno("Full flash erase", "%s looks like a system port, not a USB-serial board:\n%s\n\nTry to erase a board on it anyway?" % (port, info["description"]), parent=self):
                return
        confirm = (
            "Erase the ENTIRE flash memory of the ESP8266 on %s?\n\n"
            "This is a full chip erase. All firmware, filesystem, settings, Wi-Fi configuration and saved data "
            "on the board will be permanently erased.\n\n"
            "The board will be left blank (0xFF) and will not boot until you flash firmware again.\n\n"
            "This cannot be undone. Continue?"
        ) % port
        if not messagebox.askyesno("Confirm full flash erase", confirm, icon="warning", parent=self):
            self._append_log("Full flash erase cancelled at the confirmation prompt.", "dim")
            return

        self._active_port = port
        if self.device_port != port:
            self.device = {}
        self.device_port = port
        self.nb.select(self.tab_flash)
        self._show_help("")
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="")
        self._set_stage_text("Starting full flash erase...", ACCENT)
        self._append_log("", None)
        self._append_log("FULL FLASH ERASE requested on %s, baud 115200" % port, "dim")
        self._launch_worker(self._job_worker, job={"kind": "erase", "port": port}, mode="erase")

    def _job_worker(self, ctx, job):
        try:
            core.execute_job(job, ctx)
        except Exception as exc:  # keep the GUI alive no matter what
            ctx.log(traceback.format_exc(), "err")
            ctx.emit("failed", stage="internal", message="Unexpected error: %s (see the Log tab)." % exc)

    def _detect_worker(self, ctx, job=None):
        port = self._active_port
        esp = core.esptool_script()
        if not esp:
            ctx.emit("failed", stage="setup", message="esptool.py is missing from the bundled runtime folder. Re-extract the tool.")
            return
        try:
            status, dev = core._detect_board(ctx, port, core.python_exe(), esp)
        except Exception as exc:
            ctx.log(traceback.format_exc(), "err")
            ctx.emit("failed", stage="detect", message="Unexpected error while detecting the board: %s" % exc)
            return
        if status == "ok":
            ctx.emit("detect_done", ok=True, dev=dev or {})
        elif status == "cancelled":
            msg = "Stopped by user." if ctx.cancel_event.is_set() else "Cancelled while waiting for the board."
            ctx.emit("cancelled", message=msg)
        # "failed" was already emitted by _detect_board

    def _detect_clicked(self):
        if self.busy:
            return
        port = self._selected_port()
        info = next((p for p in self.ports if p["device"] == port), None)
        if not port or info is None:
            messagebox.showinfo(APP_NAME, "Select the serial port of the board first (or press Refresh after plugging the board in).", parent=self)
            return
        if info.get("system"):
            if not messagebox.askyesno("Detect device", "%s looks like a system port, not a USB-serial board:\n%s\n\nTry to detect a board on it anyway?" % (port, info["description"]), parent=self):
                return
        self._active_port = port
        self.device = {}
        self.device_port = port
        self._update_hw_label()
        self._show_help("")
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="")
        self._set_stage_text("Detecting chip and flash size on %s..." % port, ACCENT)
        self._append_log("", None)
        self._append_log("DETECT requested on %s" % port, "dim")
        self._launch_worker(self._detect_worker, job=None, mode="detect")

    # -- terminal events --------------------------------------------------
    def _finish_common(self, user_stopped=False):
        self._terminal_seen = True
        self.ctx = None
        self.worker = None
        self._set_busy(False)
        self._save_settings()
        return user_stopped

    def _finish_success(self, data):
        if data.get("erase"):
            self._finish_erase_success(data)
            return
        if self._terminal_seen:
            return
        self._finish_common()
        baud = data.get("baud")
        entries = data.get("entries") or []
        dev = data.get("device") or self.device or {}
        self.progress.stop()
        self.progress.configure(mode="determinate", value=100)
        self.percent_label.configure(text="100%")
        headline = "Done - flash complete and verified at %s baud." % baud
        self._set_stage_text(headline, GOOD)
        self._set_badge("Done", GOOD, PILL_OK)
        self._show_help("Flash complete and verified. The board was restarted and should now be running the new program.", "good")
        self._append_log("", None)
        self._append_log("SUCCESS: " + headline, "ok")
        for e in entries:
            self._append_log("  %s: %s (%s bytes) at %s" % (e.get("label"), e.get("name"), format(int(e.get("size", 0)), ","), core.format_addr(e.get("offset", 0))), "ok")
        self._append_log("  Flash settings: size=%s, SPI mode=%s, freq=%s" % (data.get("flash_size"), data.get("flash_mode"), data.get("flash_freq")), "ok")
        lines = ["Flash complete and verified.", ""]
        lines.append("Baud rate: %s" % baud)
        lines.append("Flash settings: %s flash, SPI mode %s, freq %s" % (data.get("flash_size"), data.get("flash_mode"), data.get("flash_freq")))
        if dev.get("chip") or dev.get("mac"):
            parts = []
            if dev.get("chip"):
                parts.append(dev["chip"])
            if dev.get("crystal"):
                parts.append("crystal " + dev["crystal"])
            if dev.get("flash"):
                parts.append("flash " + dev["flash"])
            if dev.get("mac"):
                parts.append("MAC " + dev["mac"])
            lines.append("Device: " + ", ".join(parts))
        lines.append("")
        lines.append("Written and verified:")
        for e in entries:
            lines.append("  - %s: %s (%s bytes) at %s" % (e.get("label"), e.get("name"), format(int(e.get("size", 0)), ","), core.format_addr(e.get("offset", 0))))
        lines.append("")
        lines.append("The board was restarted. You can close this tool or unplug the board.")
        try:
            messagebox.showinfo("Flash complete", "\n".join(lines), parent=self)
        except tk.TclError:
            pass

    def _finish_erase_success(self, data):
        if self._terminal_seen:
            return
        self._finish_common()
        dev = data.get("device") or self.device or {}
        self.progress.stop()
        self.progress.configure(mode="determinate", value=100)
        self.percent_label.configure(text="100%")
        headline = "Done - full flash erase complete."
        self._set_stage_text(headline, GOOD)
        self._set_badge("Done", GOOD, PILL_OK)
        self._show_help("Full flash memory erased with a chip erase. Everything on the board is now blank (0xFF). "
                        "Flash new firmware to use the board.", "good")
        self._append_log("", None)
        self._append_log("SUCCESS: " + headline, "ok")
        self._append_log("  The entire flash chip was erased (chip erase). All firmware, filesystem, settings and data are gone.", "ok")
        if dev.get("flash"):
            self._append_log("  Detected flash size: %s" % dev.get("flash"), "ok")
        lines = ["Full flash erase complete.", ""]
        if dev.get("chip") or dev.get("mac"):
            parts = []
            if dev.get("chip"):
                parts.append(dev["chip"])
            if dev.get("crystal"):
                parts.append("crystal " + dev["crystal"])
            if dev.get("flash"):
                parts.append("flash " + dev["flash"])
            if dev.get("mac"):
                parts.append("MAC " + dev["mac"])
            lines.append("Device: " + ", ".join(parts))
        lines.append("The entire flash memory was erased with a chip erase and is now blank (0xFF).")
        lines.append("All firmware, filesystem, settings and data on the board were permanently removed.")
        lines.append("")
        lines.append("The board was restarted. Flash new firmware before using it.")
        try:
            messagebox.showinfo("Erase complete", "\n".join(lines), parent=self)
        except tk.TclError:
            pass

    def _finish_failed(self, stage, message):
        if self._terminal_seen:
            return
        self._finish_common()
        prefixes = {
            "project": "Project error",
            "setup": "Setup error",
            "build": "Build failed",
            "detect": "Device detection failed",
            "flash": "Flash failed",
            "erase": "Erase failed",
            "internal": "Unexpected error",
        }
        prefix = prefixes.get(stage, "Failed")
        message = str(message or "Unknown error.")
        self.progress.stop()
        self.progress.configure(mode="determinate")
        self.percent_label.configure(text="")
        headline = "%s: %s" % (prefix, message)
        try:
            self.stage_label.configure(text=headline, fg=BAD)
            self.status_line.configure(text="%s - see the Log tab for details." % prefix)
            self._set_badge("Failed", BAD, PILL_BAD)
            self._show_help("%s\nFull details are in the Log tab." % message, "bad")
        except tk.TclError:
            pass
        self._append_log("", None)
        self._append_log("FAILED (%s): %s" % (stage or "job", message), "err")
        try:
            self.nb.select(self.tab_log)
        except tk.TclError:
            pass
        try:
            messagebox.showerror(prefix, "%s\n\nFull details are in the Log tab." % message, parent=self)
        except tk.TclError:
            pass

    def _finish_cancelled(self, message):
        if self._terminal_seen:
            return
        ctx = self.ctx
        user_stopped = bool(ctx is not None and ctx.cancel_event.is_set())
        self._finish_common(user_stopped)
        message = str(message or ("Stopped by user." if user_stopped else "Cancelled."))
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="")
        try:
            self._set_badge("Stopped", MUTED, PILL_NEUTRAL)
            self._set_stage_text(message, MUTED)
            if user_stopped:
                again = "ERASE FLASH" if self._busy_mode == "erase" else "FLASH"
                self._show_help("Stopped by user. Nothing else is being sent to the board; press %s to start again." % again, "warn")
            else:
                self._show_help(message, "warn")
        except tk.TclError:
            pass
        self._append_log("CANCELLED: " + message, "warn")
        self._append_log("", None)

    def _detect_done(self, data):
        if self._terminal_seen:
            return
        dev = dict(data.get("dev") or self.device or {})
        self.device = dev
        self.device_port = self._active_port
        self._terminal_seen = True
        self.ctx = None
        self.worker = None
        self._set_busy(False)
        self._update_hw_label()
        parts = []
        if dev.get("chip"):
            parts.append(dev["chip"])
        if dev.get("crystal"):
            parts.append("crystal " + dev["crystal"])
        if dev.get("flash"):
            parts.append("flash " + dev["flash"])
        if dev.get("mac"):
            parts.append("MAC " + dev["mac"])
        text = "Device detected on %s: %s. Ready to flash." % (self._active_port, ", ".join(parts) or "ESP8266")
        self.progress.stop()
        self.progress.configure(mode="determinate", value=0)
        self.percent_label.configure(text="")
        try:
            self._set_stage_text(text, GOOD)
            self._set_badge("Detected", GOOD, PILL_OK)
            self._show_help("Device detected on %s. Flash size comes from the board; SPI mode from the image header." % self._active_port, "good")
        except tk.TclError:
            pass
        self._append_log("DETECT OK: " + text, "ok")
        self._append_log("", None)

    # -- events from the worker ------------------------------------------
    def _handle_event(self, kind, data):
        data = data or {}
        if kind == "stage":
            text = data.get("text") or ""
            if data.get("indeterminate"):
                self._progress_indeterminate(text)
            else:
                value = data.get("progress")
                self._progress_determinate(None if value is None else float(value) * 100.0, text)
                try:
                    self.stage_label.configure(fg=TEXT)
                    self.status_line.configure(text=text)
                except tk.TclError:
                    pass
        elif kind == "progress":
            overall = float(data.get("overall", 0.0))
            pct = int(data.get("overall_pct", round(overall * 100)))
            text = data.get("text") or ""
            self._progress_determinate(overall * 100.0, text, "%d%%" % pct)
            try:
                self.stage_label.configure(fg=TEXT)
                self.status_line.configure(text=text)
            except tk.TclError:
                pass
            if not self._terminal_seen:
                self._set_badge("Erasing" if self._busy_mode == "erase" else "Flashing", ACCENT, PILL_BLUE)
        elif kind == "device":
            for key, val in data.items():
                if val:
                    self.device[key] = val
            if self.device and not self.device_port:
                self.device_port = self._active_port
            self._update_hw_label()
        elif kind == "plan":
            entries = data.get("entries") or []
            self._append_log("Flash plan: size=%s mode=%s freq=%s | %s" % (
                data.get("flash_size"), data.get("mode"), data.get("freq"),
                ", ".join("%s %s @ %s" % (e.get("label"), e.get("name"), core.format_addr(e.get("offset", 0))) for e in entries)), "dim")
        elif kind == "entries":
            self.built_entries = data.get("entries") or []
        elif kind == "detect_done":
            self._detect_done(data)
        elif kind == "success":
            self._finish_success(data)
        elif kind == "failed":
            self._finish_failed(data.get("stage", "flash"), data.get("message", "Unknown error."))
        elif kind == "cancelled":
            self._finish_cancelled(data.get("message", "Stopped."))

    def _handle_ask_retry(self, req):
        kind = req.get("kind", "connect")
        port = req.get("port") or self._selected_port()
        detail = re.sub(r"\s+", " ", str(req.get("detail") or "")).strip()
        if len(detail) > 320:
            detail = detail[:317] + "..."
        if kind == "port_busy":
            title = "Serial port busy"
            if os.name == "nt":
                steps = (
                    "1. Close any serial monitor, terminal or other program that is using %s.\n"
                    "2. Unplug the USB cable from the board and plug it back in.\n"
                    "3. If the port name changed, click Cancel, press Refresh and select the new port.\n"
                    "4. Click Retry to try again.\n"
                ) % port
                banner_help = FLASH_HELP_PORT
            else:
                steps = (
                    "1. Close any serial monitor, terminal or other program that is using %s.\n"
                    "2. No permission? Run: sudo usermod -aG dialout $USER  (then log out and back in),\n"
                    "   or install the bundled udev rule (see README.txt) so the port is always accessible.\n"
                    "3. Unplug the USB cable from the board and plug it back in.\n"
                    "4. If the port name changed, click Cancel, press Refresh and select the new port.\n"
                    "5. Click Retry to try again.\n"
                ) % port
                banner_help = (
                    "The serial port could not be opened. Close any serial monitor using the port, check "
                    "that your user is in the dialout group, replug the USB cable, then click Retry."
                )
            text = (
                "The serial port %s could not be opened.\n\n"
                "What to do:\n"
                "%s\n"
                "%s"
            ) % (port, steps, ("Details: " + detail) if detail else "")
            banner = "%s\n%s" % (banner_help, ("Details: " + detail) if detail else "")
        else:
            title = "Board not responding"
            text = (
                "The ESP8266 board on %s did not answer.\n\n"
                "Put the board in flash mode manually:\n"
                "1. Press and HOLD the FLASH (GPIO0) button on the board.\n"
                "2. Press the RST button once while still holding FLASH.\n"
                "3. Keep holding FLASH and click Retry below.\n"
                "4. Release FLASH as soon as the upload starts.\n\n"
                "If your board has no FLASH/RST buttons: connect GPIO0 to GND, press RST once\n"
                "(or replug the board), click Retry, then remove the GPIO0-to-GND link.\n\n"
                "%s"
            ) % (port, ("Details: " + detail) if detail else "")
            banner = "%s\n%s" % (FLASH_HELP_CONNECT, ("Details: " + detail) if detail else "")
        try:
            self._show_help(banner, "warn")
            self._set_badge("Waiting", WARN, PILL_WARN)
            self._append_log("", None)
            self._append_log("%s on %s: %s" % (title, port, detail or "no details"), "warn")
        except tk.TclError:
            pass
        answer = False
        try:
            answer = bool(messagebox.askretrycancel(title, text, parent=self))
        except tk.TclError:
            answer = False
        finally:
            try:
                req["reply"] = answer
                req["event"].set()
            except Exception:
                pass
        if answer:
            self._append_log("Retry requested - continuing on %s..." % port, "dim")
            try:
                self._set_badge("Working", ACCENT, PILL_BLUE)
                if kind == "connect":
                    self._set_stage_text("Waiting for the board on %s... (hold FLASH, press RST once, release FLASH when the upload starts)" % port, ACCENT)
                    self._show_help(FLASH_HELP_CONNECT, "warn")
                else:
                    self._set_stage_text("Waiting to reopen %s..." % port, ACCENT)
            except tk.TclError:
                pass
        else:
            try:
                self._set_badge("Working", ACCENT, PILL_BLUE)
                self._show_help("")
            except tk.TclError:
                pass

    def _pump(self):
        if getattr(self, "_in_pump", False):
            self.after(50, self._pump)
            return
        self._in_pump = True
        try:
            for _ in range(400):
                try:
                    msg = self.q.get_nowait()
                except queue.Empty:
                    break
                try:
                    tag = msg[0]
                    if tag == "log":
                        self._append_log(msg[1], msg[2] if len(msg) > 2 else None)
                    elif tag == "event" and len(msg) >= 3:
                        self._handle_event(msg[1], msg[2])
                    elif tag == "ask_retry":
                        self._handle_ask_retry(msg[1])
                    elif tag == "worker_done":
                        pass
                except tk.TclError:
                    pass
                except Exception:
                    try:
                        self._append_log(traceback.format_exc(), "err")
                    except Exception:
                        pass
        finally:
            self._in_pump = False
        try:
            if self.winfo_exists():
                self.after(50, self._pump)
        except tk.TclError:
            pass

    # -- window close -----------------------------------------------------
    def _on_close(self):
        if self.busy:
            try:
                if not messagebox.askyesno(APP_NAME, "A job is still running.\n\nStop it and close the program?", parent=self):
                    return
            except tk.TclError:
                pass
            ctx = self.ctx
            if ctx is not None:
                ctx.cancel_event.set()
            worker = self.worker
            if worker is not None and worker.is_alive():
                worker.join(timeout=6.0)
        try:
            self._save_settings()
        except Exception:
            pass
        try:
            if self.log_file is not None:
                self.log_file.close()
        except Exception:
            pass
        try:
            self.destroy()
        except tk.TclError:
            pass


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------

def _enable_dpi_awareness():
    if os.name == "nt":
        try:
            import ctypes
            try:
                ctypes.windll.shcore.SetProcessDpiAwareness(1)
            except Exception:
                ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass


def _run_selftest(report_path, project=None):
    """Headless self test; a windowed exe has no stdout so the result goes to a JSON file."""
    rc = 1
    try:
        rc = core.run_selftest(report_path, project)
    except Exception as exc:
        try:
            with open(report_path, "w", encoding="utf-8") as fh:
                json.dump({"app": APP_NAME, "version": APP_VERSION, "ok": False,
                           "error": "%s: %s" % (type(exc).__name__, exc),
                           "traceback": traceback.format_exc()}, fh, indent=2)
        except Exception:
            pass
    return rc


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    if "--selftest" in argv:
        idx = argv.index("--selftest")
        rest = argv[idx + 1:]
        report = rest[0] if rest else os.path.join(tempfile.gettempdir(), "esp8266-flasher-selftest.json")
        project = rest[1] if len(rest) > 1 else None
        return _run_selftest(report, project)
    _enable_dpi_awareness()
    preset = None
    for arg in argv:
        if arg and not arg.startswith("-") and os.path.exists(arg):
            preset = os.path.abspath(arg)
            break
    app = FlasherApp(preset_path=preset)
    app.mainloop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
