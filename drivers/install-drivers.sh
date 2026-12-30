#!/usr/bin/env bash
# ============================================================
#  ESP8266 USB-Serial Driver Installer (CH340 + CP210x) - Linux
#  Project: ESP8266 Flasher
#
#  On Linux both drivers are part of the mainline kernel. This
#  script makes sure the ch341 and cp210x modules are loaded,
#  installs udev rules for ESP8266 boards and grants the desktop
#  user access to the serial port.
# ============================================================

set -u

PROJECT_NAME="ESP8266 Flasher"
MODULES="ch341 cp210x"
RULES_FILE="/etc/udev/rules.d/99-esp8266-usb-serial.rules"
MODULES_LOAD_FILE="/etc/modules-load.d/esp8266-usb-serial.conf"
DRY_RUN=0

usage() {
    cat <<EOF
ESP8266 USB-Serial Driver Installer (CH340 + CP210x) - Linux

Usage:
  sudo ./install-drivers.sh            Enable both drivers and udev rules
  ./install-drivers.sh --dry-run       Show what would be done (no changes)
  ./install-drivers.sh --help          Show this help

What it does:
  - loads the mainline 'ch341' (CH340/CH341) and 'cp210x' (CP210x) modules
  - loads them automatically at boot via /etc/modules-load.d/
  - installs udev rules in $RULES_FILE
  - adds your user to the serial group (dialout/uucp) when needed
  - reloads udev; unplug and reconnect the board afterwards

If a kernel module is missing on Ubuntu/Debian, the script tries to
install linux-modules-extra-$(uname -r) or linux-image-$(uname -r).
On other distributions install the matching kernel modules package for
your running kernel first.

No vendor download is needed: both drivers ship inside the Linux kernel.
EOF
}

# Colors only when stdout is a terminal.
if [ -t 1 ]; then
    C_RESET=$'\033[0m'; C_BOLD=$'\033[1m'; C_CYAN=$'\033[36m'
    C_GREEN=$'\033[32m'; C_YELLOW=$'\033[33m'; C_RED=$'\033[31m'; C_DIM=$'\033[2m'
else
    C_RESET=""; C_BOLD=""; C_CYAN=""; C_GREEN=""; C_YELLOW=""; C_RED=""; C_DIM=""
fi

section() { printf '\n%s== %s ==%s\n' "$C_BOLD$C_CYAN" "$1" "$C_RESET"; }
step()  { printf '%s[ .... ]%s %s\n' "$C_CYAN" "$C_RESET" "$1"; }
ok()    { printf '%s[  OK  ]%s %s\n' "$C_GREEN" "$C_RESET" "$1"; }
info()  { printf '%s         %s%s\n' "$C_DIM" "$1" "$C_RESET"; }
warn()  { printf '%s[ WARN ]%s %s\n' "$C_YELLOW" "$C_RESET" "$1" >&2; }
fail()  { printf '%s[ FAIL ]%s %s\n' "$C_RED" "$C_RESET" "$1" >&2; }
die()   { fail "$1"; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --dry-run) DRY_RUN=1 ;;
        *) printf 'Unknown option: %s\n\n' "$1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

[ "$(uname -s)" = "Linux" ] || die "This installer is for Linux only."

if [ -t 1 ]; then
    printf '\n%s================================================================%s\n' "$C_CYAN" "$C_RESET"
    printf '%s   ESP8266 USB-Serial Driver Installer  -  CH340 + CP210x%s\n' "$C_BOLD$C_CYAN" "$C_RESET"
    printf '%s================================================================%s\n' "$C_CYAN" "$C_RESET"
fi
printf '   Project : %s\n' "$PROJECT_NAME"
if [ -r /etc/os-release ]; then
    DISTRO_NAME=$(. /etc/os-release && printf '%s' "${PRETTY_NAME:-${NAME:-Linux}}")
else
    DISTRO_NAME="Linux"
fi
printf '   System  : %s (%s)\n' "$DISTRO_NAME" "$(uname -r)"
if [ "$DRY_RUN" -eq 1 ]; then
    printf '   Mode    : Dry run (no changes will be made)\n'
else
    printf '   Mode    : Install drivers (administrator)\n'
fi

# Elevate with sudo unless this is a dry run.
if [ "$DRY_RUN" -eq 0 ] && [ "$(id -u)" -ne 0 ]; then
    if command -v sudo >/dev/null 2>&1; then
        printf '\nAdministrator privileges are required. Re-running with sudo...\n'
        exec sudo -E bash "$0"
    fi
    die "Administrator privileges are required. Run: sudo bash $0"
fi

REAL_USER="${SUDO_USER:-}"
if [ -z "$REAL_USER" ]; then
    REAL_USER="$(id -un)"
    [ "$REAL_USER" = "root" ] && REAL_USER=""
fi
[ "$REAL_USER" = "root" ] && REAL_USER=""

TMP_RULES="$(mktemp 2>/dev/null || true)"
cleanup() {
    [ -n "${TMP_RULES:-}" ] && rm -f "$TMP_RULES"
}
trap cleanup EXIT

