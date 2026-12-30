package com.esp8266flasher.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java helpers mirroring the Windows/Linux tool's BIN-mode planning:
 * header inspection, option resolution, address parsing and plan validation.
 */
public final class FlashRules {
    public static final int MAX_FLASH_BYTES = 16 * 1024 * 1024;
    public static final int DEFAULT_FS_OFFSET = 0x00300000;

    public static final String[] MODE_OPTIONS = {"auto", "qio", "qout", "dio", "dout"};
    public static final String[] FREQ_OPTIONS = {"auto", "40m", "26m", "20m", "80m"};
    public static final String[] SIZE_OPTIONS = {"auto", "256KB", "512KB", "1MB", "2MB", "4MB", "8MB", "16MB"};

    private static final Map<String, Integer> SIZE_BYTES = new LinkedHashMap<String, Integer>();
    private static final Map<Long, String> BYTES_SIZE = new LinkedHashMap<Long, String>();

    static {
        SIZE_BYTES.put("256KB", 256 * 1024);
        SIZE_BYTES.put("512KB", 512 * 1024);
        SIZE_BYTES.put("1MB", 1024 * 1024);
        SIZE_BYTES.put("2MB", 2 * 1024 * 1024);
        SIZE_BYTES.put("2MB-c1", 2 * 1024 * 1024);
        SIZE_BYTES.put("4MB", 4 * 1024 * 1024);
        SIZE_BYTES.put("4MB-c1", 4 * 1024 * 1024);
        SIZE_BYTES.put("8MB", 8 * 1024 * 1024);
        SIZE_BYTES.put("16MB", 16 * 1024 * 1024);
        for (Map.Entry<String, Integer> e : SIZE_BYTES.entrySet()) {
            if (!e.getKey().contains("-c1") && !BYTES_SIZE.containsKey((long) e.getValue())) {
                BYTES_SIZE.put((long) e.getValue(), e.getKey());
            }
        }
    }

    private FlashRules() {
    }

    public static class ImageHeader {
        public int segments;
        public String mode;
        public String freq;
        public String size;
    }

    /** User-selected options ("auto" or a concrete value). */
    public static class Options {
        public String mode = "auto";
        public String freq = "auto";
        public String flashSize = "auto";

        public Options() {
        }

        public Options(String mode, String freq, String flashSize) {
            this.mode = mode;
            this.freq = freq;
            this.flashSize = flashSize;
        }
    }

    /** Resolved concrete values that are sent to the bootloader / written to the header. */
    public static class Effective {
        public String mode;
        public String freq;
        public String flashSize;
        public int flashBytes;
        public boolean modeAuto;
        public boolean freqAuto;
        public boolean sizeAuto;
    }

    public static class PreparedEntry {
        public final String label;
        public final String name;
        public final int address;
        public final byte[] data;

        public PreparedEntry(String label, String name, int address, byte[] data) {
            this.label = label;
            this.name = name;
            this.address = address;
            this.data = data;
        }
    }

    public static int parseHexAddress(String text) {
        String s = text == null ? "" : text.trim().toLowerCase(Locale.US);
        if (s.startsWith("0x")) {
            s = s.substring(2);
        }
        if (s.isEmpty() || !s.matches("[0-9a-f]{1,8}")) {
            throw new IllegalArgumentException(
                    "Address must be a hexadecimal number such as 0x000000 or 0x300000.");
        }
        return (int) Long.parseLong(s, 16);
    }

    public static String formatAddress(int address) {
        return String.format(Locale.US, "0x%06X", address & 0xFFFFFFFFL);
    }

    public static String humanCount(long value) {
        return String.format(Locale.US, "%,d", value);
    }

    public static String humanSize(long bytes) {
        return humanCount(bytes) + " bytes";
    }

    public static int flashBytes(String label) {
        Integer v = label == null ? null : SIZE_BYTES.get(label);
        return v == null ? -1 : v;
    }

    public static String sizeName(long bytes) {
        String name = BYTES_SIZE.get(bytes);
        return name != null ? name : humanCount(bytes);
    }

    /** Nibble codes used by the ESP8266 image header (high nibble of byte 3). */
    public static int sizeNibbleFromLabel(String label) {
        if (label == null) {
            return -1;
        }
        if ("256KB".equals(label)) {
            return 0;
        } else if ("512KB".equals(label)) {
            return 1;
        } else if ("1MB".equals(label)) {
            return 2;
        } else if ("2MB".equals(label)) {
            return 3;
        } else if ("4MB".equals(label)) {
            return 4;
        } else if ("8MB".equals(label)) {
            return 8;
        } else if ("16MB".equals(label)) {
            return 9;
        }
        return -1;
    }

