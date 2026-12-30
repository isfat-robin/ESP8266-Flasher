# ESP8266 Flasher — Linux x86_64

**Version 1.1.0** · Same ESP8266-Flasher GUI and workflow as the Windows tool, ported to Linux. Everything needed to build PlatformIO ESP8266 projects and flash boards is included in the release archive — no Python, PlatformIO or toolchain installation is required.

## Download

Download **[`ESP8266-Flasher-Linux-x86_64.tar.gz`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Linux-x86_64.tar.gz)** (280.5 MB) from the [Releases page](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest).

- SHA-256: `1ad6a29d620de4c40c1c437507bb72928f97d5047f1e91184335fdbf749da306`.

## Quick start (portable, no installation)

```bash
tar -xzf ESP8266-Flasher-Linux-x86_64.tar.gz
cd ESP8266-Flasher-Linux
chmod +x ESP8266-Flasher install.sh
./ESP8266-Flasher
```

If you copied the folder from Windows, make the files executable first:

```bash
chmod +x ESP8266-Flasher install.sh
```

Keep `ESP8266-Flasher` next to the `runtime/` folder; it needs the bundled runtime.

## What is inside the release archive

```text
ESP8266-Flasher              Portable single-file executable (PyInstaller)
runtime/python/              Bundled Python 3.13 + PlatformIO Core 6.2 + pyserial
runtime/pio-home/            Offline ESP8266 build toolchain:
                               espressif8266 platform 4.2.1
                               Arduino ESP8266 core 3.30102.0 (3.1.2)
                               xtensa-lx106-elf toolchain
                               esptool.py 3.0, tool-esptool, scons,
                               mkspiffs, mklittlefs
runtime/offline-libs/        Offline libraries (nodemcuv2 / ESPAsyncTCP)
runtime/arduino-compat/      Compatibility headers for older Arduino sketches
app/                         Python sources and build_linux.py
settings.json                Default settings (saved next to the executable)
install.sh                   Optional installer
99-esp8266-flasher.rules     udev rule for common USB-serial adapters
esp8266-flasher.desktop      Desktop launcher template
```

## Using the tool

The workflow is the same as the Windows tool:

1. Connect the ESP8266 board with a USB **data** cable (CH340/CH341/CH343/CH9102, CP210x, FTDI, PL2303 or similar USB-serial adapter).
2. Choose what to flash:
   - **Select Project Folder:** a PlatformIO project (`platformio.ini`) or plain Arduino sketch folder (`.ino` + sources). The tool builds and flashes the project.
   - **Select BIN File:** pick one `.bin` image — for example a merged full-program image (written at `0x000000`, covering firmware + filesystem), or a standalone `firmware.bin`.
   - **Firmware.bin...** / **LittleFS / SPIFFS.bin...:** place files directly into their individual slots (`0x000000` and `0x300000` on a 4 MB layout).
3. Pick the serial port (use **Refresh** after plugging in the board) and leave **Baud** on **Auto**.
4. Press **FLASH** — the tool writes, verifies and restarts the board.
5. Press the red **ERASE FLASH** button to wipe the complete chip to blank `0xFF`.

### Project folder mode

- **PlatformIO projects:** board, flash mode/size/frequency, filesystem type and offset are read from `platformio.ini`. Offline libraries come from `runtime/offline-libs` plus the project's `lib/` folder. Extra `lib_deps` not in the offline cache are downloaded on first build (internet required once).
- **Arduino sketch folders:** a `platformio.ini` is generated inside a private build copy (the selected folder is never modified); board/flash options come from `.vscode/arduino.json` when present, otherwise NodeMCU 1.0 ESP-12E defaults. Filesystem type (LittleFS/SPIFFS) and the `data/` folder layout are detected automatically.
- Selecting a project folder turns **Full Program** on automatically (Firmware.bin and LittleFS/SPIFFS switches both ON by default). The switches can be toggled independently afterwards:
  - **Full Program** — build + flash firmware + filesystem (replaces settings, vouchers and pages).
  - **Firmware.bin only** — keeps the filesystem/settings; useful for updates.
  - **LittleFS / SPIFFS only** — builds and flashes just the filesystem.
- Projects without a `data/` folder get the filesystem switch and Full Program disabled and flash firmware only.

### Single BIN mode

