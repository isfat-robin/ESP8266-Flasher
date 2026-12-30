package com.esp8266flasher;

import android.graphics.Color;

/** Colour tokens copied from the Windows/Linux ESP8266-Flasher themes. */
final class Palette {
    final boolean dark;
    final int BG;
    final int CARD;
    final int BORDER;
    final int ACCENT;
    final int ACCENT_DARK;
    final int ACCENT_SOFT;
    final int GREEN;
    final int GREEN_ACTIVE;
    final int GREEN_OFF;
    final int RED;
    final int RED_ACTIVE;
    final int GOOD;
    final int BAD;
    final int WARN;
    final int TEXT;
    final int MUTED;
    final int HEADER_BG;
    final int HEADER_FG;
    final int HEADER_MUTED;
    final int HEADER_BTN_BG;
    final int ON_ACCENT;
    final int FLASH_DISABLED_FG;
    final int INPUT_BG;
    final int BTN_BG;
    final int BTN_ACTIVE;
    final int TAB_BG;
    final int TAB_ACTIVE;
    final int TAB_FG;
    final int PROGRESS_TROUGH;
    final int PILL_BLUE;
    final int PILL_OK;
    final int PILL_BAD;
    final int PILL_WARN;
    final int PILL_NEUTRAL;
    final int HELP_WARN_BG;
    final int HELP_WARN_FG;
    final int HELP_OK_BG;
    final int HELP_OK_FG;
    final int HELP_BAD_BG;
    final int HELP_BAD_FG;
    final int LOG_BG;
    final int LOG_FG;
    final int LOG_DIM;
    final int LOG_BTN_BG;
    final int LOG_BTN_FG;
    final int LOG_PATH_FG;
    final int LOG_ERR;
    final int LOG_WARN;
    final int LOG_OK;

    private Palette(boolean dark, String[] v) {
        this.dark = dark;
        BG = c(v[0]);
        CARD = c(v[1]);
        BORDER = c(v[2]);
        ACCENT = c(v[3]);
        ACCENT_DARK = c(v[4]);
        ACCENT_SOFT = c(v[5]);
        GREEN = c(v[6]);
        GREEN_ACTIVE = c(v[7]);
        GREEN_OFF = c(v[8]);
        RED = c(v[9]);
        RED_ACTIVE = c(v[10]);
        GOOD = c(v[11]);
        BAD = c(v[12]);
        WARN = c(v[13]);
        TEXT = c(v[14]);
        MUTED = c(v[15]);
        HEADER_BG = c(v[16]);
        HEADER_FG = c(v[17]);
        HEADER_MUTED = c(v[18]);
        HEADER_BTN_BG = c(v[19]);
        ON_ACCENT = c(v[20]);
        FLASH_DISABLED_FG = c(v[21]);
        INPUT_BG = c(v[22]);
        BTN_BG = c(v[23]);
        BTN_ACTIVE = c(v[24]);
        TAB_BG = c(v[25]);
        TAB_ACTIVE = c(v[26]);
        TAB_FG = c(v[27]);
        PROGRESS_TROUGH = c(v[28]);
        PILL_BLUE = c(v[29]);
        PILL_OK = c(v[30]);
        PILL_BAD = c(v[31]);
        PILL_WARN = c(v[32]);
        PILL_NEUTRAL = c(v[33]);
        HELP_WARN_BG = c(v[34]);
        HELP_WARN_FG = c(v[35]);
        HELP_OK_BG = c(v[36]);
        HELP_OK_FG = c(v[37]);
        HELP_BAD_BG = c(v[38]);
        HELP_BAD_FG = c(v[39]);
        LOG_BG = c(v[40]);
        LOG_FG = c(v[41]);
        LOG_DIM = c(v[42]);
        LOG_BTN_BG = c(v[43]);
        LOG_BTN_FG = c(v[44]);
        LOG_PATH_FG = c(v[45]);
        LOG_ERR = c(v[46]);
        LOG_WARN = c(v[47]);
        LOG_OK = c(v[48]);
    }

    private static int c(String hex) {
        return Color.parseColor(hex);
    }

    static Palette of(boolean dark) {
        if (dark) {
            return new Palette(true, new String[]{
                    "#0d1421", "#151f2e", "#26344a", "#4c8dff", "#3b78e7", "#1d3254",
                    "#1f9d55", "#188447", "#2b5a42", "#e5484d", "#c93a3f",
                    "#4ade80", "#f87171", "#fbbf24", "#e6edf5", "#8fa3bd",
                    "#0a101b", "#f8fafc", "#8fa3bd", "#16243a", "#ffffff", "#8fb3a1",
                    "#0f1928", "#1e2c40", "#2a3c56", "#162233", "#1e2c40", "#8fa3bd",
                    "#243247", "#1d3254", "#123524", "#3b1c1e", "#3a2c12", "#223047",
                    "#3a2c12", "#fbd38d", "#123524", "#86efac", "#3b1c1e", "#fca5a5",
                    "#080e18", "#d7e2f0", "#7f93ad", "#162233", "#d7e2f0", "#7d91aa",
                    "#ff7b72", "#e3b341", "#3fb950"
            });
        }
        return new Palette(false, new String[]{
                "#eef2f7", "#ffffff", "#dbe3ec", "#2563eb", "#1d4ed8", "#e0edff",
                "#16a34a", "#17913f", "#9fd3b3", "#dc2626", "#b91c1c",
                "#15803d", "#b91c1c", "#b45309", "#111827", "#64748b",
                "#0f1b2d", "#f8fafc", "#a8bdd6", "#1c2c44", "#ffffff", "#eef3fb",
                "#f8fafc", "#eef1f5", "#e2e6ec", "#dde5ef", "#e8eef6", "#475569",
                "#e2e8f0", "#e0edff", "#dafbe1", "#ffebe9", "#fff8c5", "#eaeef2",
                "#fff8c5", "#7d4e00", "#dafbe1", "#116329", "#ffebe9", "#a40e26",
                "#0b1220", "#d7e2f0", "#8b9bb0", "#1c2940", "#d7e2f0", "#7d91aa",
                "#ff7b72", "#e3b341", "#3fb950"
        });
    }
}