    public static ImageHeader parseImageHeader(byte[] data) {
        if (data == null || data.length < 4 || (data[0] & 0xFF) != 0xE9) {
            return null;
        }
        ImageHeader h = new ImageHeader();
        h.segments = data[1] & 0xFF;
        int mode = data[2] & 0xFF;
        String[] modes = {"qio", "qout", "dio", "dout"};
        h.mode = mode >= 0 && mode < modes.length ? modes[mode] : null;
        int nibble = (data[3] & 0xF0) >> 4;
        String[] sizes = {null, null, null, null, null, null, null, null, null, null};
        sizes[0] = "256KB";
        sizes[1] = "512KB";
        sizes[2] = "1MB";
        sizes[3] = "2MB";
        sizes[4] = "4MB";
        sizes[5] = "2MB"; // 2MB-c1
        sizes[6] = "4MB"; // 4MB-c1
        sizes[8] = "8MB";
        sizes[9] = "16MB";
        h.size = nibble < sizes.length ? sizes[nibble] : null;
        int freq = data[3] & 0x0F;
        if (freq == 0) {
            h.freq = "40m";
        } else if (freq == 1) {
            h.freq = "26m";
        } else if (freq == 2) {
            h.freq = "20m";
        } else if (freq == 0xF) {
            h.freq = "80m";
        }
        return h;
    }

    public static String freqDisplay(String freq) {
        if (freq == null) {
            return "unknown";
        }
        if (freq.endsWith("m")) {
            return freq.substring(0, freq.length() - 1) + "MHz";
        }
        return freq;
    }

    public static String describeFirmware(byte[] data) {
        ImageHeader hdr = parseImageHeader(data);
        if (hdr != null && hdr.mode != null) {
            return "ESP8266 firmware image | SPI mode " + hdr.mode + " | header flash "
                    + (hdr.size != null ? hdr.size : "unknown") + ", " + freqDisplay(hdr.freq)
                    + " | " + humanSize(data.length);
        }
        return "Raw binary (no ESP8266 image header) | " + humanSize(data.length)
                + " | SPI settings are taken from the board";
    }

    public static String describeFilesystem(byte[] data) {
        return "Filesystem image (LittleFS/SPIFFS) | " + humanSize(data.length)
                + " | usually 0x300000 on 4MB flash";
    }

    private static boolean contains(String[] values, String value) {
        if (value == null) {
            return false;
        }
        for (String v : values) {
            if (v.equals(value)) {
                return true;
            }
        }
        return false;
    }

    /** @return an error message, or null when the three option values are valid. */
    public static String validateOptions(String mode, String freq, String flashSize) {
        String m = mode == null ? "auto" : mode;
        String f = freq == null ? "auto" : freq;
        String s = flashSize == null ? "auto" : flashSize;
        if (!contains(MODE_OPTIONS, m)) {
            return "Unsupported flash mode: " + m;
        }
        if (!contains(FREQ_OPTIONS, f)) {
            return "Unsupported flash frequency: " + f;
        }
        if (!contains(SIZE_OPTIONS, s) && !"2MB-c1".equals(s) && !"4MB-c1".equals(s)) {
            return "Unsupported flash size: " + s;
        }
        return null;
    }

    public static Effective effectiveSettings(Options options, ChipInfo info, List<FlashEntry> entries) {
        Options opt = options != null ? options : new Options();
        String modeOpt = opt.mode == null ? "auto" : opt.mode;
        String freqOpt = opt.freq == null ? "auto" : opt.freq;
        String sizeOpt = opt.flashSize == null ? "auto" : opt.flashSize;
        String optionError = validateOptions(modeOpt, freqOpt, sizeOpt);
        if (optionError != null) {
            throw new IllegalArgumentException(optionError);
        }

        ImageHeader hdr = null;
        if (entries != null) {
            for (FlashEntry e : entries) {
                if (e.address == 0) {
                    hdr = parseImageHeader(e.data);
                    break;
                }
            }
        }

        Effective eff = new Effective();
        eff.modeAuto = "auto".equals(modeOpt);
        eff.freqAuto = "auto".equals(freqOpt);
        eff.sizeAuto = "auto".equals(sizeOpt);

        if (!eff.modeAuto) {
            eff.mode = modeOpt;
        } else if (hdr != null && hdr.mode != null) {
            eff.mode = hdr.mode;
        } else {
            eff.mode = "dio";
        }

        if (!eff.freqAuto) {
            eff.freq = freqOpt;
        } else if (hdr != null && hdr.freq != null) {
            eff.freq = hdr.freq;
        } else {
            eff.freq = "40m";
        }

        String detected = info != null && info.flashSizeLabel != null && flashBytes(info.flashSizeLabel) > 0
                ? info.flashSizeLabel : null;
        if (!eff.sizeAuto) {
            eff.flashSize = sizeOpt;
        } else if (detected != null) {
            eff.flashSize = detected;
        } else if (hdr != null && hdr.size != null && flashBytes(hdr.size) > 0) {
            eff.flashSize = hdr.size;
        } else {
            eff.flashSize = "4MB";
        }
        eff.flashBytes = flashBytes(eff.flashSize);
        return eff;
    }

