<p align="center">
  <img src="assets/icon.png" width="104" alt="ESP8266 Flasher icon">
</p>

<h1 align="center">ESP8266 Flasher</h1>

<p align="center">
  <strong>Cross-platform ESP8266 / ESP8285 flashing toolkit for Windows, Linux &amp; Android</strong><br>
  Build and flash PlatformIO / Arduino projects, flash prebuilt BIN images, or erase the whole chip — by <a href="https://github.com/isfat-robin">Isfat Robin</a>.
</p>

<p align="center">
  <a href="https://github.com/isfat-robin/ESP8266-Flasher/releases/latest">
    <img src="https://img.shields.io/github/v/release/isfat-robin/ESP8266-Flasher?style=for-the-badge&label=Release&color=0A84FF" alt="Latest release">
  </a>
  <img src="https://img.shields.io/badge/License-MIT-yellow?style=for-the-badge" alt="MIT License">
  <img src="https://img.shields.io/badge/Platforms-Windows%20%7C%20Linux%20%7C%20Android-2EA44F?style=for-the-badge" alt="Platforms">
  <img src="https://img.shields.io/badge/Target-ESP8266%20%2F%20ESP8285-E7352C?style=for-the-badge" alt="ESP8266 / ESP8285">
</p>

<p align="center">
  <a href="https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Portable.exe">
    <img src="assets/button-windows.svg" width="278" alt="Download for Windows — Portable EXE">
  </a>
  <a href="https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Linux-x86_64.tar.gz">
    <img src="assets/button-linux.svg" width="278" alt="Download for Linux — x86_64">
  </a>
  <a href="https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher.apk">
    <img src="assets/button-android.svg" width="278" alt="Download for Android — APK">
  </a>
</p>

- **Windows & Linux:** build + flash PlatformIO ESP8266 projects and plain Arduino sketches, or flash pre-built `.bin` files, with one-click **Full Program** flashing and **ERASE FLASH**.
- **Android:** USB-OTG flasher for pre-built firmware, filesystem, merged full-program `.bin` files, and full chip erase — no PC needed.
- All desktop builds work offline with the bundled PlatformIO toolchain and esptool.

> **বাংলা সংক্ষিপ্ত:** ESP8266 / ESP8285 বোর্ড ফ্ল্যাশ করার জন্য Windows, Linux ও Android অ্যাপ। উপরের Windows / Linux / Android বাটনে ক্লিক করে সরাসরি সর্বশেষ রিলিজ ডাউনলোড করুন। Windows/Linux ভার্সনে প্রজেক্ট ফোল্ডার বিল্ড+ফ্ল্যাশ বা `.bin` ফাইল ফ্ল্যাশ করা যায়; Android অ্যাপে USB-OTG দিয়ে রেডি `.bin` ফ্ল্যাশ করা যায়।

<p align="center">
  <a href="https://isfat-robin.github.io/ESP8266-Flasher/"><strong>Project website</strong></a> ·
  <a href="#features">Features</a> ·
  <a href="#usb-serial-drivers-ch340--cp210x">Drivers</a> ·
  <a href="#faq">FAQ</a> ·
  <a href="https://github.com/isfat-robin/ESP8266-Captive-Portal-Voucher-Hotspot">FAMHOTSPOT firmware</a>
</p>

---

## Screenshots

| Project folder mode (Windows) | Single BIN / full image (Windows) |
|---|---|
| <img src="docs/assets/windows-project.webp" alt="ESP8266 Flasher on Windows in PlatformIO project mode — build and flash an ESP8266 project"> | <img src="docs/assets/windows-fullbin.webp" alt="ESP8266 Flasher on Windows with a merged full-program BIN file selected and COM port detected"> |

---

## Download

Grab the latest builds from the **[Releases page](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest)**:

