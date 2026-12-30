package com.esp8266flasher.core;

/** One BIN file to write to flash. */
public class FlashEntry {
    /** Human readable name used in logs ("Firmware", "Filesystem", ...). */
    public final String name;
    /** Flash offset in bytes. */
    public final int address;
    /** Raw file contents (unmodified; FlashJob pads and patches a copy). */
    public final byte[] data;

    public FlashEntry(String name, int address, byte[] data) {
        this.name = name;
        this.address = address;
        this.data = data;
    }
}
