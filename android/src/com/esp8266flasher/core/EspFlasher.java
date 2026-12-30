package com.esp8266flasher.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

/**
 * ESP8266 ROM bootloader + software stub protocol, ported from esptool.py 3.0
 * (the same esptool version bundled with ESP8266-Flasher for Windows/Linux).
 *
 * Pure Java: no Android dependencies, so it is unit-tested on the desktop JVM
 * with a simulated transport.
 */
public class EspFlasher {
    public interface Log {
        void log(String level, String message);

        /**
         * Optional user-visible progress notice (shown as the current stage in the UI).
         * The default keeps protocol-only callers unchanged.
         */
        default void notice(String message) {
            log("info", message);
        }
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    // Commands supported by the ESP8266 ROM bootloader
    public static final int ESP_FLASH_BEGIN = 0x02;
    public static final int ESP_FLASH_DATA = 0x03;
    public static final int ESP_FLASH_END = 0x04;
    public static final int ESP_MEM_BEGIN = 0x05;
    public static final int ESP_MEM_END = 0x06;
    public static final int ESP_MEM_DATA = 0x07;
    public static final int ESP_SYNC = 0x08;
    public static final int ESP_WRITE_REG = 0x09;
    public static final int ESP_READ_REG = 0x0a;

    // Commands also supported by the ESP8266 stub loader
    public static final int ESP_SPI_SET_PARAMS = 0x0B;
    public static final int ESP_SPI_ATTACH = 0x0D;
    public static final int ESP_READ_FLASH_SLOW = 0x0e;
    public static final int ESP_CHANGE_BAUDRATE = 0x0F;
    public static final int ESP_FLASH_DEFL_BEGIN = 0x10;
    public static final int ESP_FLASH_DEFL_DATA = 0x11;
    public static final int ESP_FLASH_DEFL_END = 0x12;
    public static final int ESP_SPI_FLASH_MD5 = 0x13;
    /** Stub-only command that erases the whole SPI flash chip to 0xFF. */
    public static final int ESP_ERASE_FLASH = 0xD0;

    public static final int ROM_INVALID_RECV_MSG = 0x05;

    public static final int ESP_RAM_BLOCK = 0x1800;
    public static final int ROM_FLASH_WRITE_SIZE = 0x400;
    /** Stub FLASH_WRITE_SIZE; matches MAX_WRITE_BLOCK in stub_loader.c. */
    public static final int FLASH_WRITE_SIZE = 0x4000;
    public static final int ESP_ROM_BAUD = 115200;
    public static final int ESP_CHECKSUM_MAGIC = 0xEF;
    public static final int FLASH_SECTOR_SIZE = 0x1000;
    public static final int STATUS_BYTES_LENGTH = 2;

    public static final long CHIP_DETECT_MAGIC_REG_ADDR = 0x40001000L;
    public static final long CHIP_DETECT_MAGIC_VALUE = 0xFFF0C101L;

    public static final int[] AUTO_BAUDS = {921600, 460800, 230400, 115200};

    private static final int DEFAULT_TIMEOUT = 3000;
    private static final int FLASH_BLOCK_TIMEOUT = 5000;
    private static final int SYNC_TIMEOUT = 100;
    /** After the SYNC burst, wait this long for the first reply (ROM auto-baud can be slow). */
    private static final int SYNC_REPLY_WAIT = 300;
    /** A SYNC burst sends this many frames, like the working ESP8266 Loader app (3 frames, 80 ms apart). */
    private static final int SYNC_BURST = 3;
    private static final int SYNC_BURST_SPACING_MS = 80;
    /** Each SYNC frame produces one reply plus 7 extra packets from the ROM. */
    private static final int SYNC_DRAIN_PACKETS = 8 * SYNC_BURST;
    private static final int MEM_END_ROM_TIMEOUT = 50;
    private static final int MD5_TIMEOUT_PER_MB = 8000;
    /** esptool.py CHIP_ERASE_TIMEOUT: a full chip erase may take up to two minutes. */
    private static final int CHIP_ERASE_TIMEOUT = 120000;
    private static final int CONNECT_ATTEMPTS = 3;
    /** Quick no-reset checks first: a board already in the ROM loader answers immediately. */
    private static final int PROBE_SYNC_TRIES = 2;
    /** No-reset fallback window after auto-reset fails (about 16 seconds to press BOOT + RESET). */
    private static final int MANUAL_SYNC_TRIES = 30;

    private static final long SPI_REG_BASE = 0x60000200L;
    private static final long SPI_CMD_REG = SPI_REG_BASE + 0x00;
    private static final long SPI_USR_REG = SPI_REG_BASE + 0x1C;
    private static final long SPI_USR1_REG = SPI_REG_BASE + 0x20;
    private static final long SPI_USR2_REG = SPI_REG_BASE + 0x24;
    private static final long SPI_W0_REG = SPI_REG_BASE + 0x40;

    private final Transport transport;
    private final Log log;
    private final CancelCheck cancel;

    private int currentBaud = ESP_ROM_BAUD;
    private boolean isStub = false;

    private final byte[] rxBuf = new byte[1024];
    private int rxLen = 0;
    private int rxPos = 0;

    private static class Response {
        long val;
        int opRet;
        byte[] data;
    }

    public EspFlasher(Transport transport, Log log, CancelCheck cancel) {
        this.transport = transport;
        this.log = log;
        this.cancel = cancel;
    }

    public int getBaud() {
        return currentBaud;
    }

    public boolean isStub() {
        return isStub;
    }

    public void close() {
        try {
            transport.close();
        } catch (RuntimeException ignored) {
        }
    }

