# ESP Flasher for Android — v1.1.0

USB-OTG BIN flasher for **ESP8266 / ESP8285** boards, built as a native Java Android app. It follows the look and workflow of the Windows **ESP8266-Flasher** tool and flashes pre-built `.bin` images straight from an Android phone through a USB-OTG adapter. It can also erase the entire flash chip with one tap.

| | |
|---|---|
| App name | **ESP Flasher** |
| Developer | **Isfat Robin** |
| Version | **1.1.0** (`versionCode` 110) |
| Package | `com.esp8266flasher` |
| APK | **ESP8266-Flasher.apk** (from [Releases](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest)) |
| Min Android | **5.0** (API 21) |
| Target SDK | 34 (compiled against API 35) |
| Permissions | none declared (no internet, no storage, no location) |

> **Hardware note:** the protocol core is verified with the included JVM self-test; real phone + USB-OTG + board combinations vary by cable, adapter and USB-UART bridge. Test with your hardware before relying on it for production.

---

## Download and install

1. Download **[`ESP8266-Flasher.apk`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher.apk)** to the phone (or copy it over USB / Bluetooth / cloud drive).
   - Size: 415,881 bytes · SHA-256: `fb0e4962cc877d919e2c7a184002d610f787bf472e9f2ed15734f49a7d74bb87`.
