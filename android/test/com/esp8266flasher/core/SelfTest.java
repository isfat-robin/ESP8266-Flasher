package com.esp8266flasher.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Desktop-JVM self test: static helpers + full protocol flow against FakeEsp8266. */
public class SelfTest {
    private static int passed = 0;
    private static final List<String> failed = new ArrayList<String>();

    private static void section(String name) {
        System.out.println("== " + name);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed.add(name);
            System.out.println("  FAIL: " + name);
        }
    }

    private static void checkEq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        check(name + " [expected=" + expected + ", actual=" + actual + "]", ok);
    }

    private static void checkContains(String name, String haystack, String needle) {
        check(name + " (missing '" + needle + "' in: " + haystack + ")", haystack != null && haystack.contains(needle));
    }

    public static void main(String[] args) throws Exception {
        testStaticHelpers();
        testStubData();
        testDetect();
        testConnectAlreadyInBootloader();
        testManualBootDetect();
        testConnectManualBootFallback();
        testFlashPairAuto();
        testFlashOverrides();
        testRawPadding();
        testAutoBaudFallback();
        testMd5MismatchFallback();
        testExplicitBaudFailure();
        testPlanFailure();
        testWrongChip();
        testStubWithoutMemEndReply();
        testEraseFullFlash();
        testEraseFailure();
        testEraseCancel();

        System.out.println();
        System.out.println("SelfTest: " + passed + " passed, " + failed.size() + " failed");
        if (!failed.isEmpty()) {
            for (String name : failed) {
                System.out.println("  FAILED: " + name);
            }
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    static FlashEngine.PortOpener opener(final FakeEsp8266 fake) {
        return new FlashEngine.PortOpener() {
            @Override
            public Transport open(int baud) {
                fake.prepareOpen(baud);
                return fake;
            }
        };
    }

    static final class Recorder implements FlashEngine.Listener {
        final List<String> logs = new ArrayList<String>();
        final List<String> errors = new ArrayList<String>();
        final List<String> stages = new ArrayList<String>();
        int lastPercent = -1;
        String lastStage = "";
        String lastProgress = "";
        ChipInfo device;

        @Override
        public void onLog(String level, String message) {
            logs.add(level + ": " + message);
            if ("err".equals(level)) {
                errors.add(message);
            }
        }

        @Override
        public void onStage(String text, boolean indeterminate, int percent) {
            lastStage = text;
            stages.add(text);
        }

        @Override
        public void onDevice(ChipInfo info) {
            device = info;
        }

        @Override
        public void onProgress(int percent, String text) {
            lastPercent = percent;
            lastProgress = text;
        }

        boolean hasLog(String needle) {
            for (String line : logs) {
                if (line.contains(needle)) {
                    return true;
                }
            }
            return false;
        }

        boolean hasStage(String needle) {
            for (String stage : stages) {
                if (stage.contains(needle)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Build a structurally valid ESP8266 v1 firmware image with one segment. */
    static byte[] buildFirmware(int segmentDataLen, int mode, int sizeNibble, int freqNibble) {
        int headerAndSegment = 8 + 8 + segmentDataLen;
        int checksumPos = headerAndSegment + (15 - (headerAndSegment % 16));
        byte[] img = new byte[checksumPos + 1];
        img[0] = (byte) 0xE9;
        img[1] = 1;
        img[2] = (byte) mode;
        img[3] = (byte) ((sizeNibble << 4) | freqNibble);
        EspFlasher.putI(img, 4, 0x40100000L);
        EspFlasher.putI(img, 8, 0x40100000L);
        EspFlasher.putI(img, 12, segmentDataLen);
        int chk = 0xEF;
        for (int i = 0; i < segmentDataLen; i++) {
            byte v = (byte) ((i * 31 + 7) & 0xFF);
            img[16 + i] = v;
            chk ^= v & 0xFF;
        }
        img[checksumPos] = (byte) chk;
        return img;
    }

    static byte[] pattern(int length, int seed) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) ((i * 17 + seed) & 0xFF);
        }
        return out;
    }

    static boolean rangeEquals(byte[] haystack, int offset, byte[] needle) {
        if (offset < 0 || offset + needle.length > haystack.length) {
            return false;
        }
        for (int i = 0; i < needle.length; i++) {
            if (haystack[offset + i] != needle[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean throwsIllegalArgument(String text) {
        try {
            FlashRules.parseHexAddress(text);
            return false;
        } catch (IllegalArgumentException iae) {
            return true;
        }
    }

    // ------------------------------------------------------------------
    // Static helpers
    // ------------------------------------------------------------------

    static void testStaticHelpers() {
        section("static helpers");
        byte[] slip = EspFlasher.slipEncode(new byte[]{(byte) 0xC0, (byte) 0xDB, 0x01});
        check("slipEncode escaping", Arrays.equals(slip,
                new byte[]{(byte) 0xC0, (byte) 0xDB, (byte) 0xDC, (byte) 0xDB, (byte) 0xDD, 0x01, (byte) 0xC0}));
        checkEq("checksum", 0xEF, EspFlasher.checksum(new byte[]{1, 2, 3}, 0, 3, 0xEF));
        checkEq("checksum2", 0xEF ^ 0x5A, EspFlasher.checksum(new byte[]{(byte) 0x5A}, 0, 1, 0xEF));
        checkEq("md5 empty", "d41d8cd98f00b204e9800998ecf8427e", EspFlasher.md5Hex(new byte[0]));
        checkEq("divRoundUp", 3, EspFlasher.divRoundUp(40032, 16384));
        checkEq("divRoundUp exact", 2, EspFlasher.divRoundUp(32768, 16384));

        byte[] padded = EspFlasher.padTo(new byte[]{1, 2, 3, 4, 5}, 4, (byte) 0xFF);
        check("padTo 4 length", padded.length == 8);
        check("padTo 4 fill", Arrays.equals(padded, new byte[]{1, 2, 3, 4, 5, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}));
        byte[] already = EspFlasher.padTo(new byte[]{1, 2, 3, 4}, 4, (byte) 0xFF);
        check("padTo aligned", Arrays.equals(already, new byte[]{1, 2, 3, 4}));

        checkEq("erase size 4K", 4096, EspFlasher.eraseSizeEsp8266Rom(0, 4096));
        checkEq("erase size 1M at 3M", 983040, EspFlasher.eraseSizeEsp8266Rom(0x300000, 1024 * 1024));
        checkEq("flash size code 4MB", 0x40, EspFlasher.flashSizeCode("4MB"));
        checkEq("flash size code 16MB", 0x90, EspFlasher.flashSizeCode("16MB"));
        checkEq("flash size code invalid", -1, EspFlasher.flashSizeCode("bogus"));
        checkEq("flashSizeFromId 0x16", "4MB", EspFlasher.flashSizeFromId(0x16));
        checkEq("flashSizeFromId 0x13", "512KB", EspFlasher.flashSizeFromId(0x13));
        checkEq("flashSizeFromId unknown", null, EspFlasher.flashSizeFromId(0x7F));
        checkEq("flashModeCode dout", 3, EspFlasher.flashModeCode("dout"));
        checkEq("flashFreqCode 80m", 0xF, EspFlasher.flashFreqCode("80m"));

        checkEq("parseHexAddress 0x300000", 0x300000, FlashRules.parseHexAddress("0x300000"));
        checkEq("parseHexAddress 300000", 0x300000, FlashRules.parseHexAddress(" 300000 "));
        checkEq("parseHexAddress 0X0", 0, FlashRules.parseHexAddress("0X0"));
        checkEq("parseHexAddress ffffffff", -1, FlashRules.parseHexAddress("0xffffffff"));
        checkEq("formatAddress", "0x300000", FlashRules.formatAddress(0x300000));
        check("parseHexAddress invalid empty", throwsIllegalArgument(""));
        check("parseHexAddress invalid text", throwsIllegalArgument("0xZZ"));
        check("parseHexAddress too long", throwsIllegalArgument("0x100000000"));
        checkEq("humanSize", "480,112 bytes", FlashRules.humanSize(480112));
        checkEq("sizeName 1MB", "1MB", FlashRules.sizeName(1024 * 1024));
        checkEq("flashBytes 4MB", 4 * 1024 * 1024, FlashRules.flashBytes("4MB"));

        byte[] fw = buildFirmware(100, 0, 3, 1);
        FlashRules.ImageHeader hdr = FlashRules.parseImageHeader(fw);
        check("parseImageHeader not null", hdr != null);
        if (hdr != null) {
            checkEq("header mode", "qio", hdr.mode);
            checkEq("header size", "2MB", hdr.size);
            checkEq("header freq", "26m", hdr.freq);
            checkEq("header segments", 1, hdr.segments);
        }
        check("parseImageHeader raw", FlashRules.parseImageHeader(new byte[]{1, 2, 3, 4}) == null);
        check("describeFirmware", FlashRules.describeFirmware(fw).startsWith("ESP8266 firmware image | SPI mode qio | header flash 2MB, 26MHz"));
        check("describeFirmware raw", FlashRules.describeFirmware(new byte[]{1, 2, 3, 4}).startsWith("Raw binary"));

        check("canPatchImage valid", EspFlasher.canPatchImage(fw));
        check("canPatchImage bad magic", !EspFlasher.canPatchImage(new byte[]{0, 1, 2, 3, 4, 5, 6, 7}));
        check("canPatchImage truncated", !EspFlasher.canPatchImage(Arrays.copyOf(fw, fw.length - 1)));
        byte[] cloned = fw.clone();
        byte[] patched = EspFlasher.applyFlashParams(cloned, 0, "dout", "80m", "4MB");
        check("applyFlashParams mode", patched[2] == 3);
        check("applyFlashParams size+freq", (patched[3] & 0xFF) == 0x4F);
        check("applyFlashParams original untouched", (cloned[2] & 0xFF) == 0 && (cloned[3] & 0xFF) == 0x31);
        byte[] untouched = EspFlasher.applyFlashParams(cloned, 0x1000, "dout", "80m", "4MB");
        check("applyFlashParams nonzero address", Arrays.equals(untouched, cloned));
        byte[] raw = new byte[]{0, 0, 0, 0, 0, 0, 0, 0};
        check("applyFlashParams raw untouched", Arrays.equals(EspFlasher.applyFlashParams(raw, 0, "dio", "40m", "4MB"), raw));

        List<FlashEntry> one = new ArrayList<FlashEntry>();
        one.add(new FlashEntry("fw.bin", 0, fw));
        FlashRules.Options auto = new FlashRules.Options();
        ChipInfo info4 = new ChipInfo();
        info4.flashSizeLabel = "4MB";
        FlashRules.Effective eff = FlashRules.effectiveSettings(auto, info4, one);
        checkEq("effective auto mode from header", "qio", eff.mode);
        checkEq("effective auto freq from header", "26m", eff.freq);
        checkEq("effective auto size from detected chip", "4MB", eff.flashSize);
        checkEq("effective flash bytes", 4 * 1024 * 1024, eff.flashBytes);
        FlashRules.Effective eff2 = FlashRules.effectiveSettings(new FlashRules.Options("dout", "80m", "1MB"), info4, one);
        checkEq("effective override mode", "dout", eff2.mode);
        checkEq("effective override freq", "80m", eff2.freq);
        checkEq("effective override size", "1MB", eff2.flashSize);
        FlashRules.Effective eff3 = FlashRules.effectiveSettings(auto, null, one);
        checkEq("effective header size fallback", "2MB", eff3.flashSize);
        FlashRules.Effective eff4 = FlashRules.effectiveSettings(auto, null, new ArrayList<FlashEntry>());
        checkEq("effective defaults mode", "dio", eff4.mode);
        checkEq("effective defaults freq", "40m", eff4.freq);
        checkEq("effective defaults size", "4MB", eff4.flashSize);
        check("validateOptions ok", FlashRules.validateOptions("auto", "40m", "4MB") == null);
        check("validateOptions bad mode", FlashRules.validateOptions("fast", "40m", "4MB") != null);
        check("validateOptions bad size", FlashRules.validateOptions("auto", "40m", "32MB") != null);

        List<FlashEntry> pair = new ArrayList<FlashEntry>();
        pair.add(new FlashEntry("firmware.bin", 0, fw));
        pair.add(new FlashEntry("littlefs.bin", 0x300000, pattern(4096, 1)));
        check("validateEntries fits 4MB", FlashRules.validateEntries(pair, 4 * 1024 * 1024).isEmpty());
        List<String> tooSmall = FlashRules.validateEntries(pair, 1024 * 1024);
        checkEq("validateEntries 1MB count", 1, tooSmall.size());
        checkContains("validateEntries fit message", tooSmall.get(0), "littlefs.bin (4,096 bytes) at 0x300000 does not fit in 1MB flash (1,048,576 bytes).");
        List<FlashEntry> overlap = new ArrayList<FlashEntry>();
        overlap.add(new FlashEntry("a.bin", 0, pattern(100, 1)));
        overlap.add(new FlashEntry("b.bin", 0x40, pattern(10, 2)));
        checkContains("validateEntries overlap", FlashRules.validateEntries(overlap, 1024 * 1024).get(0), "overlaps");
        List<FlashEntry> unaligned = new ArrayList<FlashEntry>();
        unaligned.add(new FlashEntry("a.bin", 0x300002, pattern(10, 1)));
        checkContains("validateEntries unaligned", FlashRules.validateEntries(unaligned, 4 * 1024 * 1024).get(0), "not 4-byte aligned");
        List<FlashEntry> empty = new ArrayList<FlashEntry>();
        empty.add(new FlashEntry("a.bin", 0, new byte[0]));
        checkContains("validateEntries empty", FlashRules.validateEntries(empty, 4 * 1024 * 1024).get(0), "is empty");
        checkEq("baudCandidates Auto", Arrays.asList(921600, 460800, 230400, 115200), FlashRules.baudCandidates("Auto"));
        checkEq("baudCandidates explicit", Arrays.asList(230400), FlashRules.baudCandidates("230400"));
    }

    static void testStubData() {
        section("embedded stub data");
        checkEq("stub text length", 8104, StubData.text().length);
        checkEq("stub text md5", "e121518eb22c4c105b66bcbafd7a4666", EspFlasher.md5Hex(StubData.text()));
        checkEq("stub data length", 768, StubData.data().length);
        checkEq("stub data md5", "9ca625a818146bb91101566d9a5198ab", EspFlasher.md5Hex(StubData.data()));
        checkEq("stub entry", 0x4010e004L, StubData.ENTRY);
        checkEq("stub text start", 0x4010e000L, StubData.TEXT_START);
        checkEq("stub data start", 0x3fffaca8L, StubData.DATA_START);
    }

    // ------------------------------------------------------------------
    // Detect
    // ------------------------------------------------------------------

    static void testDetect() {
        section("detect device");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        // Board is running firmware: only the DTR/RTS auto-reset pulse puts it in flash mode.
        fake.inBootloader = false;
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.detect(opener(fake), rec, null, false);
        check("detect success", res.success);
        check("detect device", res.device != null);
        if (res.device != null) {
            checkEq("chip name", "ESP8266EX", res.device.chipName);
            checkEq("chip id", 0x00abcd12L, res.device.chipId);
            checkEq("mac", "18:fe:34:ab:cd:12", res.device.mac);
            checkEq("crystal", 26, res.device.crystalMhz);
            checkEq("flash label", "4MB", res.device.flashSizeLabel);
            checkEq("flash bytes", 4 * 1024 * 1024, res.device.flashSizeBytes);
            checkEq("flash id", 0x1640C8L, res.device.flashId);
            checkEq("flash manufacturer", 0xC8, res.device.flashManufacturer);
            checkEq("flash memory type", 0x40, res.device.flashMemoryType);
            checkEq("flash size id", 0x16, res.device.flashSizeId);
        }
        check("detect recorder device", rec.device != null);
        checkEq("detect auto-reset + hard-reset sequence",
                Arrays.asList("rts:true", "dtr:false", "dtr:true", "rts:false", "dtr:false",
                        "rts:true", "rts:false"),
                fake.lineOps);
        check("detect no fake protocol errors: " + fake.errors, fake.errors.isEmpty());
        check("detect logs detection complete", rec.hasLog("Detection complete."));
        check("detect never uploads stub", fake.memUploads.isEmpty() && !fake.stubMode);
        check("detect auto-reset path did not fall back", !rec.hasLog("Auto-reset did not connect")
                && !rec.hasLog("auto-reset skipped"));
    }

    static void testConnectAlreadyInBootloader() {
        section("auto mode connects to a board already in flash mode without resetting it");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.inBootloader = true; // BOOT held + RESET tapped before Detect/Flash was pressed
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.detect(opener(fake), rec, null, false);
        check("already-in-bootloader detect success", res.success);
        check("already-in-bootloader device", res.device != null && "4MB".equals(res.device.flashSizeLabel));
        // The probe connected before any DTR/RTS pulse; only the final hard reset remains.
        checkEq("already-in-bootloader line ops (no auto-reset pulse)",
                Arrays.asList("rts:true", "rts:false"), fake.lineOps);
        checkEq("already-in-bootloader ignored syncs", 0, fake.ignoredSyncs);
        check("already-in-bootloader skipped log", rec.hasLog("Board is already in flash mode; auto-reset skipped."));
        check("already-in-bootloader no auto-reset failure", !rec.hasLog("Auto-reset did not connect"));
        check("already-in-bootloader fake errors empty: " + fake.errors, fake.errors.isEmpty());
    }

    static void testManualBootDetect() {
        section("detect with manual boot mode");
        FakeEsp8266 fake = new FakeEsp8266(0x14);
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.detect(opener(fake), rec, null, true);
        check("manual detect success", res.success);
        checkEq("manual detect flash size", "1MB", res.device == null ? null : res.device.flashSizeLabel);
        // No DTR/RTS auto-reset toggles; only the final hard reset pulse.
        checkEq("manual boot reset lines", Arrays.asList("rts:true", "rts:false"), fake.lineOps);
        check("manual detect no errors", fake.errors.isEmpty());
    }

    static void testConnectManualBootFallback() {
        section("auto-reset fails: no-reset fallback window catches manual BOOT + RESET");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.inBootloader = false;     // board running firmware
        fake.autoResetWorks = false;   // adapter/board DTR-RTS auto-reset not wired
        // 2 probe tries x 3 SYNC frames + 3 attempts x 2 reset flavors x 2 tries x 3 frames
        // = 42 ignored SYNCs, then the user presses BOOT + RESET during the fallback window.
        fake.manualBootAfterIgnoredSyncs = 44;
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.detect(opener(fake), rec, null, false);

        check("fallback detect success", res.success);
        check("fallback device", res.device != null && "4MB".equals(res.device.flashSizeLabel));
        check("fallback logged auto-reset failure", rec.hasLog("Auto-reset did not connect"));
        check("fallback logged instructions", rec.hasLog("Trying again without reset for a few seconds"));
        check("fallback stage notice", rec.hasStage("Auto-reset failed. Hold BOOT, tap RESET, release BOOT..."));
        check("fallback logged manual connection", rec.hasLog("Board answered in flash mode without auto-reset."));
        checkEq("fallback ignored sync count", 44, fake.ignoredSyncs);
        check("fallback never skipped probe", !rec.hasLog("auto-reset skipped"));
        check("fallback fake errors empty: " + fake.errors, fake.errors.isEmpty());
        check("fallback final hard reset only",
                fake.lineOps.size() >= 2
                        && "rts:true".equals(fake.lineOps.get(fake.lineOps.size() - 2))
                        && "rts:false".equals(fake.lineOps.get(fake.lineOps.size() - 1)));
    }

    // ------------------------------------------------------------------
    // Flash
    // ------------------------------------------------------------------

    static void testFlashPairAuto() {
        section("flash firmware + filesystem (Auto baud, Auto options)");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        byte[] fw = buildFirmware(40000, 0, 3, 1); // qio, 26m, header says 2MB
        byte[] fs = pattern(65537, 3);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        entries.add(new FlashEntry("littlefs.bin", 0x300000, fs));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.portLabel = "Test port";

        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("flash pair success", res.success);
        if (!res.success) {
            checkContains("failure detail", res.errorMessage, "?");
        }
        checkEq("flash pair baud", 921600, res.baudUsed);
        checkEq("flash pair mode", "qio", res.flashMode);
        checkEq("flash pair freq", "26m", res.flashFreq);
        checkEq("flash pair size", "4MB", res.flashSize);
        checkEq("flash pair entries", 2, res.entries.size());

        // Header size nibble changes 2MB -> detected 4MB; mode/freq stay from header.
        byte[] expFw = fw.clone();
        expFw[2] = 0;
        expFw[3] = 0x41;
        byte[] expFs = Arrays.copyOf(fs, 65540);
        Arrays.fill(expFs, 65537, 65540, (byte) 0xFF);
        check("firmware landed in flash", rangeEquals(fake.flash, 0, expFw));
        check("filesystem landed in flash", rangeEquals(fake.flash, 0x300000, expFs));
        check("flash beyond filesystem untouched", fake.flash[0x300000 + expFs.length] == (byte) 0xFF);
        check("recorder progress 100", rec.lastPercent == 100);
        check("recorder has device", rec.device != null);

        checkEq("mem uploads count", 2, fake.memUploads.size());
        check("stub text uploaded intact", Arrays.equals(StubData.text(), fake.memUploads.get(StubData.TEXT_START)));
        check("stub data uploaded intact", Arrays.equals(StubData.data(), fake.memUploads.get(StubData.DATA_START)));
        checkEq("stub entry point sent", StubData.ENTRY, fake.memEntryPoint);
        check("stub mode active", fake.stubMode);
        checkEq("final baud", 921600, fake.currentBaud);
        check("flash end value (run user code)", fake.flashEndValue != null && fake.flashEndValue == 1);
        checkEq("flash_begin operations", 3, fake.flashOps.size());
        if (fake.flashOps.size() == 3) {
            checkEq("fw erase size", 40032L, fake.flashOps.get(0).eraseSize);
            checkEq("fw blocks", 3, fake.flashOps.get(0).numBlocks);
            checkEq("fw blocks written", 3, fake.flashOps.get(0).blocksWritten);
            checkEq("fw offset", 0, fake.flashOps.get(0).offset);
            checkEq("fs erase size", 65540L, fake.flashOps.get(1).eraseSize);
            checkEq("fs blocks", 5, fake.flashOps.get(1).numBlocks);
            checkEq("fs blocks written", 5, fake.flashOps.get(1).blocksWritten);
            checkEq("fs offset", 0x300000, fake.flashOps.get(1).offset);
            checkEq("finish begin erase", 0L, fake.flashOps.get(2).eraseSize);
            checkEq("finish begin blocks", 0, fake.flashOps.get(2).numBlocks);
            checkEq("finish begin offset", 0, fake.flashOps.get(2).offset);
        }
        check("no fake protocol errors: " + fake.errors, fake.errors.isEmpty());
        check("log verified pair", rec.hasLog("Flash written and verified: 2/2 hash checks."));
        check("log hash firmware", rec.hasLog("Hash of data verified: firmware.bin (1/2)."));
        check("log hash filesystem", rec.hasLog("Hash of data verified: littlefs.bin (2/2)."));
        check("stage success", "Flash completed successfully.".equals(rec.lastStage));
        check("final progress text", rec.lastProgress.contains("overall 100%"));
    }

    static void testFlashOverrides() {
        section("flash header overrides + explicit baud");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        byte[] fw = buildFirmware(1000, 2, 3, 0); // dio, 40m, header says 2MB
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = "115200";
        settings.mode = "dout";
        settings.freq = "80m";
        settings.flashSize = "4MB";
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("override flash success", res.success);
        checkEq("override baud used", 115200, res.baudUsed);
        checkEq("override current baud", 115200, fake.currentBaud);
        checkEq("override mode result", "dout", res.flashMode);
        checkEq("override freq result", "80m", res.flashFreq);
        checkEq("override size result", "4MB", res.flashSize);
        byte[] exp = fw.clone();
        exp[2] = 3;                    // dout
        exp[3] = (byte) 0x4F;          // 4MB + 80m
        check("override landed patched image", rangeEquals(fake.flash, 0, exp));
        check("override non-header bytes intact", rangeEquals(fake.flash, 16 + 500, Arrays.copyOfRange(fw, 16 + 500, 700)));
        check("override no change baud log", !rec.hasLog("Changing baud rate"));
        check("override fake errors empty", fake.errors.isEmpty());
    }

    static void testRawPadding() {
        section("raw binary at custom address + 4-byte padding");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        byte[] raw = new byte[]{1, 2, 3, 4, 5};
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("data.bin", 0x1000, raw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = "Auto";
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("raw flash success", res.success);
        checkEq("raw prepared length", 8, res.entries.get(0).data.length);
        checkEq("raw prepared padded", Arrays.asList((byte) 1, (byte) 2, (byte) 3, (byte) 4, (byte) 5,
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF), Arrays.asList(
                res.entries.get(0).data[0], res.entries.get(0).data[1], res.entries.get(0).data[2],
                res.entries.get(0).data[3], res.entries.get(0).data[4], res.entries.get(0).data[5],
                res.entries.get(0).data[6], res.entries.get(0).data[7]));
        check("raw landed at 0x1000", rangeEquals(fake.flash, 0x1000, new byte[]{1, 2, 3, 4, 5, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}));
        check("raw flash start untouched", fake.flash[0] == (byte) 0xFF);
        checkEq("raw erase size", 8L, fake.flashOps.get(0).eraseSize);
        checkEq("raw single data block", 1, fake.flashOps.get(0).blocksWritten);
        check("raw fake errors empty", fake.errors.isEmpty());
    }

    static void testAutoBaudFallback() {
        section("Auto baud fallback when 921600 is unsupported");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.unsupportedBauds.add(921600);
        byte[] fw = buildFirmware(50000, 2, 4, 0);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("fallback success", res.success);
        checkEq("fallback baud used", 460800, res.baudUsed);
        checkEq("fallback final port baud", 460800, fake.currentBaud);
        check("fallback log attempt 1", rec.hasLog("attempt 1 of 4"));
        check("fallback log attempt 2", rec.hasLog("attempt 2 of 4"));
        check("fallback log warning", rec.hasLog("Upload at 921600 baud failed"));
        check("fallback log retry", rec.hasLog("Retrying the upload at 460800 baud..."));
        check("fallback flashed data", rangeEquals(fake.flash, 0, res.entries.get(0).data));
        check("fallback fake errors empty", fake.errors.isEmpty());
        check("fallback stub re-uploaded on second attempt", fake.memUploads.size() == 2 && fake.stubMode);
    }

    static void testMd5MismatchFallback() {
        section("Auto baud fallback after MD5 mismatch at 921600");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.corruptMd5At921600Once = true;
        byte[] fw = buildFirmware(40000, 2, 4, 0);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("md5 fallback success", res.success);
        checkEq("md5 fallback baud", 460800, res.baudUsed);
        check("md5 corruption happened", fake.corrupted);
        check("md5 fallback logged mismatch", rec.hasLog("MD5 of file does not match data in flash!"));
        check("md5 fallback logged retry", rec.hasLog("Retrying the upload at 460800 baud..."));
        check("md5 fallback rewrote flash cleanly", rangeEquals(fake.flash, 0, res.entries.get(0).data));
        check("md5 fallback fake errors empty", fake.errors.isEmpty());
        checkEq("md5 fallback flash_begin ops after reopen", 2, fake.flashOps.size());
    }

    static void testExplicitBaudFailure() {
        section("explicit 921600 failure gets helpful message");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.corruptMd5At921600Once = true;
        byte[] fw = buildFirmware(40000, 2, 4, 0);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = "921600";
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("explicit failure not success", !res.success);
        check("explicit failure not cancelled", !res.cancelled);
        check("explicit failure can retry", res.canRetry);
        checkEq("explicit failure stage", "flash", res.stage);
        checkEq("explicit failure title", "Flash failed", res.errorTitle);
        checkEq("explicit failure baud", 921600, res.baudUsed);
        checkContains("explicit failure text", res.errorMessage, "Flash failed at 921600 baud:");
        checkContains("explicit failure hint", res.errorMessage, "Try Auto or 115200 baud.");
        checkContains("explicit failure md5", res.errorMessage, "MD5 of file does not match data in flash!");
        check("explicit failure no retry log", !rec.hasLog("Retrying the upload"));
        check("explicit failure one flash op", fake.flashOps.size() == 1 && fake.flashEndValue == null);
        check("explicit failure fake errors empty", fake.errors.isEmpty());
    }

    static void testPlanFailure() {
        section("plan validation failure (filesystem does not fit 1MB flash)");
        FakeEsp8266 fake = new FakeEsp8266(0x14); // detected 1MB
        byte[] fw = buildFirmware(4000, 2, 4, 0);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        entries.add(new FlashEntry("littlefs.bin", 0x300000, pattern(4096, 9)));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("plan failure not success", !res.success);
        check("plan failure not cancelled", !res.cancelled);
        check("plan failure cannot retry", !res.canRetry);
        checkEq("plan failure stage", "plan", res.stage);
        checkEq("plan failure title", "Cannot flash", res.errorTitle);
        checkContains("plan failure prefix", res.errorMessage, "Nothing was flashed.");
        checkContains("plan failure detail", res.errorMessage, "does not fit in 1MB flash (1,048,576 bytes).");
        check("plan failure logged settings 1MB", rec.hasLog("Flash settings: spi_mode=dio freq=40m flash_size=1MB (detected=1MB)"));
        check("plan failure never uploaded stub", !fake.stubMode && fake.memUploads.isEmpty());
        check("plan failure never wrote flash", fake.flashOps.isEmpty());
        check("plan failure no protocol errors", fake.errors.isEmpty());
    }

    static void testWrongChip() {
        section("wrong chip magic rejected with guidance");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.wrongMagic = true;
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.detect(opener(fake), rec, null, false);
        check("wrong chip not success", !res.success);
        checkEq("wrong chip title", "Connection failed", res.errorTitle);
        checkEq("wrong chip stage", "connect", res.stage);
        check("wrong chip can retry", res.canRetry);
        checkContains("wrong chip message", res.errorMessage, "Connected chip is not an ESP8266");
        checkContains("wrong chip guidance", res.errorMessage, "Manual boot mode");
        checkContains("wrong chip usb guidance", res.errorMessage, "USB-OTG");
        check("wrong chip no protocol errors", fake.errors.isEmpty());
    }

    static void testStubWithoutMemEndReply() {
        section("stub start when ROM sends no MEM_END reply");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.memEndReply = false;
        byte[] fw = buildFirmware(3000, 2, 4, 0);
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        entries.add(new FlashEntry("firmware.bin", 0, fw));
        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = "115200";
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.flash(opener(fake), rec, null, entries, settings);
        check("no-reply stub success", res.success);
        check("no-reply stub active", fake.stubMode);
        check("no-reply data written", rangeEquals(fake.flash, 0, res.entries.get(0).data));
        check("no-reply fake errors empty", fake.errors.isEmpty());
    }

    // ------------------------------------------------------------------
    // Full flash erase
    // ------------------------------------------------------------------

    static void testEraseFullFlash() {
        section("full flash erase (chip erase -> 0xFF)");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        Arrays.fill(fake.flash, (byte) 0xA5);
        fake.flash[0] = 0x11;
        fake.flash[0x300000] = 0x22;
        fake.flash[fake.flash.length - 1] = 0x33;

        FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = "Auto"; // erase always runs at the ROM baud rate
        settings.portLabel = "Test port";
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.erase(opener(fake), rec, null, settings);

        check("erase success", res.success);
        check("erase not cancelled", !res.cancelled);
        checkEq("erase baud used", 115200, res.baudUsed);
        check("erase detected device", res.device != null && "4MB".equals(res.device.flashSizeLabel));
        checkEq("erase result flash size", "4MB", res.flashSize);
        check("erase stub was uploaded", fake.stubMode && fake.memUploads.size() == 2);
        checkEq("erase command sent once", 1, fake.chipErases);
        checkEq("erase final baud", 115200, fake.currentBaud);
        boolean allFF = true;
        for (int i = 0; i < fake.flash.length; i++) {
            if (fake.flash[i] != (byte) 0xFF) {
                allFF = false;
                break;
            }
        }
        check("erase whole chip is 0xFF", allFF);
        check("erase issued no flash writes", fake.flashOps.isEmpty() && fake.flashEndValue == null);
        check("erase fake errors empty: " + fake.errors, fake.errors.isEmpty());
        check("erase log header", rec.hasLog("===== FULL FLASH ERASE ON Test port AT 115200 BAUD ====="));
        check("erase log started", rec.hasLog("Erasing flash (this may take a while)..."));
        check("erase log completed", rec.hasLog("Chip erase completed successfully in"));
        check("erase log final success", rec.hasLog("SUCCESS: Full flash erase complete."));
        check("erase stage complete", "Full flash erase complete.".equals(rec.lastStage));
        checkEq("erase progress complete", 100, rec.lastPercent);
        check("erase recorder has device", rec.device != null);
        int ops = fake.lineOps.size();
        check("erase hard reset at end", ops >= 2
                && "rts:true".equals(fake.lineOps.get(ops - 2))
                && "rts:false".equals(fake.lineOps.get(ops - 1)));
    }

    static void testEraseFailure() {
        section("full flash erase failure");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        fake.failErase = true;
        fake.flash[0] = 0x42;
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.erase(opener(fake), rec, null, new FlashEngine.Settings());

        check("erase failure not success", !res.success);
        check("erase failure not cancelled", !res.cancelled);
        check("erase failure can retry", res.canRetry);
        checkEq("erase failure stage", "erase", res.stage);
        checkEq("erase failure title", "Erase failed", res.errorTitle);
        checkContains("erase failure message", res.errorMessage, "Full flash erase failed:");
        checkContains("erase failure detail", res.errorMessage, "Failed to erase flash: status 0x01, reason 0x61");
        checkContains("erase failure recovery hint", res.errorMessage, "The board may be partially erased.");
        check("erase failure flash untouched by failed command", fake.flash[0] == 0x42);
        checkEq("erase failure command attempted", 0, fake.chipErases);
        check("erase failure logged", rec.hasLog("Failed to erase flash: status 0x01, reason 0x61"));

        FakeEsp8266 fresh = new FakeEsp8266(0x16);
        try {
            new EspFlasher(fresh, null, null).eraseFlash();
            check("eraseFlash without stub rejected", false);
        } catch (FatalError fe) {
            checkContains("eraseFlash stub-only guard", fe.getMessage(), "needs the flasher stub");
        }
    }

    static void testEraseCancel() {
        section("full flash erase cancel");
        FakeEsp8266 fake = new FakeEsp8266(0x16);
        Recorder rec = new Recorder();
        FlashEngine.Result res = FlashEngine.erase(opener(fake), rec, new EspFlasher.CancelCheck() {
            @Override
            public boolean isCancelled() {
                return true;
            }
        }, new FlashEngine.Settings());
        check("erase cancel flagged", res.cancelled && !res.success);
        check("erase cancel no stub upload", !fake.stubMode && fake.memUploads.isEmpty());
        checkEq("erase cancel no erase command", 0, fake.chipErases);
        check("erase cancel logged", rec.hasLog("Stopped by user."));
    }
}
