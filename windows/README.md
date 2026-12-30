# ESP8266 Flasher — Windows

**Version 1.1.0** · Portable, self-contained Windows tool that builds and flashes ESP8266 projects (NodeMCU, ESP-12E and other ESP8266 boards) without Python or PlatformIO installed on the PC.

## Download

Download **[`ESP8266-Flasher-Portable.exe`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Portable.exe)** from the [Releases page](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest).

- Single-file portable build: copy it anywhere and double-click it, no other files needed beside it.
- The first start takes a little longer while it unpacks its bundled runtime to a temporary folder.
- Works offline; no Python or PlatformIO installation is required.
- Install the USB-serial driver for your board once in Windows (for example **CP210x** or **CH340**), then plug in the board.
- SHA-256: `9f8dcac833b37d5767ff3ea3be0437f2fa2e3b6c6cf42fd6c3c9acd9e50f1dbc`.

## Quick start

1. Double-click **ESP8266-Flasher-Portable.exe**.
2. Choose what to flash:
   - **Select Project Folder** — a PlatformIO project (`platformio.ini`) or a plain Arduino sketch folder (`.ino` + sources, no `platformio.ini` needed). The project is built from source and then flashed.
   - **Select BIN File** — pick a ready-made `.bin` image. This works with:
     - one **merged full-program image** (firmware + filesystem, normally at `0x000000`) — the full 4 MB image covers both firmware and LittleFS regions;
     - a single `firmware.bin` (at `0x000000`);
     - `Firmware.bin...` and `LittleFS/SPIFFS.bin...` buttons to place files directly into each slot.
   - Project folder and single-BIN selection are mutually exclusive. Press **Deselect Folder** to return to single-BIN mode.
3. Pick the serial port (USB-serial boards are selected automatically; press **Refresh** after plugging in the board) and leave **Baud** on **Auto**.
4. Press **FLASH**. The tool writes and verifies every file and restarts the board.
5. Press the red **ERASE FLASH** button to wipe the whole chip to blank `0xFF` (no project or `.bin` needed).

> Full Program flashing replaces settings, vouchers and web pages on the board. Back up the device first if its firmware offers a backup API (for example `/admin/api/backup`).
>
> **Windows SmartScreen:** the portable exe is not code-signed. If Windows shows "Windows protected your PC", click **More info → Run anyway**.

## Project folder mode

- **PlatformIO projects** (`platformio.ini`) are built with the bundled offline PlatformIO toolchain. Board, flash mode/size/frequency, filesystem type and offset come from `platformio.ini`. Offline libraries are used from the bundled cache and the project's `lib/` folder; if a project lists extra `lib_deps` not in the cache, PlatformIO downloads them on the first build (internet required once).
- **Arduino sketch folders** (no `platformio.ini` needed) get a temporary `platformio.ini` generated in a private build copy; the selected folder is never modified. Board/flash options are read from `.vscode/arduino.json` when present, otherwise NodeMCU 1.0 (ESP-12E, 4 MB) defaults are used. The filesystem type is detected automatically: LittleFS when the sketch uses LittleFS, otherwise SPIFFS. If the `data/` folder is too large for an old Arduino config's small filesystem, the tool logs a warning and uses the board's 4 MB layout (1 MB LittleFS at `0x300000`).
- Old esp8266_deauther-style sketches that need `<StringSplitter.h>` or `<dhcpserver.h>` work via compatibility headers bundled in the runtime.
- Projects without a `data/` folder flash firmware only; the filesystem switch and Full Program are disabled for them.

### Flash options (project folder)

- **Firmware.bin** — ON by default; builds and flashes firmware.
- **LittleFS/SPIFFS** — ON by default; builds and flashes the filesystem image.
- **Full Program** — active automatically when both switches are ON (the normal case). Clicking it turns both ON. Turning either switch OFF afterwards changes the job to firmware-only or filesystem-only.
  - Full Program: replaces settings, vouchers and pages.
  - Firmware only: keeps the existing filesystem/settings — useful for firmware updates.
  - Filesystem only: builds and flashes just the filesystem.
  - Projects without `data/` can only flash firmware.

