package com.esp8266flasher;

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.esp8266flasher.core.ChipInfo;
import com.esp8266flasher.core.EspFlasher;
import com.esp8266flasher.core.FatalError;
import com.esp8266flasher.core.FlashEngine;
import com.esp8266flasher.core.FlashEntry;
import com.esp8266flasher.core.FlashRules;
import com.esp8266flasher.core.Transport;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ESP Flasher for Android - USB-OTG BIN flasher for ESP8266 / ESP8285.
 *
 * The UI is built programmatically on purpose: the whole app is compiled with
 * aapt2 + javac + d8, without Gradle or AndroidX.
 */
public class MainActivity extends Activity {
    private static final String PREFS = "esp_flasher_prefs";
    private static final String ACTION_USB_PERMISSION = "com.esp8266flasher.USB_PERMISSION";
    private static final int REQ_FW = 1001;
    private static final int REQ_FS = 1002;
    private static final int REQ_FULL = 1003;
    private static final int SLOT_FW = 0;
    private static final int SLOT_FS = 1;
    private static final int SLOT_FULL = 2;
    private static final String MODE_FULL = "full";
    private static final String MODE_SPLIT = "split";
    private static final int PAGE_FLASH = 0;
    private static final int PAGE_LOG = 1;
    private static final int ACTION_NONE = 0;
    private static final int ACTION_DETECT = 1;
    private static final int ACTION_FLASH = 2;
    private static final int ACTION_ERASE = 3;

    private static final String[] BAUD_LABELS = {"Auto", "921600", "460800", "230400", "115200"};
    private static final String[] MODE_LABELS = {"Auto", "QIO", "QOUT", "DIO", "DOUT"};
    private static final String[] MODE_VALUES = {"auto", "qio", "qout", "dio", "dout"};
    private static final String[] FREQ_LABELS = {"Auto", "40 MHz", "26 MHz", "20 MHz", "80 MHz"};
    private static final String[] FREQ_VALUES = {"auto", "40m", "26m", "20m", "80m"};
    private static final String[] SIZE_LABELS = {"Auto", "256 KB", "512 KB", "1 MB", "2 MB", "4 MB", "8 MB", "16 MB"};
    private static final String[] SIZE_VALUES = {"auto", "256KB", "512KB", "1MB", "2MB", "4MB", "8MB", "16MB"};

    // Last detected board, kept across theme recreation. Written from the job
    // thread and read on the main thread, so both fields are volatile.
    private static volatile ChipInfo lastDetected;
    private static volatile String lastDetectedKey = "";

    private Palette P;
    private boolean dark;
    private SharedPreferences prefs;
    private LogBook logBook;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService ioExecutor;
    private ExecutorService fileExecutor;
    private int lastPercent = 0;
    private boolean destroyed = false;
    private boolean settingUp = false;

    // Job state (main thread)
    private boolean busy = false;
    private String busyKind = "";
    private boolean stopRequested = false;
    private volatile AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private boolean planOk = false;
    private String planMessage = "";
    private String planHint = "";
    private int page = PAGE_FLASH;

    // USB state
    private UsbManager usbManager;
    private List<UsbPorts.Entry> usbEntries = new ArrayList<UsbPorts.Entry>();
    private String selectedPortKey = "";
    private int pendingPermissionAction = ACTION_NONE;
    private boolean usbReceiverRegistered = false;
    private boolean updatingDeviceSpinner = false;

    // Image slots
    private byte[] fwData;
    private byte[] fsData;
    private byte[] fullData;
    private String fwName = "";
    private String fsName = "";
    private String fullName = "";
    private String fwUri = "";
    private String fsUri = "";
    private String fullUri = "";
    private boolean fwLoading = false;
    private boolean fsLoading = false;
    private boolean fullLoading = false;
    private int fwLoadToken = 0;
    private int fsLoadToken = 0;
    private int fullLoadToken = 0;
    private boolean fwEnabled = true;
    private boolean fsEnabled = true;
    private String flashMode = MODE_SPLIT;
    private boolean contentUiGuard = false;

    // Views: shell
    private LinearLayout root;
    private LinearLayout headerView;
    private LinearLayout tabBar;
    private TextView tabFlash;
    private TextView tabLog;
    private LinearLayout flashPage;
    private LinearLayout logPage;
    private ScrollView flashScroll;
    private TextView badgeView;

    // Views: card 1 (files)
    private TextView modeFullBtn;
    private TextView modeSplitBtn;
    private TextView modeHint;
    private LinearLayout fullBox;
    private LinearLayout splitBox;
    private LinearLayout fullSlot;
    private ImageView fullIcon;
    private TextView fullNameView;
    private TextView fullDescView;
    private ImageView fullClear;
    private EditText addrFull;
    private TextView fullError;
    private TextView fullWarn;
    private TextView fullKeep;
    private TextView bothOnBtn;
    private TextView contentHint;
    private Switch fwSwitch;
    private Switch fsSwitch;
    private LinearLayout fwSlot;
    private LinearLayout fsSlot;
    private ImageView fwIcon;
    private ImageView fsIcon;
    private TextView fwNameView;
    private TextView fwDescView;
    private TextView fsNameView;
    private TextView fsDescView;
    private ImageView fwClear;
    private ImageView fsClear;
    private EditText addrFw;
    private EditText addrFs;
    private TextView fwError;
    private TextView fsError;
    private TextView fsWarn;
    private TextView fsKeep;

    // Views: card 2 (connection)
    private Spinner deviceSpinner;
    private Spinner baudSpinner;
    private Switch manualSwitch;
    private TextView deviceHint;
    private TextView detectBtn;
    private LinearLayout detectPanel;
    private TextView detTitle;
    private TextView detChipId;
    private TextView detPill;
    private TextView detMac;
    private TextView detDetails;
    private TextView detFlash;
    private TextView detectHint;
    private View refreshBtn;

    // Views: card 3 (options + plan)
    private Spinner modeSpinner;
    private Spinner freqSpinner;
    private Spinner sizeSpinner;
    private TextView planBox;
    private TextView eraseBtn;

    // Views: pinned bottom card
    private TextView stageText;
    private TextView percentText;
    private ProgressBar progressBar;
    private TextView hintText;
    private TextView stopBtn;
    private TextView flashBtn;

    // Views: log page
    private ScrollView logScroll;
    private TextView logText;
    private int uiLogLines = 0;

    // File loading in flight
    private boolean loadingFiles() {
        return fwLoading || fsLoading || fullLoading;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        dark = prefs.getBoolean("dark", false);
        P = Palette.of(dark);
        setTheme(R.style.AppTheme);
        getWindow().setBackgroundDrawable(new ColorDrawable(P.BG));
        getWindow().setStatusBarColor(P.HEADER_BG);
        // Light navigation-bar icons exist from API 26; older releases keep a dark bar instead.
        getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 26 ? P.BG : P.HEADER_BG);
        applySystemBarIcons();

        logBook = LogBook.init(getApplicationContext());
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        ioExecutor = Executors.newSingleThreadExecutor();
        fileExecutor = Executors.newSingleThreadExecutor();
        registerUsbReceiver();

        settingUp = true;
        buildUi();
        restoreState();
        settingUp = false;

        refreshPorts(false);
        refreshFileSlotsUi();
        updateDetectedPanel();
        updatePlan();

