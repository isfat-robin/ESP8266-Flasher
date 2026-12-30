package com.esp8266flasher;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;

import com.esp8266flasher.core.FatalError;
import com.esp8266flasher.core.Transport;
import com.felhr.usbserial.UsbSerialDevice;
import com.felhr.usbserial.UsbSerialInterface;

import java.io.IOException;
import java.util.ArrayDeque;

/**
 * {@link Transport} backed by the felHR85 UsbSerial library (the same USB-serial stack
 * the working ESP8266 Loader app uses: CH340/CH341, CP210x, FTDI, PL2303, CDC ACM).
 *
 * Two details matter on real phones and are different from a naive synchronous port:
 *  - The port is opened/configured in the exact order ESP8266 Loader uses:
 *    open() -> baud -> 8 data bits -> 1 stop bit -> no parity -> no flow control ->
 *    DTR/RTS idle -> read(callback). Reads are delivered asynchronously by the library's
 *    worker thread (a blocking UsbRequest) into our own receive queue, so no bytes are
 *    ever lost between poll calls.
 *  - Writes are blocking and verified byte-for-byte (see {@link UsbSerialDevice#blockingWrite}),
 *    instead of fire-and-forget, so a short/failed transfer is reported as an error
 *    rather than silently corrupting the SLIP stream.
 */
final class AndroidUsbTransport implements Transport {
    private static final int WRITE_TIMEOUT_MS = 8000;

    private final UsbSerialDevice serial;
    private final UsbDeviceConnection connection;
    private final Object rxLock = new Object();
    private final ArrayDeque<byte[]> rxChunks = new ArrayDeque<byte[]>();
    private byte[] current;
    private int currentPos;
    private int rxQueued;
    private long rxTotal;
    private int rxCallbacks;
    private volatile boolean closed = false;

    private final UsbSerialInterface.UsbReadCallback readCallback =
            new UsbSerialInterface.UsbReadCallback() {
                @Override
                public void onReceivedData(byte[] data) {
                    if (data == null || data.length == 0) {
                        return;
                    }
                    synchronized (rxLock) {
                        if (closed) {
                            return;
                        }
                        rxChunks.addLast(data);
                        rxQueued += data.length;
                        rxTotal += data.length;
                        rxCallbacks++;
                        rxLock.notifyAll();
                    }
                }
            };

    private AndroidUsbTransport(UsbSerialDevice serial, UsbDeviceConnection connection) {
        this.serial = serial;
        this.connection = connection;
    }

    private static String message(Throwable t) {
        String m = t.getMessage();
        return m == null || m.trim().isEmpty() ? t.getClass().getSimpleName() : m;
    }

    static AndroidUsbTransport open(UsbManager usb, UsbDevice device, int baud) throws FatalError {
        if (usb == null || device == null) {
            throw new FatalError("USB serial device is not available.", false);
        }
        boolean granted;
        try {
            granted = usb.hasPermission(device);
        } catch (RuntimeException re) {
            granted = false;
        }
        if (!granted) {
            throw new FatalError("USB permission for this device has not been granted. "
                    + "Plug the board in again and allow the USB permission prompt.", false);
        }
        UsbDeviceConnection connection;
        try {
            connection = usb.openDevice(device);
        } catch (SecurityException se) {
            throw new FatalError("Android denied access to the USB device. Re-plug it and allow USB permission.", true);
        } catch (RuntimeException re) {
            throw new FatalError("Could not open the USB device: " + message(re), true);
        }
        if (connection == null) {
            throw new FatalError("Could not open the USB device (another app may be using it). Close other serial apps and retry.", true);
        }

        UsbSerialDevice serial = null;
        try {
            serial = UsbSerialDevice.createUsbSerialDevice(device, connection);
            if (serial == null) {
                throw new FatalError("Unsupported USB serial adapter "
                        + String.format("%04x:%04x", device.getVendorId(), device.getProductId())
                        + ". Supported: CH340/CH341, CP210x, FTDI, PL2303 and CDC ACM.", false);
            }
            boolean opened;
            try {
                opened = serial.open();
            } catch (RuntimeException re) {
                opened = false;
            }
            if (!opened) {
                throw new FatalError("Could not open the USB-UART adapter (driver initialization failed). "
                        + "Unplug the board, replug it and retry; close any other serial app that may be using it.", true);
            }
            AndroidUsbTransport t = new AndroidUsbTransport(serial, connection);
            // Same configuration order as the working ESP8266 Loader app.
            serial.setBaudRate(baud);
            serial.setDataBits(UsbSerialInterface.DATA_BITS_8);
            serial.setStopBits(UsbSerialInterface.STOP_BITS_1);
            serial.setParity(UsbSerialInterface.PARITY_NONE);
            serial.setFlowControl(UsbSerialInterface.FLOW_CONTROL_OFF);
            // Idle lines: EN released, GPIO0 not held in boot mode.
            try {
                serial.setDTR(false);
            } catch (RuntimeException ignored) {
            }
            try {
                serial.setRTS(false);
            } catch (RuntimeException ignored) {
            }
            // Starts the library's asynchronous reader (blocking UsbRequest on the IN endpoint).
            serial.read(t.readCallback);
            return t;
        } catch (FatalError fe) {
            closeQuietly(serial, connection);
            throw fe;
        } catch (RuntimeException re) {
            closeQuietly(serial, connection);
            throw new FatalError("Could not initialize the USB serial port: " + message(re), true);
        }
    }