    private void log(String level, String message) {
        if (log != null) {
            log.log(level, message);
        }
    }

    private void notice(String message) {
        if (log != null) {
            log.notice(message);
        }
    }

    private void checkCancelled() throws FatalError {
        if (cancel != null && cancel.isCancelled()) {
            throw new FatalError("Cancelled.", false);
        }
    }

    // ------------------------------------------------------------------
    // SLIP framing and raw packet I/O
    // ------------------------------------------------------------------

    public static byte[] slipEncode(byte[] packet) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(packet.length + 16);
        out.write(0xC0);
        for (int i = 0; i < packet.length; i++) {
            int v = packet[i] & 0xFF;
            if (v == 0xDB) {
                out.write(0xDB);
                out.write(0xDD);
            } else if (v == 0xC0) {
                out.write(0xDB);
                out.write(0xDC);
            } else {
                out.write(v);
            }
        }
        out.write(0xC0);
        return out.toByteArray();
    }

    private int readByte(long deadlineNanos, String waitingFor) throws FatalError {
        while (rxPos >= rxLen) {
            long remainNanos = deadlineNanos - System.nanoTime();
            if (remainNanos <= 0) {
                throw new FatalError("Timed out waiting for packet " + waitingFor);
            }
            int waitMs = (int) Math.min(250L, Math.max(1L, remainNanos / 1000000L));
            int n;
            try {
                n = transport.read(rxBuf, rxBuf.length, waitMs);
            } catch (IOException ioe) {
                throw new FatalError("Serial read failed: " + ioe.getMessage());
            }
            if (n > 0) {
                rxLen = Math.min(n, rxBuf.length);
                rxPos = 0;
            }
        }
        return rxBuf[rxPos++] & 0xFF;
    }

    private byte[] readPacket(int timeoutMs) throws FatalError {
        long deadline = System.nanoTime() + timeoutMs * 1000000L;
        ByteArrayOutputStream packet = null;
        boolean inEscape = false;
        while (true) {
            checkCancelled();
            if (deadline - System.nanoTime() <= 0) {
                throw new FatalError("Timed out waiting for packet " + (packet == null ? "header" : "content"));
            }
            int b = readByte(deadline, packet == null ? "header" : "content");
            if (packet == null) {
                if (b == 0xC0) {
                    packet = new ByteArrayOutputStream(64);
                }
                // Anything else before a frame start is boot-log noise (the ROM prints its
                // banner at 74880 baud). Skip it and keep looking for an 0xC0 within the timeout.
            } else if (inEscape) {
                inEscape = false;
                if (b == 0xDC) {
                    packet.write(0xC0);
                } else if (b == 0xDD) {
                    packet.write(0xDB);
                } else {
                    throw new FatalError(String.format("Invalid SLIP escape (0xdb, 0x%02x)", b));
                }
            } else if (b == 0xDB) {
                inEscape = true;
            } else if (b == 0xC0) {
                return packet.toByteArray();
            } else {
                packet.write(b);
            }
        }
    }

    private void writeRaw(byte[] framed) throws FatalError {
        try {
            transport.write(framed, framed.length);
        } catch (IOException ioe) {
            throw new FatalError("Serial write failed: " + ioe.getMessage());
        } catch (RuntimeException re) {
            throw new FatalError("Serial write failed: " + re.getMessage());
        }
    }

    private void writePacket(byte[] packet) throws FatalError {
        writeRaw(slipEncode(packet));
    }

    /**
     * Read the next response-direction packet and return it whatever its opcode is.
     * Non-response frames and boot-log noise are skipped until the deadline.
     */
    private Response readAnyResponse(int timeoutMs) throws FatalError {
        long deadline = System.nanoTime() + timeoutMs * 1000000L;
        for (int retry = 0; retry < 100; retry++) {
            long remainingMs = (deadline - System.nanoTime()) / 1000000L;
            if (remainingMs <= 0) {
                throw new FatalError("Timed out waiting for packet header");
            }
            byte[] p = readPacket((int) Math.max(1, remainingMs));
            if (p.length < 8) {
                continue;
            }
            if ((p[0] & 0xFF) != 1) {
                continue;
            }
            Response r = new Response();
            r.opRet = p[1] & 0xFF;
            r.val = u32(p, 4);
            r.data = new byte[p.length - 8];
            System.arraycopy(p, 8, r.data, 0, r.data.length);
            return r;
        }
        throw new FatalError("Response doesn't match request");
    }

    private String transportStats() {
        try {
            String s = transport.stats();
            return s == null ? "" : s.trim();
        } catch (RuntimeException re) {
            return "";
        }
    }

