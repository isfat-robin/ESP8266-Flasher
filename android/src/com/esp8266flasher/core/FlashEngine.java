package com.esp8266flasher.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * High-level detect / flash orchestration, independent of Android so the whole
 * flow (connect, detect, stub upload, baud change, write, MD5 verify, auto-baud
 * fallback) can be exercised with a simulated ESP8266 in the JVM self-test.
 */
public final class FlashEngine {
    public static final int ROM_BAUD = 115200;

    public interface PortOpener {
        /** Open the serial transport at {@code baud} (always 115200 for ROM sync). */
        Transport open(int baud) throws FatalError;
    }

    public interface Listener {
        void onLog(String level, String message);

        /** percent &lt; 0 means indeterminate, otherwise 0..100. */
        void onStage(String text, boolean indeterminate, int percent);

        void onDevice(ChipInfo info);

        void onProgress(int percent, String text);
    }

    public static class Settings {
        public String baud = "Auto";
        public String mode = "auto";
        public String freq = "auto";
        public String flashSize = "auto";
        public boolean manualBoot = false;
        public String portLabel = "USB";
    }

    public static class Result {
        public boolean success;
        public boolean cancelled;
        public String errorTitle = "";
        public String errorMessage = "";
        public boolean canRetry;
        public String stage = "";
        public int baudUsed;
        public String flashMode = "";
        public String flashFreq = "";
        public String flashSize = "";
        public ChipInfo device;
        public List<FlashRules.PreparedEntry> entries = new ArrayList<FlashRules.PreparedEntry>();
    }

    private FlashEngine() {
    }

    private static EspFlasher.Log logAdapter(final Listener listener) {
        return new EspFlasher.Log() {
            @Override
            public void log(String level, String message) {
                if (listener != null) {
                    listener.onLog(level, message);
                }
            }

            @Override
            public void notice(String message) {
                if (listener != null) {
                    listener.onLog("info", message);
                    listener.onStage(message, true, -1);
                }
            }
        };
    }

    private static boolean isCancelled(EspFlasher.CancelCheck cancel) {
        return cancel != null && cancel.isCancelled();
    }

    private static Result cancelledResult(Listener listener) {
        Result res = new Result();
        res.cancelled = true;
        res.errorMessage = "Stopped by user.";
        res.canRetry = false;
        if (listener != null) {
            listener.onLog("warn", "Stopped by user.");
            listener.onStage("Stopped by user.", false, 0);
        }
        return res;
    }

    private static String connectGuidance(boolean manualBoot) {
        if (manualBoot) {
            return "Manual boot mode is on: put the board into flash mode first "
                    + "(hold BOOT, tap RESET, release BOOT), then tap Retry.";
        }
        return "Check that the board has power, USB-OTG is connected, and no other app is using the USB device. "
                + "A board already put into flash mode by hand (hold BOOT, tap RESET, release BOOT) connects without "
                + "auto-reset; if auto-reset failed, hold BOOT and tap RESET while the connection runs, or enable "
                + "\"Manual boot mode\" in Connection and retry.";
    }

    private static void logChip(Listener listener, ChipInfo info) {
        listener.onLog("info", "Chip is " + info.chipName + String.format(Locale.US, " (Chip ID 0x%08x)", info.chipId));
        listener.onLog("dim", "Crystal is " + info.crystalMhz + "MHz");
        listener.onLog("info", "MAC: " + info.mac);
        listener.onLog("info", info.flashSummary());
    }

    public static Result detect(PortOpener opener, Listener listener, EspFlasher.CancelCheck cancel, boolean manualBoot) {
        Result res = new Result();
        EspFlasher flasher = null;
        String stage = "connect";
        try {
            listener.onStage("Connecting to the board at " + ROM_BAUD + " baud...", true, -1);
            Transport transport = opener.open(ROM_BAUD);
            if (transport == null) {
                throw new FatalError("Could not open the USB serial port.", false);
            }
            flasher = new EspFlasher(transport, logAdapter(listener), cancel);
            flasher.connect(manualBoot);
            stage = "detect";
            listener.onStage("Reading chip details...", true, -1);
            ChipInfo info = flasher.detectChipInfo();
            try {
                flasher.readFlashInfo(info);
            } catch (FatalError fe) {
                listener.onLog("warn", "Could not read flash ID: " + fe.getMessage());
            }
            logChip(listener, info);
            listener.onDevice(info);
            flasher.hardReset();
            flasher.close();
            flasher = null;
            res.success = true;
            res.device = info;
            listener.onStage("Detection complete.", false, 100);
            listener.onLog("ok", "Detection complete.");
            return res;
        } catch (FatalError fe) {
            if (isCancelled(cancel) || "Cancelled.".equals(fe.getMessage())) {
                if (flasher != null) {
                    flasher.hardReset();
                }
                return cancelledResult(listener);
            }
            listener.onLog("err", fe.getMessage());
            res.stage = stage;
            res.errorTitle = "connect".equals(stage) ? "Connection failed" : "Detection failed";
            res.canRetry = true;
            if ("connect".equals(stage)) {
                res.errorMessage = fe.getMessage() + "\n\n" + connectGuidance(manualBoot);
            } else {
                res.errorMessage = fe.getMessage();
            }
            return res;
        } catch (RuntimeException re) {
            listener.onLog("err", "Unexpected error: " + re);
            res.stage = stage;
            res.errorTitle = "Detection failed";
            res.canRetry = true;
            res.errorMessage = "Unexpected error: " + re;
            return res;
        } finally {
            if (flasher != null) {
                flasher.close();
            }
        }
    }