is_module_loaded() {
    [ -d "/sys/module/$1" ] && return 0
    if command -v lsmod >/dev/null 2>&1; then
        lsmod 2>/dev/null | awk '{print $1}' | grep -qx "$1" && return 0
    fi
    return 1
}

install_kernel_module_pkg() {
    pkg=""
    if command -v apt-get >/dev/null 2>&1; then
        step "Trying to install missing kernel modules for $(uname -r) with apt-get"
        if [ "$DRY_RUN" -eq 1 ]; then
            info "[dry-run] would run: apt-get install -y --no-install-recommends linux-modules-extra-$(uname -r)"
            info "[dry-run] (or linux-image-$(uname -r) on Debian)"
            return 0
        fi
        for pkg in "linux-modules-extra-$(uname -r)" "linux-image-$(uname -r)"; do
            if env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "$pkg" >/dev/null 2>&1; then
                return 0
            fi
        done
        info "Packages not available in current lists; refreshing apt lists and retrying..."
        apt-get update -qq >/dev/null 2>&1 || true
        for pkg in "linux-modules-extra-$(uname -r)" "linux-image-$(uname -r)"; do
            if env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "$pkg" >/dev/null 2>&1; then
                return 0
            fi
        done
        return 1
    fi
    if command -v dnf >/dev/null 2>&1; then
        step "Trying to install missing kernel modules for $(uname -r) with dnf"
        if [ "$DRY_RUN" -eq 1 ]; then
            info "[dry-run] would run: dnf install -y kernel-modules-extra-$(uname -r)"
            return 0
        fi
        for pkg in "kernel-modules-extra-$(uname -r)" "kernel-modules-extra"; do
            if dnf install -y "$pkg" >/dev/null 2>&1; then
                return 0
            fi
        done
        return 1
    fi
    if command -v zypper >/dev/null 2>&1; then
        step "Trying to install extra kernel modules with zypper"
        if [ "$DRY_RUN" -eq 1 ]; then
            info "[dry-run] would run: zypper --non-interactive install kernel-default-extra"
            return 0
        fi
        zypper --non-interactive install kernel-default-extra >/dev/null 2>&1
        return $?
    fi
    return 1
}

section "Kernel modules (ch341 + cp210x)"
MISSING=""
for mod in $MODULES; do
    if [ "$DRY_RUN" -eq 1 ]; then
        if is_module_loaded "$mod"; then
            ok "$mod module is already loaded"
        else
            step "Would load kernel module: $mod"
        fi
        continue
    fi
    if is_module_loaded "$mod"; then
        ok "$mod module is already loaded"
        continue
    fi
    step "Loading kernel module: $mod"
    # modprobe also succeeds when the driver is built into the kernel.
    if command -v modprobe >/dev/null 2>&1 && modprobe "$mod" 2>/dev/null; then
        ok "$mod module loaded"
    else
        warn "$mod module is not available"
        MISSING="$MISSING $mod"
    fi
done

STILL_MISSING=""
if [ -n "$MISSING" ]; then
    if [ "$DRY_RUN" -eq 1 ]; then
        step "Would try installing the kernel modules package for:$MISSING"
    else
        if install_kernel_module_pkg; then
            for mod in $MISSING; do
                if modprobe "$mod" 2>/dev/null; then
                    ok "$mod module loaded after package install"
                else
                    warn "Still missing kernel module: $mod"
                    STILL_MISSING="$STILL_MISSING $mod"
                fi
            done
        else
            warn "Could not install the kernel modules package automatically."
            STILL_MISSING="$MISSING"
        fi
    fi
fi

section "Boot-time module loading"
if [ "$DRY_RUN" -eq 1 ]; then
    step "Would write $MODULES_LOAD_FILE (ch341, cp210x)"
else
    mkdir -p "$(dirname "$MODULES_LOAD_FILE")"
    if {
        echo "# ESP8266 USB-serial bridges: CH340/CH341 and CP210x"
        for mod in $MODULES; do echo "$mod"; done
    } > "$MODULES_LOAD_FILE"; then
        ok "Updated $MODULES_LOAD_FILE"
    else
        warn "Could not write $MODULES_LOAD_FILE"
    fi
fi