    /** Same checks as flasher_core.validate_entries(), with human-readable messages. */
    public static List<String> validateEntries(List<FlashEntry> entries, long flashBytes) {
        List<String> problems = new ArrayList<String>();
        if (entries == null || entries.isEmpty()) {
            problems.add("Nothing to flash.");
            return problems;
        }
        List<long[]> spans = new ArrayList<long[]>();
        List<String> spanNames = new ArrayList<String>();
        for (FlashEntry e : entries) {
            String label = e.name != null && e.name.length() > 0 ? e.name : "Image";
            long offset = e.address & 0xFFFFFFFFL;
            long size = e.data == null ? 0 : e.data.length;
            if (size <= 0) {
                problems.add(label + " is empty.");
                continue;
            }
            if ((offset % 4) != 0) {
                problems.add(String.format(Locale.US, "%s address 0x%06X is not 4-byte aligned.", label, offset));
            }
            if (offset + size > flashBytes) {
                problems.add(String.format(Locale.US, "%s (%s bytes) at 0x%06X does not fit in %s flash (%s bytes).",
                        label, humanCount(size), offset, sizeName(flashBytes), humanCount(flashBytes)));
            }
            spans.add(new long[]{offset, offset + size});
            spanNames.add(label);
        }
        // Sort spans by start address (insertion sort; there are at most a handful of entries).
        for (int i = 1; i < spans.size(); i++) {
            long[] span = spans.get(i);
            String name = spanNames.get(i);
            int j = i - 1;
            while (j >= 0 && spans.get(j)[0] > span[0]) {
                spans.set(j + 1, spans.get(j));
                spanNames.set(j + 1, spanNames.get(j));
                j--;
            }
            spans.set(j + 1, span);
            spanNames.set(j + 1, name);
        }
        for (int i = 0; i + 1 < spans.size(); i++) {
            long[] a = spans.get(i);
            long[] b = spans.get(i + 1);
            if (b[0] < a[1]) {
                problems.add(String.format(Locale.US, "%s at 0x%06X overlaps %s at 0x%06X.",
                        spanNames.get(i + 1), b[0], spanNames.get(i), a[0]));
            }
        }
        return problems;
    }

    /**
     * Copy and prepare an entry the way esptool does: pad to 4 bytes with 0xFF,
     * patch the flash mode/freq/size bytes of a valid image at address 0.
     */
    public static PreparedEntry prepareEntry(FlashEntry entry, Effective eff) {
        byte[] data = entry.data.clone();
        if (entry.address == 0) {
            data = EspFlasher.applyFlashParams(data, 0, eff.mode, eff.freq, eff.flashSize);
        }
        data = EspFlasher.padTo(data, 4, (byte) 0xFF);
        return new PreparedEntry(entry.name, entry.name, entry.address, data);
    }

    public static List<PreparedEntry> prepareEntries(List<FlashEntry> entries, Effective eff) {
        List<PreparedEntry> out = new ArrayList<PreparedEntry>();
        for (FlashEntry e : entries) {
            out.add(prepareEntry(e, eff));
        }
        return out;
    }

    public static long totalBytes(List<PreparedEntry> entries) {
        long total = 0;
        for (PreparedEntry e : entries) {
            total += e.data.length;
        }
        return total;
    }

    public static String join(List<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(separator);
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    public static int[] autoBauds() {
        return new int[]{921600, 460800, 230400, 115200};
    }

    public static List<Integer> baudCandidates(String selected) {
        List<Integer> out = new ArrayList<Integer>();
        String text = selected == null ? "Auto" : selected.trim();
        if (text.length() > 0 && !"Auto".equalsIgnoreCase(text)) {
            try {
                out.add(Integer.parseInt(text));
                return out;
            } catch (NumberFormatException nfe) {
                out.add(921600);
                return out;
            }
        }
        for (int b : autoBauds()) {
            out.add(b);
        }
        return out;
    }

    public static List<FlashEntry> newEntryList(FlashEntry... entries) {
        return Collections.unmodifiableList(new ArrayList<FlashEntry>(Arrays.asList(entries)));
    }
}
