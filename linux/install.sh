#!/usr/bin/env bash
# ESP8266-Flasher Linux installer
# Copies the portable folder to ~/.local/share/ESP8266-Flasher, creates a
# command in ~/.local/bin and a desktop launcher, and optionally installs the
# udev rule and adds the user to the dialout group (needs sudo).

set -u

SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PREFIX="${ESP8266_FLASHER_PREFIX:-$HOME/.local/share/ESP8266-Flasher}"
BIN_DIR="$HOME/.local/bin"
DESKTOP_DIR="$HOME/.local/share/applications"
ICON_DIR="$HOME/.local/share/icons/hicolor/64x64/apps"
ASSUME_YES=0
NO_SYSTEM=0

usage() {
    cat <<EOF
Usage: ./install.sh [options]

Options:
  -y, --yes         Do not ask before installing the udev rule / dialout group.
      --no-system   Skip the system-wide udev rule and dialout group setup.
      --prefix DIR  Install folder (default: \$HOME/.local/share/ESP8266-Flasher).
  -h, --help        Show this help.

Environment:
  ESP8266_FLASHER_PREFIX   Same as --prefix.
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        -y|--yes) ASSUME_YES=1 ;;
        --no-system) NO_SYSTEM=1 ;;
        --prefix)
            shift
            if [ $# -eq 0 ]; then echo "error: --prefix needs a directory" >&2; exit 2; fi
            PREFIX="$1"
            ;;
        --prefix=*) PREFIX="${1#--prefix=}" ;;
        -h|--help) usage; exit 0 ;;
        *) echo "error: unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

say()  { printf '%s\n' "$*"; }
warn() { printf 'WARNING: %s\n' "$*" >&2; }

if [ "$(uname -s)" != "Linux" ]; then
    warn "This installer is for Linux."
    exit 1
fi
if [ ! -f "$SRC_DIR/ESP8266-Flasher" ] || [ ! -d "$SRC_DIR/runtime" ]; then
    warn "ESP8266-Flasher or runtime/ not found next to install.sh ($SRC_DIR)."
    exit 1
fi

# Resolve absolute paths so "running from the install folder" is detected.
case "$PREFIX" in
    "~"|"~/"*) PREFIX="$HOME${PREFIX#\~}" ;;
esac
mkdir -p "$(dirname "$PREFIX")" || { warn "Cannot create $(dirname "$PREFIX")"; exit 1; }
PREFIX="$(cd "$(dirname "$PREFIX")" && pwd -P)/$(basename "$PREFIX")"
SRC_REAL="$(cd "$SRC_DIR" && pwd -P)"

if [ "$SRC_REAL" != "$PREFIX" ]; then
    say "Installing files to $PREFIX ..."
    mkdir -p "$PREFIX" || { warn "Cannot create $PREFIX"; exit 1; }
    OLD_SETTINGS=""
    if [ -f "$PREFIX/settings.json" ]; then
        OLD_SETTINGS="$(mktemp)"
        cp -p "$PREFIX/settings.json" "$OLD_SETTINGS" || OLD_SETTINGS=""
    fi
    if ! cp -a "$SRC_DIR/." "$PREFIX/"; then
        warn "Copying files failed. Is there enough free disk space (~700 MB needed)?"
        exit 1
    fi
    if [ -n "$OLD_SETTINGS" ] && [ -f "$OLD_SETTINGS" ]; then
        cp -p "$OLD_SETTINGS" "$PREFIX/settings.json" || true
        rm -f "$OLD_SETTINGS"
    fi
else
    say "Running from the install folder; skipping the file copy."
fi

chmod +x "$PREFIX/ESP8266-Flasher" 2>/dev/null || true
chmod +x "$PREFIX/install.sh" 2>/dev/null || true

# Command line launcher in ~/.local/bin
mkdir -p "$BIN_DIR" || warn "Cannot create $BIN_DIR"
cat > "$BIN_DIR/esp8266-flasher" <<EOF
#!/usr/bin/env bash
exec "$PREFIX/ESP8266-Flasher" "\$@"
EOF
chmod +x "$BIN_DIR/esp8266-flasher" 2>/dev/null || true
say "Created command: $BIN_DIR/esp8266-flasher"

# Desktop launcher + icon
mkdir -p "$DESKTOP_DIR" "$ICON_DIR" 2>/dev/null || true
if [ -f "$PREFIX/app/icon.png" ]; then
    cp -f "$PREFIX/app/icon.png" "$ICON_DIR/esp8266-flasher.png" 2>/dev/null || true