section "udev rules for USB-serial adapters"
RULES_CONTENT=$(cat <<'EOF'
# ESP8266 USB-serial rules (installed by install-drivers.sh)
# Covers CH340/CH341, CH9102, CP210x, FTDI, PL2303 and ESP32-C3/S3
# USB-serial/JTAG. Grants the logged-in desktop user access, keeps
# ModemManager away from the port and creates /dev/esp8266-<tty>.
# Reload with: sudo udevadm control --reload-rules && sudo udevadm trigger
# Then unplug and replug the board.

# WCH CH340 / CH341 / CH343 / CH9102
SUBSYSTEM=="tty", ATTRS{idVendor}=="1a86", ATTRS{idProduct}=="7523", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="1a86", ATTRS{idProduct}=="5523", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="1a86", ATTRS{idProduct}=="55d3", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="1a86", ATTRS{idProduct}=="55d4", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"

# Silicon Labs CP210x
SUBSYSTEM=="tty", ATTRS{idVendor}=="10c4", ATTRS{idProduct}=="ea60", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="10c4", ATTRS{idProduct}=="ea70", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"

# FTDI FT232R / FT231X / FT2232
SUBSYSTEM=="tty", ATTRS{idVendor}=="0403", ATTRS{idProduct}=="6001", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="0403", ATTRS{idProduct}=="6015", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
SUBSYSTEM=="tty", ATTRS{idVendor}=="0403", ATTRS{idProduct}=="6010", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"

# Prolific PL2303
SUBSYSTEM=="tty", ATTRS{idVendor}=="067b", ATTRS{idProduct}=="2303", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"

# Espressif USB serial/JTAG (ESP32-C3/S3 etc., harmless for ESP8266 boards)
SUBSYSTEM=="tty", ATTRS{idVendor}=="303a", ATTRS{idProduct}=="1001", ENV{ID_MM_DEVICE_IGNORE}="1", MODE="0666", GROUP="dialout", TAG+="uaccess", SYMLINK+="esp8266-%n"
EOF
)

if [ -z "${TMP_RULES:-}" ] || [ ! -f "$TMP_RULES" ]; then
    die "Could not create a temporary file for the udev rules."
fi
printf '%s\n' "$RULES_CONTENT" > "$TMP_RULES"

if [ "$DRY_RUN" -eq 1 ]; then
    step "Would install udev rules: $RULES_FILE"
    info "Covers CH340/CH341, CH9102, CP210x, FTDI and PL2303; creates /dev/esp8266-* links"
else
    mkdir -p "$(dirname "$RULES_FILE")"
    if [ -f "$RULES_FILE" ] && cmp -s "$TMP_RULES" "$RULES_FILE"; then
        ok "udev rules already up to date: $RULES_FILE"
    else
        if install -m 0644 "$TMP_RULES" "$RULES_FILE"; then
            ok "Installed udev rules: $RULES_FILE"
        else
            warn "Could not write $RULES_FILE"
        fi
    fi
fi

section "Reloading udev"
if [ "$DRY_RUN" -eq 1 ]; then
    step "Would reload udev rules and re-trigger tty devices"
else
    if command -v udevadm >/dev/null 2>&1; then
        if udevadm control --reload-rules >/dev/null 2>&1; then
            ok "udev rules reloaded"
        else
            warn "Could not reload udev rules (is udev running?)"
        fi
        if udevadm trigger --subsystem-match=tty >/dev/null 2>&1; then
            ok "tty devices re-triggered"
        else
            warn "Could not trigger tty devices; they will update after replugging the board."
        fi
    else
        warn "udevadm not found; rules will apply on next boot or after replugging the board."
    fi
fi

section "Serial port permissions"
GROUP_NAME=""
if getent group dialout >/dev/null 2>&1; then
    GROUP_NAME="dialout"
elif getent group uucp >/dev/null 2>&1; then
    GROUP_NAME="uucp"
fi
NEED_RELOGIN=0
if [ -n "$REAL_USER" ] && id "$REAL_USER" >/dev/null 2>&1; then
    if [ -n "$GROUP_NAME" ]; then
        if id -nG "$REAL_USER" 2>/dev/null | tr ' ' '\n' | grep -qx "$GROUP_NAME"; then
            ok "$REAL_USER is already in the '$GROUP_NAME' group"
        elif [ "$DRY_RUN" -eq 1 ]; then
            step "Would add $REAL_USER to the '$GROUP_NAME' group"
        else
            if usermod -aG "$GROUP_NAME" "$REAL_USER" >/dev/null 2>&1; then
                ok "Added $REAL_USER to the '$GROUP_NAME' group"
                NEED_RELOGIN=1
            else
                warn "Could not add $REAL_USER to '$GROUP_NAME'. Run: sudo usermod -aG $GROUP_NAME $REAL_USER"
            fi
        fi
    else
        warn "Neither 'dialout' nor 'uucp' group exists; skipping group setup."
    fi
else
    info "No sudo user detected; skipping serial group setup."
fi

section "Summary"
if [ "$DRY_RUN" -eq 1 ]; then
    ok "Dry run completed. Re-run with sudo to apply these changes."
    exit 0
fi
if [ -n "$STILL_MISSING" ]; then
    fail "Missing kernel modules:$STILL_MISSING"
    info "Install it, then run this script again:"
    info "  Ubuntu: sudo apt install linux-modules-extra-$(uname -r)"
    info "  Debian: sudo apt install linux-image-$(uname -r)"
    exit 1
fi
ok "ch341 and cp210x kernel modules are loaded"
ok "udev rules are installed in $RULES_FILE"
if [ "$NEED_RELOGIN" -eq 1 ]; then
    info "Log out and log back in (or run 'newgrp $GROUP_NAME') to refresh group permissions."
fi
printf '\n%sAll done.%s Unplug and reconnect your ESP8266 board, then check:\n' "$C_GREEN$C_BOLD" "$C_RESET"
printf '  ls -l /dev/ttyUSB* /dev/esp8266-* 2>/dev/null\n'
printf '  dmesg | tail -n 20\n'
exit 0
