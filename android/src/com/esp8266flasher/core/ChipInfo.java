package com.esp8266flasher.core;

/** Information read from an ESP8266/ESP8285 and its SPI flash chip. */
public class ChipInfo {
    public boolean is8285;
    public String chipName = "ESP8266EX";
    public long chipId;
    public String mac = "";
    public int crystalMhz = 26;

    public long flashId;
    public int flashManufacturer;
    public int flashMemoryType;
    public int flashSizeId;
    /** "256KB", "512KB", "1MB", "2MB", "4MB", "8MB", "16MB" or null when unknown. */
    public String flashSizeLabel;
    /** Size in bytes, 0 when unknown. */
    public int flashSizeBytes;

    public String flashSummary() {
        String size = flashSizeLabel != null ? flashSizeLabel : "unknown size (assuming 4MB)";
        return String.format("Flash 0x%06x: manufacturer 0x%02x, device 0x%02x%02x, %s",
                flashId & 0xFFFFFFL, flashManufacturer & 0xFF, flashMemoryType & 0xFF,
                flashSizeId & 0xFF, size);
    }
}