- **Firmware.bin** and **LittleFS/SPIFFS** are independent options, both ON by default. Each slot has its own Choose/Remove buttons, description and hex flash address.
- You can flash firmware only, filesystem only, or both. An option that is ON with no file is skipped with an explicit note instead of blocking the other file.
- Companion `firmware.bin` + `littlefs.bin` / `spiffs.bin` files in the same folder fill the other slot automatically only when it is empty.
- A merged full-program `.bin` can be selected with **Select BIN File** (firmware address `0x000000`); it is written as one image covering both firmware and filesystem.
- Project folder and single-BIN selection are mutually exclusive. While a project folder is active, BIN selections stay listed but disabled (dormant); **Deselect Folder** brings them back.
- Remove only clears the app's selection — it never deletes the file on disk.

### Other features

- **Serial port list** with Refresh (USB-serial adapters first; built-in `/dev/ttyS*` ports pushed to the bottom).
- **Baud:** Auto (tries 921600, 460800, 230400, 115200 and falls back if a speed fails) or a fixed rate.
- **Detect Device:** reads chip type, MAC, flash size and flash mode.
- **Full flash erase:** red ERASE FLASH button wipes the entire chip to blank `0xFF` (firmware, filesystem, settings, Wi-Fi config and data). Destructive, needs no file, asks for confirmation first, runs at 115200 baud and can take up to about 2 minutes.
- Progress bar, pinned FLASH and ERASE FLASH buttons, retry dialogs, Log tab, light/dark theme, settings saved in `settings.json`.

## Full flash erase (destructive)

The ERASE FLASH button erases the complete SPI flash chip (esptool `erase_flash`) to blank `0xFF`. The board will not boot until firmware is flashed again. A warning dialog asks for confirmation first; this cannot be undone. Do not unplug the board during erase. The board is restarted when it finishes.

> A full flash overwrites the filesystem. Back up the device first if its firmware offers a backup API (for example `/admin/api/backup`).

## Serial port permission

On Linux a normal user may not be able to open `/dev/ttyUSB0` or `/dev/ttyACM0`. Use one of these:

- Run `./install.sh` once — it installs the udev rule and adds you to the `dialout` group (asks for sudo), then unplug/replug the board (log out/back in if the group changed).
- Or manually:

```bash
sudo cp 99-esp8266-flasher.rules /etc/udev/rules.d/
sudo udevadm control --reload-rules && sudo udevadm trigger
sudo usermod -aG dialout "$USER"
```

- Quick temporary test only: `sudo chmod a+rw /dev/ttyUSB0`.

## Optional installation

```bash
./install.sh                # copies to ~/.local/share/ESP8266-Flasher, adds ~/.local/bin/esp8266-flasher,
                            # desktop menu entry and udev / dialout setup (needs sudo)
./install.sh --no-system    # skip udev rule and dialout group
./install.sh --yes          # do not ask before sudo steps
./install.sh --prefix DIR   # install to another folder
```

After installation, start it from the application menu (**ESP8266 Flasher**) or with `esp8266-flasher`.

## Linux specifics

- Settings file: `settings.json` in the tool folder. If the folder is not writable (for example installed under `/opt`), it falls back to `~/.config/esp8266-flasher/settings.json`.
- Logs and temporary build/session files: `~/.local/state/ESP8266-Flasher/` (or `$XDG_STATE_HOME/ESP8266-Flasher`). The Log tab shows the current log file path.
- Fonts: DejaVu Sans / DejaVu Sans Mono.
- Mouse wheel works on X11 and Wayland (XWayland).
- **Open log folder** uses `xdg-open`.

## Requirements

- x86_64 Linux (tested on Debian 13; any modern glibc distribution should work), graphical desktop (X11 or Wayland with XWayland).
- USB data cable connected to the ESP8266 board (CH340/CH341/CH343/CH9102, CP210x, FTDI, PL2303 or similar).
- If the window fails to start because of missing X libraries:

```bash
sudo apt install libx11-6 libxft2 libfontconfig1 libxss1
```

## Troubleshooting

- **"could not be opened" / Permission denied:** install the udev rule or join the `dialout` group, then unplug and replug the board and press Retry/Refresh.
- **Port busy:** close any serial monitor or other flashing tool using the port. The bundled udev rule also tells ModemManager to ignore these adapters.
- **Failed to connect:** use a real USB data cable (not charge-only), try another USB port, or select 115200 baud. Some boards need GPIO0 connected to GND while resetting.
- **Verify failed at high baud:** keep baud on Auto so the tool retries at a lower speed, or select 115200.
- **Window does not start / missing X libraries:** install the packages listed under Requirements.
- **Do not move `ESP8266-Flasher` out of its folder** — it needs `runtime/` next to it.

## Command line (optional)

```bash
./ESP8266-Flasher --selftest report.json /path/to/project
./ESP8266-Flasher --help
```

## License

MIT License — Copyright (c) 2026 Isfat Robin. See [../LICENSE](../LICENSE).
