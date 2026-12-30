# USB-Serial Driver Installer (CH340 + CP210x)

One-click scripts that prepare **Windows** and **Linux** to talk to ESP8266 / ESP8285 boards over USB. You do not need to know which USB-UART chip your board uses - both common chips are installed automatically, so **ESP8266 Flasher** can list the board's COM / serial port.

| Chip | Typical USB VID:PID | Windows driver | Linux driver |
|---|---|---|---|
| WCH CH340 / CH341 | `1a86:7523`, `1a86:5523` | WCH `CH341SER` v4.0 (WHQL certified) | `ch341` kernel module |
| Silicon Labs CP210x | `10c4:ea60`, `10c4:ea70` | Silicon Labs Universal VCP 11.5.0.417 (WHQL certified) | `cp210x` kernel module |

| File | Platform | Purpose |
|---|---|---|
| [`install-drivers.bat`](install-drivers.bat) | Windows 10 (1803+) / Windows 11 | Downloads, verifies and installs both drivers |
| [`install-drivers.sh`](install-drivers.sh) | Linux | Loads both kernel drivers, installs udev rules and fixes permissions |

---

## Windows - `install-drivers.bat`

### Run it

Double-click **`install-drivers.bat`**, then click **Yes** on the UAC prompt. The script elevates itself and runs the embedded PowerShell payload for both drivers.

```bat
drivers\install-drivers.bat
```

You can also run it from a terminal:

```bat
drivers\install-drivers.bat              :: install both drivers (self-elevates)
drivers\install-drivers.bat --dry-run    :: download + verify only, no install
drivers\install-drivers.bat --no-pause   :: do not wait for a key at the end
drivers\install-drivers.bat --help       :: show help
```

### What it does

1. Downloads the official **WCH `CH341SER.EXE`** package for CH340 / CH341 boards.
2. Downloads the official **Silicon Labs `CP210x_Universal_Windows_Driver.zip`** for CP210x boards.
   - If the Silicon Labs CDN returns `403` on your network, the script automatically tries signature-verified GitHub mirrors of the same driver package.
3. Verifies every package with **Authenticode**: WCH/Qinheng signer, Silicon Labs signer and Microsoft WHQL catalog signatures. Installation is aborted if any signature is invalid.
4. Extracts both packages with the built-in Windows `tar.exe` and installs them silently with `pnputil /add-driver ... /install`.
5. Confirms that `ch341ser.inf` and `silabser.inf` are present in the Windows driver store.

No setup wizard, no bundled installer and no reboot is normally required. Just unplug and reconnect the board, open **Device Manager -> Ports (COM & LPT)** to see the new COM port, then pick that port in **ESP8266 Flasher**.

### Requirements

- Windows 10 version **1803 (build 17134)** or newer, or Windows 11 - x64, x86 or ARM64.
- An internet connection (driver packages are about 1 MB in total).
- Windows PowerShell 5.1 (included with Windows 10/11).

### Manual fallback (Windows)

If the script cannot run on your PC, install the same drivers manually:

- **CH340 / CH341:** open the official WCH page <https://www.wch-ic.com/downloads/CH341SER_EXE.html>, download `CH341SER.EXE` and run it as administrator.
- **CP210x:** open the official Silicon Labs page <https://www.silabs.com/developer-tools/usb-to-uart-bridge-vcp-drivers>, download **CP210x Universal Windows Driver**, extract the ZIP, then right-click `silabser.inf` -> **Install** (or run `pnputil /add-driver silabser.inf /install` from an elevated terminal).

---

## Linux - `install-drivers.sh`

On Linux, **both drivers are already part of the mainline kernel** (`ch341` for CH340/CH341 and `cp210x` for CP210x). The script does not download vendor binaries - it makes sure the kernel modules are loaded, installs udev rules and grants your user access to the serial port.

### Run it

```bash
chmod +x drivers/install-drivers.sh
sudo ./drivers/install-drivers.sh
```

The script elevates itself with `sudo` if needed, so `./drivers/install-drivers.sh` also works. Options:

```bash
./drivers/install-drivers.sh --dry-run   # show what would be done, change nothing
./drivers/install-drivers.sh --help      # show help
```

### What it does

