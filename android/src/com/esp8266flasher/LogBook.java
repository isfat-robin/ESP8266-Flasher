package com.esp8266flasher;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * In-memory activity log (survives theme recreation) + app-specific log file.
 * The file lives in the app's external files dir, so no storage permission is needed.
 */
final class LogBook {
    static final int MAX_LINES = 3000;
    private static final long MAX_FILE_BYTES = 2L * 1024 * 1024;
    private static final int LOAD_TAIL_LINES = 250;
    private static LogBook instance;
    private static boolean sessionStarted = false;

    static final class Line {
        final String level;
        final String time;
        final String message;

        Line(String level, String time, String message) {
            this.level = level;
            this.time = time;
            this.message = message;
        }
    }

    private final File file;
    private final List<Line> lines = new ArrayList<Line>();
    private final SimpleDateFormat fileFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private final SimpleDateFormat uiFormat = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private LogBook(File file) {
        this.file = file;
    }

    static synchronized LogBook init(Context context) {
        if (instance == null) {
            File dir = context.getExternalFilesDir("logs");
            if (dir == null) {
                dir = new File(context.getFilesDir(), "logs");
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            LogBook book = new LogBook(new File(dir, "esp-flasher.log"));
            book.rotateIfHuge();
            book.loadTail();
            instance = book;
        }
        if (!sessionStarted) {
            sessionStarted = true;
            instance.append("dim", "");
            instance.append("info", AppInfo.APP_NAME + " v" + AppInfo.VERSION
                    + " \u2014 developed by " + AppInfo.DEVELOPER);
            instance.append("dim", "Android USB-OTG BIN flasher. Building PlatformIO projects is not available on Android.");
        }
        return instance;
    }

    File file() {
        return file;
    }

    synchronized List<Line> lines() {
        return new ArrayList<Line>(lines);
    }

    synchronized String allText() {
        StringBuilder sb = new StringBuilder();
        for (Line l : lines) {
            if (l.time != null && l.time.length() > 0) {
                sb.append(l.time).append("  ");
            }
            sb.append(l.message).append('\n');
        }
        return sb.toString();
    }

    synchronized List<Line> append(String level, String message) {
        String lv = level == null ? "info" : level;
        String msg = message == null ? "" : message;
        Date now = new Date();
        String time = uiFormat.format(now);
        List<Line> added = new ArrayList<Line>();
        String[] parts = msg.split("\n", -1);
        for (String part : parts) {
            Line line = new Line(lv, time, part);
            lines.add(line);
            added.add(line);
            writeFileLine(now, lv, part);
        }
        while (lines.size() > MAX_LINES) {
            lines.remove(0);
        }
        return added;
    }

    synchronized void clear() {
        lines.clear();
        try {
            FileOutputStream fos = new FileOutputStream(file, false);
            fos.close();
        } catch (Exception ignored) {
        }
    }

    private void rotateIfHuge() {
        try {
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                File old = new File(file.getParentFile(), file.getName() + ".old");
                if (old.exists()) {
                    old.delete();
                }
                file.renameTo(old);
            }
        } catch (Exception ignored) {
        }
    }

    private void loadTail() {
        if (!file.exists()) {
            return;
        }
        ArrayDeque<Line> tail = new ArrayDeque<Line>();
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"));
            String raw;
            while ((raw = reader.readLine()) != null) {
                tail.addLast(parseFileLine(raw));
                if (tail.size() > LOAD_TAIL_LINES) {
                    tail.removeFirst();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Exception ignored) {
                }
            }
        }
        lines.addAll(tail);
    }

    private Line parseFileLine(String raw) {
        // 2026-12-30 12:34:56 [INFO] message
        try {
            if (raw.length() > 27 && raw.charAt(4) == '-' && raw.charAt(7) == '-'
                    && raw.charAt(10) == ' ' && raw.charAt(13) == ':' && raw.charAt(16) == ':'
                    && raw.charAt(19) == ' ' && raw.charAt(20) == '[') {
                int close = raw.indexOf("] ", 21);
                if (close > 21) {
                    String tag = raw.substring(21, close).trim().toUpperCase(Locale.US);
                    String level;
                    if ("ERROR".equals(tag) || "ERR".equals(tag)) {
                        level = "err";
                    } else if ("WARN".equals(tag) || "WARNING".equals(tag)) {
                        level = "warn";
                    } else if ("OK".equals(tag)) {
                        level = "ok";
                    } else if ("DEBUG".equals(tag) || "DIM".equals(tag)) {
                        level = "dim";
                    } else {
                        level = "info";
                    }
                    String time = raw.substring(11, 19);
                    String msg = raw.substring(close + 2);
                    return new Line(level, time, msg);
                }
            }
        } catch (RuntimeException ignored) {
        }
        return new Line("info", "", raw);
    }

    private void writeFileLine(Date now, String level, String msg) {
        String tag;
        if ("err".equals(level)) {
            tag = "ERROR";
        } else if ("warn".equals(level)) {
            tag = "WARN";
        } else if ("ok".equals(level)) {
            tag = "OK";
        } else if ("dim".equals(level)) {
            tag = "DEBUG";
        } else {
            tag = "INFO";
        }
        BufferedWriter writer = null;
        try {
            writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true), "UTF-8"));
            writer.write(fileFormat.format(now));
            writer.write(" [");
            writer.write(tag);
            writer.write("] ");
            writer.write(msg);
            writer.newLine();
        } catch (Exception ignored) {
        } finally {
            if (writer != null) {
                try {
                    writer.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