| Platform | File | Version | Size | Notes |
|---|---|---|---|---|
| **Windows** | [`ESP8266-Flasher-Portable.exe`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Portable.exe) | 1.1.0 | 149.5 MB | Self-contained single file. No Python / PlatformIO install needed. |
| **Linux x86_64** | [`ESP8266-Flasher-Linux-x86_64.tar.gz`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher-Linux-x86_64.tar.gz) | 1.1.0 | 280.5 MB | Contains the executable + bundled offline runtime. |
| **Android** | [`ESP8266-Flasher.apk`](https://github.com/isfat-robin/ESP8266-Flasher/releases/latest/download/ESP8266-Flasher.apk) | 1.1.0 | 406 KB | Android 5.0+, USB-OTG host mode required. |

### SHA-256 checksums (v1.1.0)

```text
9f8dcac833b37d5767ff3ea3be0437f2fa2e3b6c6cf42fd6c3c9acd9e50f1dbc  ESP8266-Flasher-Portable.exe
1ad6a29d620de4c40c1c437507bb72928f97d5047f1e91184335fdbf749da306  ESP8266-Flasher-Linux-x86_64.tar.gz
fb0e4962cc877d919e2c7a184002d610f787bf472e9f2ed15734f49a7d74bb87  ESP8266-Flasher.apk
```

---

## Quick start

### Windows

1. Download and double-click `ESP8266-Flasher-Portable.exe`.
2. Connect the ESP8266 board over USB. If Windows does not show the port, double-click [`drivers\install-drivers.bat`](drivers/install-drivers.bat) to install both **CP210x** and **CH340** drivers automatically (see [drivers/README.md](drivers/README.md)).
3. Select a **project folder** (PlatformIO or Arduino sketch) **or** click **Select BIN File** and pick a `.bin` image.
4. Pick the serial port, leave baud on **Auto**, and click **FLASH** (or **ERASE FLASH** to wipe the chip).

Full guide: **[windows/README.md](windows/README.md)**

### Linux

```bash
tar -xzf ESP8266-Flasher-Linux-x86_64.tar.gz
cd ESP8266-Flasher-Linux
chmod +x ESP8266-Flasher install.sh
./ESP8266-Flasher
```

Optional: run `./install.sh` once to install the udev rule, dialout group access and application-menu entry. Full guide: **[linux/README.md](linux/README.md)**

> **No serial port?** Both Linux drivers ship with the kernel - from a clone of this repository run `sudo ./drivers/install-drivers.sh` to load the `ch341` + `cp210x` modules, install udev rules and add your user to `dialout`. See [drivers/README.md](drivers/README.md).

### Android

1. Install `ESP8266-Flasher.apk` on an Android 5.0+ phone that supports USB-OTG.
2. Connect the board through a USB-OTG adapter and a USB **data** cable.
3. Pick **Full Program (.bin)** (single merged image) or **Firmware + LittleFS** (separate images), select the USB device, and tap **FLASH**. Tap **ERASE FULL FLASH** to wipe the chip.

Full guide: **[android/README.md](android/README.md)**

---

## USB-serial drivers (CH340 + CP210x)

If the board's COM / serial port does not appear, run the one-click installer - it handles **both** common ESP8266 USB-UART chips automatically, so you do not need to know which one your board uses.

| Platform | Command | What it does |
|---|---|---|
| **Windows** 10 (1803+) / 11 | double-click [`drivers\install-drivers.bat`](drivers/install-drivers.bat) | Self-elevates, downloads the official WCH CH340/CH341 and Silicon Labs CP210x drivers, verifies their signatures and installs both silently with `pnputil`. |
| **Linux** | `sudo ./drivers/install-drivers.sh` | Loads the built-in `ch341` + `cp210x` kernel modules, installs udev rules, adds you to `dialout` and reloads udev. |
| **Android** | nothing to install | USB-OTG serial support (`UsbSerial`) is already built into the app. |

Windows quick run from a terminal (from the repository root):

```bat
drivers\install-drivers.bat
```

Linux quick run from a clone of this repository:

```bash
chmod +x drivers/install-drivers.sh
sudo ./drivers/install-drivers.sh
```

> **Windows:** no reboot is normally needed - just unplug and reconnect the board, then press Refresh in ESP8266 Flasher.  
> **Linux:** log out and log back in (or run `newgrp dialout`) if the script added you to the group, then replug the board.

Full guide, manual download links, verification commands and troubleshooting: **[drivers/README.md](drivers/README.md)**.

---

## One-file full-program flashing

A merged ESP8266 image (firmware + LittleFS in one `.bin`, normally written at `0x000000`) can be flashed without selecting two files:

- **Android:** choose **Full Program (.bin)** mode and pick the merged `.bin`.
- **Windows / Linux:** click **Select BIN File** and pick the merged `.bin`; it is written at `0x000000` and the full 4 MB image covers both the firmware and filesystem regions.
- **Windows / Linux project mode:** select the project folder and keep **Full Program** (Firmware.bin + LittleFS/SPIFFS) active to build both from source and flash them.

---

## Features

| Feature | Windows | Linux | Android |
|---|:---:|:---:|:---:|
| Build + flash PlatformIO / Arduino projects | Yes | Yes | — |
| Flash firmware `.bin` / filesystem `.bin` | Yes | Yes | Yes |
| Single merged Full Program `.bin` | Yes | Yes | Yes |
| Detect chip, MAC, flash size, flash mode | Yes | Yes | Yes |
| Full chip erase to blank `0xFF` | Yes | Yes | Yes |
| Auto baud with fallback | Yes | Yes | Yes |
| USB-OTG support | — | — | Yes |
| CH340 + CP210x driver helper | `install-drivers.bat` | `install-drivers.sh` | Built-in |
| Light / dark theme, log view | Yes | Yes | Yes |

Supported targets: **ESP8266 / ESP8285** only (ESP32 is not supported).
Supported USB-UART bridges: CP210x, CH340/CH341, CH9102, FTDI, PL2303, CDC-ACM (and the Android app's vendored UsbSerial stack).

---

## Repository layout

```text
ESP8266-Flasher/
├── windows/
│   ├── README.md          Windows usage guide
│   └── app/               Python source + PyInstaller build scripts
├── linux/
│   ├── README.md          Linux usage guide
│   ├── app/               Python source + build script
│   ├── install.sh         Optional installer (menu, PATH, udev, dialout)
│   ├── 99-esp8266-flasher.rules
│   └── esp8266-flasher.desktop
├── android/
│   ├── README.md          Android usage guide
│   ├── AndroidManifest.xml, build.ps1, test-core.ps1
│   ├── src/               Java app + pure-Java ESP8266 protocol core
│   ├── libs/              okio, stream, UsbSerial jars
│   ├── res/               Android resources and icons
│   ├── test/              JVM protocol self-test + ESP8266 simulator
│   └── tools/             Launcher icon generator
├── drivers/
│   ├── README.md          driver installation, verification & troubleshooting
│   ├── install-drivers.bat  Windows one-click installer (CH340 + CP210x)
│   └── install-drivers.sh   Linux module + udev + permission setup
├── docs/                  GitHub Pages website (index.html, sitemap.xml, og image, screenshots)
├── screenshots/           UI screenshots
├── LICENSE                MIT License
└── README.md
```

The release packages ship the bundled offline runtime (`runtime/`) that is too large to keep in the Git repository. The Android release key is also not committed; builds from source generate a local self-signed keystore automatically when none is present.

---

## FAQ

**What is ESP8266 Flasher?**
ESP8266 Flasher is a free, cross-platform **ESP8266 / ESP8285 firmware flasher** for Windows, Linux and Android. It builds and flashes PlatformIO or Arduino projects, writes prebuilt `.bin` files (firmware, LittleFS/SPIFFS or a merged Full Program image) and can erase the whole chip.

**Do I need Python or PlatformIO installed?**
No. The Windows portable EXE and Linux tarball bundle the offline runtime. BIN-file flashing works fully offline; building a project from source uses the bundled PlatformIO toolchain.

**Which chips and USB-serial adapters are supported?**
ESP8266 and ESP8285 boards only (ESP32 is not supported). Supported USB-UART bridges include CP210x, CH340/CH341, CH9102, FTDI, PL2303 and CDC-ACM. Windows and Linux driver installers for CH340 + CP210x are in [`drivers/`](drivers/README.md).

**Can I flash without a PC?**
Yes — the Android app flashes `.bin` files (firmware, filesystem and merged Full Program) over USB-OTG on Android 5.0+. Building a project from source requires Windows or Linux.

**My board is not detected — what should I check?**
Use a USB **data** cable, install the CP210x + CH340 drivers, press **Refresh**, close any serial monitor using the port, and hold **FLASH/BOOT (GPIO0)** while tapping **RST** if the firmware is stuck. See the [drivers guide](drivers/README.md) and [Troubleshooting](linux/README.md) sections in the platform guides.

**Is ESP8266 Flasher free and open source?**
Yes, MIT License — source code and releases are on GitHub.

---

## Credits

- **[Isfat Robin](https://github.com/isfat-robin)** — Windows and Linux flasher, Android app, UI and integration.
- PlatformIO Core, ESP8266 Arduino core, esptool.py 3.0 and the bundled toolchain components.
- **felHR85 UsbSerial** by Felipe Herranz (MIT) — Android USB-serial stack (`android/src/com/felhr/`).
- okio and stream libraries used by UsbSerial on Android (see `android/libs/README.txt`).
- usb-serial-for-android by Mike Castleman and contributors (MPL-2.0) — included in `android/libs/` for reference, not compiled in the current build.

## License

MIT License — see [LICENSE](LICENSE). Copyright (c) 2026 Isfat Robin.
Third-party components keep their own licenses (for example `android/src/com/felhr/LICENSE.txt`).