    private static String joinInts(List<Integer> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(values.get(i));
        }
        return sb.toString();
    }

    private static String titleForStage(String stage) {
        if ("connect".equals(stage)) {
            return "Connection failed";
        } else if ("plan".equals(stage)) {
            return "Cannot flash";
        }
        return "Flash failed";
    }

    private static String flashFailureMessage(String stage, String detail, Settings settings,
                                               List<Integer> attempted, boolean auto, int baud) {
        if ("connect".equals(stage)) {
            return detail + "\n\n" + connectGuidance(settings.manualBoot);
        }
        if ("plan".equals(stage)) {
            return "Nothing was flashed. " + detail;
        }
        if (auto && attempted.size() > 1 && ("flash".equals(stage) || "finish".equals(stage))) {
            return "Flash failed at every baud rate (" + joinInts(attempted) + "). Last error: " + detail;
        }
        if (!auto && baud > ROM_BAUD) {
            return "Flash failed at " + baud + " baud: " + detail + " Try Auto or 115200 baud.";
        }
        return "Flash failed: " + detail;
    }

    /**
     * Run a complete BIN flash job. Handles connection, chip/flash detection, effective
     * option resolution, validation, stub upload, optional baud change, writes, MD5
     * verification, reboot and auto-baud fallback.
     */
    public static Result flash(PortOpener opener, Listener listener, EspFlasher.CancelCheck cancel,
                               List<FlashEntry> entries, Settings settings) {
        if (settings == null) {
            settings = new Settings();
        }
        if (entries == null) {
            entries = new ArrayList<FlashEntry>();
        }
        List<Integer> bauds = FlashRules.baudCandidates(settings.baud);
        boolean auto = bauds.size() > 1 || "Auto".equalsIgnoreCase(settings.baud == null ? "" : settings.baud.trim());
        int idx = 0;
        List<Integer> attempted = new ArrayList<Integer>();
        int lastBaud = bauds.isEmpty() ? ROM_BAUD : bauds.get(0);
        Result res = new Result();

        while (idx < bauds.size()) {
            int baud = bauds.get(idx);
            lastBaud = baud;
            attempted.add(baud);
            if (isCancelled(cancel)) {
                return cancelledResult(listener);
            }
            listener.onLog("dim", "");
            listener.onLog("dim", String.format(Locale.US, "===== FLASH ON %s AT %d BAUD (attempt %d of %d) =====",
                    settings.portLabel, baud, idx + 1, bauds.size()));
            listener.onStage("Connecting to the board at " + ROM_BAUD + " baud...", true, -1);

            EspFlasher flasher = null;
            String stage = "connect";
            try {
                Transport transport = opener.open(ROM_BAUD);
                if (transport == null) {
                    throw new FatalError("Could not open the USB serial port.", false);
                }
                flasher = new EspFlasher(transport, logAdapter(listener), cancel);
                flasher.connect(settings.manualBoot);

                stage = "detect";
                listener.onStage("Detecting chip and flash...", true, -1);
                ChipInfo info = flasher.detectChipInfo();
                try {
                    flasher.readFlashInfo(info);
                } catch (FatalError fe) {
                    listener.onLog("warn", "Could not read flash ID: " + fe.getMessage());
                }
                logChip(listener, info);
                listener.onDevice(info);

                stage = "plan";
                FlashRules.Options opts = new FlashRules.Options(settings.mode, settings.freq, settings.flashSize);
                final FlashRules.Effective eff = FlashRules.effectiveSettings(opts, info, entries);
                listener.onLog("dim", String.format(Locale.US,
                        "Flash settings: spi_mode=%s freq=%s flash_size=%s (detected=%s)",
                        eff.mode, eff.freq, eff.flashSize, info.flashSizeLabel != null ? info.flashSizeLabel : "n/a"));
                List<String> problems = FlashRules.validateEntries(entries, eff.flashBytes);
                if (!problems.isEmpty()) {
                    throw new FatalError(FlashRules.join(problems, " "), false);
                }
                final List<FlashRules.PreparedEntry> prepared = FlashRules.prepareEntries(entries, eff);
                // Store the resolved plan on every return path below.
                res.device = info;
                res.flashMode = eff.mode;
                res.flashFreq = eff.freq;
                res.flashSize = eff.flashSize;
                res.entries = prepared;

                stage = "stub";
                listener.onStage("Uploading stub...", true, -1);
                flasher.runStub();

                stage = "baud";
                if (baud != ROM_BAUD) {
                    listener.onStage("Changing baud rate to " + baud + "...", true, -1);
                    flasher.changeBaud(baud);
                }

                stage = "flash";
                final long total = FlashRules.totalBytes(prepared);
                long doneBase = 0;
                int entryNo = 0;
                for (final FlashRules.PreparedEntry pe : prepared) {
                    entryNo++;
                    if (isCancelled(cancel)) {
                        throw new FatalError("Cancelled.", false);
                    }
                    final long base = doneBase;
                    final int number = entryNo;
                    final int count = prepared.size();
                    listener.onLog("info", String.format(Locale.US, "Writing %s (%s) at 0x%06X...",
                            pe.name, FlashRules.humanSize(pe.data.length), pe.address & 0xFFFFFFFFL));
                    int startPct = total > 0 ? (int) (base * 100L / total) : 0;
                    listener.onProgress(Math.min(99, startPct), String.format(Locale.US,
                            "Writing %s at 0x%06X... (%d/%d)", pe.name, pe.address & 0xFFFFFFFFL, number, count));
                    flasher.writeFlash(pe.address, pe.data, new EspFlasher.Progress() {
                        @Override
                        public void onProgress(int written, int entryTotal) {
                            int overall = total > 0 ? (int) ((base + written) * 100L / total) : 100;
                            if (overall > 99) {
                                overall = 99;
                            }
                            listener.onProgress(overall, String.format(Locale.US,
                                    "Writing %s at 0x%06X... %d%% (%d/%d)", pe.name,
                                    pe.address & 0xFFFFFFFFL, overall, number, count));
                        }
                    });
                    doneBase += pe.data.length;
                    listener.onLog("ok", String.format(Locale.US, "Hash of data verified: %s (%d/%d).",
                            pe.name, number, count));
                }

                stage = "finish";
                listener.onStage("Restarting the board...", true, -1);
                listener.onLog("info", "Leaving...");
                flasher.finishAndRun();
                flasher.hardReset();
                flasher.close();
                flasher = null;

                listener.onProgress(100, "Uploading complete (overall 100%)");
                listener.onStage("Flash completed successfully.", false, 100);
                listener.onLog("ok", String.format(Locale.US,
                        "Flash written and verified: %d/%d hash checks. Mode %s, freq %s, size %s, baud %d.",
                        prepared.size(), prepared.size(), eff.mode, eff.freq, eff.flashSize, baud));
                res.success = true;
                res.baudUsed = baud;
                return res;
            } catch (FatalError fe) {
                boolean cancelled = isCancelled(cancel) || "Cancelled.".equals(fe.getMessage());
                if (flasher != null) {
                    if (cancelled) {
                        flasher.hardReset();
                    }
                    flasher.close();
                    flasher = null;
                }
                if (cancelled) {
                    return cancelledResult(listener);
                }
                listener.onLog("err", fe.getMessage());
                boolean baudDependent = "baud".equals(stage) || "flash".equals(stage) || "finish".equals(stage);
                if (auto && baudDependent && fe.retryable && idx + 1 < bauds.size()) {
                    int next = bauds.get(idx + 1);
                    listener.onLog("warn", "Upload at " + baud + " baud failed: " + fe.getMessage());
                    listener.onLog("warn", "Retrying the upload at " + next + " baud...");
                    idx++;
                    continue;
                }
                res.stage = stage;
                res.baudUsed = baud;
                res.errorTitle = titleForStage(stage);
                res.errorMessage = flashFailureMessage(stage, fe.getMessage(), settings, attempted, auto, baud);
                res.canRetry = !"plan".equals(stage);
                return res;
            } catch (RuntimeException re) {
                if (flasher != null) {
                    flasher.close();
                    flasher = null;
                }
                listener.onLog("err", "Unexpected error: " + re);
                res.stage = stage;
                res.baudUsed = baud;
                res.errorTitle = "Flash failed";
                res.errorMessage = "Unexpected error: " + re;
                res.canRetry = true;
                return res;
            }
        }
        // The loop only exits this way when the candidate list was empty.
        res.stage = "setup";
        res.baudUsed = lastBaud;
        res.errorTitle = "Flash failed";
        res.errorMessage = "No baud rate candidates to try.";
        res.canRetry = true;
        return res;
    }

    /**
     * Run a full flash erase job. Connects at the ROM baud rate, identifies the chip,
     * uploads the stub, issues the stub's chip-erase command (ESP_ERASE_FLASH) and
     * hard-resets the board. Every byte of flash ends up as 0xFF: firmware, filesystem,
     * settings and saved data are all destroyed. No image file is needed.
     */
    public static Result erase(PortOpener opener, Listener listener, EspFlasher.CancelCheck cancel,
                               Settings settings) {
        if (settings == null) {
            settings = new Settings();
        }
        Result res = new Result();
        if (isCancelled(cancel)) {
            return cancelledResult(listener);
        }
        listener.onLog("dim", "");
        listener.onLog("dim", String.format(Locale.US, "===== FULL FLASH ERASE ON %s AT %d BAUD =====",
                settings.portLabel, ROM_BAUD));
        listener.onStage("Connecting to the board at " + ROM_BAUD + " baud...", true, -1);

        EspFlasher flasher = null;
        String stage = "connect";
        try {
            Transport transport = opener.open(ROM_BAUD);
            if (transport == null) {
                throw new FatalError("Could not open the USB serial port.", false);
            }
            flasher = new EspFlasher(transport, logAdapter(listener), cancel);
            flasher.connect(settings.manualBoot);

            stage = "detect";
            listener.onStage("Detecting chip and flash...", true, -1);
            ChipInfo info = flasher.detectChipInfo();
            try {
                flasher.readFlashInfo(info);
            } catch (FatalError fe) {
                listener.onLog("warn", "Could not read flash ID: " + fe.getMessage());
            }
            logChip(listener, info);
            listener.onDevice(info);
            res.device = info;
            res.flashSize = info.flashSizeLabel != null ? info.flashSizeLabel : "";
            res.baudUsed = ROM_BAUD;

            stage = "stub";
            listener.onStage("Uploading stub...", true, -1);
            flasher.runStub();

            stage = "erase";
            listener.onProgress(0, "Erasing full flash memory...");
            listener.onStage("Erasing full flash memory... this can take up to 2 minutes. Do not unplug the board.",
                    true, -1);
            flasher.eraseFlash();
            listener.onLog("ok", "Full flash erase complete: all flash memory has been erased (blank 0xFF).");

            stage = "finish";
            listener.onStage("Restarting the board...", true, -1);
            flasher.hardReset();
            flasher.close();
            flasher = null;

            listener.onProgress(100, "Full flash erase complete (100%)");
            listener.onStage("Full flash erase complete.", false, 100);
            listener.onLog("ok", "SUCCESS: Full flash erase complete. The entire flash chip is blank (0xFF).");
            res.success = true;
            return res;
        } catch (FatalError fe) {
            boolean cancelled = isCancelled(cancel) || "Cancelled.".equals(fe.getMessage());
            if (flasher != null) {
                if (cancelled) {
                    flasher.hardReset();
                }
                flasher.close();
                flasher = null;
            }
            if (cancelled) {
                return cancelledResult(listener);
            }
            listener.onLog("err", fe.getMessage());
            res.stage = stage;
            res.baudUsed = ROM_BAUD;
            if ("connect".equals(stage)) {
                res.errorTitle = "Connection failed";
                res.errorMessage = fe.getMessage() + "\n\n" + connectGuidance(settings.manualBoot);
            } else {
                res.errorTitle = "Erase failed";
                res.errorMessage = "Full flash erase failed: " + fe.getMessage()
                        + "\n\nThe board may be partially erased. Run the full flash erase again, "
                        + "or flash firmware to recover it.";
            }
            res.canRetry = true;
            return res;
        } catch (RuntimeException re) {
            if (flasher != null) {
                flasher.close();
                flasher = null;
            }
            listener.onLog("err", "Unexpected error: " + re);
            res.stage = stage;
            res.baudUsed = ROM_BAUD;
            res.errorTitle = "Erase failed";
            res.errorMessage = "Unexpected error: " + re;
            res.canRetry = true;
            return res;
        } finally {
            if (flasher != null) {
                flasher.close();
            }
        }
    }
}