    private static void closeQuietly(UsbSerialDevice serial, UsbDeviceConnection connection) {
        if (serial != null) {
            try {
                serial.close();
            } catch (Exception ignored) {
            }
        }
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void write(byte[] data, int length) throws IOException {
        if (closed) {
            throw new IOException("USB serial port is closed.");
        }
        if (data == null || length <= 0) {
            return;
        }
        int len = Math.min(length, data.length);
        byte[] payload;
        if (len == data.length) {
            payload = data;
        } else {
            payload = new byte[len];
            System.arraycopy(data, 0, payload, 0, len);
        }
        try {
            int sent = serial.blockingWrite(payload, WRITE_TIMEOUT_MS);
            if (sent != len) {
                throw new IOException("USB write failed after " + Math.max(sent, 0) + " of " + len
                        + " bytes. Re-plug the USB cable/OTG adapter and retry.");
            }
        } catch (RuntimeException re) {
            throw new IOException(message(re));
        }
    }

    @Override
    public int read(byte[] buffer, int length, int timeoutMs) throws IOException {
        if (closed) {
            throw new IOException("USB serial port is closed.");
        }
        if (buffer == null || length <= 0) {
            return 0;
        }
        int want = Math.min(length, buffer.length);
        long deadline = System.nanoTime() + Math.max(0, timeoutMs) * 1000000L;
        synchronized (rxLock) {
            while (true) {
                if (closed) {
                    throw new IOException("USB serial port is closed.");
                }
                int copied = 0;
                while (copied < want) {
                    if (current == null || currentPos >= current.length) {
                        current = rxChunks.pollFirst();
                        currentPos = 0;
                        if (current == null) {
                            break;
                        }
                    }
                    int n = Math.min(want - copied, current.length - currentPos);
                    System.arraycopy(current, currentPos, buffer, copied, n);
                    currentPos += n;
                    copied += n;
                    rxQueued -= n;
                }
                if (copied > 0) {
                    return copied;
                }
                long remainNanos = deadline - System.nanoTime();
                if (remainNanos <= 0) {
                    return 0;
                }
                long waitMs = Math.max(1L, Math.min(200L, remainNanos / 1000000L));
                try {
                    rxLock.wait(waitMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while reading the USB serial port.");
                }
            }
        }
    }

    @Override
    public void setDtr(boolean value) throws IOException {
        try {
            serial.setDTR(value);
        } catch (RuntimeException re) {
            throw new IOException(message(re));
        }
    }

    @Override
    public void setRts(boolean value) throws IOException {
        try {
            serial.setRTS(value);
        } catch (RuntimeException re) {
            throw new IOException(message(re));
        }
    }

    @Override
    public void setBaud(int baud) throws IOException {
        try {
            serial.setBaudRate(baud);
        } catch (RuntimeException re) {
            throw new IOException(message(re));
        }
    }

    @Override
    public void flushInput() throws IOException {
        synchronized (rxLock) {
            rxChunks.clear();
            current = null;
            currentPos = 0;
            rxQueued = 0;
        }
    }

    @Override
    public void flushOutput() throws IOException {
        // Writes are blocking, so there is nothing buffered to discard.
    }

    @Override
    public String stats() {
        synchronized (rxLock) {
            return "USB serial received " + rxTotal + " byte(s) in " + rxCallbacks
                    + " read callback(s) from the board"
                    + (rxQueued > 0 ? " (" + rxQueued + " unread)" : "");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        synchronized (rxLock) {
            rxChunks.clear();
            current = null;
            currentPos = 0;
            rxQueued = 0;
            rxLock.notifyAll();
        }
        closeQuietly(serial, connection);
    }
}
