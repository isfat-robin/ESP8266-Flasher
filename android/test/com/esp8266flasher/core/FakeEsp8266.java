package com.esp8266flasher.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Protocol-level ESP8266 + stub simulator used by SelfTest. It parses SLIP
 * packets from the host, validates framing/checksums/sequence numbers, stores
 * writes in simulated SPI flash and answers like the ROM loader and esptool stub.
 */
final class FakeEsp8266 implements Transport {
    static final int ROM_MAGIC = 0xFFF0C101;

    static final class FlashOp {
        long eraseSize;
        int numBlocks;
        int writeSize;
        int offset;
        int blocksWritten;
    }

    int currentBaud = 115200;
    boolean stubMode = false;

    boolean wrongMagic = false;
    boolean memEndReply = true;
    boolean failErase = false;
    int chipErases = 0;
    final Set<Integer> unsupportedBauds = new HashSet<Integer>();
    boolean corruptMd5At921600Once = false;
    boolean corrupted = false;
    int memEndReplyDelayMs = 0;

    // Simulated boot state and reset wiring.
    /** True when the ROM loader is listening for SYNC (running the application when false). */
    boolean inBootloader = true;
    /** Whether the DTR/RTS auto-reset circuit is wired to EN/IO0. */
    boolean autoResetWorks = true;
    /** Simulated user holding BOOT (IO0 low) across a reset pulse. */
    boolean bootHeld = false;
    /**
     * If >= 0, the board is put into flash mode by hand after this many SYNCs have
     * been ignored (simulates pressing BOOT + RESET during the fallback window).
     */
    int manualBootAfterIgnoredSyncs = -1;
    int ignoredSyncs = 0;
    private boolean resetAsserted = false;
    private boolean dtrLowInReset = false;

    final int flashSizeId;
    final byte[] flash;
    final long flashId;

    // Simulated efuse / MAC registers
    long mac0 = 0x12000000L;
    long mac1 = 0x0000ABCDL;
    long mac2 = 0x00000000L;
    long mac3 = 0x00000000L;
    long uartDiv = 451L; // 26 MHz crystal at 115200 baud

    final Map<Long, byte[]> memUploads = new LinkedHashMap<Long, byte[]>();
    long memEntryPoint = -1;
    long memStart;
    int memBlockSize;
    int memBlocks;
    int memExpectedSize;
    int memSeq;
    ByteArrayOutputStream memData;
    FlashOp curOp;
    final List<FlashOp> flashOps = new ArrayList<FlashOp>();
    Integer flashEndValue;
    final List<String> lineOps = new ArrayList<String>();
    final List<String> errors = new ArrayList<String>();

    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private int pendingPos = 0;
    private boolean inFrame = false;
    private boolean escape = false;
    private final ByteArrayOutputStream frame = new ByteArrayOutputStream();

    // Not used, but keeps the unused import warning away for ArrayDeque in older compilers.
    @SuppressWarnings("unused")
    private final ArrayDeque<Byte> unused = null;

    FakeEsp8266(int flashSizeId) {
        this.flashSizeId = flashSizeId;
        int len;
        switch (flashSizeId & 0xFF) {
            case 0x12:
                len = 256 * 1024;
                break;
            case 0x13:
                len = 512 * 1024;
                break;
            case 0x14:
                len = 1024 * 1024;
                break;
            case 0x15:
                len = 2 * 1024 * 1024;
                break;
            case 0x17:
                len = 8 * 1024 * 1024;
                break;
            case 0x18:
                len = 16 * 1024 * 1024;
                break;
            case 0x16:
            default:
                len = 4 * 1024 * 1024;
                break;
        }
        this.flash = new byte[len];
        Arrays.fill(this.flash, (byte) 0xFF);
        this.flashId = ((long) (flashSizeId & 0xFF) << 16) | 0x40C8L;
    }

    /** Reset the volatile protocol state as if the board had been power-cycled. Flash persists. */
    synchronized void prepareOpen(int baud) {
        stubMode = false;
        currentBaud = baud;
        pending.reset();
        pendingPos = 0;
        inFrame = false;
        escape = false;
        frame.reset();
        memUploads.clear();
        memData = null;
        memEntryPoint = -1;
        curOp = null;
        flashOps.clear();
        flashEndValue = null;
        chipErases = 0;
    }

