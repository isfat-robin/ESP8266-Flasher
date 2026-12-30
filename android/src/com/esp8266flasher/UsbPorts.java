package com.esp8266flasher;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import com.felhr.deviceids.CH34xIds;
import com.felhr.deviceids.CP210xIds;
import com.felhr.deviceids.FTDISioIds;
import com.felhr.deviceids.PL2303Ids;
import com.felhr.usbserial.UsbSerialDevice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Enumerates USB-serial adapters using the same felHR85 UsbSerial library and device-ID
 * tables as the proven ESP8266 Loader app (CH340/CH341, CP210x, FTDI, PL2303, CDC ACM),
 * and gives them stable keys/labels.
 */
final class UsbPorts {
    private UsbPorts() {
    }

    static final class Entry {
        final UsbDevice device;
        final String key;
        final String label;
        final String driver;

        Entry(UsbDevice device, String key, String label, String driver) {
            this.device = device;
            this.key = key;
            this.label = label;
            this.driver = driver;
        }
    }

    /** Driver class name for a device, or null if this app has no driver for it. */
    static String driverName(UsbDevice dev) {
        if (dev == null) {
            return null;
        }
        int vid = dev.getVendorId();
        int pid = dev.getProductId();
        try {
            if (FTDISioIds.isDeviceSupported(dev)) {
                return "FTDI USB-UART";
            }
            if (CP210xIds.isDeviceSupported(vid, pid)) {
                return "CP210x USB-UART";
            }
            if (PL2303Ids.isDeviceSupported(vid, pid)) {
                return "PL2303 USB-UART";
            }
            if (CH34xIds.isDeviceSupported(vid, pid)) {
                return "CH340 / CH341 USB-UART";
            }
            if (UsbSerialDevice.isCdcDevice(dev)) {
                return "CDC ACM USB-UART";
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    static List<Entry> list(UsbManager usb) {
        List<Entry> out = new ArrayList<Entry>();
        if (usb == null) {
            return out;
        }
        Map<String, UsbDevice> devices;
        try {
            devices = usb.getDeviceList();
        } catch (RuntimeException re) {
            return out;
        }
        if (devices == null || devices.isEmpty()) {
            return out;
        }
        Map<String, Integer> seen = new HashMap<String, Integer>();
        for (UsbDevice dev : devices.values()) {
            if (dev == null) {
                continue;
            }
            String driver = driverName(dev);
            if (driver == null) {
                continue;
            }
            String ids = String.format(Locale.US, "%04x:%04x", dev.getVendorId(), dev.getProductId());
            Integer count = seen.get(ids);
            int n = count == null ? 0 : count;
            seen.put(ids, n + 1);
            String key = n == 0 ? ids : ids + "#" + n;
            StringBuilder label = new StringBuilder();
            label.append(driver).append("  \u00b7  ").append(ids);
            if (n > 0) {
                label.append("  #").append(n + 1);
            }
            out.add(new Entry(dev, key, label.toString(), driver));
        }
        return out;
    }

    static Entry findByKey(List<Entry> entries, String key) {
        if (key == null) {
            return null;
        }
        for (Entry e : entries) {
            if (key.equals(e.key)) {
                return e;
            }
        }
        return null;
    }
}