        setPage(PAGE_FLASH);
        showIdleState();
        appendLog("dim", "");
        appendLog("info", AppInfo.APP_NAME + " v" + AppInfo.VERSION + " ready.");
        if (fwUri.length() > 0) {
            startSlotLoad(Uri.parse(fwUri), SLOT_FW, true, fwName);
        }
        if (fsUri.length() > 0) {
            startSlotLoad(Uri.parse(fsUri), SLOT_FS, true, fsName);
        }
        if (fullUri.length() > 0) {
            startSlotLoad(Uri.parse(fullUri), SLOT_FULL, true, fullName);
        }
        refreshFileSlotsUi();
        updatePlan();
    }

    private void applySystemBarIcons() {
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                if (dark) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!busy && !destroyed && usbManager != null) {
            // Picks up devices attached while the permission dialog or another app was open.
            refreshPorts(false);
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        cancelFlag.set(true);
        clearKeepScreenOn();
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {
            }
            usbReceiverRegistered = false;
        }
        if (ioExecutor != null) {
            ioExecutor.shutdown();
        }
        if (fileExecutor != null) {
            fileExecutor.shutdown();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (busy) {
            showDialog("Job in progress",
                    "A flash or detect job is still running.\n\nStop it and close the app?",
                    "Stop & exit", new Runnable() {
                        @Override
                        public void run() {
                            cancelFlag.set(true);
                            finish();
                        }
                    },
                    "Stay", null, P.RED);
            return;
        }
        if (page == PAGE_LOG) {
            setPage(PAGE_FLASH);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------
    // Small UI helpers
    // ------------------------------------------------------------------

    private int dp(float v) {
        return UiKit.dp(this, v);
    }

    private void clearKeepScreenOn() {
        try {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Exception ignored) {
        }
    }

    private void keepScreenOn(boolean on) {
        if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            clearKeepScreenOn();
        }
    }

    private void hideKeyboard() {
        try {
            View focus = getCurrentFocus();
            if (focus != null) {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                }
                focus.clearFocus();
            }
        } catch (Exception ignored) {
        }
    }

    private String valueAt(int index, String[] values, String fallback) {
        if (index < 0 || index >= values.length) {
            return fallback;
        }
        return values[index];
    }

    private int spinnerIndex(Spinner spinner) {
        int p = spinner.getSelectedItemPosition();
        return p < 0 ? 0 : p;
    }

    private String selectedMode() {
        return valueAt(spinnerIndex(modeSpinner), MODE_VALUES, "auto");
    }

    private String selectedFreq() {
        return valueAt(spinnerIndex(freqSpinner), FREQ_VALUES, "auto");
    }

    private String selectedSize() {
        return valueAt(spinnerIndex(sizeSpinner), SIZE_VALUES, "auto");
    }

    private String selectedBaud() {
        return valueAt(spinnerIndex(baudSpinner), BAUD_LABELS, "Auto");
    }

    private FlashRules.Options currentOptions() {
        return new FlashRules.Options(selectedMode(), selectedFreq(), selectedSize());
    }

    private String displayFwName() {
        return fwName == null || fwName.length() == 0 ? "firmware.bin" : fwName;
    }

    private String displayFsName() {
        return fsName == null || fsName.length() == 0 ? "filesystem.bin" : fsName;
    }

    private String displayFullName() {
        return fullName == null || fullName.length() == 0 ? "full-program.bin" : fullName;
    }

    private boolean isFullMode() {
        return MODE_FULL.equals(flashMode);
    }

    private int colorForLogLevel(String level) {
        if ("err".equals(level)) {
            return P.LOG_ERR;
        } else if ("warn".equals(level)) {
            return P.LOG_WARN;
        } else if ("ok".equals(level)) {
            return P.LOG_OK;
        } else if ("dim".equals(level)) {
            return P.LOG_DIM;
        }
        return P.LOG_FG;
    }

    private void appendLineToView(LogBook.Line line) {
        if (logText == null) {
            return;
        }
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String msg = line.message == null ? "" : line.message;
        sb.append(msg);
        int end = sb.length();
        sb.append("\n");
        sb.setSpan(new ForegroundColorSpan(colorForLogLevel(line.level)), 0, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        logText.append(sb);
        uiLogLines++;
        if (uiLogLines > 3600) {
            rebuildLogView();
            return;
        }
        scrollLogToBottom();
    }

    private void rebuildLogView() {
        if (logText == null) {
            return;
        }
        SpannableStringBuilder all = new SpannableStringBuilder();
        int count = 0;
        for (LogBook.Line line : logBook.lines()) {
            int start = all.length();
            String msg = line.message == null ? "" : line.message;
            all.append(msg);
            all.setSpan(new ForegroundColorSpan(colorForLogLevel(line.level)), start, all.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            all.append("\n");
            count++;
        }
        logText.setText(all);
        uiLogLines = count;
        scrollLogToBottom();
    }

    private void scrollLogToBottom() {
        if (logScroll == null) {
            return;
        }
        logScroll.post(new Runnable() {
            @Override
            public void run() {
                try {
                    logScroll.fullScroll(View.FOCUS_DOWN);
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** Main-thread logger: writes the file, updates the Log tab and (if visible) the view. */
    private void appendLog(String level, String message) {
        List<LogBook.Line> added = logBook.append(level, message);
        for (LogBook.Line line : added) {
            appendLineToView(line);
        }
    }

    private void postLog(final String level, final String message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!destroyed) {
                    appendLog(level, message);
                }
            }
        });
    }

    private int pillBackgroundColor(String kind) {
        if ("ok".equals(kind)) {
            return P.PILL_OK;
        } else if ("bad".equals(kind)) {
            return P.PILL_BAD;
        } else if ("warn".equals(kind)) {
            return P.PILL_WARN;
        } else if ("neutral".equals(kind)) {
            return P.PILL_NEUTRAL;
        }
        return P.PILL_BLUE;
    }

    private int pillTextColor(String kind) {
        if ("ok".equals(kind)) {
            return P.GOOD;
        } else if ("bad".equals(kind)) {
            return P.BAD;
        } else if ("warn".equals(kind)) {
            return P.WARN;
        } else if ("neutral".equals(kind)) {
            return P.MUTED;
        }
        return P.ACCENT;
    }

    private void setBadge(String text, int textColor, int bgColor) {
        if (badgeView == null) {
            return;
        }
        badgeView.setText(text);
        badgeView.setTextColor(textColor);
        badgeView.setBackground(UiKit.round(this, bgColor, 11, 0, 0));
    }

    private void setStage(String text, int color) {
        if (stageText == null) {
            return;
        }
        stageText.setText(text);
        stageText.setTextColor(color);
    }

    private void setHint(String text) {
        if (hintText != null) {
            hintText.setText(text == null ? "" : text);
        }
    }

    private void setProgressDeterminate(int percent) {
        if (progressBar == null) {
            return;
        }
        if (progressBar.isIndeterminate()) {
            progressBar.setIndeterminate(false);
        }
        int p = Math.max(0, Math.min(100, percent));
        progressBar.setProgress(p);
        if (percentText != null) {
            percentText.setText(percent < 0 ? "" : (percent + "%"));
        }
    }

    private void setProgressIndeterminate() {
        if (progressBar == null) {
            return;
        }
        progressBar.setIndeterminate(true);
        if (percentText != null) {
            percentText.setText("");
        }
    }

    private void setProgressTint(int color) {
        if (progressBar == null) {
            return;
        }
        progressBar.setProgressTintList(ColorStateList.valueOf(color));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(color));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(P.PROGRESS_TROUGH));
    }

    private void showIdleState() {
        setBadge("Ready", P.ACCENT, P.PILL_BLUE);
        setStage("Idle - nothing flashed yet.", P.TEXT);
        setProgressTint(P.ACCENT);
        if (progressBar != null && progressBar.isIndeterminate()) {
            progressBar.setIndeterminate(false);
        }
        setProgressDeterminate(0);
        if (percentText != null) {
            percentText.setText("");
        }
        updateIdleHint();
    }

    // ------------------------------------------------------------------
    // Dialog helper
    // ------------------------------------------------------------------

    static class BoundedScrollView extends ScrollView {
        final int maxHeight;

        BoundedScrollView(Context context, int maxHeight) {
            super(context);
            this.maxHeight = maxHeight;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int bounded = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            super.onMeasure(widthMeasureSpec, bounded);
        }
    }

    /** Custom themed dialog (works in both light and dark palettes). */
    private void showDialog(String title, String message, String positive, final Runnable onPositive,
                            String negative, final Runnable onNegative, int accentColor) {
        if (destroyed || isFinishing()) {
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(UiKit.round(this, P.CARD, 20, P.BORDER, 1));
        int pad = dp(20);
        box.setPadding(pad, dp(18), pad, dp(14));

        TextView titleView = UiKit.textView(this, title, 18f, P.TEXT, UiKit.bold());
        titleView.setLineSpacing(0, 1.05f);
        box.addView(titleView);

        BoundedScrollView scroll = new BoundedScrollView(this,
                (int) (getResources().getDisplayMetrics().heightPixels * 0.52f));
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        scroll.setLayoutParams(slp);

        TextView msgView = new TextView(this);
        msgView.setText(message == null ? "" : message);
        msgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msgView.setTextColor(P.MUTED);
        msgView.setTypeface(UiKit.sans(Typeface.NORMAL));
        msgView.setLineSpacing(dp(3), 1f);
        scroll.addView(msgView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(scroll);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(16);
        buttons.setLayoutParams(blp);

        if (negative != null) {
            TextView neg = UiKit.clickableText(this, negative, 14f, P.TEXT, UiKit.medium(),
                    0x00000000, 12, UiKit.blend(P.CARD, P.TEXT, 0.08f), 0x33FFFFFF);
            neg.setPadding(dp(16), dp(11), dp(16), dp(11));
            neg.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    if (onNegative != null) {
                        onNegative.run();
                    }
                }
            });
            buttons.addView(neg);
        }

        if (positive != null) {
            final int pressed = UiKit.blend(accentColor, Color.BLACK, 0.16f);
            TextView pos = UiKit.clickableText(this, positive, 14f, P.ON_ACCENT, UiKit.bold(),
                    accentColor, 12, pressed, 0x44FFFFFF);
            pos.setPadding(dp(22), dp(11), dp(22), dp(11));
            if (buttons.getChildCount() > 0) {
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                plp.leftMargin = dp(8);
                pos.setLayoutParams(plp);
            }
            pos.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    if (onPositive != null) {
                        onPositive.run();
                    }
                }
            });
            buttons.addView(pos);
        }
        box.addView(buttons);

        dialog.setContentView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.setCanceledOnTouchOutside(true);
        dialog.setCancelable(true);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.min(dp(520),
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92f));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    // ------------------------------------------------------------------
    // UI construction
    // ------------------------------------------------------------------

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(P.BG);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildHeader();
        buildTabBar();

        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        flashPage = buildFlashPage();
        logPage = buildLogPage();
        content.addView(flashPage);
        content.addView(logPage);
        root.addView(content);

        setContentView(root);
        rebuildLogView();
        updateControls();
    }

    private void buildHeader() {
        headerView = new LinearLayout(this);
        headerView.setOrientation(LinearLayout.VERTICAL);
        int gradEnd = UiKit.blend(P.HEADER_BG, P.ACCENT, P.dark ? 0.20f : 0.32f);
        headerView.setBackground(UiKit.gradient(this, new int[]{P.HEADER_BG, gradEnd},
                GradientDrawable.Orientation.TL_BR, 0, 0, 0));
        headerView.setPadding(dp(16), dp(13), dp(14), dp(15));
        headerView.setElevation(dp(2));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView logo = new ImageView(this);
        // Plain PNG rather than the adaptive XML so the logo keeps its rounded shape
        // inside the header on every Android version.
        logo.setImageResource(R.mipmap.ic_launcher_legacy);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        row.addView(logo, logoLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(11);
        titleCol.setLayoutParams(colLp);

        TextView title = UiKit.textView(this, AppInfo.APP_NAME, 22f, P.HEADER_FG, UiKit.bold());
        title.setLetterSpacing(0.01f);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(title);

        TextView dev = UiKit.textView(this, "by " + AppInfo.DEVELOPER + "  \u00b7  v" + AppInfo.VERSION,
                12f, P.HEADER_MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams devLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        devLp.topMargin = dp(4);
        dev.setLayoutParams(devLp);
        dev.setSingleLine(true);
        dev.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(dev);
        row.addView(titleCol);

        badgeView = UiKit.textView(this, "Ready", 11f, P.ACCENT, UiKit.bold());
        badgeView.setGravity(Gravity.CENTER);
        badgeView.setPadding(dp(10), dp(4), dp(10), dp(4));
        badgeView.setBackground(UiKit.round(this, P.PILL_BLUE, 11, 0, 0));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(6);
        row.addView(badgeView, badgeLp);

        FrameLayout theme = new FrameLayout(this);
        theme.setBackground(UiKit.ripple(UiKit.round(this, P.HEADER_BTN_BG, 20, 0, 0), 0x40FFFFFF));
        theme.setClickable(true);
        theme.setFocusable(true);
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        themeLp.leftMargin = dp(8);
        theme.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTheme();
            }
        });
        ImageView themeIcon = new ImageView(this);
        themeIcon.setImageResource(dark ? R.drawable.ic_sun : R.drawable.ic_moon);
        themeIcon.setColorFilter(P.HEADER_FG, PorterDuff.Mode.SRC_IN);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(19), dp(19));
        iconLp.gravity = Gravity.CENTER;
        theme.addView(themeIcon, iconLp);
        row.addView(theme, themeLp);

        headerView.addView(row);
        root.addView(headerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView makeTab(String label) {
        TextView tab = UiKit.textView(this, label, 14f, P.TAB_FG, UiKit.medium());
        tab.setGravity(Gravity.CENTER);
        tab.setClickable(true);
        tab.setFocusable(true);
        tab.setLayoutParams(new LinearLayout.LayoutParams(0, dp(38), 1f));
        tab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPage("Log".equals(((TextView) v).getText().toString()) ? PAGE_LOG : PAGE_FLASH);
            }
        });
        return tab;
    }

    private void buildTabBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(14), dp(10), dp(14), dp(4));

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(UiKit.round(this, P.TAB_BG, 14, 0, 0));
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabBar.setElevation(dp(0));
        tabFlash = makeTab("Flash");
        tabLog = makeTab("Log");
        tabBar.addView(tabFlash);
        tabBar.addView(tabLog);
        wrap.addView(tabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(wrap);
    }

    private void styleTabs() {
        TextView[] tabs = {tabFlash, tabLog};
        int[] pages = {PAGE_FLASH, PAGE_LOG};
        for (int i = 0; i < tabs.length; i++) {
            TextView t = tabs[i];
            if (t == null) {
                continue;
            }
            boolean active = page == pages[i];
            if (active) {
                t.setTextColor(P.ACCENT);
                t.setTypeface(UiKit.bold());
                t.setBackground(UiKit.round(this, P.CARD, 11, 0, 0));
                t.setElevation(dp(1));
            } else {
                t.setTextColor(P.TAB_FG);
                t.setTypeface(UiKit.medium());
                t.setBackgroundColor(Color.TRANSPARENT);
                t.setElevation(0);
            }
        }
    }

    private void setPage(int which) {
        page = which;
        if (flashPage != null) {
            flashPage.setVisibility(which == PAGE_FLASH ? View.VISIBLE : View.GONE);
        }
        if (logPage != null) {
            logPage.setVisibility(which == PAGE_LOG ? View.VISIBLE : View.GONE);
        }
        styleTabs();
        if (which == PAGE_LOG) {
            scrollLogToBottom();
        }
    }

    private LinearLayout newCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiKit.round(this, P.CARD, 18, P.BORDER, 1));
        int h = dp(16);
        c.setPadding(h, dp(14), h, dp(15));
        c.setElevation(dp(1.5f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout cardHeader(String number, String title, String rightText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView chip = UiKit.textView(this, number, 12.5f, P.ACCENT, UiKit.bold());
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(UiKit.round(this, P.ACCENT_SOFT, 13, 0, 0));
        row.addView(chip, new LinearLayout.LayoutParams(dp(26), dp(26)));

        TextView t = UiKit.textView(this, title, 15.5f, P.TEXT, UiKit.medium());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(9);
        row.addView(t, tlp);

        if (rightText != null) {
            TextView r = UiKit.textView(this, rightText, 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rlp.leftMargin = dp(8);
            r.setGravity(Gravity.END);
            row.addView(r, rlp);
        }
        return row;
    }

    private LinearLayout labelRow(String left, String right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = UiKit.textView(this, left, 12.5f, P.MUTED, UiKit.medium());
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) {
            TextView r = UiKit.textView(this, right, 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
            row.addView(r);
        }
        return row;
    }

    private LinearLayout labelRowToggle(String left, Switch toggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = UiKit.textView(this, left, 13f, P.TEXT, UiKit.medium());
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (toggle != null) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.leftMargin = dp(8);
            row.addView(toggle, tlp);
        }
        return row;
    }

    private Switch makeAppSwitch(boolean checked) {
        Switch sw = new Switch(this);
        sw.setText("");
        sw.setShowText(false);
        sw.setChecked(checked);
        if (Build.VERSION.SDK_INT >= 23) {
            int[][] states = new int[][]{
                    {-android.R.attr.state_checked},
                    {android.R.attr.state_checked}
            };
            sw.setThumbTintList(new ColorStateList(states, new int[]{P.MUTED, P.ACCENT}));
            sw.setTrackTintList(new ColorStateList(states, new int[]{
                    P.BORDER, UiKit.blend(P.CARD, P.ACCENT, 0.45f)}));
        }
        return sw;
    }

    /** Update one of the independent Firmware.bin / LittleFS-SPIFFS options. */
    private void setOptionChecked(boolean fs, boolean on) {
        contentUiGuard = true;
        if (fs) {
            fsEnabled = on;
            if (fsSwitch != null) {
                fsSwitch.setChecked(on);
            }
        } else {
            fwEnabled = on;
            if (fwSwitch != null) {
                fwSwitch.setChecked(on);
            }
        }
        contentUiGuard = false;
        prefs.edit().putBoolean(fs ? "fs_enabled" : "fw_enabled", on).apply();
    }

    /** Turn both split-mode options ON; options can still be toggled independently afterwards. */
    private void setContentOptions(boolean fw, boolean fs) {
        if (busy) {
            return;
        }
        contentUiGuard = true;
        fwEnabled = fw;
        fsEnabled = fs;
        if (fwSwitch != null) {
            fwSwitch.setChecked(fw);
        }
        if (fsSwitch != null) {
            fsSwitch.setChecked(fs);
        }
        contentUiGuard = false;
        prefs.edit().putBoolean("fw_enabled", fw).putBoolean("fs_enabled", fs).apply();
        appendLog("info", "Flash content: " + contentSummary() + (fw && fs ? " (both ON)" : ""));
        applyContentChanged();
    }

    /** Switch between the two exclusive modes: one full-program .bin OR firmware + LittleFS. */
    private void setFlashMode(String mode) {
        if (busy) {
            toast("Wait for the current job to finish.");
            return;
        }
        if (loadingFiles()) {
            toast("Wait for the selected file to finish loading.");
            return;
        }
        String next = MODE_FULL.equals(mode) ? MODE_FULL : MODE_SPLIT;
        if (next.equals(flashMode)) {
            return;
        }
        flashMode = next;
        prefs.edit().putString("flash_mode", flashMode).apply();
        boolean full = isFullMode();
        appendLog("info", "Flash mode: " + (full
                ? "Full Program (single merged .bin)"
                : "Firmware + LittleFS (separate .bin files)") + ".");
        if (full && (fwData != null || fsData != null)) {
            appendLog("dim", "Firmware.bin / LittleFS files stay saved but are disabled while "
                    + "Full Program is selected. Switch back to use them.");
        }
        if (!full && fullData != null) {
            appendLog("dim", "Full Program .bin stays saved but is disabled while "
                    + "Firmware + LittleFS is selected. Switch back to use it.");
        }
        applyContentChanged();
    }

    private String contentSummary() {
        if (fwEnabled && fsEnabled) {
            return "Firmware.bin + LittleFS/SPIFFS";
        }
        if (fwEnabled) {
            return "Firmware.bin only";
        }
        if (fsEnabled) {
            return "LittleFS/SPIFFS only";
        }
        return "nothing selected";
    }

    private void applyContentChanged() {
        refreshFileSlotsUi();
        updateContentUi();
        updatePlan();
        updateControls();
        updateIdleHint();
    }

    private void styleModeButton(TextView btn, boolean active) {
        if (btn == null) {
            return;
        }
        int fill = active ? P.ACCENT : P.BTN_BG;
        btn.setTextColor(active ? P.ON_ACCENT : P.TEXT);
        btn.setBackground(UiKit.pressedBackground(this, fill, 11,
                active ? P.ACCENT_DARK : UiKit.blend(P.BTN_BG, P.ACCENT, 0.12f), 0x33FFFFFF));
    }

    private void updateContentUi() {
        boolean full = isFullMode();
        styleModeButton(modeFullBtn, full);
        styleModeButton(modeSplitBtn, !full);
        if (fullBox != null) {
            fullBox.setVisibility(full ? View.VISIBLE : View.GONE);
        }
        if (splitBox != null) {
            splitBox.setVisibility(full ? View.GONE : View.VISIBLE);
        }
        if (modeHint != null) {
            if (full) {
                String t = "Full Program flashes ONE merged .bin and replaces everything on the board "
                        + "(firmware, filesystem, settings and saved data).";
                if (fwData != null || fsData != null) {
                    t += " Your Firmware + LittleFS files stay saved but are disabled in this mode.";
                }
                modeHint.setText(t);
            } else {
                String t = "Firmware + LittleFS flashes the firmware and/or LittleFS .bin files chosen below.";
                if (fullData != null) {
                    t += " Your Full Program .bin stays saved but is disabled in this mode.";
                }
                modeHint.setText(t);
            }
        }
        if (bothOnBtn != null) {
            boolean show = !(fwEnabled && fsEnabled);
            bothOnBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (contentHint != null) {
            if (fwEnabled && fsEnabled) {
                contentHint.setText("Firmware.bin + LittleFS/SPIFFS are ON. Both are flashed when files are selected.");
            } else if (fwEnabled) {
                contentHint.setText("Firmware.bin is ON; LittleFS/SPIFFS is OFF and skipped.");
            } else if (fsEnabled) {
                contentHint.setText("LittleFS/SPIFFS is ON; Firmware.bin is OFF and skipped.");
            } else {
                contentHint.setText("Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.");
            }
            contentHint.setTextColor((!fwEnabled && !fsEnabled) ? P.BAD : P.MUTED);
        }
    }

    private View hDivider(int topMarginDp, int bottomMarginDp) {
        View v = new View(this);
        v.setBackgroundColor(UiKit.blend(P.CARD, P.BORDER, 0.9f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(topMarginDp);
        lp.bottomMargin = dp(bottomMarginDp);
        v.setLayoutParams(lp);
        return v;
    }

    private Drawable slotBackground() {
        return UiKit.ripple(UiKit.round(this, P.INPUT_BG, 14, P.BORDER, 1),
                UiKit.blend(0x00000000, P.ACCENT, 0.16f));
    }

    private LinearLayout buildFileSlot(final int slotIndex) {
        final boolean fs = slotIndex == SLOT_FS;
        final boolean full = slotIndex == SLOT_FULL;
        final int tint = full ? P.GOOD : (fs ? P.WARN : P.ACCENT);
        final LinearLayout slot = new LinearLayout(this);
        slot.setOrientation(LinearLayout.HORIZONTAL);
        slot.setGravity(Gravity.CENTER_VERTICAL);
        slot.setBackground(slotBackground());
        slot.setPadding(dp(12), dp(10), dp(8), dp(10));
        slot.setClickable(true);
        slot.setFocusable(true);
        slot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile(full ? REQ_FULL : (fs ? REQ_FS : REQ_FW));
            }
        });

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_file);
        icon.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        slot.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(10);
        colLp.rightMargin = dp(4);
        col.setLayoutParams(colLp);
        col.setClickable(false);
        col.setFocusable(false);
        slot.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        TextView name = UiKit.textView(this, "", 14f, P.TEXT, UiKit.medium());
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name);

        TextView desc = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        desc.setMaxLines(3);
        desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        desc.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(3);
        desc.setLayoutParams(dlp);
        col.addView(desc);
        slot.addView(col);

        ImageView clear = new ImageView(this);
        clear.setImageResource(R.drawable.ic_close);
        clear.setColorFilter(P.MUTED, PorterDuff.Mode.SRC_IN);
        clear.setPadding(dp(7), dp(7), dp(7), dp(7));
        clear.setBackground(UiKit.ripple(UiKit.round(this, P.BTN_BG, 16, 0, 0), 0x33FFFFFF));
        clear.setClickable(true);
        clear.setFocusable(true);
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearSlot(slotIndex);
            }
        });
        slot.addView(clear, new LinearLayout.LayoutParams(dp(32), dp(32)));

        if (full) {
            fullSlot = slot;
            fullIcon = icon;
            fullNameView = name;
            fullDescView = desc;
            fullClear = clear;
        } else if (fs) {
            fsSlot = slot;
            fsIcon = icon;
            fsNameView = name;
            fsDescView = desc;
            fsClear = clear;
        } else {
            fwSlot = slot;
            fwIcon = icon;
            fwNameView = name;
            fwDescView = desc;
            fwClear = clear;
        }
        return slot;
    }

    private EditText buildAddressInput(final String prefsKey, String defaultValue) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        e.setTypeface(UiKit.mono(), Typeface.BOLD);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        e.setTextColor(P.ACCENT);
        e.setHintTextColor(P.MUTED);
        e.setBackground(UiKit.inputBackground(this, P));
        e.setPadding(dp(8), 0, dp(8), 0);
        e.setGravity(Gravity.CENTER);
        e.setSelectAllOnFocus(true);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        e.setText(defaultValue);
        e.setLayoutParams(new LinearLayout.LayoutParams(dp(122), dp(42)));
        e.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard();
                    return true;
                }
                return false;
            }
        });
        e.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (settingUp) {
                    return;
                }
                prefs.edit().putString(prefsKey, s.toString()).apply();
                updatePlan();
            }
        });
        return e;
    }

    private LinearLayout addressRow(String label, EditText input) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        TextView l = UiKit.textView(this, label, 12.5f, P.MUTED, UiKit.medium());
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(input);
        return row;
    }

    private TextView buildErrorLine() {
        TextView e = UiKit.textView(this, "", 11.5f, P.BAD, UiKit.sans(Typeface.NORMAL));
        e.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        e.setLayoutParams(lp);
        return e;
    }

    private LinearLayout buildCardFiles() {
        LinearLayout card = newCard();
        card.addView(cardHeader("1", "Firmware files", "BIN images"));

        fwEnabled = prefs.getBoolean("fw_enabled", true);
        fsEnabled = prefs.getBoolean("fs_enabled", true);

        // Two exclusive modes: flash ONE merged Full Program .bin, OR flash
        // Firmware.bin + LittleFS/SPIFFS as two separate files. Files that belong
        // to the inactive mode stay saved but are disabled (dormant).
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrlp.topMargin = dp(12);
        modeRow.setLayoutParams(mrlp);

        modeFullBtn = UiKit.clickableText(this, "Full Program (.bin)", 12.5f, P.TEXT, UiKit.bold(),
                P.BTN_BG, 11, UiKit.blend(P.BTN_BG, P.ACCENT, 0.12f), 0x33FFFFFF);
        modeFullBtn.setPadding(dp(6), dp(10), dp(6), dp(10));
        modeFullBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFlashMode(MODE_FULL);
            }
        });
        modeRow.addView(modeFullBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        modeSplitBtn = UiKit.clickableText(this, "Firmware + LittleFS", 12.5f, P.TEXT, UiKit.bold(),
                P.BTN_BG, 11, UiKit.blend(P.BTN_BG, P.ACCENT, 0.12f), 0x33FFFFFF);
        modeSplitBtn.setPadding(dp(6), dp(10), dp(6), dp(10));
        modeSplitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFlashMode(MODE_SPLIT);
            }
        });
        LinearLayout.LayoutParams mslp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mslp.leftMargin = dp(8);
        modeRow.addView(modeSplitBtn, mslp);
        card.addView(modeRow);

        modeHint = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        modeHint.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams mhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mhlp.topMargin = dp(8);
        modeHint.setLayoutParams(mhlp);
        card.addView(modeHint);

        // ---- Full Program: one merged .bin ----
        fullBox = new LinearLayout(this);
        fullBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fblp.topMargin = dp(12);
        fullBox.setLayoutParams(fblp);
        fullBox.addView(labelRow("Full program .bin", "one merged image"));

        LinearLayout fslot = buildFileSlot(SLOT_FULL);
        LinearLayout.LayoutParams fslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fslp.topMargin = dp(7);
        fslot.setLayoutParams(fslp);
        fullBox.addView(fslot);

        String savedFullAddr = prefs.getString("full_addr", "0x000000");
        addrFull = buildAddressInput("full_addr", savedFullAddr == null ? "0x000000" : savedFullAddr);
        fullBox.addView(addressRow("Flash address", addrFull));
        fullError = buildErrorLine();
        fullBox.addView(fullError);

        fullWarn = UiKit.textView(this,
                "Flashing a full program .bin replaces everything on the board: firmware, filesystem, "
                        + "settings and saved data. Use the merged image built for this board "
                        + "(usually flashed at 0x000000).",
                11.5f, P.HELP_WARN_FG, UiKit.medium());
        fullWarn.setBackground(UiKit.round(this, P.HELP_WARN_BG, 10, 0, 0));
        fullWarn.setPadding(dp(10), dp(8), dp(10), dp(8));
        fullWarn.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams fwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fwlp.topMargin = dp(10);
        fullWarn.setLayoutParams(fwlp);
        fullWarn.setVisibility(View.GONE);
        fullBox.addView(fullWarn);

        fullKeep = UiKit.textView(this,
                "Tap the slot above to choose one merged full-program .bin (firmware + filesystem combined).",
                11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams fklp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fklp.topMargin = dp(9);
        fullKeep.setLayoutParams(fklp);
        fullKeep.setLineSpacing(dp(1.5f), 1f);
        fullBox.addView(fullKeep);
        card.addView(fullBox);

        // ---- Firmware + LittleFS: two separate .bin files ----
        splitBox = new LinearLayout(this);
        splitBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.topMargin = dp(12);
        splitBox.setLayoutParams(sblp);

        LinearLayout contentRow = new LinearLayout(this);
        contentRow.setOrientation(LinearLayout.HORIZONTAL);
        contentRow.setGravity(Gravity.CENTER_VERTICAL);
        contentRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentHint = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        contentHint.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        contentRow.addView(contentHint, chlp);

        bothOnBtn = UiKit.clickableText(this, "Both ON", 12f, P.TEXT, UiKit.bold(),
                P.BTN_BG, 10, UiKit.blend(P.BTN_BG, P.ACCENT, 0.12f), 0x33FFFFFF);
        bothOnBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        bothOnBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setContentOptions(true, true);
            }
        });
        LinearLayout.LayoutParams bolp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bolp.leftMargin = dp(8);
        contentRow.addView(bothOnBtn, bolp);
        splitBox.addView(contentRow);

        fwSwitch = makeAppSwitch(fwEnabled);
        fwSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (settingUp || contentUiGuard) {
                    return;
                }
                fwEnabled = isChecked;
                prefs.edit().putBoolean("fw_enabled", isChecked).apply();
                appendLog("info", "Firmware.bin turned " + (isChecked ? "ON." : "OFF - skipped."));
                applyContentChanged();
            }
        });
        LinearLayout fwLabel = labelRowToggle("Firmware.bin", fwSwitch);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(12);
        fwLabel.setLayoutParams(flp);
        splitBox.addView(fwLabel);

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(7);
        LinearLayout slot = buildFileSlot(SLOT_FW);
        slot.setLayoutParams(slp);
        splitBox.addView(slot);

        String savedFwAddr = prefs.getString("fw_addr", "0x000000");
        addrFw = buildAddressInput("fw_addr", savedFwAddr == null ? "0x000000" : savedFwAddr);
        splitBox.addView(addressRow("Flash address", addrFw));
        fwError = buildErrorLine();
        splitBox.addView(fwError);

        splitBox.addView(hDivider(14, 11));

        fsSwitch = makeAppSwitch(fsEnabled);
        fsSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (settingUp || contentUiGuard) {
                    return;
                }
                fsEnabled = isChecked;
                prefs.edit().putBoolean("fs_enabled", isChecked).apply();
                appendLog("info", "LittleFS/SPIFFS turned " + (isChecked ? "ON." : "OFF - skipped."));
                applyContentChanged();
            }
        });
        LinearLayout fsLabel = labelRowToggle("LittleFS / SPIFFS", fsSwitch);
        splitBox.addView(fsLabel);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.topMargin = dp(7);
        LinearLayout slot2 = buildFileSlot(SLOT_FS);
        slot2.setLayoutParams(slp2);
        splitBox.addView(slot2);

        String savedFsAddr = prefs.getString("fs_addr", "0x300000");
        addrFs = buildAddressInput("fs_addr", savedFsAddr == null ? "0x300000" : savedFsAddr);
        splitBox.addView(addressRow("Filesystem address", addrFs));
        fsError = buildErrorLine();
        splitBox.addView(fsError);

        fsWarn = UiKit.textView(this,
                "Filesystem will be overwritten: settings, vouchers and pages on the board "
                        + "will be replaced. Back up first via /admin/api/backup if the firmware provides it.",
                11.5f, P.HELP_WARN_FG, UiKit.medium());
        fsWarn.setBackground(UiKit.round(this, P.HELP_WARN_BG, 10, 0, 0));
        fsWarn.setPadding(dp(10), dp(8), dp(10), dp(8));
        fsWarn.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(10);
        fsWarn.setLayoutParams(wlp);
        fsWarn.setVisibility(View.GONE);
        splitBox.addView(fsWarn);

        fsKeep = UiKit.textView(this,
                "Leave this slot empty to keep the board's current filesystem and settings.",
                11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.topMargin = dp(9);
        fsKeep.setLayoutParams(klp);
        fsKeep.setLineSpacing(dp(1.5f), 1f);
        splitBox.addView(fsKeep);
        card.addView(splitBox);

        updateContentUi();
        return card;
    }

    private View buildIconButton(int iconRes, int tintColor) {
        FrameLayout btn = new FrameLayout(this);
        btn.setBackground(UiKit.ripple(UiKit.round(this, P.BTN_BG, 12, 0, 0), 0x33000000));
        btn.setClickable(true);
        btn.setFocusable(true);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(20), dp(20));
        ilp.gravity = Gravity.CENTER;
        btn.addView(icon, ilp);
        return btn;
    }

    private Spinner makeSpinner(String[] items, boolean empty) {
        Spinner s = new Spinner(this);
        s.setBackground(UiKit.round(this, P.INPUT_BG, 11, P.BORDER, 1));
        s.setPopupBackgroundDrawable(UiKit.round(this, P.CARD, 12, P.BORDER, 1));
        s.setDropDownVerticalOffset(dp(4));
        s.setAdapter(new StyledSpinnerAdapter(this, P, items, empty));
        return s;
    }

    private static int clampIndex(int value, int size) {
        if (value < 0 || value >= size) {
            return 0;
        }
        return value;
    }

    private LinearLayout buildCardConnection() {
        LinearLayout card = newCard();
        card.addView(cardHeader("2", "Connection", "USB-OTG"));

        LinearLayout devLabel = labelRow("USB serial device", null);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(12);
        devLabel.setLayoutParams(dlp);
        card.addView(devLabel);

        LinearLayout devRow = new LinearLayout(this);
        devRow.setOrientation(LinearLayout.HORIZONTAL);
        devRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams drlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drlp.topMargin = dp(6);
        devRow.setLayoutParams(drlp);

        deviceSpinner = makeSpinner(new String[]{"No USB serial device"}, true);
        deviceSpinner.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deviceSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (settingUp || updatingDeviceSpinner) {
                    return;
                }
                if (position < 0 || position >= usbEntries.size()) {
                    return;
                }
                String key = usbEntries.get(position).key;
                if (!key.equals(selectedPortKey)) {
                    selectedPortKey = key;
                    prefs.edit().putString("port_key", key).apply();
                    updateDetectedPanel();
                    updatePlan();
                    updateControls();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        devRow.addView(deviceSpinner);

        refreshBtn = buildIconButton(R.drawable.ic_refresh, P.ACCENT);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(46), dp(46));
        rlp.leftMargin = dp(8);
        refreshBtn.setLayoutParams(rlp);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onRefreshClicked();
            }
        });
        devRow.addView(refreshBtn);
        card.addView(devRow);

        deviceHint = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams dhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dhlp.topMargin = dp(7);
        deviceHint.setLayoutParams(dhlp);
        deviceHint.setLineSpacing(dp(1.5f), 1f);
        card.addView(deviceHint);

        LinearLayout baudRow = new LinearLayout(this);
        baudRow.setOrientation(LinearLayout.HORIZONTAL);
        baudRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brlp.topMargin = dp(12);
        baudRow.setLayoutParams(brlp);
        TextView baudLabel = UiKit.textView(this, "Baud rate", 12.5f, P.MUTED, UiKit.medium());
        baudRow.addView(baudLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        baudSpinner = makeSpinner(BAUD_LABELS, false);
        baudSpinner.setSelection(clampIndex(prefs.getInt("baud_idx", 0), BAUD_LABELS.length), false);
        baudSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (settingUp) {
                    return;
                }
                prefs.edit().putInt("baud_idx", position).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(dp(140),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        baudSpinner.setLayoutParams(bslp);
        baudRow.addView(baudSpinner);
        card.addView(baudRow);

        LinearLayout manualRow = new LinearLayout(this);
        manualRow.setOrientation(LinearLayout.HORIZONTAL);
        manualRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(12);
        manualRow.setLayoutParams(mlp);

        LinearLayout manualCol = new LinearLayout(this);
        manualCol.setOrientation(LinearLayout.VERTICAL);
        manualCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView manualTitle = UiKit.textView(this, "Manual boot mode", 14f, P.TEXT, UiKit.medium());
        manualCol.addView(manualTitle);
        TextView manualSub = UiKit.textView(this,
                "Skip auto-reset. Hold BOOT, tap RESET, release BOOT, then detect or flash.",
                11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        manualSub.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams mslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mslp.topMargin = dp(3);
        manualSub.setLayoutParams(mslp);
        manualCol.addView(manualSub);
        manualRow.addView(manualCol);

        manualSwitch = new Switch(this);
        manualSwitch.setText("");
        manualSwitch.setShowText(false);
        manualSwitch.setChecked(prefs.getBoolean("manual_boot", false));
        if (Build.VERSION.SDK_INT >= 23) {
            int[][] states = new int[][]{
                    {-android.R.attr.state_checked},
                    {android.R.attr.state_checked}
            };
            manualSwitch.setThumbTintList(new ColorStateList(states, new int[]{P.MUTED, P.ACCENT}));
            manualSwitch.setTrackTintList(new ColorStateList(states, new int[]{
                    P.BORDER, UiKit.blend(P.CARD, P.ACCENT, 0.45f)}));
        }
        manualSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (settingUp) {
                    return;
                }
                prefs.edit().putBoolean("manual_boot", isChecked).apply();
            }
        });
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.leftMargin = dp(10);
        manualRow.addView(manualSwitch, swlp);
        card.addView(manualRow);

        detectBtn = UiKit.clickableText(this, "Detect Device", 14.5f, P.ACCENT, UiKit.bold(),
                P.ACCENT_SOFT, 12, UiKit.blend(P.ACCENT_SOFT, P.ACCENT, 0.14f), 0x3363A8FF);
        detectBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        detectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onDetectClicked();
            }
        });
        LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        detLp.topMargin = dp(12);
        card.addView(detectBtn, detLp);

        detectPanel = new LinearLayout(this);
        detectPanel.setOrientation(LinearLayout.VERTICAL);
        detectPanel.setBackground(UiKit.round(this, P.INPUT_BG, 14, P.BORDER, 1));
        detectPanel.setPadding(dp(12), dp(11), dp(12), dp(11));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(11);
        detectPanel.setLayoutParams(plp);
        detectPanel.setVisibility(View.GONE);

        LinearLayout detRow = new LinearLayout(this);
        detRow.setOrientation(LinearLayout.HORIZONTAL);
        detRow.setGravity(Gravity.CENTER_VERTICAL);
        detTitle = UiKit.textView(this, "ESP8266EX", 15f, P.TEXT, UiKit.medium());
        detRow.addView(detTitle);
        detChipId = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.mono());
        LinearLayout.LayoutParams cidLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cidLp.leftMargin = dp(8);
        detChipId.setLayoutParams(cidLp);
        detChipId.setSingleLine(true);
        detChipId.setEllipsize(android.text.TextUtils.TruncateAt.END);
        detRow.addView(detChipId);
        detPill = UiKit.textView(this, "Detected", 10.5f, P.GOOD, UiKit.bold());
        detPill.setGravity(Gravity.CENTER);
        detPill.setPadding(dp(9), dp(3), dp(9), dp(3));
        detPill.setBackground(UiKit.round(this, P.PILL_OK, 9, 0, 0));
        detRow.addView(detPill);
        detectPanel.addView(detRow);

        detMac = UiKit.textView(this, "", 12f, P.TEXT, UiKit.mono());
        LinearLayout.LayoutParams macLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        macLp.topMargin = dp(8);
        detMac.setLayoutParams(macLp);
        detectPanel.addView(detMac);

        detDetails = UiKit.textView(this, "", 12f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams ddLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ddLp.topMargin = dp(5);
        detDetails.setLayoutParams(ddLp);
        detectPanel.addView(detDetails);

        detFlash = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.mono());
        LinearLayout.LayoutParams dfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dfLp.topMargin = dp(4);
        detFlash.setLayoutParams(dfLp);
        detFlash.setLineSpacing(dp(1.5f), 1f);
        detectPanel.addView(detFlash);
        card.addView(detectPanel);

        detectHint = UiKit.textView(this,
                "Reads chip, MAC, crystal and flash size at 115200 baud. Nothing is written to flash.",
                11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        LinearLayout.LayoutParams dhlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dhlp2.topMargin = dp(8);
        detectHint.setLayoutParams(dhlp2);
        detectHint.setLineSpacing(dp(1.5f), 1f);
        card.addView(detectHint);

        return card;
    }

    private LinearLayout optionColumn(String label, Spinner spinner) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView l = UiKit.textView(this, label, 11.5f, P.MUTED, UiKit.medium());
        col.addView(l);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        col.addView(spinner, slp);
        return col;
    }

    private AdapterView.OnItemSelectedListener optionListener(final String key) {
        return new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (settingUp) {
                    return;
                }
                prefs.edit().putInt(key, position).apply();
                updatePlan();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
    }

    private LinearLayout buildCardOptions() {
        LinearLayout card = newCard();
        card.addView(cardHeader("3", "Flash options", "Optional overrides"));

        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(12);
        cols.setLayoutParams(clp);

        modeSpinner = makeSpinner(MODE_LABELS, false);
        freqSpinner = makeSpinner(FREQ_LABELS, false);
        sizeSpinner = makeSpinner(SIZE_LABELS, false);
        modeSpinner.setSelection(clampIndex(prefs.getInt("mode_idx", 0), MODE_LABELS.length), false);
        freqSpinner.setSelection(clampIndex(prefs.getInt("freq_idx", 0), FREQ_LABELS.length), false);
        sizeSpinner.setSelection(clampIndex(prefs.getInt("size_idx", 0), SIZE_LABELS.length), false);

        modeSpinner.setOnItemSelectedListener(optionListener("mode_idx"));
        freqSpinner.setOnItemSelectedListener(optionListener("freq_idx"));
        sizeSpinner.setOnItemSelectedListener(optionListener("size_idx"));

        LinearLayout modeCol = optionColumn("Mode", modeSpinner);
        LinearLayout freqCol = optionColumn("Frequency", freqSpinner);
        LinearLayout sizeCol = optionColumn("Flash size", sizeSpinner);

        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        c2.leftMargin = dp(8);
        LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        c3.leftMargin = dp(8);
        cols.addView(modeCol, c1);
        cols.addView(freqCol, c2);
        cols.addView(sizeCol, c3);
        card.addView(cols);

        planBox = UiKit.textView(this, "", 12.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        planBox.setLineSpacing(dp(2.5f), 1f);
        planBox.setPadding(dp(11), dp(10), dp(11), dp(10));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(12);
        planBox.setLayoutParams(plp);
        setPlanBox("neutral", "Choose a firmware .bin and/or a filesystem .bin to see the flash plan.");
        card.addView(planBox);

        card.addView(hDivider(16, 2));

        LinearLayout eraseLabel = labelRow("Full flash erase", "Destructive");
        card.addView(eraseLabel);

        TextView eraseWarn = UiKit.textView(this,
                "Erases the ENTIRE flash chip to blank (0xFF): firmware, filesystem, settings, "
                        + "Wi-Fi configuration and saved data. No firmware file is needed. "
                        + "The board will not boot until you flash firmware again.",
                11.5f, P.HELP_BAD_FG, UiKit.medium());
        eraseWarn.setBackground(UiKit.round(this, P.HELP_BAD_BG, 10, 0, 0));
        eraseWarn.setPadding(dp(10), dp(8), dp(10), dp(8));
        eraseWarn.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams ewlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ewlp.topMargin = dp(6);
        eraseWarn.setLayoutParams(ewlp);
        card.addView(eraseWarn);

        eraseBtn = UiKit.clickableText(this, "ERASE FULL FLASH", 14.5f, P.ON_ACCENT, UiKit.bold(),
                P.RED, 12, P.RED_ACTIVE, 0x40FFFFFF);
        eraseBtn.setGravity(Gravity.CENTER);
        eraseBtn.setLetterSpacing(0.06f);
        eraseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onEraseClicked();
            }
        });
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        eblp.topMargin = dp(10);
        card.addView(eraseBtn, eblp);

        return card;
    }

    private LinearLayout buildBottomCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.round(this, P.CARD, 18, P.BORDER, 1));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setElevation(dp(3));

        LinearLayout stageRow = new LinearLayout(this);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        stageRow.setGravity(Gravity.CENTER_VERTICAL);
        stageText = UiKit.textView(this, "Idle - nothing flashed yet.", 13.5f, P.TEXT, UiKit.medium());
        stageText.setMaxLines(2);
        stageText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        stageText.setLineSpacing(dp(1.5f), 1f);
        stageRow.addView(stageText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        percentText = UiKit.textView(this, "", 13.5f, P.ACCENT, UiKit.bold());
        percentText.setGravity(Gravity.END);
        percentText.setMinWidth(dp(42));
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptlp.leftMargin = dp(8);
        stageRow.addView(percentText, ptlp);
        card.addView(stageRow);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setProgressTintList(ColorStateList.valueOf(P.ACCENT));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(P.ACCENT));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(P.PROGRESS_TROUGH));
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        pblp.topMargin = dp(9);
        progressBar.setLayoutParams(pblp);
        card.addView(progressBar);

        hintText = UiKit.textView(this, "", 11.5f, P.MUTED, UiKit.sans(Typeface.NORMAL));
        hintText.setLineSpacing(dp(2), 1f);
        hintText.setMaxLines(3);
        hintText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(8);
        hintText.setLayoutParams(hlp);
        card.addView(hintText);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        buttons.setLayoutParams(blp);

        stopBtn = UiKit.textView(this, "STOP", 14.5f, P.ON_ACCENT, UiKit.bold());
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setLetterSpacing(0.06f);
        stopBtn.setClickable(true);
        stopBtn.setFocusable(true);
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStopClicked();
            }
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(0, dp(52), 0.38f);
        buttons.addView(stopBtn, sblp);

        flashBtn = UiKit.textView(this, "FLASH", 16f, P.ON_ACCENT, UiKit.bold());
        flashBtn.setGravity(Gravity.CENTER);
        flashBtn.setLetterSpacing(0.08f);
        flashBtn.setClickable(true);
        flashBtn.setFocusable(true);
        flashBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onFlashClicked();
            }
        });
        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(0, dp(52), 0.62f);
        fblp.leftMargin = dp(10);
        buttons.addView(flashBtn, fblp);
        card.addView(buttons);

        return card;
    }

    private LinearLayout buildFlashPage() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        flashScroll = new ScrollView(this);
        flashScroll.setVerticalScrollBarEnabled(false);
        flashScroll.setClipToPadding(false);
        flashScroll.setFillViewport(false);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(14), dp(8), dp(14), dp(4));
        inner.addView(buildCardFiles());
        inner.addView(buildCardConnection());
        inner.addView(buildCardOptions());
        flashScroll.addView(inner, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(flashScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = buildBottomCard();
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(14);
        blp.rightMargin = dp(14);
        blp.topMargin = dp(2);
        blp.bottomMargin = dp(10);
        container.addView(bottom, blp);
        return container;
    }

    private TextView makeLogButton(String label, View.OnClickListener listener) {
        TextView b = UiKit.clickableText(this, label, 11.5f, P.LOG_BTN_FG, UiKit.bold(),
                P.LOG_BTN_BG, 10, UiKit.blend(P.LOG_BTN_BG, P.LOG_FG, 0.16f), 0x33FFFFFF);
        b.setPadding(dp(11), 0, dp(11), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout buildLogPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        page.setPadding(dp(14), dp(8), dp(14), dp(10));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.round(this, P.LOG_BG, 18, P.BORDER, 1));
        card.setPadding(dp(12), dp(12), dp(12), dp(6));
        card.setElevation(dp(1.5f));
        card.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = UiKit.textView(this, "Activity log", 15f, P.LOG_FG, UiKit.medium());
        toolbar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        toolbar.addView(makeLogButton("Copy", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyLog();
            }
        }));
        toolbar.addView(makeLogButton("Share", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLog();
            }
        }));
        toolbar.addView(makeLogButton("Clear", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearLog();
            }
        }));
        card.addView(toolbar);

        String path = logBook.file() != null ? logBook.file().getAbsolutePath() : "";
        TextView pathView = UiKit.textView(this, "Saved to " + path, 10f, P.LOG_PATH_FG, UiKit.mono());
        pathView.setMaxLines(2);
        pathView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams pathLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pathLp.topMargin = dp(7);
        pathView.setLayoutParams(pathLp);
        card.addView(pathView);

        logScroll = new ScrollView(this);
        logScroll.setVerticalScrollBarEnabled(false);
        logScroll.setFillViewport(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(10);
        logScroll.setLayoutParams(slp);

        logText = new TextView(this);
        logText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logText.setTextColor(P.LOG_FG);
        logText.setTypeface(UiKit.mono());
        logText.setLineSpacing(dp(2.5f), 1f);
        logText.setTextIsSelectable(true);
        logText.setPadding(0, 0, 0, dp(8));
        logScroll.addView(logText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(logScroll);

        page.addView(card);
        return page;
    }

    /** Spinner adapter with a custom selected row (text + chevron) and clean dropdown rows. */
    static class StyledSpinnerAdapter extends ArrayAdapter<String> {
        private final Palette p;
        private final boolean empty;
        private final Context ctx;

        StyledSpinnerAdapter(Context context, Palette palette, String[] items, boolean empty) {
            super(context, 0, items);
            this.ctx = context;
            this.p = palette;
            this.empty = empty;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(UiKit.dp(ctx, 44));
            row.setPadding(UiKit.dp(ctx, 12), 0, UiKit.dp(ctx, 10), 0);

            TextView tv = new TextView(ctx);
            tv.setText(getItem(position));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setTextColor(empty ? p.MUTED : p.TEXT);
            tv.setTypeface(UiKit.medium());
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView arrow = new ImageView(ctx);
            arrow.setImageResource(R.drawable.ic_chevron_down);
            arrow.setColorFilter(p.MUTED, PorterDuff.Mode.SRC_IN);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    UiKit.dp(ctx, 16), UiKit.dp(ctx, 16));
            alp.leftMargin = UiKit.dp(ctx, 4);
            row.addView(arrow, alp);
            return row;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            TextView tv = new TextView(ctx);
            tv.setText(getItem(position));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setTextColor(empty ? p.MUTED : p.TEXT);
            tv.setTypeface(UiKit.sans(Typeface.NORMAL));
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12));
            tv.setBackgroundColor(Color.TRANSPARENT);
            return tv;
        }
    }

    // ------------------------------------------------------------------
    // State restore / theme
    // ------------------------------------------------------------------

    private void restoreState() {
        fwUri = prefs.getString("fw_uri", "");
        fsUri = prefs.getString("fs_uri", "");
        fullUri = prefs.getString("full_uri", "");
        fwName = prefs.getString("fw_name", "");
        fsName = prefs.getString("fs_name", "");
        fullName = prefs.getString("full_name", "");
        fwEnabled = prefs.getBoolean("fw_enabled", true);
        fsEnabled = prefs.getBoolean("fs_enabled", true);
        flashMode = prefs.getString("flash_mode", MODE_SPLIT);
        if (!MODE_FULL.equals(flashMode)) {
            flashMode = MODE_SPLIT;
        }
        contentUiGuard = true;
        if (fwSwitch != null) {
            fwSwitch.setChecked(fwEnabled);
        }
        if (fsSwitch != null) {
            fsSwitch.setChecked(fsEnabled);
        }
        contentUiGuard = false;
        updateContentUi();
        selectedPortKey = prefs.getString("port_key", "");
        if (fwUri == null) {
            fwUri = "";
        }
        if (fsUri == null) {
            fsUri = "";
        }
        if (fullUri == null) {
            fullUri = "";
        }
        if (fwName == null) {
            fwName = "";
        }
        if (fsName == null) {
            fsName = "";
        }
        if (fullName == null) {
            fullName = "";
        }
        if (selectedPortKey == null) {
            selectedPortKey = "";
        }
    }

    private void toggleTheme() {
        if (busy) {
            toast("Wait for the current job to finish before changing the theme.");
            return;
        }
        if (loadingFiles()) {
            // Recreating now would drop the file that is still being read (its URI
            // is only persisted once loading succeeds).
            toast("Wait for the selected file to finish loading before changing the theme.");
            return;
        }
        dark = !dark;
        prefs.edit().putBoolean("dark", dark).apply();
        appendLog("dim", "");
        appendLog("info", "Theme changed to " + (dark ? "dark" : "light") + ".");
        recreate();
    }

    private void toast(String message) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------
    // USB: receiver, permission, enumeration
    // ------------------------------------------------------------------

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || destroyed) {
                return;
            }
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                UsbDevice device = null;
                try {
                    device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                } catch (RuntimeException ignored) {
                }
                int pending = pendingPermissionAction;
                pendingPermissionAction = ACTION_NONE;
                if (granted) {
                    String who = device != null
                            ? String.format(Locale.US, "%04x:%04x", device.getVendorId(), device.getProductId())
                            : "USB device";
                    appendLog("ok", "USB permission granted for " + who + ".");
                    refreshPorts(false);
                    if (pending == ACTION_FLASH) {
                        startFlashJob();
                    } else if (pending == ACTION_DETECT) {
                        startDetectJob();
                    } else if (pending == ACTION_ERASE) {
                        startEraseJob();
                    }
                } else {
                    appendLog("warn", "USB permission denied.");
                    refreshPorts(false);
                    final int retryAction = pending;
                    if (retryAction == ACTION_FLASH || retryAction == ACTION_DETECT || retryAction == ACTION_ERASE) {
                        showDialog("USB permission needed",
                                "Android denied access to the USB serial device, so the board cannot be reached.\n\n"
                                        + "Try again and choose \"OK\" in the system USB permission dialog. If you "
                                        + "previously chose \"Cancel\" permanently, unplug and replug the board first.",
                                "Try again", new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!destroyed && !busy) {
                                            ensurePermissionThen(retryAction);
                                        }
                                    }
                                },
                                "Close", null, P.ACCENT);
                    }
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                appendLog("info", "USB device attached.");
                if (!busy) {
                    refreshPorts(false);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                appendLog("warn", "USB device detached.");
                if (!busy) {
                    refreshPorts(false);
                }
            }
        }
    };

    private void registerUsbReceiver() {
        if (usbReceiverRegistered) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_USB_PERMISSION);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(usbReceiver, filter);
            }
            usbReceiverRegistered = true;
        } catch (RuntimeException ignored) {
        }
    }

    private void refreshPorts(boolean userAction) {
        if (deviceSpinner == null || busy) {
            return;
        }
        List<UsbPorts.Entry> found = UsbPorts.list(usbManager);
        boolean empty = found.isEmpty();
        String[] labels;
        if (empty) {
            labels = new String[]{"No USB serial device"};
        } else {
            labels = new String[found.size()];
            for (int i = 0; i < found.size(); i++) {
                labels[i] = found.get(i).label;
            }
        }

        int index = -1;
        String preferred = selectedPortKey;
        if (!empty) {
            if (preferred != null && preferred.length() > 0) {
                for (int i = 0; i < found.size(); i++) {
                    if (found.get(i).key.equals(preferred)) {
                        index = i;
                        break;
                    }
                }
            }
            if (index < 0) {
                String saved = prefs.getString("port_key", "");
                for (int i = 0; i < found.size(); i++) {
                    if (found.get(i).key.equals(saved)) {
                        index = i;
                        break;
                    }
                }
            }
            if (index < 0) {
                index = 0;
            }
            selectedPortKey = found.get(index).key;
            if (!selectedPortKey.equals(prefs.getString("port_key", ""))) {
                // Keep the saved key in sync with the visible selection so a theme
                // recreation restores the same device and detected-chip panel.
                prefs.edit().putString("port_key", selectedPortKey).apply();
            }
        } else {
            selectedPortKey = "";
        }
        usbEntries = found;

        updatingDeviceSpinner = true;
        try {
            deviceSpinner.setAdapter(new StyledSpinnerAdapter(this, P, labels, empty));
            if (index >= 0) {
                deviceSpinner.setSelection(index, false);
            }
        } catch (RuntimeException ignored) {
        } finally {
            updatingDeviceSpinner = false;
        }

        if (empty) {
            boolean hasHost = false;
            try {
                hasHost = getPackageManager().hasSystemFeature(
                        android.content.pm.PackageManager.FEATURE_USB_HOST);
            } catch (RuntimeException ignored) {
            }
            if (!hasHost) {
                deviceHint.setText("This phone does not report USB-OTG host support. A USB-OTG adapter "
                        + "(and a phone that supports USB host mode) is required to flash a board.");
            } else {
                deviceHint.setText("No USB serial adapter found. Connect the ESP8266 board through a "
                        + "USB-OTG adapter (CH340, CP210x, FTDI, PL2303 or CDC ACM), then tap refresh.");
            }
        } else if (usbEntries.size() == 1) {
            deviceHint.setText("1 USB serial port found. Android asks for USB permission the first time "
                    + "you detect or flash.");
        } else {
            deviceHint.setText(usbEntries.size() + " serial ports found. Pick your board's adapter; "
                    + "Android asks for USB permission the first time you detect or flash.");
        }

        if (userAction) {
            appendLog("dim", "USB refresh: " + (empty ? "no serial ports found."
                    : usbEntries.size() + " serial port(s) found."));
        }
        updateDetectedPanel();
        updatePlan();
    }

    private void resetStalePermissionRequest() {
        // A pending request from a previous interaction must never auto-run after an unrelated click.
        pendingPermissionAction = ACTION_NONE;
    }

    private void onRefreshClicked() {
        if (busy) {
            toast("A job is in progress. Wait or stop it first.");
            return;
        }
        resetStalePermissionRequest();
        hideKeyboard();
        refreshPorts(true);
        updateControls();
        toast(usbEntries.isEmpty() ? "No USB serial device found"
                : usbEntries.size() + " serial port(s) found");
    }

    // ------------------------------------------------------------------
    // File slots (SAF picker + background loading)
    // ------------------------------------------------------------------

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        int slot;
        if (requestCode == REQ_FW) {
            slot = SLOT_FW;
        } else if (requestCode == REQ_FS) {
            slot = SLOT_FS;
        } else if (requestCode == REQ_FULL) {
            slot = SLOT_FULL;
        } else {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        if (destroyed) {
            return;
        }
        if (busy) {
            // The picker can only return while a job runs in multi-window mode; never
            // swap the image slots under a running flash job.
            toast("A job is in progress. Pick the file again after it finishes.");
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Some providers do not offer persistable grants; the file still works this session.
        }
        String old = slot == SLOT_FULL ? fullUri : (slot == SLOT_FS ? fsUri : fwUri);
        if (old != null && old.length() > 0 && !old.equals(uri.toString())) {
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(old),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        hideKeyboard();
        startSlotLoad(uri, slot, false, null);
    }

    private void pickFile(int requestCode) {
        if (busy) {
            toast("Wait for the current job to finish.");
            return;
        }
        hideKeyboard();
        String what = requestCode == REQ_FULL ? "full-program"
                : (requestCode == REQ_FS ? "filesystem" : "firmware");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, requestCode);
            appendLog("dim", "Opening file picker for " + what + " image...");
        } catch (ActivityNotFoundException anfe) {
            showDialog("No file picker",
                    "Android did not provide a file picker on this device. Install or enable a file manager "
                            + "(DocumentsUI) and try again.",
                    "OK", null, null, null, P.RED);
        } catch (RuntimeException re) {
            showDialog("Could not open file picker", String.valueOf(re.getMessage()),
                    "OK", null, null, null, P.RED);
        }
    }

    static final class LoadResult {
        byte[] data;
        String name;
        String error;
    }

    private String queryColumn(Uri uri, String column) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{column}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(column);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    return cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private LoadResult readSlotFile(Uri uri, String fallbackName, String defaultName) {
        LoadResult out = new LoadResult();
        String name = null;
        long declared = -1;
        try {
            name = queryColumn(uri, OpenableColumns.DISPLAY_NAME);
            String sizeText = queryColumn(uri, OpenableColumns.SIZE);
            if (sizeText != null) {
                try {
                    declared = Long.parseLong(sizeText.trim());
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (RuntimeException ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = fallbackName != null && fallbackName.trim().length() > 0 ? fallbackName : defaultName;
        }
        out.name = name;
        if (declared > FlashRules.MAX_FLASH_BYTES) {
            out.error = "\"" + name + "\" is " + FlashRules.humanSize(declared)
                    + ", which is larger than the 16 MB maximum this app can flash.";
            return out;
        }
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) {
                out.error = "Could not open \"" + name + "\". Pick the file again.";
                return out;
            }
            // Providers usually report the exact size; pre-sizing avoids repeated
            // reallocations for multi-megabyte images (the cap is 16 MB).
            int initial = declared > 0 && declared <= FlashRules.MAX_FLASH_BYTES ? (int) declared : 65536;
            ByteArrayOutputStream bos = new ByteArrayOutputStream(initial);
            byte[] buffer = new byte[65536];
            long total = 0;
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > FlashRules.MAX_FLASH_BYTES) {
                    out.error = "\"" + name + "\" is larger than 16 MB. This app only flashes BIN images up "
                            + "to 16 MB (the largest ESP8266 flash size).";
                    return out;
                }
                bos.write(buffer, 0, n);
            }
            byte[] data = bos.toByteArray();
            if (data.length == 0) {
                out.error = "\"" + name + "\" is empty (0 bytes).";
                return out;
            }
            out.data = data;
            return out;
        } catch (SecurityException se) {
            out.error = "Android no longer allows reading \"" + name + "\". Pick the file again.";
            return out;
        } catch (Exception e) {
            String m = e.getMessage();
            out.error = "Could not read \"" + name + "\": "
                    + (m == null || m.trim().isEmpty() ? e.getClass().getSimpleName() : m);
            return out;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String slotUriKey(int slot) {
        return slot == SLOT_FULL ? "full_uri" : (slot == SLOT_FS ? "fs_uri" : "fw_uri");
    }

    private static String slotNameKey(int slot) {
        return slot == SLOT_FULL ? "full_name" : (slot == SLOT_FS ? "fs_name" : "fw_name");
    }

    private static String slotKindLabel(int slot) {
        return slot == SLOT_FULL ? "full-program" : (slot == SLOT_FS ? "filesystem" : "firmware");
    }

    private void startSlotLoad(final Uri uri, final int slot, final boolean restored, final String restoredName) {
        final int token;
        if (slot == SLOT_FULL) {
            token = ++fullLoadToken;
            fullLoading = true;
        } else if (slot == SLOT_FS) {
            token = ++fsLoadToken;
            fsLoading = true;
        } else {
            token = ++fwLoadToken;
            fwLoading = true;
        }
        refreshFileSlotsUi();
        updatePlan();
        final String fallback = restored ? restoredName : null;
        final ExecutorService exec = fileExecutor;
        if (exec == null) {
            return;
        }
        exec.execute(new Runnable() {
            @Override
            public void run() {
                final String defaultName = slot == SLOT_FULL ? "full-program.bin"
                        : (slot == SLOT_FS ? "filesystem.bin" : "firmware.bin");
                final LoadResult lr = readSlotFile(uri, fallback, defaultName);
                Runnable deliver = new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) {
                            return;
                        }
                        int current = slot == SLOT_FULL ? fullLoadToken
                                : (slot == SLOT_FS ? fsLoadToken : fwLoadToken);
                        if (token != current) {
                            return;
                        }
                        if (slot == SLOT_FULL) {
                            fullLoading = false;
                        } else if (slot == SLOT_FS) {
                            fsLoading = false;
                        } else {
                            fwLoading = false;
                        }
                        String kind = slotKindLabel(slot);
                        if (lr.error != null) {
                            appendLog("err", "Could not load " + kind + " image: " + lr.error);
                            if (restored) {
                                if (slot == SLOT_FULL) {
                                    fullUri = "";
                                    fullName = "";
                                    fullData = null;
                                } else if (slot == SLOT_FS) {
                                    fsUri = "";
                                    fsName = "";
                                    fsData = null;
                                } else {
                                    fwUri = "";
                                    fwName = "";
                                    fwData = null;
                                }
                                prefs.edit()
                                        .remove(slotUriKey(slot))
                                        .remove(slotNameKey(slot))
                                        .apply();
                                try {
                                    getContentResolver().releasePersistableUriPermission(uri,
                                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } catch (Exception ignored) {
                                    // Not every provider grants persistable permissions.
                                }
                            }
                            refreshFileSlotsUi();
                            updatePlan();
                            showDialog("Could not load file", lr.error, "OK", null, null, null, P.RED);
                        } else {
                            boolean wasOff = slot == SLOT_FS ? !fsEnabled
                                    : (slot == SLOT_FW ? !fwEnabled : false);
                            if (slot == SLOT_FULL) {
                                fullData = lr.data;
                                fullName = lr.name;
                                fullUri = uri.toString();
                            } else if (slot == SLOT_FS) {
                                fsData = lr.data;
                                fsName = lr.name;
                                fsUri = uri.toString();
                            } else {
                                fwData = lr.data;
                                fwName = lr.name;
                                fwUri = uri.toString();
                            }
                            prefs.edit()
                                    .putString(slotUriKey(slot), uri.toString())
                                    .putString(slotNameKey(slot), lr.name)
                                    .apply();
                            if (wasOff) {
                                setOptionChecked(slot == SLOT_FS, true);
                                appendLog("info", (slot == SLOT_FS ? "LittleFS/SPIFFS" : "Firmware.bin")
                                        + " turned ON for the newly selected image.");
                            }
                            String where = "";
                            if (slot == SLOT_FS && addrFs != null) {
                                where = " at " + addrFs.getText().toString().trim();
                            } else if (slot == SLOT_FULL && addrFull != null) {
                                where = " at " + addrFull.getText().toString().trim();
                            }
                            appendLog("ok", "Loaded " + kind + " image: " + lr.name + " ("
                                    + FlashRules.humanSize(lr.data.length) + ")" + where);
                            refreshFileSlotsUi();
                            updatePlan();
                        }
                    }
                };
                if (main != null) {
                    main.post(deliver);
                }
            }
        });
    }

    private void clearSlot(final int slot) {
        if (busy) {
            toast("Wait for the current job to finish.");
            return;
        }
        String old;
        if (slot == SLOT_FULL) {
            fullLoadToken++;
            fullLoading = false;
            fullData = null;
            fullName = "";
            old = fullUri;
            fullUri = "";
        } else if (slot == SLOT_FS) {
            fsLoadToken++;
            fsLoading = false;
            fsData = null;
            fsName = "";
            old = fsUri;
            fsUri = "";
        } else {
            fwLoadToken++;
            fwLoading = false;
            fwData = null;
            fwName = "";
            old = fwUri;
            fwUri = "";
        }
        prefs.edit().remove(slotUriKey(slot)).remove(slotNameKey(slot)).apply();
        if (old != null && old.length() > 0) {
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(old),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        appendLog("info", "Removed " + slotKindLabel(slot) + " image.");
        refreshFileSlotsUi();
        updatePlan();
        updateControls();
        updateDetectedPanel();
    }

    private void refreshFileSlotsUi() {
        if (fwNameView == null || fullNameView == null) {
            return;
        }
        if (fullLoading) {
            fullNameView.setText("Loading full program\u2026");
            fullNameView.setTextColor(P.MUTED);
            fullDescView.setText("Reading the selected file from storage\u2026");
            fullIcon.setColorFilter(P.MUTED, PorterDuff.Mode.SRC_IN);
            fullClear.setVisibility(View.GONE);
            fullWarn.setVisibility(View.GONE);
            fullKeep.setVisibility(View.VISIBLE);
        } else if (fullData != null) {
            fullNameView.setText(displayFullName());
            fullNameView.setTextColor(P.TEXT);
            fullDescView.setText("Merged full program \u00b7 " + FlashRules.describeFirmware(fullData));
            fullIcon.setColorFilter(P.GOOD, PorterDuff.Mode.SRC_IN);
            fullClear.setVisibility(View.VISIBLE);
            fullWarn.setVisibility(View.VISIBLE);
            fullKeep.setVisibility(View.GONE);
        } else {
            fullNameView.setText("Choose full program .bin");
            fullNameView.setTextColor(P.TEXT);
            fullDescView.setText("Tap to pick one merged full-program image (firmware + filesystem).");
            fullIcon.setColorFilter(P.GOOD, PorterDuff.Mode.SRC_IN);
            fullClear.setVisibility(View.GONE);
            fullWarn.setVisibility(View.GONE);
            fullKeep.setVisibility(View.VISIBLE);
        }
        if (fwLoading) {
            fwNameView.setText("Loading firmware\u2026");
            fwNameView.setTextColor(P.MUTED);
            fwDescView.setText("Reading the selected file from storage\u2026");
            fwIcon.setColorFilter(P.MUTED, PorterDuff.Mode.SRC_IN);
            fwClear.setVisibility(View.GONE);
        } else if (fwData != null) {
            fwNameView.setText(displayFwName());
            fwNameView.setTextColor(fwEnabled ? P.TEXT : P.MUTED);
            fwDescView.setText(fwEnabled ? FlashRules.describeFirmware(fwData)
                    : "Turned off - skipped. Turn on Firmware.bin to include this image.");
            fwIcon.setColorFilter(fwEnabled ? P.ACCENT : P.MUTED, PorterDuff.Mode.SRC_IN);
            fwClear.setVisibility(View.VISIBLE);
        } else {
            fwNameView.setText("Choose firmware .bin");
            fwNameView.setTextColor(fwEnabled ? P.TEXT : P.MUTED);
            fwDescView.setText(fwEnabled
                    ? "Tap to pick the firmware image. Leave empty to flash only a filesystem image."
                    : "Firmware.bin is off - skipped. Turn on the switch to include firmware.");
            fwIcon.setColorFilter(fwEnabled ? P.ACCENT : P.MUTED, PorterDuff.Mode.SRC_IN);
            fwClear.setVisibility(View.GONE);
        }

        if (fsLoading) {
            fsNameView.setText("Loading filesystem\u2026");
            fsNameView.setTextColor(P.MUTED);
            fsDescView.setText("Reading the selected file from storage\u2026");
            fsIcon.setColorFilter(P.MUTED, PorterDuff.Mode.SRC_IN);
            fsClear.setVisibility(View.GONE);
            fsWarn.setVisibility(View.GONE);
            fsKeep.setVisibility(View.VISIBLE);
            fsKeep.setText("Leave this slot empty to keep the board's current filesystem and settings.");
        } else if (fsData != null) {
            fsNameView.setText(displayFsName());
            fsNameView.setTextColor(fsEnabled ? P.TEXT : P.MUTED);
            fsDescView.setText(fsEnabled ? FlashRules.describeFilesystem(fsData)
                    : "Turned off - skipped. Turn on LittleFS/SPIFFS to include this image.");
            fsIcon.setColorFilter(fsEnabled ? P.WARN : P.MUTED, PorterDuff.Mode.SRC_IN);
            fsClear.setVisibility(View.VISIBLE);
            fsWarn.setVisibility(fsEnabled ? View.VISIBLE : View.GONE);
            fsKeep.setVisibility(fsEnabled ? View.GONE : View.VISIBLE);
            if (!fsEnabled) {
                fsKeep.setText("LittleFS/SPIFFS is off - the board's existing filesystem and settings are kept.");
            }
        } else {
            fsNameView.setText("Choose filesystem .bin");
            fsNameView.setTextColor(fsEnabled ? P.TEXT : P.MUTED);
            fsDescView.setText(fsEnabled
                    ? "Tap to pick a LittleFS/SPIFFS image. Leave empty to keep the board's current filesystem."
                    : "LittleFS/SPIFFS is off - skipped. The board's current filesystem is kept.");
            fsIcon.setColorFilter(fsEnabled ? P.WARN : P.MUTED, PorterDuff.Mode.SRC_IN);
            fsClear.setVisibility(View.GONE);
            fsWarn.setVisibility(View.GONE);
            fsKeep.setVisibility(View.VISIBLE);
            fsKeep.setText(fsEnabled
                    ? "Leave this slot empty to keep the board's current filesystem and settings."
                    : "LittleFS/SPIFFS is off - the board's current filesystem and settings are kept.");
        }
        updateContentUi();
    }

    // ------------------------------------------------------------------
    // Plan validation, plan box and button states
    // ------------------------------------------------------------------

    private void showErrors(String fwErr, String fsErr) {
        if (fwError != null) {
            if (fwErr != null && fwErr.length() > 0) {
                fwError.setText(fwErr);
                fwError.setVisibility(View.VISIBLE);
            } else {
                fwError.setVisibility(View.GONE);
            }
        }
        if (fsError != null) {
            if (fsErr != null && fsErr.length() > 0) {
                fsError.setText(fsErr);
                fsError.setVisibility(View.VISIBLE);
            } else {
                fsError.setVisibility(View.GONE);
            }
        }
    }

    private void setFullError(String msg) {
        if (fullError == null) {
            return;
        }
        if (msg != null && msg.length() > 0) {
            fullError.setText(msg);
            fullError.setVisibility(View.VISIBLE);
        } else {
            fullError.setVisibility(View.GONE);
        }
    }

    private void setPlanBox(String kind, String message) {
        planMessage = message;
        if (planBox == null) {
            return;
        }
        planBox.setText(message == null ? "" : message);
        if ("bad".equals(kind)) {
            planBox.setTextColor(P.HELP_BAD_FG);
            planBox.setBackground(UiKit.round(this, P.HELP_BAD_BG, 11, 0, 0));
        } else if ("warn".equals(kind)) {
            planBox.setTextColor(P.HELP_WARN_FG);
            planBox.setBackground(UiKit.round(this, P.HELP_WARN_BG, 11, 0, 0));
        } else if ("ok".equals(kind)) {
            planBox.setTextColor(P.HELP_OK_FG);
            planBox.setBackground(UiKit.round(this, P.HELP_OK_BG, 11, 0, 0));
        } else {
            planBox.setTextColor(P.MUTED);
            planBox.setBackground(UiKit.round(this, P.INPUT_BG, 11, P.BORDER, 1));
        }
    }

    private void updatePlan() {
        if (planBox == null || addrFw == null || addrFs == null || addrFull == null) {
            return;
        }
        planOk = false;
        planHint = "";

        if (loadingFiles()) {
            setPlanBox("neutral", "Loading the selected file\u2026");
            showErrors("", "");
            setFullError("");
            updateControls();
            if (!busy) {
                updateIdleHint();
            }
            return;
        }

        boolean full = isFullMode();
        List<FlashEntry> entries = new ArrayList<FlashEntry>();
        String kindLabel;
        if (full) {
            showErrors("", "");
            if (fullData == null) {
                setFullError("");
                String missing = "Full Program is selected. Choose one merged full-program .bin to see the flash plan.";
                setPlanBox("neutral", missing);
                planHint = missing;
                updateControls();
                if (!busy) {
                    updateIdleHint();
                }
                return;
            }
            int fullAddr;
            try {
                fullAddr = FlashRules.parseHexAddress(addrFull.getText().toString());
            } catch (IllegalArgumentException iae) {
                setFullError("Full program address: " + iae.getMessage());
                setPlanBox("bad", "Cannot flash:\n\u2022 Fix the highlighted flash address above.");
                planHint = "Flash addresses look like 0x000000 and must be 4-byte aligned.";
                updateControls();
                if (!busy) {
                    updateIdleHint();
                }
                return;
            }
            setFullError("");
            entries.add(new FlashEntry(displayFullName(), fullAddr, fullData));
            kindLabel = " (Full Program)";
        } else {
            setFullError("");
            boolean fwActive = fwEnabled && fwData != null;
            boolean fsActive = fsEnabled && fsData != null;
            if (!fwEnabled && !fsEnabled) {
                setPlanBox("bad", "Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.");
                planHint = "Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.";
                showErrors("", "");
                updateControls();
                if (!busy) {
                    updateIdleHint();
                }
                return;
            }
            if (!fwActive && !fsActive) {
                String missing;
                if (fwEnabled && fsEnabled) {
                    missing = "Choose a firmware .bin and/or a filesystem .bin to see the flash plan.";
                } else if (fwEnabled) {
                    missing = "Firmware.bin is ON. Choose a firmware .bin to see the flash plan.";
                } else {
                    missing = "LittleFS/SPIFFS is ON. Choose a filesystem .bin to see the flash plan.";
                }
                setPlanBox("neutral", missing);
                planHint = missing;
                showErrors("", "");
                updateControls();
                if (!busy) {
                    updateIdleHint();
                }
                return;
            }

            String fwErr = "";
            String fsErr = "";
            int fwAddr = 0;
            int fsAddr = 0;
            if (fwActive) {
                try {
                    fwAddr = FlashRules.parseHexAddress(addrFw.getText().toString());
                } catch (IllegalArgumentException iae) {
                    fwErr = "Firmware address: " + iae.getMessage();
                }
            }
            if (fsActive) {
                try {
                    fsAddr = FlashRules.parseHexAddress(addrFs.getText().toString());
                } catch (IllegalArgumentException iae) {
                    fsErr = "Filesystem address: " + iae.getMessage();
                }
            }
            if (fwErr.length() > 0 || fsErr.length() > 0) {
                showErrors(fwErr, fsErr);
                setPlanBox("bad", "Cannot flash:\n\u2022 Fix the highlighted flash address above.");
                planHint = "Flash addresses look like 0x000000 and must be 4-byte aligned.";
                updateControls();
                if (!busy) {
                    updateIdleHint();
                }
                return;
            }
            showErrors("", "");
            if (fwActive) {
                entries.add(new FlashEntry(displayFwName(), fwAddr, fwData));
            }
            if (fsActive) {
                entries.add(new FlashEntry(displayFsName(), fsAddr, fsData));
            }
            kindLabel = (fwActive && fsActive) ? " (Firmware + LittleFS)"
                    : (fwActive ? " (firmware only)" : " (filesystem only)");
        }
        ChipInfo info = (lastDetected != null && lastDetectedKey.equals(selectedPortKey))
                ? lastDetected : null;
        final FlashRules.Effective eff;
        try {
            eff = FlashRules.effectiveSettings(currentOptions(), info, entries);
        } catch (RuntimeException re) {
            setPlanBox("bad", "Cannot flash: " + re.getMessage());
            planHint = "Check the flash options above.";
            updateControls();
            if (!busy) {
                updateIdleHint();
            }
            return;
        }
        List<String> problems = FlashRules.validateEntries(entries, eff.flashBytes);
        if (!problems.isEmpty()) {
            StringBuilder sb = new StringBuilder("Cannot flash:");
            for (String p : problems) {
                sb.append("\n\u2022 ").append(p);
            }
            setPlanBox("bad", sb.toString());
            planHint = "Adjust the file, address or flash size override so everything fits without overlap.";
            updateControls();
            if (!busy) {
                updateIdleHint();
            }
            return;
        }

        long total = 0;
        StringBuilder sb = new StringBuilder("Ready to flash").append(kindLabel).append("\n");
        for (int i = 0; i < entries.size(); i++) {
            FlashEntry e = entries.get(i);
            total += e.data.length;
            if (i > 0) {
                sb.append("\n");
            }
            sb.append("\u2022 ").append(e.name).append(" \u2192 ")
                    .append(FlashRules.formatAddress(e.address))
                    .append("  \u00b7  ").append(FlashRules.humanSize(e.data.length));
        }
        sb.append("\nMode ").append(eff.mode.toUpperCase(Locale.US))
                .append(eff.modeAuto ? " (auto)" : "")
                .append("  \u00b7  ").append(FlashRules.freqDisplay(eff.freq))
                .append(eff.freqAuto ? " (auto)" : "")
                .append("  \u00b7  ").append(eff.flashSize)
                .append(" flash");
        if (eff.sizeAuto) {
            sb.append(info != null ? " (detected)" : " (auto)");
        }
        sb.append("\nTotal ").append(FlashRules.humanSize(total)).append("  \u00b7  target ")
                .append(FlashRules.sizeName(eff.flashBytes));
        // An ON option without a selected file is skipped with an explicit note
        // rather than blocking the other option.
        if (full) {
            sb.append("\nNote: Full Program replaces all firmware, filesystem, settings and saved data on the board.");
        } else {
            if (fwEnabled && fwData == null) {
                sb.append("\nNote: Firmware.bin is ON but no firmware file is selected - skipped.");
            }
            if (fsEnabled && fsData == null) {
                sb.append("\nNote: LittleFS/SPIFFS is ON but no filesystem file is selected - skipped.");
            }
            if (fwData != null && !fwEnabled) {
                sb.append("\nNote: Firmware image is loaded but turned off - skipped.");
            }
            if (fsData != null && !fsEnabled) {
                sb.append("\nNote: Filesystem image is loaded but turned off - skipped.");
            }
        }

        String modeTxt = eff.mode.toUpperCase(Locale.US) + (eff.modeAuto ? " (auto)" : "");
        String freqTxt = FlashRules.freqDisplay(eff.freq) + (eff.freqAuto ? " (auto)" : "");
        String sizeTxt = eff.flashSize + " flash" + (eff.sizeAuto ? (info != null ? " (detected)" : " (auto)") : "");
        planHint = "Mode " + modeTxt + " \u00b7 " + freqTxt + " \u00b7 " + sizeTxt
                + "\n" + FlashRules.humanSize(total) + " will be written and verified (MD5).";

        planOk = true;
        setPlanBox("ok", sb.toString());
        updateControls();
        if (!busy) {
            updateIdleHint();
        }
    }

    private void updateIdleHint() {
        if (hintText == null || busy) {
            return;
        }
        if (loadingFiles()) {
            setHint("Loading the selected file\u2026");
        } else if (isFullMode()) {
            if (fullData == null) {
                setHint("Pick one merged full-program .bin to flash, select the USB device, then tap FLASH.");
            } else if (!planOk) {
                setHint(planHint.length() > 0 ? planHint : "Fix the flash plan above before flashing.");
            } else if (selectedPortKey.length() == 0) {
                setHint("Image ready. Connect the board through USB-OTG and select its USB serial device.");
            } else {
                setHint(planHint);
            }
        } else if (!fwEnabled && !fsEnabled) {
            setHint("Turn on Firmware.bin or LittleFS/SPIFFS to choose what to flash.");
        } else if ((!fwEnabled || fwData == null) && (!fsEnabled || fsData == null)) {
            setHint("Pick a firmware .bin, a filesystem .bin, or both, select the USB device, then tap FLASH. To wipe the whole chip instead, use ERASE FULL FLASH in Flash options.");
        } else if (!planOk) {
            setHint(planHint.length() > 0 ? planHint : "Fix the flash plan above before flashing.");
        } else if (selectedPortKey.length() == 0) {
            setHint("Image ready. Connect the board through USB-OTG and select its USB serial device.");
        } else {
            setHint(planHint);
        }
    }

    private void styleSolid(TextView btn, boolean enabled, int normal, int pressed, int disabled,
                            int textOn, int textOff) {
        btn.setEnabled(enabled);
        btn.setAlpha(1f);
        if (enabled) {
            btn.setBackground(UiKit.pressedBackground(this, normal, 14, pressed, 0x40FFFFFF));
            btn.setTextColor(textOn);
        } else {
            btn.setBackground(UiKit.round(this, disabled, 14, 0, 0));
            btn.setTextColor(textOff);
        }
    }

    private void updateControls() {
        if (flashBtn == null) {
            return;
        }
        boolean loading = loadingFiles();
        boolean hasDevice = selectedPortKey.length() > 0 && UsbPorts.findByKey(usbEntries, selectedPortKey) != null;
        boolean canFlash = planOk && hasDevice && !busy && !loading;
        boolean canDetect = hasDevice && !busy && !loading;
        boolean canErase = hasDevice && !busy && !loading;

        styleSolid(flashBtn, canFlash, P.GREEN, P.GREEN_ACTIVE, P.GREEN_OFF, P.ON_ACCENT, P.FLASH_DISABLED_FG);
        flashBtn.setText(busy && "flash".equals(busyKind) ? (stopRequested ? "STOPPING\u2026" : "FLASHING\u2026") : "FLASH");

        if (eraseBtn != null) {
            styleSolid(eraseBtn, canErase, P.RED, P.RED_ACTIVE, P.BTN_BG, P.ON_ACCENT, P.MUTED);
            eraseBtn.setText(busy && "erase".equals(busyKind)
                    ? (stopRequested ? "STOPPING\u2026" : "ERASING\u2026") : "ERASE FULL FLASH");
        }

        boolean stopEnabled = busy && !stopRequested;
        stopBtn.setEnabled(stopEnabled);
        stopBtn.setAlpha(1f);
        if (busy) {
            stopBtn.setText(stopRequested ? "STOPPING" : "STOP");
            if (stopEnabled) {
                stopBtn.setBackground(UiKit.pressedBackground(this, P.RED, 14, P.RED_ACTIVE, 0x40FFFFFF));
                stopBtn.setTextColor(P.ON_ACCENT);
            } else {
                stopBtn.setBackground(UiKit.round(this, UiKit.blend(P.CARD, P.RED, 0.18f), 14, 0, 0));
                stopBtn.setTextColor(P.MUTED);
            }
        } else {
            stopBtn.setText("STOP");
            stopBtn.setBackground(UiKit.round(this, P.BTN_BG, 14, 0, 0));
            stopBtn.setTextColor(P.MUTED);
        }

        detectBtn.setEnabled(canDetect);
        detectBtn.setAlpha(1f);
        detectBtn.setText(busy && "detect".equals(busyKind) ? "Detecting\u2026" : "Detect Device");
        if (canDetect) {
            detectBtn.setBackground(UiKit.pressedBackground(this, P.ACCENT_SOFT, 12,
                    UiKit.blend(P.ACCENT_SOFT, P.ACCENT, 0.14f), 0x3363A8FF));
            detectBtn.setTextColor(P.ACCENT);
        } else {
            detectBtn.setBackground(UiKit.round(this, P.BTN_BG, 12, 0, 0));
            detectBtn.setTextColor(P.MUTED);
        }

        if (refreshBtn != null) {
            refreshBtn.setEnabled(!busy);
            refreshBtn.setAlpha(busy ? 0.45f : 1f);
        }
        float slotAlpha = busy ? 0.6f : 1f;
        fwSlot.setAlpha(slotAlpha);
        fsSlot.setAlpha(slotAlpha);
        if (fullSlot != null) {
            fullSlot.setAlpha(slotAlpha);
        }
        boolean clearEnabled = !busy && !loading;
        fwClear.setEnabled(clearEnabled);
        fsClear.setEnabled(clearEnabled);
        if (fullClear != null) {
            fullClear.setEnabled(clearEnabled);
        }

        boolean inputsEnabled = !busy && !loading;
        float inputAlpha = inputsEnabled ? 1f : 0.55f;
        if (modeFullBtn != null) {
            modeFullBtn.setEnabled(inputsEnabled);
            modeFullBtn.setAlpha(inputAlpha);
        }
        if (modeSplitBtn != null) {
            modeSplitBtn.setEnabled(inputsEnabled);
            modeSplitBtn.setAlpha(inputAlpha);
        }
        if (bothOnBtn != null) {
            bothOnBtn.setEnabled(inputsEnabled);
            bothOnBtn.setAlpha(inputAlpha);
        }
        if (fwSwitch != null) {
            fwSwitch.setEnabled(inputsEnabled);
            fwSwitch.setAlpha(inputAlpha);
        }
        if (fsSwitch != null) {
            fsSwitch.setEnabled(inputsEnabled);
            fsSwitch.setAlpha(inputAlpha);
        }
        View[] inputs = {deviceSpinner, baudSpinner, manualSwitch, modeSpinner, freqSpinner, sizeSpinner};
        for (int i = 0; i < inputs.length; i++) {
            if (inputs[i] != null) {
                inputs[i].setEnabled(inputsEnabled);
                inputs[i].setAlpha(inputAlpha);
            }
        }
        boolean fullAddrEnabled = inputsEnabled && isFullMode() && fullData != null;
        if (addrFull != null) {
            addrFull.setEnabled(fullAddrEnabled);
            addrFull.setAlpha(fullAddrEnabled ? 1f : 0.55f);
        }
        boolean splitActive = !isFullMode();
        boolean fwAddrEnabled = inputsEnabled && splitActive && fwEnabled && fwData != null;
        boolean fsAddrEnabled = inputsEnabled && splitActive && fsEnabled && fsData != null;
        if (addrFw != null) {
            addrFw.setEnabled(fwAddrEnabled);
            addrFw.setAlpha(fwAddrEnabled ? 1f : 0.55f);
        }
        if (addrFs != null) {
            addrFs.setEnabled(fsAddrEnabled);
            addrFs.setAlpha(fsAddrEnabled ? 1f : 0.55f);
        }
    }

    // ------------------------------------------------------------------
    // Detected device panel
    // ------------------------------------------------------------------

    private void updateDetectedPanel() {
        if (detectPanel == null) {
            return;
        }
        ChipInfo info = lastDetected;
        boolean show = info != null && lastDetectedKey != null
                && lastDetectedKey.length() > 0 && lastDetectedKey.equals(selectedPortKey);
        if (!show) {
            detectPanel.setVisibility(View.GONE);
            return;
        }
        detTitle.setText(info.chipName);
        detChipId.setText(String.format(Locale.US, "Chip ID 0x%08x", info.chipId));
        detMac.setText("MAC  " + (info.mac == null || info.mac.length() == 0 ? "\u2014" : info.mac));
        String flashSize = info.flashSizeLabel != null ? info.flashSizeLabel : "unknown";
        detDetails.setText("Crystal " + info.crystalMhz + " MHz  \u00b7  SPI flash " + flashSize
                + (info.is8285 ? "  \u00b7  ESP8285 (internal flash)" : ""));
        detFlash.setText(info.flashSummary());
        detectPanel.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------
    // Log tab actions
    // ------------------------------------------------------------------

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("Clipboard is not available.");
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("ESP Flasher log", logBook.allText()));
            toast("Log copied to clipboard.");
        } catch (RuntimeException re) {
            toast("Could not copy the log: " + re.getMessage());
        }
    }

    private void shareLog() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, AppInfo.APP_NAME + " v" + AppInfo.VERSION + " activity log");
            send.putExtra(Intent.EXTRA_TEXT, logBook.allText());
            startActivity(Intent.createChooser(send, "Share ESP Flasher log"));
        } catch (RuntimeException re) {
            toast("Could not share the log: " + re.getMessage());
        }
    }

    private void clearLog() {
        showDialog("Clear activity log",
                "Clear all lines from the Log tab and empty the log file?\n\n"
                        + (logBook.file() != null ? logBook.file().getAbsolutePath() : ""),
                "Clear", new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) {
                            return;
                        }
                        logBook.clear();
                        rebuildLogView();
                        appendLog("dim", "");
                        appendLog("info", AppInfo.APP_NAME + " v" + AppInfo.VERSION
                                + " \u2014 developed by " + AppInfo.DEVELOPER);
                        appendLog("info", "Log cleared.");
                    }
                },
                "Cancel", null, P.RED);
    }

    // ------------------------------------------------------------------
    // USB permission + click handlers
    // ------------------------------------------------------------------

    private void ensurePermissionThen(final int action) {
        pendingPermissionAction = ACTION_NONE;
        if (busy || destroyed) {
            return;
        }
        final UsbPorts.Entry entry = UsbPorts.findByKey(usbEntries, selectedPortKey);
        if (entry == null) {
            showDialog("No USB device",
                    "No USB serial device is selected.\n\nConnect the ESP8266 board through a USB-OTG "
                            + "adapter (or check that the OTG cable is seated), tap the refresh button next "
                            + "to the device list, then try again.",
                    "OK", null, null, null, P.ACCENT);
            return;
        }
        if (usbManager == null) {
            showDialog("USB unavailable",
                    "Android's USB service is not available on this device, so USB-OTG flashing cannot work.",
                    "OK", null, null, null, P.RED);
            return;
        }
        boolean granted = false;
        try {
            granted = usbManager.hasPermission(entry.device);
        } catch (RuntimeException ignored) {
        }
        if (granted) {
            if (action == ACTION_FLASH) {
                startFlashJob();
            } else if (action == ACTION_DETECT) {
                startDetectJob();
            } else if (action == ACTION_ERASE) {
                startEraseJob();
            }
            return;
        }
        pendingPermissionAction = action;
        appendLog("info", "Requesting USB permission for " + entry.label + "\u2026");
        try {
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(this, 0,
                    new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName()), flags);
            usbManager.requestPermission(entry.device, pi);
        } catch (RuntimeException re) {
            pendingPermissionAction = ACTION_NONE;
            String m = re.getMessage() == null ? re.getClass().getSimpleName() : re.getMessage();
            appendLog("err", "Could not request USB permission: " + m);
            showDialog("USB permission error",
                    "Android could not show the USB permission prompt: " + m
                            + "\n\nUnplug and replug the board, then try again.",
                    "OK", null, null, null, P.RED);
        }
    }

    private void showNoDeviceDialog() {
        showDialog("No USB device",
                "No USB serial device is selected.\n\nConnect the ESP8266 board through a USB-OTG "
                        + "adapter (or check that the OTG cable is seated), tap the refresh button next "
                        + "to the device list, then try again.",
                "OK", null, null, null, P.ACCENT);
    }

    private void showDeviceChangedDialog() {
        showDialog("USB device changed",
                "The selected USB serial device is no longer connected, so the job was not started.\n\n"
                        + "Reconnect the board if needed, pick the USB serial device in Connection, and try again.",
                "OK", null, null, null, P.ACCENT);
    }

    private void onDetectClicked() {
        if (busy) {
            return;
        }
        hideKeyboard();
        resetStalePermissionRequest();
        String before = selectedPortKey;
        refreshPorts(false);
        if (selectedPortKey.length() == 0) {
            showNoDeviceDialog();
            return;
        }
        if (before != null && before.length() > 0 && !before.equals(selectedPortKey)) {
            showDeviceChangedDialog();
            return;
        }
        ensurePermissionThen(ACTION_DETECT);
    }

    private void onFlashClicked() {
        if (busy) {
            return;
        }
        hideKeyboard();
        updatePlan();
        if (!planOk) {
            String detail = planMessage == null || planMessage.length() == 0 ? "" : planMessage;
            showDialog("Cannot flash", "Nothing was flashed.\n\n" + detail, "OK", null, null, null, P.ACCENT);
            return;
        }
        resetStalePermissionRequest();
        String before = selectedPortKey;
        refreshPorts(false);
        if (selectedPortKey.length() == 0) {
            showNoDeviceDialog();
            return;
        }
        if (before != null && before.length() > 0 && !before.equals(selectedPortKey)) {
            showDeviceChangedDialog();
            return;
        }
        ensurePermissionThen(ACTION_FLASH);
    }

    private void onEraseClicked() {
        if (busy) {
            return;
        }
        hideKeyboard();
        resetStalePermissionRequest();
        String before = selectedPortKey;
        refreshPorts(false);
        if (selectedPortKey.length() == 0) {
            showNoDeviceDialog();
            return;
        }
        if (before != null && before.length() > 0 && !before.equals(selectedPortKey)) {
            showDeviceChangedDialog();
            return;
        }
        UsbPorts.Entry entry = UsbPorts.findByKey(usbEntries, selectedPortKey);
        if (entry == null) {
            showNoDeviceDialog();
            return;
        }
        String message = "Erase the ENTIRE flash memory of the ESP8266 on " + entry.label + "?\n\n"
                + "This is a full chip erase. All firmware, filesystem, settings, Wi-Fi configuration "
                + "and saved data on the board will be permanently erased.\n\n"
                + "The board will be left blank (0xFF) and will not boot until you flash firmware again.\n\n"
                + "This cannot be undone. Continue?";
        showDialog("Confirm full flash erase", message, "ERASE", new Runnable() {
            @Override
            public void run() {
                ensurePermissionThen(ACTION_ERASE);
            }
        }, "Cancel", null, P.RED);
    }

    private void onStopClicked() {
        if (!busy || stopRequested) {
            return;
        }
        stopRequested = true;
        cancelFlag.set(true);
        appendLog("warn", "Stop requested. Waiting for the current step to finish\u2026");
        setBadge("Stopping", P.WARN, P.PILL_WARN);
        setStage("Stopping - finishing the current step\u2026", P.WARN);
        setHint("Stopping safely. Wait for confirmation before unplugging the board.");
        updateControls();
    }

    // ------------------------------------------------------------------
    // Job lifecycle helpers
    // ------------------------------------------------------------------

    private AtomicBoolean beginJob(String kind) {
        busy = true;
        busyKind = kind;
        stopRequested = false;
        lastPercent = 0;
        pendingPermissionAction = ACTION_NONE;
        AtomicBoolean cancel = new AtomicBoolean(false);
        cancelFlag = cancel;
        keepScreenOn(true);
        updateControls();
        return cancel;
    }

    private void endJob() {
        busy = false;
        busyKind = "";
        stopRequested = false;
        keepScreenOn(false);
        refreshPorts(false);
        updateDetectedPanel();
        updatePlan();
        updateIdleHint();
        updateControls();
    }

    private void retryAction(final int action) {
        if (destroyed || busy) {
            return;
        }
        String before = selectedPortKey;
        refreshPorts(false);
        if (selectedPortKey.length() == 0) {
            showNoDeviceDialog();
            return;
        }
        if (before != null && before.length() > 0 && !before.equals(selectedPortKey)) {
            showDeviceChangedDialog();
            return;
        }
        updatePlan();
        if (action == ACTION_FLASH && !planOk) {
            String detail = planMessage == null || planMessage.length() == 0 ? "" : planMessage;
            showDialog("Cannot flash", "Nothing was flashed.\n\n" + detail, "OK", null, null, null, P.ACCENT);
            return;
        }
        ensurePermissionThen(action);
    }

    // ------------------------------------------------------------------
    // Detect job
    // ------------------------------------------------------------------

    private void startDetectJob() {
        if (busy || loadingFiles()) {
            return;
        }
        final UsbPorts.Entry entry = UsbPorts.findByKey(usbEntries, selectedPortKey);
        if (entry == null) {
            showNoDeviceDialog();
            return;
        }
        final UsbDevice port = entry.device;
        final UsbManager usb = usbManager;
        final String portKey = entry.key;
        final String portLabel = entry.label;
        final boolean manual = manualSwitch != null && manualSwitch.isChecked();
        final AtomicBoolean cancel = beginJob("detect");

        setBadge("Detecting", P.ACCENT, P.PILL_BLUE);
        setStage("Connecting to the board at " + FlashEngine.ROM_BAUD + " baud\u2026", P.ACCENT);
        setHint("Reading chip details. If auto-reset fails, hold BOOT and tap RESET when the stage text asks (or turn on Manual boot mode).");
        setProgressTint(P.ACCENT);
        setProgressIndeterminate();
        appendLog("dim", "");
        appendLog("info", "===== DETECT DEVICE =====");
        appendLog("dim", "Port: " + portLabel + (manual ? "  \u00b7  manual boot mode" : ""));

        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final FlashEngine.Result res = FlashEngine.detect(
                        new FlashEngine.PortOpener() {
                            @Override
                            public Transport open(int baud) throws FatalError {
                                return AndroidUsbTransport.open(usb, port, baud);
                            }
                        },
                        new FlashEngine.Listener() {
                            @Override
                            public void onLog(String level, String message) {
                                postLog(level, message);
                            }

                            @Override
                            public void onStage(final String text, final boolean indeterminate, final int percent) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        if (!indeterminate) {
                                            lastPercent = Math.max(0, Math.min(100, percent));
                                        }
                                        setStage(text, P.TEXT);
                                        if (indeterminate) {
                                            setProgressIndeterminate();
                                        } else {
                                            setProgressDeterminate(percent);
                                        }
                                    }
                                });
                            }

                            @Override
                            public void onDevice(ChipInfo info) {
                                lastDetected = info;
                                lastDetectedKey = portKey;
                            }

                            @Override
                            public void onProgress(final int percent, final String text) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        lastPercent = Math.max(0, Math.min(100, percent));
                                        setProgressDeterminate(percent);
                                    }
                                });
                            }
                        },
                        new EspFlasher.CancelCheck() {
                            @Override
                            public boolean isCancelled() {
                                return cancel.get();
                            }
                        },
                        manual);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        finishDetectJob(res, portKey);
                    }
                });
            }
        });
    }

    private void finishDetectJob(FlashEngine.Result res, String portKey) {
        if (destroyed) {
            return;
        }
        endJob();
        if (res.cancelled) {
            setBadge("Stopped", P.WARN, P.PILL_WARN);
            setStage("Stopped by user.", P.WARN);
            setProgressTint(P.ACCENT);
            setProgressDeterminate(0);
            setHint("Detection was stopped. Nothing was changed on the board.");
            updateControls();
            return;
        }
        if (res.success) {
            lastDetected = res.device;
            lastDetectedKey = portKey;
            updateDetectedPanel();
            setBadge("Detected", P.GOOD, P.PILL_OK);
            setStage("Detection complete.", P.GOOD);
            setProgressTint(P.GOOD);
            setProgressDeterminate(100);
            ChipInfo info = res.device;
            String summary = info == null ? "device found"
                    : info.chipName + ", " + (info.flashSizeLabel != null ? info.flashSizeLabel + " flash" : "flash size unknown")
                    + ", MAC " + info.mac;
            setHint("Chip detected (" + summary + "). Review the plan and tap FLASH to write the firmware.");
            toast("Device detected");
            updateControls();
            return;
        }
        setBadge("Failed", P.BAD, P.PILL_BAD);
        setStage("Detection failed.", P.BAD);
        setProgressTint(P.BAD);
        setProgressDeterminate(0);
        setHint("Detection failed. Check the connection and board boot mode, then retry.");
        updateControls();
        String title = res.errorTitle == null || res.errorTitle.length() == 0 ? "Detection failed" : res.errorTitle;
        String message = res.errorMessage == null ? "" : res.errorMessage;
        if (res.canRetry) {
            showDialog(title, message, "Retry", new Runnable() {
                @Override
                public void run() {
                    retryAction(ACTION_DETECT);
                }
            }, "Close", null, P.ACCENT);
        } else {
            showDialog(title, message, "OK", null, null, null, P.ACCENT);
        }
    }

    // ------------------------------------------------------------------
    // Flash job
    // ------------------------------------------------------------------

    private void startFlashJob() {
        if (busy || loadingFiles()) {
            return;
        }
        updatePlan();
        if (!planOk) {
            String detail = planMessage == null || planMessage.length() == 0 ? "The flash plan is not valid." : planMessage;
            showDialog("Cannot flash", "Nothing was flashed.\n\n" + detail, "OK", null, null, null, P.ACCENT);
            return;
        }
        final UsbPorts.Entry entry = UsbPorts.findByKey(usbEntries, selectedPortKey);
        if (entry == null) {
            showNoDeviceDialog();
            return;
        }
        final List<FlashEntry> entries = new ArrayList<FlashEntry>();
        try {
            if (isFullMode()) {
                int fullAddr = FlashRules.parseHexAddress(addrFull.getText().toString());
                entries.add(new FlashEntry(displayFullName(), fullAddr, fullData));
            } else {
                boolean fwActive = fwEnabled && fwData != null;
                boolean fsActive = fsEnabled && fsData != null;
                if (fwActive) {
                    int fwAddr = FlashRules.parseHexAddress(addrFw.getText().toString());
                    entries.add(new FlashEntry(displayFwName(), fwAddr, fwData));
                }
                if (fsActive) {
                    int fsAddr = FlashRules.parseHexAddress(addrFs.getText().toString());
                    entries.add(new FlashEntry(displayFsName(), fsAddr, fsData));
                }
            }
        } catch (IllegalArgumentException iae) {
            updatePlan();
            showDialog("Cannot flash", "Nothing was flashed. " + iae.getMessage(), "OK", null, null, null, P.ACCENT);
            return;
        }
        if (entries.isEmpty()) {
            String detail = planMessage == null || planMessage.length() == 0 ? "The flash plan is not valid." : planMessage;
            showDialog("Cannot flash", "Nothing was flashed.\n\n" + detail, "OK", null, null, null, P.ACCENT);
            return;
        }

        final FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = selectedBaud();
        settings.mode = selectedMode();
        settings.freq = selectedFreq();
        settings.flashSize = selectedSize();
        settings.manualBoot = manualSwitch != null && manualSwitch.isChecked();
        settings.portLabel = entry.label;

        final UsbDevice port = entry.device;
        final UsbManager usb = usbManager;
        final String portKey = entry.key;
        final AtomicBoolean cancel = beginJob("flash");

        setBadge("Flashing", P.ACCENT, P.PILL_BLUE);
        setStage("Preparing flash\u2026", P.ACCENT);
        setProgressTint(P.ACCENT);
        setProgressDeterminate(0);
        setHint("Do not unplug the board, press buttons, or close the app while flashing. If auto-reset fails while connecting, hold BOOT, tap RESET, release BOOT when the stage text asks.");
        appendLog("dim", "");
        appendLog("info", "===== START FLASH JOB =====");
        for (FlashEntry fe : entries) {
            appendLog("dim", "Entry: " + fe.name + " \u2192 " + FlashRules.formatAddress(fe.address)
                    + " (" + FlashRules.humanSize(fe.data.length) + ")");
        }
        appendLog("dim", "Options: baud=" + settings.baud + ", mode=" + settings.mode + ", freq=" + settings.freq
                + ", flashSize=" + settings.flashSize + (settings.manualBoot ? ", manual boot" : ""));

        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final FlashEngine.Result res = FlashEngine.flash(
                        new FlashEngine.PortOpener() {
                            @Override
                            public Transport open(int baud) throws FatalError {
                                return AndroidUsbTransport.open(usb, port, baud);
                            }
                        },
                        new FlashEngine.Listener() {
                            @Override
                            public void onLog(String level, String message) {
                                postLog(level, message);
                            }

                            @Override
                            public void onStage(final String text, final boolean indeterminate, final int percent) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        if (!indeterminate) {
                                            lastPercent = Math.max(0, Math.min(100, percent));
                                        }
                                        setStage(text, P.TEXT);
                                        if (indeterminate) {
                                            setProgressIndeterminate();
                                        } else {
                                            setProgressDeterminate(percent);
                                        }
                                    }
                                });
                            }

                            @Override
                            public void onDevice(final ChipInfo info) {
                                lastDetected = info;
                                lastDetectedKey = portKey;
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!destroyed) {
                                            updateDetectedPanel();
                                        }
                                    }
                                });
                            }

                            @Override
                            public void onProgress(final int percent, final String text) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        lastPercent = Math.max(0, Math.min(100, percent));
                                        setProgressDeterminate(percent);
                                        setStage(text, P.TEXT);
                                    }
                                });
                            }
                        },
                        new EspFlasher.CancelCheck() {
                            @Override
                            public boolean isCancelled() {
                                return cancel.get();
                            }
                        },
                        entries, settings);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        finishFlashJob(res, portKey);
                    }
                });
            }
        });
    }

    private void finishFlashJob(FlashEngine.Result res, String portKey) {
        if (destroyed) {
            return;
        }
        int reached = lastPercent;
        endJob();
        if (res.device != null) {
            lastDetected = res.device;
            lastDetectedKey = portKey;
        }
        updateDetectedPanel();
        if (res.cancelled) {
            setBadge("Stopped", P.WARN, P.PILL_WARN);
            setStage("Stopped by user.", P.WARN);
            setProgressTint(P.ACCENT);
            setProgressDeterminate(0);
            setHint("Flash stopped. The board may contain partial data - flash again to recover it.");
            updateControls();
            toast("Flash stopped");
            return;
        }
        if (res.success) {
            setBadge("Done", P.GOOD, P.PILL_OK);
            String headline = "Done - flash complete and verified at " + res.baudUsed + " baud.";
            setStage(headline, P.GOOD);
            setProgressTint(P.GOOD);
            setProgressDeterminate(100);
            setHint("Flash complete and verified. The board was restarted and should now be running the new firmware.");
            appendLog("dim", "");
            appendLog("ok", "SUCCESS: " + headline);
            for (FlashRules.PreparedEntry pe : res.entries) {
                appendLog("ok", "  " + pe.name + ": " + FlashRules.formatAddress(pe.address)
                        + " (" + FlashRules.humanSize(pe.data.length) + ")");
            }
            updateControls();

            StringBuilder sb = new StringBuilder("Flash complete and verified.\n\n");
            sb.append("Baud rate: ").append(res.baudUsed).append("\n");
            sb.append("Flash settings: ").append(res.flashSize).append(" flash, SPI mode ")
                    .append(res.flashMode).append(", freq ").append(res.flashFreq).append("\n");
            if (res.device != null) {
                ChipInfo d = res.device;
                sb.append("Device: ").append(d.chipName)
                        .append(", crystal ").append(d.crystalMhz).append(" MHz")
                        .append(", flash ").append(d.flashSizeLabel != null ? d.flashSizeLabel : "unknown")
                        .append(", MAC ").append(d.mac).append("\n");
            }
            sb.append("\nWritten and verified:\n");
            for (FlashRules.PreparedEntry pe : res.entries) {
                sb.append("  - ").append(pe.name).append(" (")
                        .append(FlashRules.humanSize(pe.data.length)).append(") at ")
                        .append(FlashRules.formatAddress(pe.address)).append("\n");
            }
            sb.append("\nThe board was restarted. You can close this app or unplug the board.");
            toast("Flash complete");
            showDialog("Flash complete", sb.toString(), "OK", null, null, null, P.GREEN);
            return;
        }

        setBadge("Failed", P.BAD, P.PILL_BAD);
        String failTitle = res.errorTitle == null || res.errorTitle.length() == 0 ? "Flash failed" : res.errorTitle;
        setStage(failTitle + ".", P.BAD);
        setProgressTint(P.BAD);
        setProgressDeterminate(reached);
        setHint("Flash failed. Read the message, fix the cause, then retry.");
        updateControls();

        String message = res.errorMessage == null ? "" : res.errorMessage;
        if (res.canRetry) {
            showDialog(failTitle, message, "Retry", new Runnable() {
                @Override
                public void run() {
                    retryAction(ACTION_FLASH);
                }
            }, "Close", null, P.ACCENT);
        } else {
            showDialog(failTitle, message, "OK", null, null, null, P.ACCENT);
        }
    }

    // ------------------------------------------------------------------
    // Full flash erase job
    // ------------------------------------------------------------------

    private void startEraseJob() {
        if (busy) {
            return;
        }
        final UsbPorts.Entry entry = UsbPorts.findByKey(usbEntries, selectedPortKey);
        if (entry == null) {
            showNoDeviceDialog();
            return;
        }
        final FlashEngine.Settings settings = new FlashEngine.Settings();
        settings.baud = String.valueOf(FlashEngine.ROM_BAUD);
        settings.manualBoot = manualSwitch != null && manualSwitch.isChecked();
        settings.portLabel = entry.label;

        final UsbDevice port = entry.device;
        final UsbManager usb = usbManager;
        final String portKey = entry.key;
        final AtomicBoolean cancel = beginJob("erase");

        setBadge("Erasing", P.RED, P.PILL_BAD);
        setStage("Connecting to the board at " + FlashEngine.ROM_BAUD + " baud\u2026", P.ACCENT);
        setProgressTint(P.RED);
        setProgressIndeterminate();
        setHint("Full chip erase in progress. Do not unplug the board; this can take up to 2 minutes. "
                + "Firmware, filesystem, settings and data are being permanently erased.");
        appendLog("dim", "");
        appendLog("info", "===== FULL FLASH ERASE =====");
        appendLog("dim", "Port: " + entry.label + "  \u00b7  " + FlashEngine.ROM_BAUD + " baud"
                + (settings.manualBoot ? "  \u00b7  manual boot mode" : ""));
        appendLog("warn", "DESTRUCTIVE: the entire flash chip will be erased to blank (0xFF).");

        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final FlashEngine.Result res = FlashEngine.erase(
                        new FlashEngine.PortOpener() {
                            @Override
                            public Transport open(int baud) throws FatalError {
                                return AndroidUsbTransport.open(usb, port, baud);
                            }
                        },
                        new FlashEngine.Listener() {
                            @Override
                            public void onLog(String level, String message) {
                                postLog(level, message);
                            }

                            @Override
                            public void onStage(final String text, final boolean indeterminate, final int percent) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        if (!indeterminate) {
                                            lastPercent = Math.max(0, Math.min(100, percent));
                                        }
                                        setStage(text, P.TEXT);
                                        if (indeterminate) {
                                            setProgressIndeterminate();
                                        } else {
                                            setProgressDeterminate(percent);
                                        }
                                    }
                                });
                            }

                            @Override
                            public void onDevice(final ChipInfo info) {
                                lastDetected = info;
                                lastDetectedKey = portKey;
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!destroyed) {
                                            updateDetectedPanel();
                                        }
                                    }
                                });
                            }

                            @Override
                            public void onProgress(final int percent, final String text) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (destroyed) {
                                            return;
                                        }
                                        lastPercent = Math.max(0, Math.min(100, percent));
                                        setProgressDeterminate(percent);
                                        setStage(text, P.TEXT);
                                    }
                                });
                            }
                        },
                        new EspFlasher.CancelCheck() {
                            @Override
                            public boolean isCancelled() {
                                return cancel.get();
                            }
                        },
                        settings);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        finishEraseJob(res, portKey);
                    }
                });
            }
        });
    }

    private void finishEraseJob(FlashEngine.Result res, String portKey) {
        if (destroyed) {
            return;
        }
        int reached = lastPercent;
        endJob();
        if (res.device != null) {
            lastDetected = res.device;
            lastDetectedKey = portKey;
        }
        updateDetectedPanel();
        if (res.cancelled) {
            setBadge("Stopped", P.WARN, P.PILL_WARN);
            setStage("Erase stopped.", P.WARN);
            setProgressTint(P.ACCENT);
            setProgressDeterminate(0);
            setHint("Erase stopped. The board may be partially erased or blank - run ERASE FULL FLASH again "
                    + "or flash firmware to recover it.");
            updateControls();
            toast("Erase stopped");
            return;
        }
        if (res.success) {
            setBadge("Done", P.GOOD, P.PILL_OK);
            String headline = "Done - full flash erase complete.";
            setStage(headline, P.GOOD);
            setProgressTint(P.GOOD);
            setProgressDeterminate(100);
            setHint("Full flash memory erased with a chip erase. Everything on the board is now blank (0xFF). "
                    + "Flash new firmware to use it.");
            appendLog("dim", "");
            appendLog("ok", "SUCCESS: " + headline);
            appendLog("ok", "  The entire flash chip was erased (chip erase). "
                    + "All firmware, filesystem, settings and data are gone.");
            if (res.device != null && res.device.flashSizeLabel != null) {
                appendLog("ok", "  Detected flash size: " + res.device.flashSizeLabel);
            }
            updateControls();

            StringBuilder sb = new StringBuilder("Full flash erase complete.\n\n");
            if (res.device != null) {
                ChipInfo d = res.device;
                sb.append("Device: ").append(d.chipName)
                        .append(", crystal ").append(d.crystalMhz).append(" MHz")
                        .append(", flash ").append(d.flashSizeLabel != null ? d.flashSizeLabel : "unknown")
                        .append(", MAC ").append(d.mac).append("\n\n");
            }
            sb.append("The entire flash memory was erased with a chip erase and is now blank (0xFF).\n");
            sb.append("All firmware, filesystem, settings and data on the board were permanently removed.\n\n");
            sb.append("The board was restarted. Flash new firmware before using it.");
            toast("Full flash erase complete");
            showDialog("Erase complete", sb.toString(), "OK", null, null, null, P.GREEN);
            return;
        }

        setBadge("Failed", P.BAD, P.PILL_BAD);
        String failTitle = res.errorTitle == null || res.errorTitle.length() == 0 ? "Erase failed" : res.errorTitle;
        setStage(failTitle + ".", P.BAD);
        setProgressTint(P.BAD);
        setProgressDeterminate(reached);
        setHint("Erase failed. Read the message, fix the cause, then retry or flash firmware to recover the board.");
        updateControls();

        String message = res.errorMessage == null ? "" : res.errorMessage;
        if (res.canRetry) {
            showDialog(failTitle, message, "Retry", new Runnable() {
                @Override
                public void run() {
                    retryAction(ACTION_ERASE);
                }
            }, "Close", null, P.ACCENT);
        } else {
            showDialog(failTitle, message, "OK", null, null, null, P.ACCENT);
        }
    }
}
