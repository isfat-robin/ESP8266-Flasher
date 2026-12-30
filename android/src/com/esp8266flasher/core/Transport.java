package com.esp8266flasher.core;

import java.io.IOException;

/** Byte-stream transport used by {@link EspFlasher}. Implemented on Android by a USB-serial port. */
public interface Transport {
    void write(byte[] data, int length) throws IOException;

    /**
     * Read up to {@code length} bytes, waiting at most {@code timeoutMs} milliseconds.
     * Returns the number of bytes read, or 0 when the timeout expired without data.
     */
    int read(byte[] buffer, int length, int timeoutMs) throws IOException;

    void setDtr(boolean value) throws IOException;

    void setRts(boolean value) throws IOException;

    void setBaud(int baud) throws IOException;

    /** Discard any bytes waiting in the driver / hardware buffers. */
    void flushInput() throws IOException;

    void flushOutput() throws IOException;

    void close();

    /**
     * Optional diagnostic summary of the low-level link (for example how many bytes the
     * USB adapter received from the board). Used in connection-failure messages.
     */
    default String stats() {
        return "";
    }
}