    private void flushInput() {
        rxLen = 0;
        rxPos = 0;
        try {
            transport.flushInput();
        } catch (IOException ignored) {
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Send a command packet and optionally wait for its response.
     * op &lt; 0 sends nothing and reads any response packet (used to drain sync replies).
     */
    private Response command(int op, byte[] data, int chk, boolean waitResponse, int timeoutMs) throws FatalError {
        if (op >= 0) {
            int dataLen = data == null ? 0 : data.length;
            byte[] pkt = new byte[8 + dataLen];
            pkt[0] = 0x00;
            pkt[1] = (byte) op;
            putU16(pkt, 2, dataLen);
            putI(pkt, 4, chk & 0xFFFFFFFFL);
            if (dataLen > 0) {
                System.arraycopy(data, 0, pkt, 8, dataLen);
            }
            writePacket(pkt);
        }
        if (!waitResponse) {
            return null;
        }
        for (int retry = 0; retry < 100; retry++) {
            byte[] p = readPacket(timeoutMs);
            if (p.length < 8) {
                continue;
            }
            int resp = p[0] & 0xFF;
            if (resp != 1) {
                continue;
            }
            int opRet = p[1] & 0xFF;
            long val = u32(p, 4);
            byte[] rdata = new byte[p.length - 8];
            System.arraycopy(p, 8, rdata, 0, rdata.length);
            if (op < 0 || opRet == op) {
                Response r = new Response();
                r.val = val;
                r.opRet = opRet;
                r.data = rdata;
                return r;
            }
            if (rdata.length >= 2 && rdata[0] != 0 && (rdata[1] & 0xFF) == ROM_INVALID_RECV_MSG) {
                flushInput();
                throw new UnsupportedCommandError(String.format("Unsupported command 0x%02x", op));
            }
        }
        throw new FatalError("Response doesn't match request");
    }

    private byte[] checkCommand(String description, int op, byte[] data, int chk, int timeoutMs) throws FatalError {
        Response r = command(op, data, chk, true, timeoutMs);
        byte[] d = r.data;
        if (d.length < STATUS_BYTES_LENGTH) {
            throw new FatalError("Failed to " + description + ". Only got " + d.length + " byte status response.");
        }
        int status = d[d.length - 2] & 0xFF;
        if (status != 0) {
            int reason = d[d.length - 1] & 0xFF;
            throw new FatalError(String.format("Failed to %s: status 0x%02x, reason 0x%02x", description, status, reason));
        }
        byte[] extra = new byte[d.length - STATUS_BYTES_LENGTH];
        System.arraycopy(d, 0, extra, 0, extra.length);
        return extra;
    }

    // ------------------------------------------------------------------
    // Connection / reset
    // ------------------------------------------------------------------

    private void sync(int timeoutMs) throws FatalError {
        byte[] d = new byte[36];
        d[0] = 0x07;
        d[1] = 0x07;
        d[2] = 0x12;
        d[3] = 0x20;
        Arrays.fill(d, 4, 36, (byte) 0x55);
        byte[] frame = slipEncode(packet(ESP_SYNC, d, 0));
        // Send a short burst of SYNC frames (same idea as the working ESP8266 Loader app:
        // 3 frames, 80 ms apart). The ROM loader's UART auto-baud may need more than one
        // clean SYNC frame to lock onto the baud rate, especially right after reset while
        // the boot log is still being printed.
        for (int i = 0; i < SYNC_BURST; i++) {
            checkCancelled();
            if (i > 0) {
                sleep(SYNC_BURST_SPACING_MS);
            }
            writeRaw(frame);
        }
        long deadline = System.nanoTime() + Math.max(timeoutMs, SYNC_REPLY_WAIT) * 1000000L;
        while (true) {
            checkCancelled();
            long remainingMs = (deadline - System.nanoTime()) / 1000000L;
            if (remainingMs <= 0) {
                throw new FatalError("Timed out waiting for packet header");
            }
            Response r = readAnyResponse((int) Math.max(1, remainingMs));
            if (r.opRet == ESP_SYNC) {
                break;
            }
            // Response to something else (a stale packet): keep waiting for the SYNC reply.
        }
        // The ESP8266 answers every SYNC with one reply plus 7 extra packets; consume them
        // so they cannot be mistaken for responses to later commands.
        for (int i = 0; i < SYNC_DRAIN_PACKETS; i++) {
            try {
                readAnyResponse(60);
            } catch (FatalError fe) {
                break;
            }
        }
        flushInput();
    }

    /**
     * Flush stale bytes and try to SYNC up to {@code tries} times without touching
     * DTR/RTS. Each try sends a SYNC burst and waits {@code timeoutMs} for the reply.
     */
    private FatalError trySync(int tries, int timeoutMs) {
        FatalError last = null;
        for (int i = 0; i < tries; i++) {
            if (cancel != null && cancel.isCancelled()) {
                return new FatalError("Cancelled.", false);
            }
            try {
                flushInput();
                try {
                    transport.flushOutput();
                } catch (IOException ignored) {
                }
                sync(timeoutMs);
                return null;
            } catch (FatalError fe) {
                last = fe;
                if (!fe.retryable) {
                    return fe;
                }
                sleep(40);
            }
        }
        return last;
    }

    private static final int RESET_FLAVOR_NODEMCU = 0;
    private static final int RESET_FLAVOR_CLASSIC = 1;

    private FatalError connectAttempt(int flavor, boolean noReset) {
        if (!noReset) {
            try {
                // RTS = EN / nRESET (active low), DTR = GPIO0 (active low = boot to flasher)
                if (flavor == RESET_FLAVOR_NODEMCU) {
                    // ESP8266 Loader "nodemcu" reset timing.
                    transport.setRts(true);
                    transport.setDtr(false);
                    Thread.sleep(40);
                    transport.setDtr(true);
                    transport.setRts(false);
                    Thread.sleep(40);
                    transport.setDtr(false);
                    Thread.sleep(40);
                } else {
                    // Classic esptool reset timing.
                    transport.setDtr(false);
                    transport.setRts(true);
                    Thread.sleep(100);
                    transport.setDtr(true);
                    transport.setRts(false);
                    Thread.sleep(50);
                    transport.setDtr(false);
                }
            } catch (IOException ioe) {
                return new FatalError("Failed to toggle DTR/RTS reset lines: " + ioe.getMessage()
                        + " (if this adapter lacks DTR/RTS, use Manual boot mode)", false);
            } catch (RuntimeException re) {
                return new FatalError("Failed to toggle DTR/RTS reset lines: " + re.getMessage()
                        + " (if this adapter lacks DTR/RTS, use Manual boot mode)", false);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return new FatalError("Cancelled.", false);
            }
        }
        FatalError err = trySync(1, SYNC_TIMEOUT);
        if (err != null && err.retryable) {
            // A second burst covers a boot log that was still being printed during the first.
            err = trySync(1, SYNC_TIMEOUT);
        }
        return err;
    }

    /** Reset the board into the ROM bootloader and synchronise with it. */
    public void connect() throws FatalError {
        connect(false);
    }

    /**
     * Connect to the ROM bootloader.
     *
     * In automatic mode this first checks whether the board is already sitting in the ROM
     * loader (for example BOOT was held while RESET was tapped, or a previous attempt left
     * it there) so the DTR/RTS pulse does not reboot it into the application firmware.
     * If auto-reset then fails, one last no-reset window is tried so holding BOOT and
     * tapping RESET while the log asks for it still connects.
     *
     * @param noReset true to skip the DTR/RTS reset pulse from the start (Manual boot mode).
     */
    public void connect(boolean noReset) throws FatalError {
        log("info", "Connecting to ESP8266" + (noReset ? " (manual boot mode, no reset)..." : "..."));
        FatalError lastError = null;
        if (noReset) {
            for (int attempt = 0; attempt < CONNECT_ATTEMPTS; attempt++) {
                checkCancelled();
                lastError = connectAttempt(RESET_FLAVOR_CLASSIC, true);
                if (lastError == null) {
                    break;
                }
                if (!lastError.retryable) {
                    break;
                }
            }
        } else {
            // Probe first without resetting. A board already in the ROM loader answers at once;
            // pulsing DTR/RTS here would boot it back into the application firmware.
            log("dim", "Checking if the board is already in flash mode...");
            lastError = trySync(PROBE_SYNC_TRIES, SYNC_TIMEOUT);
            if (lastError == null) {
                log("info", "Board is already in flash mode; auto-reset skipped.");
            } else {
                for (int attempt = 0; attempt < CONNECT_ATTEMPTS; attempt++) {
                    checkCancelled();
                    lastError = connectAttempt(RESET_FLAVOR_NODEMCU, false);
                    if (lastError == null) {
                        break;
                    }
                    if (lastError.retryable) {
                        checkCancelled();
                        lastError = connectAttempt(RESET_FLAVOR_CLASSIC, false);
                        if (lastError == null) {
                            break;
                        }
                    }
                    if (!lastError.retryable) {
                        break;
                    }
                }
                if (lastError != null) {
                    checkCancelled();
                    log("warn", "Auto-reset did not connect (" + lastError.getMessage() + ").");
                    notice("Auto-reset failed. Hold BOOT, tap RESET, release BOOT...");
                    log("info", "Trying again without reset for a few seconds - hold BOOT, tap RESET, release BOOT now...");
                    lastError = trySync(MANUAL_SYNC_TRIES, SYNC_TIMEOUT);
                    if (lastError == null) {
                        log("info", "Board answered in flash mode without auto-reset.");
                    }
                }
            }
        }
        if (lastError != null) {
            String stats = transportStats();
            if (!stats.isEmpty()) {
                log("warn", "Connection diagnostics: " + stats);
            }
            throw new FatalError("Failed to connect to ESP8266: " + lastError.getMessage()
                    + (stats.isEmpty() ? "" : " (" + stats + ")"), false);
        }
        checkCancelled();
        long magic = readReg(CHIP_DETECT_MAGIC_REG_ADDR);
        if (magic != CHIP_DETECT_MAGIC_VALUE) {
            throw new FatalError(String.format(
                    "Connected chip is not an ESP8266 (chip magic 0x%08x). Only ESP8266/ESP8285 boards are supported.",
                    magic), false);
        }
    }

    public long readReg(long addr) throws FatalError {
        Response r = command(ESP_READ_REG, packI(addr), 0, true, DEFAULT_TIMEOUT);
        if (r.data.length < 1 || r.data[0] != 0) {
            String extra = r.data.length > 1 ? String.format(" (0x%02x)", r.data[1] & 0xFF) : "";
            throw new FatalError(String.format("Failed to read register 0x%08x%s", addr, extra));
        }
        return r.val & 0xFFFFFFFFL;
    }

    public void writeReg(long addr, long value) throws FatalError {
        byte[] d = packIIII(addr, value & 0xFFFFFFFFL, 0xFFFFFFFFL, 0);
        checkCommand("write target memory", ESP_WRITE_REG, d, 0, DEFAULT_TIMEOUT);
    }

    public void hardReset() {
        log("info", "Hard resetting via RTS pin...");
        try {
            transport.setRts(true);
            Thread.sleep(100);
            transport.setRts(false);
        } catch (IOException ioe) {
            log("warn", "Could not reset via RTS: " + ioe.getMessage());
        } catch (RuntimeException re) {
            log("warn", "Could not reset via RTS: " + re.getMessage());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // Chip / flash identification
    // ------------------------------------------------------------------

    public ChipInfo detectChipInfo() throws FatalError {
        long magic = readReg(CHIP_DETECT_MAGIC_REG_ADDR);
        if (magic != CHIP_DETECT_MAGIC_VALUE) {
            throw new FatalError(String.format(
                    "Connected chip is not an ESP8266 (chip magic 0x%08x).", magic), false);
        }
        ChipInfo info = new ChipInfo();
        long mac0 = readReg(0x3FF00050L);
        long mac1 = readReg(0x3FF00054L);
        long mac2 = readReg(0x3FF00058L);
        long mac3 = readReg(0x3FF0005CL);
        info.is8285 = ((mac0 & 0x10L) != 0) || ((mac2 & 0x10000L) != 0);
        info.chipName = info.is8285 ? "ESP8285" : "ESP8266EX";
        info.chipId = ((mac0 >> 24) & 0xFFL) | ((mac1 & 0xFFFFFFL) << 8);

        int o0;
        int o1;
        int o2;
        if (mac3 != 0) {
            o0 = (int) ((mac3 >> 16) & 0xFF);
            o1 = (int) ((mac3 >> 8) & 0xFF);
            o2 = (int) (mac3 & 0xFF);
        } else if (((mac1 >> 16) & 0xFF) == 0) {
            o0 = 0x18;
            o1 = 0xFE;
            o2 = 0x34;
        } else if (((mac1 >> 16) & 0xFF) == 1) {
            o0 = 0xAC;
            o1 = 0xD0;
            o2 = 0x74;
        } else {
            o0 = 0;
            o1 = 0;
            o2 = 0;
        }
        info.mac = String.format("%02x:%02x:%02x:%02x:%02x:%02x", o0, o1, o2,
                (int) ((mac1 >> 8) & 0xFF), (int) (mac1 & 0xFF), (int) ((mac0 >> 24) & 0xFF));

        long uartDiv = readReg(0x60000014L) & 0xFFFFFL;
        double est = (currentBaud * (double) uartDiv) / 1000000.0 / 2.0;
        info.crystalMhz = est > 33.0 ? 40 : 26;
        return info;
    }

    /** Run an arbitrary SPI flash command through the SPI USR registers (ESP8266 layout). */
    public long runSpiFlashCommand(int command, byte[] data, int readBits) throws FatalError {
        if (readBits > 32) {
            throw new FatalError("Reading more than 32 bits back from a SPI flash operation is unsupported", false);
        }
        int dataBits = data == null ? 0 : data.length * 8;
        if (data == null ? false : data.length > 64) {
            throw new FatalError("Writing more than 64 bytes of data with one SPI command is unsupported", false);
        }
        int mosiMask = dataBits == 0 ? 0 : dataBits - 1;
        int misoMask = readBits == 0 ? 0 : readBits - 1;
        long usr1 = (((long) misoMask) << 8) | (((long) mosiMask) << 17);

        long flags = (1L << 31); // SPI_USR_COMMAND
        if (readBits > 0) {
            flags |= (1L << 28); // SPI_USR_MISO
        }
        if (dataBits > 0) {
            flags |= (1L << 27); // SPI_USR_MOSI
        }

        long oldSpiUsr = readReg(SPI_USR_REG);
        long oldSpiUsr2 = readReg(SPI_USR2_REG);
        writeReg(SPI_USR1_REG, usr1);
        writeReg(SPI_USR_REG, flags);
        writeReg(SPI_USR2_REG, (7L << 28) | (command & 0xFFL));
        if (dataBits == 0) {
            writeReg(SPI_W0_REG, 0);
        } else {
            byte[] padded = padTo(data, 4, (byte) 0);
            for (int off = 0; off < padded.length; off += 4) {
                writeReg(SPI_W0_REG + off, u32(padded, off));
            }
        }
        writeReg(SPI_CMD_REG, 1L << 18); // SPI_CMD_USR

        boolean done = false;
        for (int i = 0; i < 10; i++) {
            if ((readReg(SPI_CMD_REG) & (1L << 18)) == 0) {
                done = true;
                break;
            }
        }
        if (!done) {
            throw new FatalError("SPI command did not complete in time");
        }
        long status = readReg(SPI_W0_REG) & 0xFFFFFFFFL;
        writeReg(SPI_USR_REG, oldSpiUsr);
        writeReg(SPI_USR2_REG, oldSpiUsr2);
        return status;
    }

    public void readFlashInfo(ChipInfo info) throws FatalError {
        long flashId = runSpiFlashCommand(0x9F, null, 24) & 0xFFFFFFL;
        info.flashId = flashId;
        info.flashManufacturer = (int) (flashId & 0xFF);
        info.flashMemoryType = (int) ((flashId >> 8) & 0xFF);
        info.flashSizeId = (int) ((flashId >> 16) & 0xFF);
        info.flashSizeLabel = flashSizeFromId(info.flashSizeId);
        info.flashSizeBytes = info.flashSizeLabel != null ? flashSizeBytes(info.flashSizeLabel) : 0;
        log("info", String.format("Manufacturer: %02x", info.flashManufacturer));
        log("info", String.format("Device: %02x%02x", info.flashMemoryType, info.flashSizeId));
        log("info", "Detected flash size: " + (info.flashSizeLabel != null ? info.flashSizeLabel : "unknown"));
    }

    // ------------------------------------------------------------------
    // Stub loader
    // ------------------------------------------------------------------

    private void memBegin(int size, int blocks, int blockSize, long offset) throws FatalError {
        byte[] d = packIIII(size, blocks, blockSize, offset);
        checkCommand("enter RAM download mode", ESP_MEM_BEGIN, d, 0, DEFAULT_TIMEOUT);
    }

    private void memBlock(byte[] data, int seq) throws FatalError {
        byte[] d = new byte[16 + data.length];
        putI(d, 0, data.length);
        putI(d, 4, seq);
        putI(d, 8, 0);
        putI(d, 12, 0);
        System.arraycopy(data, 0, d, 16, data.length);
        int chk = checksum(data, 0, data.length, ESP_CHECKSUM_MAGIC);
        checkCommand("write to target RAM", ESP_MEM_DATA, d, chk, DEFAULT_TIMEOUT);
    }

    private void memFinish(long entrypoint) throws FatalError {
        // ESP_MEM_END may not send a reply before the new code starts running (the ROM
        // loader can reset its UART). Send it without waiting; runStub() reads until it
        // sees the stub's "OHAI" greeting, skipping a late ROM reply if one arrives.
        byte[] d = packII(0, entrypoint);
        writePacket(packet(ESP_MEM_END, d, 0));
    }

    private static byte[] packet(int op, byte[] data, int chk) {
        int dataLen = data == null ? 0 : data.length;
        byte[] pkt = new byte[8 + dataLen];
        pkt[0] = 0x00;
        pkt[1] = (byte) op;
        putU16(pkt, 2, dataLen);
        putI(pkt, 4, chk & 0xFFFFFFFFL);
        if (dataLen > 0) {
            System.arraycopy(data, 0, pkt, 8, dataLen);
        }
        return pkt;
    }

    private void uploadRam(byte[] blob, long start) throws FatalError {
        int length = blob.length;
        int blocks = divRoundUp(length, ESP_RAM_BLOCK);
        memBegin(length, blocks, ESP_RAM_BLOCK, start);
        for (int seq = 0; seq < blocks; seq++) {
            int off = seq * ESP_RAM_BLOCK;
            int n = Math.min(ESP_RAM_BLOCK, length - off);
            byte[] chunk = new byte[n];
            System.arraycopy(blob, off, chunk, 0, n);
            memBlock(chunk, seq);
        }
    }

    /** Upload and start the flasher stub (needed for high baud rates and flash MD5). */
    public void runStub() throws FatalError {
        if (isStub) {
            throw new FatalError("Stub is already running.", false);
        }
        log("info", "Uploading stub...");
        uploadRam(StubData.text(), StubData.TEXT_START);
        uploadRam(StubData.data(), StubData.DATA_START);
        log("info", "Running stub...");
        memFinish(StubData.ENTRY);
        byte[] p = null;
        boolean ohai = false;
        // Read until the stub greets with "OHAI". This is more forgiving than a fixed
        // sequence: a late ROM MEM_END reply (or a missing one) cannot lose the greeting.
        for (int i = 0; i < 5; i++) {
            byte[] pkt;
            try {
                pkt = readPacket(i == 0 ? 3000 : 1500);
            } catch (FatalError fe) {
                if (i == 0) {
                    throw new FatalError("Failed to start stub: " + fe.getMessage(), false);
                }
                break;
            }
            p = pkt;
            if (pkt.length == 4 && pkt[0] == 'O' && pkt[1] == 'H' && pkt[2] == 'A' && pkt[3] == 'I') {
                ohai = true;
                break;
            }
            // Skip a late ROM reply to ESP_MEM_END (response header: 01 06 ...).
            if (!(pkt.length >= 8 && pkt[0] == 1 && pkt[1] == ESP_MEM_END)) {
                break;
            }
        }
        if (!ohai) {
            throw new FatalError("Failed to start stub. Unexpected response: "
                    + (p == null ? "(none)" : hexify(p)), false);
        }
        isStub = true;
        flushInput();
        log("info", "Stub running.");
    }

    public void changeBaud(int baud) throws FatalError {
        log("info", "Changing baud rate to " + baud + "...");
        // Stub takes the new baud rate and the current one.
        command(ESP_CHANGE_BAUDRATE, packII(baud, currentBaud), 0, true, DEFAULT_TIMEOUT);
        try {
            transport.setBaud(baud);
        } catch (IOException ioe) {
            throw new FatalError("Failed to set baud rate " + baud + ": " + ioe.getMessage());
        } catch (RuntimeException re) {
            throw new FatalError("Failed to set baud rate " + baud + ": " + re.getMessage());
        }
        currentBaud = baud;
        sleep(50);
        flushInput();
        log("info", "Changed.");
    }

    // ------------------------------------------------------------------
    // Flash operations (stub layout; ROM fallbacks kept for fidelity)
    // ------------------------------------------------------------------

    public int flashBegin(int size, int offset) throws FatalError {
        int writeSize = isStub ? FLASH_WRITE_SIZE : ROM_FLASH_WRITE_SIZE;
        long nb = ((long) size + writeSize - 1) / writeSize;
        if (nb > Integer.MAX_VALUE) {
            throw new FatalError("File is too large to flash.", false);
        }
        int numBlocks = (int) nb;
        int eraseSize = isStub ? size : eraseSizeEsp8266Rom(offset, size);
        int timeout = isStub ? DEFAULT_TIMEOUT : (int) Math.max(DEFAULT_TIMEOUT, 30000.0 * size / 1e6);
        byte[] params = packIIII(eraseSize & 0xFFFFFFFFL, numBlocks, writeSize, offset & 0xFFFFFFFFL);
        checkCommand("enter Flash download mode", ESP_FLASH_BEGIN, params, 0, timeout);
        return numBlocks;
    }

    public void flashBlock(byte[] data, int seq) throws FatalError {
        byte[] pkt = new byte[16 + data.length];
        putI(pkt, 0, data.length);
        putI(pkt, 4, seq);
        putI(pkt, 8, 0);
        putI(pkt, 12, 0);
        System.arraycopy(data, 0, pkt, 16, data.length);
        int chk = checksum(data, 0, data.length, ESP_CHECKSUM_MAGIC);
        checkCommand("write to target Flash after seq " + seq, ESP_FLASH_DATA, pkt, chk, FLASH_BLOCK_TIMEOUT);
    }

    public void flashFinish(boolean reboot) throws FatalError {
        // Same wire encoding as esptool.py 3.0: reboot=False sends 1, reboot=True sends 0.
        byte[] pkt = packI(reboot ? 0 : 1);
        checkCommand("leave Flash mode", ESP_FLASH_END, pkt, 0, DEFAULT_TIMEOUT);
    }

    public void finishAndRun() throws FatalError {
        flashBegin(0, 0);
        flashFinish(false);
    }

    public String flashMd5sum(int addr, int size) throws FatalError {
        int timeout = (int) Math.max(DEFAULT_TIMEOUT, MD5_TIMEOUT_PER_MB * (size / 1000000.0));
        byte[] extra = checkCommand("calculate md5sum", ESP_SPI_FLASH_MD5,
                packIIII(addr & 0xFFFFFFFFL, size & 0xFFFFFFFFL, 0, 0), 0, timeout);
        if (extra.length == 32) {
            return new String(extra, java.nio.charset.StandardCharsets.US_ASCII).toLowerCase(Locale.US);
        } else if (extra.length == 16) {
            return hexify(extra);
        }
        throw new FatalError("MD5Sum command returned unexpected result: " + hexify(extra));
    }

    /**
     * Erase the entire SPI flash chip (firmware, filesystem, settings and data -> 0xFF).
     * Mirrors esptool.py 3.0 erase_flash(): a stub-only ESP_ERASE_FLASH command with
     * the standard status response and the long CHIP_ERASE_TIMEOUT.
     */
    public void eraseFlash() throws FatalError {
        if (!isStub) {
            throw new FatalError("Full flash erase needs the flasher stub. Run the stub first.", false);
        }
        checkCancelled();
        log("info", "Erasing flash (this may take a while)...");
        long started = System.nanoTime();
        checkCommand("erase flash", ESP_ERASE_FLASH, null, 0, CHIP_ERASE_TIMEOUT);
        double seconds = (System.nanoTime() - started) / 1000000000.0;
        log("ok", String.format(Locale.US, "Chip erase completed successfully in %.1fs", seconds));
    }

    public interface Progress {
        void onProgress(int written, int total);
    }

    /**
     * Write one prepared image (padded to 4 bytes, header already patched) and verify
     * it with the stub's flash MD5 command. Mirrors esptool.py write_flash --no-compress.
     *
     * @return the verified MD5 hex string
     */
    public String writeFlash(int address, byte[] image, Progress progress) throws FatalError {
        if (image == null || image.length == 0) {
            throw new FatalError("Image is empty.", false);
        }
        int blocks = flashBegin(image.length, address);
        int seq = 0;
        int lastDecile = -1;
        for (int off = 0; off < image.length; off += FLASH_WRITE_SIZE) {
            checkCancelled();
            int n = Math.min(FLASH_WRITE_SIZE, image.length - off);
            byte[] block = new byte[FLASH_WRITE_SIZE];
            System.arraycopy(image, off, block, 0, n);
            if (n < block.length) {
                Arrays.fill(block, n, block.length, (byte) 0xFF);
            }
            flashBlock(block, seq);
            seq++;
            int written = Math.min(off + n, image.length);
            int pct = (int) (written * 100L / image.length);
            int decile = pct / 10;
            if (decile != lastDecile || written == image.length) {
                lastDecile = decile;
                log("dim", String.format(Locale.US, "Writing at 0x%08x... (%d %%)", (off & 0xFFFFFFFFL), pct));
            }
            if (progress != null) {
                progress.onProgress(written, image.length);
            }
        }
        if (seq != blocks) {
            throw new FatalError("Internal error: wrote " + seq + " blocks, expected " + blocks, false);
        }
        String expected = md5Hex(image);
        String actual = flashMd5sum(address, image.length);
        log("dim", "File  md5: " + expected);
        log("dim", "Flash md5: " + actual);
        if (!expected.equalsIgnoreCase(actual)) {
            throw new FatalError("MD5 of file does not match data in flash!", true);
        }
        return actual;
    }

    // ------------------------------------------------------------------
    // Static helpers (pure functions, covered by the JVM self-test)
    // ------------------------------------------------------------------

    public static int checksum(byte[] data, int offset, int length, int state) {
        int s = state & 0xFF;
        for (int i = 0; i < length; i++) {
            s ^= data[offset + i] & 0xFF;
        }
        return s & 0xFF;
    }

    public static int divRoundUp(int a, int b) {
        return (int) (((long) a + b - 1) / b);
    }

    public static byte[] padTo(byte[] data, int alignment, byte padValue) {
        int padded = divRoundUp(data.length, alignment) * alignment;
        byte[] out = new byte[padded];
        System.arraycopy(data, 0, out, 0, data.length);
        if (padded > data.length && padValue != 0) {
            Arrays.fill(out, data.length, padded, padValue);
        }
        return out;
    }

    /** esptool.py ESP8266ROM.get_erase_size(): bootloader erase-size workaround. */
    public static int eraseSizeEsp8266Rom(int offset, int size) {
        int sectorsPerBlock = 16;
        int sectorSize = FLASH_SECTOR_SIZE;
        int numSectors = (int) (((long) size + sectorSize - 1) / sectorSize);
        int startSector = offset / sectorSize;
        int headSectors = sectorsPerBlock - (startSector % sectorsPerBlock);
        if (numSectors < headSectors) {
            headSectors = numSectors;
        }
        if (numSectors < 2 * headSectors) {
            return ((numSectors + 1) / 2) * sectorSize;
        }
        return (numSectors - headSectors) * sectorSize;
    }

    public static int flashSizeCode(String label) {
        if ("512KB".equals(label)) {
            return 0x00;
        } else if ("256KB".equals(label)) {
            return 0x10;
        } else if ("1MB".equals(label)) {
            return 0x20;
        } else if ("2MB".equals(label)) {
            return 0x30;
        } else if ("4MB".equals(label)) {
            return 0x40;
        } else if ("2MB-c1".equals(label)) {
            return 0x50;
        } else if ("4MB-c1".equals(label)) {
            return 0x60;
        } else if ("8MB".equals(label)) {
            return 0x80;
        } else if ("16MB".equals(label)) {
            return 0x90;
        }
        return -1;
    }

    public static int flashSizeBytes(String label) {
        if (label == null) {
            return -1;
        }
        try {
            if (label.endsWith("MB")) {
                return Integer.parseInt(label.substring(0, label.length() - 2)) * 1024 * 1024;
            }
            if (label.endsWith("KB")) {
                return Integer.parseInt(label.substring(0, label.length() - 2)) * 1024;
            }
        } catch (NumberFormatException ignored) {
        }
        return -1;
    }

    public static String flashSizeFromId(int sizeId) {
        switch (sizeId & 0xFF) {
            case 0x12:
                return "256KB";
            case 0x13:
                return "512KB";
            case 0x14:
                return "1MB";
            case 0x15:
                return "2MB";
            case 0x16:
                return "4MB";
            case 0x17:
                return "8MB";
            case 0x18:
                return "16MB";
            default:
                return null;
        }
    }

    public static int flashModeCode(String mode) {
        if ("qio".equals(mode)) {
            return 0;
        } else if ("qout".equals(mode)) {
            return 1;
        } else if ("dio".equals(mode)) {
            return 2;
        } else if ("dout".equals(mode)) {
            return 3;
        }
        return -1;
    }

    public static int flashFreqCode(String freq) {
        if ("40m".equals(freq)) {
            return 0x0;
        } else if ("26m".equals(freq)) {
            return 0x1;
        } else if ("20m".equals(freq)) {
            return 0x2;
        } else if ("80m".equals(freq)) {
            return 0xF;
        }
        return -1;
    }

    /**
     * Mirrors ESP8266ROMFirmwareImage parsing used by esptool.py's
     * _update_image_flash_params(): starts with magic 0xE9, at most 16 segments,
     * all segment data present and a checksum byte at the next 16-byte boundary.
     */
    public static boolean canPatchImage(byte[] image) {
        if (image == null || image.length < 8) {
            return false;
        }
        if ((image[0] & 0xFF) != 0xE9) {
            return false;
        }
        int segments = image[1] & 0xFF;
        if (segments > 16) {
            return false;
        }
        long off = 8;
        for (int i = 0; i < segments; i++) {
            if (off + 8 > image.length) {
                return false;
            }
            long segLen = u32(image, (int) off + 4);
            off += 8;
            if (segLen > image.length - off) {
                return false;
            }
            off += segLen;
        }
        off += 15 - (off % 16); // align_file_position(f, 16) in esptool.py
        return off < image.length;
    }

    /** Patch flash mode / frequency / size bytes 2 and 3 of an ESP8266 image at offset 0. */
    public static byte[] applyFlashParams(byte[] image, int address, String mode, String freq, String size) {
        if (image == null || image.length < 8 || address != 0) {
            return image;
        }
        boolean modeKeep = mode == null || "keep".equals(mode);
        boolean freqKeep = freq == null || "keep".equals(freq);
        boolean sizeKeep = size == null || "keep".equals(size);
        if (modeKeep && freqKeep && sizeKeep) {
            return image;
        }
        if ((image[0] & 0xFF) != 0xE9 || !canPatchImage(image)) {
            return image;
        }
        int modeCode = image[2] & 0xFF;
        if (!modeKeep) {
            int c = flashModeCode(mode);
            if (c < 0) {
                throw new IllegalArgumentException("Unsupported flash mode: " + mode);
            }
            modeCode = c;
        }
        int sizeFreq = image[3] & 0xFF;
        int freqCode = sizeFreq & 0x0F;
        if (!freqKeep) {
            int c = flashFreqCode(freq);
            if (c < 0) {
                throw new IllegalArgumentException("Unsupported flash frequency: " + freq);
            }
            freqCode = c;
        }
        int sizeCode = sizeFreq & 0xF0;
        if (!sizeKeep) {
            int c = flashSizeCode(size);
            if (c < 0) {
                throw new IllegalArgumentException("Unsupported flash size: " + size);
            }
            sizeCode = c;
        }
        byte[] out = image.clone();
        out[2] = (byte) modeCode;
        out[3] = (byte) (sizeCode | freqCode);
        return out;
    }

    public static String md5Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return hexify(md.digest(data));
        } catch (Exception e) {
            throw new RuntimeException("MD5 is not available", e);
        }
    }

    public static String hexify(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (int i = 0; i < data.length; i++) {
            sb.append(String.format(Locale.US, "%02x", data[i] & 0xFF));
        }
        return sb.toString();
    }

    public static byte[] packI(long a) {
        byte[] b = new byte[4];
        putI(b, 0, a);
        return b;
    }

    public static byte[] packII(long a, long b) {
        byte[] out = new byte[8];
        putI(out, 0, a);
        putI(out, 4, b);
        return out;
    }

    public static byte[] packIIII(long a, long b, long c, long d) {
        byte[] out = new byte[16];
        putI(out, 0, a);
        putI(out, 4, b);
        putI(out, 8, c);
        putI(out, 12, d);
        return out;
    }

    public static void putI(byte[] b, int off, long v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    public static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    public static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