## Single BIN mode

- **Firmware.bin** and **LittleFS/SPIFFS** are independent options, both ON by default. Each slot has its own file chooser, Remove button, description and flash address.
- Pick only a firmware `.bin`, only a filesystem `.bin`, or both. If both slots hold files, the plan is **Full Program**.
- Companion files (`firmware.bin` + `littlefs.bin` / `spiffs.bin` in the same folder) are detected automatically and fill the other slot only when that slot is empty: firmware at `0x000000`, filesystem at `0x300000` (4 MB layout).
- An option that is ON with no file is skipped with an explicit note, so one empty slot never blocks flashing the other file.
- Selecting a project folder keeps your BIN selections saved but disabled (dormant) while the folder is active. Removing a file only clears the selection in the app; the file on disk is never deleted.
- **Merged full-program `.bin`:** select it with **Select BIN File** and leave the firmware address at `0x000000`. It is written as one image and includes both firmware and filesystem.

## Full flash erase (destructive)

- Press the red **ERASE FLASH** button next to FLASH. Only a serial port and connected board are needed — no project folder or `.bin` file.
- Erases the entire SPI flash chip to blank `0xFF`: firmware, filesystem, settings, Wi-Fi configuration and saved data are permanently removed. The board cannot boot until firmware is flashed again.
- A confirmation dialog appears first; this cannot be undone.
- Erase always runs at 115200 baud, uploads the esptool stub and can take up to about 2 minutes. Do not unplug the board during erase. The board resets when finished.
- For a non-USB serial port the tool warns before trying; prefer the USB-serial COM port of the board.

## What is detected automatically

- **Detect Device** reads chip, crystal, flash size and MAC from the board. The board's flash size is used for flashing.
- **Baud:** Auto starts fast and falls back automatically if the adapter does not like it; a fixed rate can also be selected.
- Flash size, SPI mode and frequency come from the board and the image header. Build settings come from `platformio.ini` or generated defaults.
- Every written file is verified and the board is restarted via RTS after flashing.
- Progress shows overall percentage, current-file percentage and uploaded amount.

## If flashing does not start

- **Board does not answer:** hold the **FLASH/BOOT (GPIO0)** button, press **RST** once while holding it, click **Retry** in the dialog, then release FLASH when upload starts. Some boards also need to be put in boot mode manually before clicking FLASH again.
- **Port is busy:** close any serial monitor or other program using the port, replug the USB cable and click **Retry**.
- Use a real **USB data cable**, not a charge-only cable; try another USB port or select 115200 baud.
- An instruction banner stays above the FLASH button whenever a retry is needed.

## Window, logs and settings

- **Flash tab:** source, connection, flash options, pinned **FLASH** / **ERASE FLASH** buttons and progress bar (always visible).
- **Log tab:** full build / esptool log and error details; **Copy Log**, **Clear Log**, **Open Log Folder**.
- Session logs are also written to `%LOCALAPPDATA%\ESP8266-Flasher\logs\`.
- **Light / Dark** button switches the theme.
- Last source, port, baud rate and theme are saved in `settings.json` beside the exe (or `%APPDATA%\ESP8266-Flasher\settings.json` if the folder is read-only).
- A project folder or `.bin` file can be dropped onto the exe or passed as a command-line argument to preselect it.
- Window is 900 × 700 on normal screens, down to 760 × 520 on small screens; option cards scroll while FLASH stays pinned.

## Command line (optional)

```text
ESP8266-Flasher-Portable.exe --selftest report.json [project-folder]
```

Runs the built-in offline checks (bundled runtime, tool discovery, esptool erase command check and, when a project folder is given, a full test build) and writes a JSON report. Nothing is flashed and no window opens.

## Files in the release package

```text
ESP8266-Flasher-Portable.exe   self-contained portable program (v1.1.0)
```

The portable exe contains the bundled Python, PlatformIO, ESP8266 toolchain, esptool and Arduino compatibility headers. The source code lives in `windows/app/` of this repository; the release runtime is not stored in Git.

## License

MIT License — Copyright (c) 2026 Isfat Robin. See [../LICENSE](../LICENSE).