2. Open the APK on the phone and allow **"Install unknown apps"** for the file manager when Android asks (Android 8+ asks per app).
3. Launch **ESP Flasher**. The header shows `ESP Flasher`, `by Isfat Robin - v1.1.0`.
4. Connect the ESP8266 board through a USB-OTG adapter and a real USB **data** cable (see [Hardware / USB-OTG notes](#hardware--usb-otg-notes)).

The app has **no project-folder build** — Android cannot run the PlatformIO toolchain. It flashes pre-built `.bin` images only. Build firmware/filesystem images on Windows or Linux (or download them from the firmware project's Releases) and copy the `.bin` to the phone.

---

## Flashing steps

1. **Firmware files** — pick one of the two exclusive modes at the top of the card:
   - **Full Program (.bin)** — tap the **Full program .bin** slot and pick one merged full-program `.bin` (firmware + filesystem in a single image, address default `0x000000`). The whole chip content (firmware, filesystem, settings) is replaced by that one file. **Use this for FAMHOTSPOT's `FAMHOTSPOT-NodeMCU-4MB-full.bin`.**
   - **Firmware + LittleFS** — Firmware.bin and LittleFS / SPIFFS are independent switches, both **ON by default**. Tap the **Firmware.bin** slot to pick a firmware `.bin` (address default `0x000000`); tap the **LittleFS / SPIFFS** slot to pick a filesystem `.bin` (address default `0x300000`). Each slot has its own address field and remove (X) button. You can flash a firmware-only `.bin`, a filesystem-only `.bin`, or both. If a switch is ON but its slot is empty, that slot is skipped with a note in the plan box (for example "Firmware.bin is ON but no firmware file is selected - skipped.").
   - Picking a file for a slot whose switch is OFF turns that slot's switch back ON automatically. The other slot's switch is not changed. Tap **Both ON** to turn both switches back ON.
   - Switching modes never deletes files: the other mode's selected `.bin` files stay saved but disabled (dormant) and come back when you switch back. The mode itself is saved across restarts.
2. **Connection** — pick the USB serial adapter (tap the refresh button if the list is empty), choose the baud rate (`Auto` by default; Auto tries 921600, 460800, 230400 and finally 115200), and leave *Manual boot mode* off.
3. Optionally tap **Detect Device** to read the chip, chip ID, MAC, crystal and flash size. Detection only reads; nothing is written to flash.
4. Leave **Flash options** on `Auto`, or override SPI mode (QIO/QOUT/DIO/DOUT), frequency (40/26/20/80 MHz) or flash size (256 KB – 16 MB). The plan box shows the resolved settings and final write layout, and turns red if files overlap, do not fit the flash size, or an address is invalid.
5. Tap **FLASH**. The first time, Android shows its USB permission dialog — tap **OK**. Do not unplug the board or close the app while flashing.
6. When flashing and MD5 verification finish, the board is reset and starts the new firmware. A *Flash complete* dialog lists baud rate, flash settings, device and every image written.

**STOP** requests a safe stop at the next protocol check; the board may then contain partial data, so flash again to recover it.

---

## Full flash erase (destructive)

To wipe the whole chip instead of flashing a file, use the red destructive section at the bottom of **Flash options**:

1. Connect the board and pick its USB serial device. **No firmware or filesystem `.bin` is needed** — **ERASE FULL FLASH** is enabled whenever a device is selected and no job is running.
2. Tap **ERASE FULL FLASH** and confirm the warning dialog.
3. The app connects at 115200 baud, detects the chip, uploads the esptool stub and sends the full chip-erase command (`ESP_ERASE_FLASH = 0xD0`), then hard-resets the board. This can take up to about 2 minutes — do not unplug the board.

Everything on the board is erased to blank `0xFF`: firmware, filesystem, settings, Wi-Fi configuration and saved data. The board will not boot until you flash firmware again. If the erase is stopped or fails, retry or flash firmware to recover the board.

---

## Manual boot mode (connection troubleshooting)

With **Manual boot mode** off (the default), the app connects in three steps:

1. **Already in flash mode?** It first sends a quick SYNC probe without touching DTR/RTS (two bursts, no reset). A board already sitting in the ROM loader connects immediately.
2. **Auto-reset.** If the board was running firmware, up to three rounds of normal esptool DTR/RTS reset sequences are tried, alternating the NodeMCU-style pulse and the classic esptool pulse. Each round sends a 3-frame SYNC burst (80 ms apart) and waits for the reply.
3. **No-reset fallback window.** If auto-reset still fails (for example the adapter/board does not wire DTR/RTS to EN/GPIO0), the stage text shows **"Auto-reset failed. Hold BOOT, tap RESET, release BOOT..."** and the app keeps sending SYNC bursts without resetting for about 15 seconds. Hold **BOOT**, tap **RESET** and release **BOOT** during that window to complete the connection.

You can also turn on **Manual boot mode** in the Connection card to skip steps 1–2:

1. Hold **BOOT** (GPIO0), tap **RESET**, release **BOOT**.
2. Tap **Detect Device**, **FLASH** or **ERASE FULL FLASH**.

With Manual boot mode on, the app skips the reset pulse and talks to the already-running loader.

---

## Features

- **Two exclusive flash modes: Full Program (.bin) or Firmware + LittleFS.** *Full Program* flashes one merged full-program `.bin`; *Firmware + LittleFS* has independent Firmware.bin / LittleFS-SPIFFS switches (both ON by default, saved across restarts), separate slots, Remove buttons and validated hex flash addresses. Files of the inactive mode stay saved but disabled. Firmware-only, filesystem-only and both-in-one flashes all work without a project folder.
- **Full flash erase** of the entire SPI flash chip to blank `0xFF` using the stub-only `ESP_ERASE_FLASH` (`0xD0`) command, matching esptool.py. It needs no `.bin` file, requires destructive confirmation, runs at 115200 baud, has a 120-second erase timeout followed by a hard reset.
- **ESP8266 ROM loader + esptool stub:** sync, chip/flash detection, stub upload, optional high-baud switch, block writes, per-image MD5 verification, reboot into the new firmware, and automatic fallback to the next lower baud rate when a high-baud attempt fails.
- **Robust connect:** checks whether the board is already in flash mode before pulsing DTR/RTS, alternates two reset pulse flavors over three rounds, tolerates the ROM's 74880-baud boot log noise while waiting for a SLIP frame, and after failed auto-reset keeps polling without reset for about 15 seconds while the stage text asks for BOOT + RESET.
- **USB failure diagnostics:** transport read statistics are appended to the log and to the connection error.
- **Header handling:** a valid ESP8266 firmware image (`0xE9` magic, at most 16 segments, address `0x000000`) has its flash mode / frequency / size header bytes updated to the resolved settings before flashing, using esptool-compatible rules. Raw binaries and images at other addresses are only padded to 4 bytes with `0xFF`.
- **Flash plan preview** with overlap/out-of-range validation, explicit Full Program / Firmware + LittleFS / firmware only / filesystem only labels and skip notes, and a 16 MB limit per image (empty files and files over 16 MB are rejected).
- **File access via Android's Storage Access Framework** (`ACTION_OPEN_DOCUMENT`) — no storage permission needed. Selected files are remembered across app restarts using persistable URI permissions.
- **USB-OTG support** through the vendored felHR85 UsbSerial stack: CH340/CH341, CP210x, FTDI, PL2303 and CDC ACM bridges. Devices are listed with a refresh button and identified by a stable `vid:pid:port` key.
- **Android USB permission flow** per device, requested only when you tap Detect, Flash or Erase, with a retry prompt if permission is denied.
- **Log tab** with **Copy**, **Share** and **Clear**, live colour-coded log lines, and a persistent log file.
- **Light / dark theme** toggle in the header. The choice is saved; toggling recreates the screen and is blocked while a job or file load is running.
- **State restore:** selected files (including dormant mode files), flash mode, flash-option switches, addresses, baud/mode/frequency/size, manual-boot switch, device key and theme survive theme changes and app restarts. The detected-chip panel is restored when the same adapter is still connected.
- **Portrait**, single-activity UI built entirely in code; keeps the screen on while a job is running.

---

## Scope: Android vs Windows / Linux

| | Windows / Linux tool | Android app |
|---|---|---|
| PlatformIO / Arduino project build | Yes, offline bundled toolchain | **No** |
| Flash firmware `.bin` from file | Yes (BIN files mode) | **Yes** |
| Flash filesystem `.bin` from file | Yes (independent option) | **Yes** (Firmware + LittleFS mode) |
| Merged full-program `.bin` | Yes (single BIN at `0x000000`) | **Yes** (Full Program `.bin` mode) |
| Detect chip / MAC / flash info | Yes | Yes |
| Full flash erase (entire chip to 0xFF) | Yes (ERASE FLASH) | **Yes** (ERASE FULL FLASH) |
| Flash options (mode / frequency / size) | Yes | Yes |
| Auto baud with fallback | Yes | Yes |
| Serial port selection | Desktop serial ports | USB-OTG serial adapters only |
| Read / dump flash | No | No |
| ESP32 support | No (ESP8266 tool) | No (ESP8266 / ESP8285 only) |

**Apart from full flash erase, the Android app only writes pre-built `.bin` files.** Building a PlatformIO or Arduino project requires the desktop toolchain; use the Windows or Linux ESP8266-Flasher to build `firmware.bin` (and a filesystem image if wanted), copy the `.bin` to the phone, and flash it with this app.

Like the desktop tool, this is an **ESP8266 / ESP8285** flasher — the embedded stub and protocol target the ESP8266 ROM loader; ESP32 chips are rejected with a clear error.

---

## Hardware / USB-OTG notes

- **Phone support:** the phone must support USB host mode (USB-OTG). The app declares `android.hardware.usb.host` as *not required* so it still installs on phones without OTG; in that case the Connection card explains that a host-capable phone is needed.
- **Cable / adapter:** use a USB-OTG adapter (USB-C or micro-USB to USB-A) and a real USB **data** cable to the board. Charge-only cables will not enumerate.
- **USB-UART bridge:** the board (NodeMCU, Wemos D1 mini, ...) or a bare ESP8266 with a USB-UART adapter must use a supported bridge: CH340/CH341 (most NodeMCU/Wemos clones), CP210x, FTDI, PL2303 or CDC ACM. Unsupported or misbehaving clones will not appear in the device list.
- **Power:** ESP8266 boards draw roughly 70–250 mA with peaks above 400 mA during flash writes. Most phones with OTG supply enough, but some phones limit OTG current and the board may brown out or disconnect. If the device drops off during connect or flash, use a **powered OTG hub** or power the board separately from a stable 3.3 V / 5 V source **with a common ground**.
- **Auto-reset wiring:** DTR/RTS auto-reset works on standard NodeMCU/Wemos boards. Some bare boards or adapters do not wire DTR/RTS to EN/GPIO0 — the app falls back to a no-reset polling window (hold BOOT, tap RESET when the stage text asks), or turn on **Manual boot mode** and put the board into flash mode before tapping Detect/Flash.
- **Close other serial apps:** only one app can hold the USB device. Close serial monitor / terminal apps before detecting or flashing.
- Keep the app in the foreground while flashing; the screen stays on during a job, but switching apps can pause or kill the job.
- Android's USB permission is granted per device and can be revoked when the device is unplugged; simply allow the prompt again.

---

## Logs and settings

- **Settings** are stored in `SharedPreferences` (`esp_flasher_prefs`), private to the app: theme, last file URIs/names, active flash mode, Firmware.bin / LittleFS-SPIFFS switches, flash addresses, baud, mode, frequency, flash size, manual-boot switch and selected USB port key.
- **Log file:** `Android/data/com.esp8266flasher/files/logs/esp-flasher.log` on the phone's shared storage (app-specific external directory; falls back to internal app files directory if external storage is unavailable). The Log tab shows the exact path of the current file.
- No storage permission is needed for the log. The file is rotated to `esp-flasher.log.old` when it exceeds 2 MB, and the last 250 lines are loaded into the Log tab on a cold start. **Clear** empties the file from the Log tab.
- Each session starts with the banner `ESP Flasher v1.1.0 - developed by Isfat Robin`, followed by a note that building PlatformIO projects is not available on Android.

---

## Troubleshooting

- **No USB serial device found** — check that the OTG adapter is seated, the cable is a data cable, the phone supports USB host mode, and the board uses a supported USB-UART bridge. Tap the refresh button after plugging in.
- **"Connection failed" / `Failed to connect to ESP8266: Timed out waiting for packet header`** — the serial adapter is present but the ESP8266 ROM loader did not answer SYNC at 115200. Read the appended `Connection diagnostics: USB serial received N byte(s) in M read callback(s)` line:
  - `N = 0` means Android never delivered any data from the board — check the USB-UART bridge/chip, try another OTG adapter/cable, close other serial apps, or try a powered hub. Also try Manual boot mode.
  - `N > 0` but still no connection means bytes arrive but no valid SYNC reply was matched — use the BOOT + RESET manual sequence during the fallback window, keep baud on `Auto`/`115200`, and check board power/grounding.
  - If auto-reset never works on your board/adapter, enable **Manual boot mode**, put the board into flash mode by hand, then tap Detect/Flash/Erase. Replug the board and allow the USB permission prompt again after changing cables.
- **USB permission denied** — tap *Try again* and choose **OK** in the system dialog; if denied permanently, unplug and replug the board first.
- **Flash failed at a high baud rate** — keep baud on **Auto** so the app falls back to lower speeds, or select **115200**.
- **"Could not load file" on startup** — Android may have revoked the saved file permission (for example after moving/deleting the file); pick the file again. The slot is cleared automatically when this happens.
- **Board stops responding after a stop, failure or full erase** — flash firmware again; the ROM loader can be re-entered with Manual boot mode.
- **UI details** — the app is portrait-only and built for Android 5.0+. On very small screens the Flash tab scrolls; the bottom status card stays pinned.

---

## Credits

- Protocol ported from **esptool.py 3.0**, pure Java in `src/com/esp8266flasher/core`.
- USB serial drivers: **felHR85 UsbSerial** by Felipe Herranz (MIT License), vendored in `src/com/felhr/` with a small `blockingWrite` patch in `UsbSerialDevice.java`; okio 2.1.0 and stream 1.2.1 jars are bundled for it.
- The previous transport jar **usb-serial-for-android 3.12.0** by Mike Castleman and contributors (MPL-2.0) remains in `libs/` but is unused.
- App, UI and Android integration: **Isfat Robin**.

## License

MIT License — Copyright (c) 2026 Isfat Robin. See [../LICENSE](../LICENSE).
Third-party components keep their own licenses (see `src/com/felhr/LICENSE.txt` and `libs/README.txt`).
