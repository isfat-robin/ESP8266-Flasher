package com.esp8266flasher.core;

/** The bootloader rejected a command as unsupported (ROM invalid-message response). */
public class UnsupportedCommandError extends FatalError {
    public UnsupportedCommandError(String message) {
        super(message, false);
    }
}