- Detects and loads the `ch341` and `cp210x` kernel modules (`modprobe`).
- If a module is missing on Ubuntu/Debian, tries `linux-modules-extra-$(uname -r)` or `linux-image-$(uname -r)` (Fedora: `kernel-modules-extra`; openSUSE: `kernel-default-extra`).
- Adds both modules to `/etc/modules-load.d/esp8266-usb-serial.conf` so they load automatically at boot.
- Installs `/etc/udev/rules.d/99-esp8266-usb-serial.rules` with access rules for CH340/CH341, CH9102, CP210x, FTDI and PL2303 adapters. The rules also keep ModemManager from grabbing the board and create stable `/dev/esp8266-*` symlinks.
- Reloads udev rules and re-triggers tty devices.
- Adds your user to the `dialout` group (or `uucp` on Arch Linux). Log out and log back in, or run `newgrp dialout`, if the script added you to the group.

Afterwards, unplug and reconnect the board. It should appear as `/dev/ttyUSB0` (or `/dev/esp8266-ttyUSB0`), and **ESP8266 Flasher** can use it as the serial port:

```bash
ls -l /dev/ttyUSB* /dev/esp8266-* 2>/dev/null
dmesg | tail -n 20
```

> The portable Linux release also includes `linux/install.sh`, which installs the udev rule, application-menu entry and dialout access. `drivers/install-drivers.sh` is the driver-focused equivalent that explicitly loads `ch341` + `cp210x` and works from a repository clone.

### Requirements

- Any modern Linux distribution with the mainline `ch341` and `cp210x` modules (Ubuntu, Debian, Fedora, Arch, openSUSE, etc.).
- `sudo` / root access for installing udev rules and the optional module package.
- No vendor download is required.

> **WSL / containers:** USB passthrough must be configured first (for example `usbipd-win` for WSL). This installer targets normal Linux desktops.

---

## Android

No driver installation is needed on Android - **ESP8266 Flasher** includes the `UsbSerial` stack and Android's kernel handles USB-OTG adapters. Just connect the board with a USB-OTG adapter and a data cable.

---

## Verify the installation

| Platform | Command / check |
|---|---|
| Windows | `pnputil /enum-drivers \| findstr /i /c:"ch341ser.inf" /c:"silabser.inf"` shows both packages. Device Manager -> **Ports (COM & LPT)** shows the board's COM port after replugging. |
| Linux | `lsmod \| grep -E 'ch341\|cp210x'` lists both modules. `ls -l /dev/ttyUSB*` shows the board. |
| Both | Unplug/replug the board and check that a new serial port appears. Hold **FLASH/BOOT (GPIO0)** and tap **RST** if the board is stuck in a sketch and not detected. |

---

## Troubleshooting

| Problem | Fix |
|---|---|
| UAC prompt does not appear / "Access denied" | Right-click `install-drivers.bat` -> **Run as administrator**. |
| "Could not download ..." or HTTP 403 | Check internet/proxy/firewall. For CP210x the script already tries mirrors; if all sources fail, use the manual links above. |
| "Unsupported Windows version" | Windows 10 1803+ or Windows 11 is required. On Windows 7/8.1 install the vendor drivers manually. |
| Driver installed but no COM port in ESP8266 Flasher | Use a USB **data** cable (not charge-only), try another USB port, replug the board, press Refresh in the flasher, close other serial monitors. |
| "Signature is not valid" | Do not continue; re-download from the official vendor page. The script never disables Windows driver signature enforcement. |
| Linux: "Permission denied" on `/dev/ttyUSB0` | Log out/in (or `newgrp dialout`) after the script adds you to the group, then replug the board. |
| Linux: module missing / no `/dev/ttyUSB*` | Install the kernel modules package matching `uname -r`, boot into that kernel, then run the script again. |
| Linux: `udevadm` not found | Rules will apply after the next boot or after replugging the board. |

---

## Security notes

- Driver packages are downloaded only from official vendor endpoints; GitHub mirrors are used only as a fallback and every file is still verified with Authenticode before installation.
- The Windows script uses only built-in Windows tools (`tar.exe`, `pnputil.exe`, PowerShell 5.1) and cleans up its temporary folder afterwards.
- The Linux script does not download or compile any out-of-tree kernel module; it uses the drivers that already ship with your kernel.