fi
cat > "$DESKTOP_DIR/esp8266-flasher.desktop" <<EOF
[Desktop Entry]
Type=Application
Version=1.0
Name=ESP8266 Flasher
GenericName=ESP8266 Firmware Flasher
Comment=Build PlatformIO ESP8266 projects and flash firmware / LittleFS over USB
Exec="$PREFIX/ESP8266-Flasher"
Icon=$ICON_DIR/esp8266-flasher.png
Terminal=false
Categories=Development;Utility;Electronics;
StartupNotify=true
StartupWMClass=ESP8266-Flasher
EOF
chmod +x "$DESKTOP_DIR/esp8266-flasher.desktop" 2>/dev/null || true
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
fi
say "Created desktop launcher: $DESKTOP_DIR/esp8266-flasher.desktop"

case ":$PATH:" in
    *":$BIN_DIR:"*) ;;
    *) say "Note: $BIN_DIR is not in your PATH. Use the application menu or run:"
       say "      $BIN_DIR/esp8266-flasher" ;;
esac

# Optional system configuration: udev rule + dialout group
RULES_SRC="$PREFIX/99-esp8266-flasher.rules"
RULES_DST="/etc/udev/rules.d/99-esp8266-flasher.rules"
CURRENT_USER="$(id -un 2>/dev/null || echo "${USER:-}")"
NEED_UDEV=0
if [ -f "$RULES_SRC" ]; then
    if [ ! -f "$RULES_DST" ] || ! cmp -s "$RULES_SRC" "$RULES_DST" 2>/dev/null; then
        NEED_UDEV=1
    fi
fi
NEED_GROUP=0
if [ -n "$CURRENT_USER" ] && ! id -nG "$CURRENT_USER" 2>/dev/null | tr ' ' '\n' | grep -qx dialout; then
    NEED_GROUP=1
fi

GROUP_ADDED=0
if [ "$NO_SYSTEM" -eq 0 ] && { [ "$NEED_UDEV" -eq 1 ] || [ "$NEED_GROUP" -eq 1 ]; }; then
    DO_SYSTEM=0
    if [ "$ASSUME_YES" -eq 1 ]; then
        DO_SYSTEM=1
    elif [ -t 0 ]; then
        say ""
        say "Optional system setup (needs sudo):"
        [ "$NEED_UDEV" -eq 1 ] && say "  - install the udev rule $RULES_DST"
        [ "$NEED_GROUP" -eq 1 ] && say "  - add user '$CURRENT_USER' to the 'dialout' group"
        read -r -p "Continue? [Y/n] " answer || answer=""
        case "$answer" in
            ""|y|Y|yes|YES) DO_SYSTEM=1 ;;
        esac
    else
        say "Non-interactive shell: skipping optional udev / dialout setup (use --yes to enable)."
    fi

    if [ "$DO_SYSTEM" -eq 1 ]; then
        if [ "$NEED_UDEV" -eq 1 ]; then
            if sudo install -m 644 "$RULES_SRC" "$RULES_DST"; then
                sudo udevadm control --reload-rules 2>/dev/null || true
                sudo udevadm trigger --subsystem-match=tty 2>/dev/null || true
                say "Installed udev rule: $RULES_DST (unplug and replug the board)."
            else
                warn "Could not install the udev rule. Copy it manually:"
                warn "  sudo cp \"$RULES_SRC\" $RULES_DST"
                warn "  sudo udevadm control --reload-rules && sudo udevadm trigger"
            fi
        fi
        if [ "$NEED_GROUP" -eq 1 ]; then
            if sudo usermod -aG dialout "$CURRENT_USER"; then
                GROUP_ADDED=1
                say "Added '$CURRENT_USER' to the dialout group."
            else
                warn "Could not add '$CURRENT_USER' to dialout. Run manually:"
                warn "  sudo usermod -aG dialout \"$CURRENT_USER\""
            fi
        fi
    fi
elif [ "$NO_SYSTEM" -eq 1 ]; then
    say "Skipped system setup (--no-system). For serial access install $RULES_SRC"
    say "into /etc/udev/rules.d/ and/or add yourself to the dialout group."
fi

say ""
say "Done."
if [ "$GROUP_ADDED" -eq 1 ]; then
    say "IMPORTANT: log out and back in (or reboot) so the new dialout membership takes effect."
fi
say "Start the flasher from the application menu, or run: $BIN_DIR/esp8266-flasher"
say "(installed folder: $PREFIX)"