    private boolean hasPending() {
        return pendingPos < pending.size();
    }

    @Override
    public synchronized void write(byte[] data, int length) throws IOException {
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xFF;
            if (!inFrame) {
                if (b == 0xC0) {
                    inFrame = true;
                    escape = false;
                    frame.reset();
                }
                continue;
            }
            if (escape) {
                escape = false;
                if (b == 0xDC) {
                    frame.write(0xC0);
                } else if (b == 0xDD) {
                    frame.write(0xDB);
                } else {
                    errors.add(String.format("bad SLIP escape 0x%02x", b));
                    inFrame = false;
                }
            } else if (b == 0xDB) {
                escape = true;
            } else if (b == 0xC0) {
                inFrame = false;
                handlePacket(frame.toByteArray());
            } else {
                frame.write(b);
            }
        }
    }

    @Override
    public synchronized int read(byte[] buffer, int length, int timeoutMs) throws IOException {
        if (!hasPending()) {
            int sleepMs = Math.min(Math.max(timeoutMs, 1), 2);
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return 0;
        }
        int n = Math.min(length, pending.size() - pendingPos);
        System.arraycopy(pending.toByteArray(), pendingPos, buffer, 0, n);
        pendingPos += n;
        if (pendingPos >= pending.size()) {
            pending.reset();
            pendingPos = 0;
        }
        return n;
    }

    @Override
    public synchronized void setDtr(boolean value) {
        lineOps.add("dtr:" + value);
        if (value && resetAsserted) {
            dtrLowInReset = true;
        }
    }

    @Override
    public synchronized void setRts(boolean value) {
        lineOps.add("rts:" + value);
        if (value) {
            // RTS asserted = EN low = chip held in reset.
            resetAsserted = true;
            dtrLowInReset = false;
        } else if (resetAsserted) {
            // Releasing reset: the chip enters the ROM loader when IO0 is low at that moment.
            resetAsserted = false;
            inBootloader = bootHeld || (autoResetWorks && dtrLowInReset);
            dtrLowInReset = false;
        }
    }

    @Override
    public synchronized void setBaud(int baud) throws IOException {
        if (unsupportedBauds.contains(baud)) {
            throw new IOException("Simulated: baud " + baud + " is not supported by this adapter");
        }
        currentBaud = baud;
    }

    @Override
    public void flushInput() {
    }

    @Override
    public void flushOutput() {
    }

    @Override
    public void close() {
    }

    // ------------------------------------------------------------------
    // Packet helpers
    // ------------------------------------------------------------------

    private void queueSlip(byte[] packet) {
        pending.write(0xC0);
        for (byte value : packet) {
            int b = value & 0xFF;
            if (b == 0xDB) {
                pending.write(0xDB);
                pending.write(0xDD);
            } else if (b == 0xC0) {
                pending.write(0xDB);
                pending.write(0xDC);
            } else {
                pending.write(b);
            }
        }
        pending.write(0xC0);
    }

    private void sendResp(int op, long val, byte[] data) {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(1);
        p.write(op & 0xFF);
        p.write(data.length & 0xFF);
        p.write((data.length >> 8) & 0xFF);
        for (int i = 0; i < 4; i++) {
            p.write((int) ((val >> (8 * i)) & 0xFF));
        }
        for (byte b : data) {
            p.write(b & 0xFF);
        }
        queueSlip(p.toByteArray());
    }

    private void sendStatus(int op) {
        sendResp(op, 0, new byte[]{0, 0});
    }

    private void sendError(int op, int reason) {
        errors.add(String.format("host command 0x%02x rejected (reason 0x%02x)", op, reason));
        sendResp(op, 0, new byte[]{1, (byte) reason});
    }

    private long regValue(long addr) {
        if (addr == EspFlasher.CHIP_DETECT_MAGIC_REG_ADDR) {
            return wrongMagic ? 0x12345678L : ROM_MAGIC;
        }
        if (addr == 0x3FF00050L) {
            return mac0;
        }
        if (addr == 0x3FF00054L) {
            return mac1;
        }
        if (addr == 0x3FF00058L) {
            return mac2;
        }
        if (addr == 0x3FF0005CL) {
            return mac3;
        }
        if (addr == 0x60000014L) {
            return uartDiv;
        }
        if (addr == 0x60000200L) {
            return 0; // SPI_CMD: USR bit clear -> command finished
        }
        if (addr == 0x60000240L) {
            return flashId; // SPI_W0: RDID result
        }
        return 0;
    }

    private void handlePacket(byte[] p) {
        if (p.length < 8) {
            errors.add("short packet " + p.length);
            return;
        }
        if (p[0] != 0) {
            errors.add("request byte is not 0");
            return;
        }
        int op = p[1] & 0xFF;
        int len = EspFlasher.u16(p, 2);
        long chk = EspFlasher.u32(p, 4);
        if (p.length != 8 + len) {
            errors.add(String.format("length mismatch op=0x%02x header=%d packet=%d", op, len, p.length));
            return;
        }
        if (op == EspFlasher.ESP_SYNC && !inBootloader) {
            // Running the application: SYNC is ignored (host times out).
            ignoredSyncs++;
            if (manualBootAfterIgnoredSyncs >= 0 && ignoredSyncs >= manualBootAfterIgnoredSyncs) {
                inBootloader = true;
            }
            return;
        }
        byte[] data = Arrays.copyOfRange(p, 8, p.length);
        switch (op) {
            case EspFlasher.ESP_SYNC:
                for (int i = 0; i < 8; i++) {
                    sendStatus(EspFlasher.ESP_SYNC);
                }
                break;
            case EspFlasher.ESP_READ_REG:
                if (len != 4) {
                    sendError(op, 0x01);
                    break;
                }
                long addr = EspFlasher.u32(data, 0);
                sendResp(EspFlasher.ESP_READ_REG, regValue(addr), new byte[]{0, 0});
                break;
            case EspFlasher.ESP_WRITE_REG:
                if (len != 16) {
                    sendError(op, 0x01);
                } else {
                    sendStatus(op);
                }
                break;
            case EspFlasher.ESP_MEM_BEGIN:
                if (len != 16) {
                    sendError(op, 0x01);
                    break;
                }
                memExpectedSize = (int) EspFlasher.u32(data, 0);
                memBlocks = (int) EspFlasher.u32(data, 4);
                memBlockSize = (int) EspFlasher.u32(data, 8);
                memStart = EspFlasher.u32(data, 12);
                memSeq = 0;
                memData = new ByteArrayOutputStream();
                if (memBlockSize != EspFlasher.ESP_RAM_BLOCK
                        || memBlocks != EspFlasher.divRoundUp(memExpectedSize, memBlockSize)) {
                    sendError(op, 0x02);
                } else {
                    sendStatus(op);
                }
                break;
            case EspFlasher.ESP_MEM_DATA:
                handleMemData(op, data, chk);
                break;
            case EspFlasher.ESP_MEM_END:
                handleMemEnd(op, data);
                break;
            case EspFlasher.ESP_CHANGE_BAUDRATE:
                if (!stubMode || len != 8) {
                    sendError(op, 0x03);
                    break;
                }
                sendStatus(op);
                break;
            case EspFlasher.ESP_FLASH_BEGIN:
                handleFlashBegin(op, data);
                break;
            case EspFlasher.ESP_FLASH_DATA:
                handleFlashData(op, data, chk);
                break;
            case EspFlasher.ESP_FLASH_END:
                if (!stubMode || len != 4) {
                    sendError(op, 0x04);
                    break;
                }
                flashEndValue = (int) EspFlasher.u32(data, 0);
                sendStatus(op);
                break;
            case EspFlasher.ESP_SPI_FLASH_MD5:
                handleMd5(op, data);
                break;
            case EspFlasher.ESP_ERASE_FLASH:
                if (!stubMode || len != 0 || chk != 0) {
                    sendError(op, 0x60);
                    break;
                }
                if (failErase) {
                    sendError(op, 0x61);
                    break;
                }
                Arrays.fill(flash, (byte) 0xFF);
                chipErases++;
                sendStatus(op);
                break;
            default:
                // Same "invalid message" shape as the ROM loader.
                sendResp(op, 0, new byte[]{1, EspFlasher.ROM_INVALID_RECV_MSG});
                break;
        }
    }

    private void handleMemData(int op, byte[] data, long chk) {
        if (memData == null || data.length < 16) {
            sendError(op, 0x10);
            return;
        }
        int len = (int) EspFlasher.u32(data, 0);
        int seq = (int) EspFlasher.u32(data, 4);
        if (len <= 0 || data.length != 16 + len || seq != memSeq) {
            sendError(op, 0x11);
            return;
        }
        byte[] chunk = Arrays.copyOfRange(data, 16, data.length);
        int calc = EspFlasher.checksum(chunk, 0, chunk.length, EspFlasher.ESP_CHECKSUM_MAGIC);
        if (calc != (int) (chk & 0xFFL)) {
            sendError(op, 0x12);
            return;
        }
        memData.write(chunk, 0, chunk.length);
        memSeq++;
        if (memData.size() >= memExpectedSize) {
            memUploads.put(memStart, memData.toByteArray());
            memData = null;
        }
        sendStatus(op);
    }

    private void handleMemEnd(int op, byte[] data) {
        if (data.length != 8) {
            sendError(op, 0x20);
            return;
        }
        memEntryPoint = EspFlasher.u32(data, 4);
        if (memEndReply) {
            sendStatus(EspFlasher.ESP_MEM_END);
        }
        stubMode = true;
        // The stub greets the host with an unwrapped SLIP packet "OHAI".
        queueSlip(new byte[]{'O', 'H', 'A', 'I'});
    }

    private void handleFlashBegin(int op, byte[] data) {
        if (!stubMode || data.length != 16) {
            sendError(op, 0x30);
            return;
        }
        long eraseSize = EspFlasher.u32(data, 0);
        int numBlocks = (int) EspFlasher.u32(data, 4);
        int writeSize = (int) EspFlasher.u32(data, 8);
        long offset = EspFlasher.u32(data, 12);
        boolean finishOnly = eraseSize == 0 && numBlocks == 0;
        boolean ok = writeSize == EspFlasher.FLASH_WRITE_SIZE
                && (finishOnly || numBlocks == (int) ((eraseSize + writeSize - 1) / writeSize));
        if (!ok) {
            sendError(op, 0x31);
            return;
        }
        FlashOp fop = new FlashOp();
        fop.eraseSize = eraseSize;
        fop.numBlocks = numBlocks;
        fop.writeSize = writeSize;
        fop.offset = (int) offset;
        flashOps.add(fop);
        curOp = fop;
        sendStatus(op);
    }

    private void handleFlashData(int op, byte[] data, long chk) {
        if (!stubMode || curOp == null || data.length < 16) {
            sendError(op, 0x40);
            return;
        }
        int len = (int) EspFlasher.u32(data, 0);
        int seq = (int) EspFlasher.u32(data, 4);
        byte[] block = Arrays.copyOfRange(data, 16, data.length);
        int calc = EspFlasher.checksum(block, 0, block.length, EspFlasher.ESP_CHECKSUM_MAGIC);
        if (len != EspFlasher.FLASH_WRITE_SIZE || block.length != len
                || seq != curOp.blocksWritten || calc != (int) (chk & 0xFFL)) {
            sendError(op, 0x41);
            return;
        }
        long dest = (curOp.offset & 0xFFFFFFFFL) + (long) seq * EspFlasher.FLASH_WRITE_SIZE;
        if (dest + len > flash.length) {
            sendError(op, 0x42);
            return;
        }
        System.arraycopy(block, 0, flash, (int) dest, len);
        curOp.blocksWritten++;
        sendStatus(op);
    }

    private void handleMd5(int op, byte[] data) {
        if (!stubMode || data.length != 16) {
            sendError(op, 0x50);
            return;
        }
        long addr = EspFlasher.u32(data, 0);
        int size = (int) EspFlasher.u32(data, 4);
        if (addr < 0 || addr + size > flash.length) {
            sendError(op, 0x51);
            return;
        }
        if (corruptMd5At921600Once && !corrupted && currentBaud == 921600) {
            flash[(int) addr] ^= 0x01;
            corrupted = true;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            md.update(flash, (int) addr, size);
            byte[] digest = md.digest();
            byte[] resp = new byte[18];
            System.arraycopy(digest, 0, resp, 0, 16);
            resp[16] = 0;
            resp[17] = 0;
            sendResp(op, 0, resp);
        } catch (Exception e) {
            sendError(op, 0x52);
        }
    }
}
