package com.esp8266flasher.core;

/** Error talking to or flashing the ESP8266. */
public class FatalError extends Exception {
    /** True if trying again (for example at a lower baud rate) may succeed. */
    public final boolean retryable;

    public FatalError(String message) {
        this(message, true);
    }

    public FatalError(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }
}
