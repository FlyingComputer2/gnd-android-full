package com.flyingcomputer.gndfull;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import com.flyingcomputer.gndfull.cli.CliView;
import com.flyingcomputer.gndfull.control.ControlSession;
import com.flyingcomputer.gndfull.control.DrivingMode;
import com.flyingcomputer.gndfull.control.DrivingState;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapterFactory;
import com.flyingcomputer.gndfull.files.FilesView;
import com.flyingcomputer.gndfull.transport.UsbGroundSession;
import com.flyingcomputer.gndfull.transport.rover.GroundLinkFrame;
import com.flyingcomputer.gndfull.transport.rover.RoverTelemFrame;
import com.flyingcomputer.gndfull.ui.EdgeTxLcdView;
import com.flyingcomputer.gndfull.ui.EdgeTxUiWire;
import com.flyingcomputer.gndfull.ui.OsdPresenter;
import com.flyingcomputer.gndfull.ui.StickClusterView;
import com.flyingcomputer.gndfull.ui.SwitchConfigDialog;
import com.flyingcomputer.gndfull.ui.SwitchStripView;
import com.flyingcomputer.gndfull.video.VideoMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class MainActivity extends Activity implements SurfaceHolder.Callback {
    private static final String TAG = "GndFull";
    private static final String USB_PERMISSION = "com.flyingcomputer.gndfull.USB_PERMISSION";
    private static final int REQUEST_UPLOAD = 41;
    private static final int REQUEST_EXPORT_METRICS = 42;

    private final ExecutorService usbSetup = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private EdgeTxUiWire edgeTxUi;
    private Button powerButton;

    private UsbManager usbManager;
    private ControlSession control;
    private UsbGroundSession usbSession;
    private SurfaceView videoSurface;
    private TextView osd;
    private EdgeTxLcdView lcdView;
    private volatile boolean surfaceReady;
    private volatile int currentDevice = -1;
    // RC-only views (LCD, switches, gimbals), hidden in CLI / FILES mode.
    private final List<View> rcViews = new ArrayList<>();
    private CliView cliView;
    private FilesView filesView;
    private FrameLayout videoPane;
    private boolean videoFirst;
    private int lastOsdSize = 12;
    private float videoAspect = 16f / 9f;
    private View lcdPreview;
    private FrameLayout lcdFrame;
    private static final int CONFIG_SAVE = 43, CONFIG_OPEN = 44;
    private int videoHeightCli;
    private int stickMm;

    private String physicalSize() {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        float mm = ControlLayout.pixelsPerMm(dm.xdpi, dm.ydpi, dm.density);
        return "Estimated screen " + Math.round(dm.widthPixels / mm) + " × "
                + Math.round(dm.heightPixels / mm) + " mm · sticks " + stickMm + " mm";
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        // Cancel active pointers before relocating controls; preserve held throttle semantics.
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent cancel = android.view.MotionEvent.obtain(
                now, now, android.view.MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        try { getWindow().getDecorView().dispatchTouchEvent(cancel); }
        finally { cancel.recycle(); }
        // Normally locked while armed; where that does not apply (just armed, split screen, some
        // tablets) the controls move under the thumbs, so the held throttle must not stay on.
        if (config.orientation != lastOrientation) {
            lastOrientation = config.orientation;
            // orientationLocked: armed at the last tick, should a slow rotation look like a hang.
            if (orientationLocked || control.state() == DrivingState.ARMED) {
                leftStick.gimbal().centre();
                showStatus("Screen rotated while armed — throttle to neutral");
            }
        }
        super.onConfigurationChanged(config);
        getWindow().getDecorView().requestApplyInsets();
    }
    /** RC, CLI or FILES; anything but RC keeps driving blocked. */
    private DrivingMode activeMode = DrivingMode.RC;
    /** Device id with a permission request in flight (no repeat prompts), or -1. */
    private int permissionPending = -1;
    private static final long USB_RETRY_MS = 2000;
    private final Runnable usbRetry = this::discoverUsb;

    private final Runnable lcdRefresh =
            new Runnable() {
                @Override
                public void run() {
                    if (lcdView != null) {
                        lcdView.refreshFrame();
                    }
                    ui.postDelayed(this, 100);
                }
            };

    private final Runnable osdRefresh =
            new Runnable() {
                @Override
                public void run() {
                    osd.setText(OsdPresenter.format(osdInput()));
                    ui.postDelayed(this, 500);
                }
            };

    private boolean orientationLocked;
    private int lastOrientation;
    private StickClusterView leftStick;

    /** Every 50 ms: tells the control session the UI is alive, and holds the screen while armed. */
    private final Runnable safetyTick =
            new Runnable() {
                @Override
                public void run() {
                    control.uiHeartbeat();
                    boolean armed = control.state() == DrivingState.ARMED;
                    if (armed != orientationLocked) {
                        orientationLocked = armed;
                        setRequestedOrientation(
                                armed
                                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
                    }
                    ui.postDelayed(this, 50);
                }
            };

    private OsdPresenter.Input osdInput() {
        long now = System.nanoTime();
        boolean linked = usbSession != null && currentDevice >= 0;
        if (!linked) {
            return new OsdPresenter.Input(0, null, 0, null, null, -1, -1);
        }
        GroundLinkFrame ground = usbSession.groundLink(now);
        RoverTelemFrame telem = usbSession.telemetry(now);
        return new OsdPresenter.Input(
                ground == null ? 0 : ground.rssiDbm,
                usbSession.rovTx().result(now),
                telem == null ? 0 : telem.rssiDbm,
                usbSession.gndTx().result(now),
                usbSession.videoMetrics().window(now),
                telem == null ? -1 : telem.rcLatMs,
                telem == null ? -1 : telem.rcLossPerMille);
    }

    private final BroadcastReceiver usbEvents =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (USB_PERMISSION.equals(intent.getAction())) {
                        permissionPending = -1;
                        // Ask the system, not the extras: they depend on the PendingIntent flags.
                        UsbDevice ground = findGround();
                        if (ground == null) {
                            discoverUsb();
                        } else if (usbManager.hasPermission(ground)) {
                            connectUsb(ground);
                        } else {
                            showStatus("USB permission denied — replug the ground to retry");
                        }
                    } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                        permissionPending = -1;
                        ui.removeCallbacks(usbRetry);
                        if (device != null && device.getDeviceId() == currentDevice) {
                            submit(
                                    () -> {
                                        disconnectUsb();
                                        showStatus("USB disconnected — failsafe");
                                    });
                        }
                    } else {
                        discoverUsb();
                    }
                }
            };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usbManager = (UsbManager) getSystemService(USB_SERVICE);
        control = GndFullApp.from(this).control();
        control.setInteractive(false);
        // The session outlives activities: a new one starts in RC mode with no menu open, whatever
        // the last one showed when it was closed.
        control.setLinkHold(false);
        control.setMenuOpen(false);
        control.uiHeartbeat();
        EdgeTxAdapter edgeTx = control.adapter();
        edgeTxUi = new EdgeTxUiWire(control);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(
                            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                            () -> moveTaskToBack(true));
        }
        usbSession =
                new UsbGroundSession(
                        control,
                        new UsbGroundSession.Listener() {
                            @Override
                            public void onStatus(String message) {
                                showStatus(message);
                            }

                            @Override
                            public void onFailure(Exception error) {
                                submit(
                                        () -> {
                                            disconnectUsb();
                                            showStatus("USB error: " + error.getMessage());
                                            ui.post(MainActivity.this::scheduleUsbRetry);
                                        });
                            }

                            @Override
                            public void onTelemetry(RoverTelemFrame telem) {}

                            @Override
                            public void onVideoAspect(float ratio) {
                                ui.post(() -> {
                                    videoAspect = ratio;
                                    if (videoPane != null) videoPane.requestLayout();
                                });
                            }

                            @Override
                            public void onVideoMetrics(VideoMetrics.Snapshot metrics) {}
                        },
                        // RC + telemetry on USB channel 2, driven by EdgeTX's CRSF
                        // external module (see RoverControlBridge).
                        true);
        // csv-logger streams of the boards (USB channel 6) and the phone's own.
        usbSession.setCsvLog(this, GndFullApp.from(this).csvLog());

        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(density * 6f);
        int padV = Math.round(density * 2f);
        int barH = Math.round(density * 28f);
        int navKeyH = Math.round(density * 40f);
        int switchH = (int) (density * 34);
        int header = barH + padV * 2;
        int keys = navKeyH + padV * 2;
        videoFirst = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("video_first", true);
        LinearLayout topBar = new LinearLayout(this);
        LinearLayout lcdNav = new LinearLayout(this);
        SwitchStripView upper = new SwitchStripView(this, null);
        SwitchStripView lower = new SwitchStripView(this, null);
        StickClusterView left = buildStickCluster(true);
        leftStick = left;
        lastOrientation = getResources().getConfiguration().orientation;
        StickClusterView right = buildStickCluster(false);
        FrameLayout root = new FrameLayout(this) {
            private void place(View view, ControlLayout.Box box) {
                LayoutParams lp = (LayoutParams) view.getLayoutParams();
                lp.gravity = Gravity.LEFT | Gravity.TOP;
                lp.leftMargin = box.x();
                lp.topMargin = header + box.y();
                lp.width = Math.max(1, box.w());
                lp.height = Math.max(1, box.h());
            }

            @Override protected void onMeasure(int ws, int hs) {
                int w = MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight();
                int h = MeasureSpec.getSize(hs) - getPaddingTop() - getPaddingBottom() - header;
                if (w > 0 && h > 0) {
                    boolean rc = activeMode == DrivingMode.RC;
                    boolean full = false;
                    if (rc) {
                        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                        float mm = ControlLayout.pixelsPerMm(dm.xdpi, dm.ydpi, dm.density);
                        ControlLayout fit = new ControlLayout(w, h, keys, switchH, mm, videoAspect, videoFirst);
                        place(videoPane, fit.video);
                        place(lcdFrame, fit.lcd);
                        place(lcdNav, fit.nav);
                        place(upper, fit.upper);
                        place(lower, fit.lower);
                        place(left, fit.left);
                        place(right, fit.right);
                        full = fit.bothFull;
                        stickMm = Math.round(fit.left.w() / mm);
                    } else {
                        DisplayFit fit = new DisplayFit(w, Math.min(h / 3, videoHeightCli), videoAspect, true, false);
                        place(videoPane, new ControlLayout.Box((w - fit.videoWidth) / 2, 0, fit.videoWidth, fit.videoHeight));
                        place(activeMode == DrivingMode.CLI ? cliView : filesView,
                                new ControlLayout.Box(0, fit.videoHeight, w, h - fit.videoHeight));
                    }
                    lcdPreview.setVisibility(rc && videoFirst && !full ? VISIBLE : GONE);
                    videoPane.setClickable(rc && !videoFirst && !full);
                    int size = rc && (videoFirst || full) ? 12 : 9;
                    if (size != lastOsdSize) {
                        osd.setTextSize(size);
                        lastOsdSize = size;
                    }
                }
                super.onMeasure(ws, hs);
            }
        };
        root.setMotionEventSplittingEnabled(true);
        root.setBackgroundColor(0xffeef1f3);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(padH, padV, padH, padV);
        topBar.setBackgroundColor(0xffdce5eb);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_flyingcomputer);
        logo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        logo.setContentDescription("FlyingComputer2");
        topBar.addView(logo, new LinearLayout.LayoutParams(barH, barH));
        View spacer = new View(this);
        topBar.addView(
                spacer, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        Spinner mode = new Spinner(this);
        String[] modeLabels = new String[DrivingMode.values().length];
        for (int i = 0; i < modeLabels.length; i++) {
            modeLabels[i] = DrivingMode.values()[i].label;
        }
        mode.setAdapter(
                new ArrayAdapter<>(
                        this,
                        android.R.layout.simple_spinner_dropdown_item,
                        modeLabels));
        mode.setSelection(DrivingMode.RC.ordinal());
        mode.setPadding(0, 0, 0, 0);
        mode.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener() {
                    @Override
                    public void onItemSelected(
                            android.widget.AdapterView<?> parent, View view, int position, long id) {
                        DrivingMode picked = DrivingMode.values()[position];
                        if (picked != DrivingMode.PLN) {
                            setMode(picked);
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Not available")
                                    .setMessage("PLN is not implemented yet.")
                                    .setPositiveButton("OK", null)
                                    .show();
                            mode.setSelection(activeMode.ordinal());
                        }
                    }

                    @Override
                    public void onNothingSelected(android.widget.AdapterView<?> parent) {}
                });
        topBar.addView(mode);

        powerButton = new Button(this);
        powerButton.setText("PWR");
        powerButton.setTextSize(11f);
        powerButton.setMinHeight(barH);
        powerButton.setPadding(padH, 0, padH, 0);
        powerButton.setOnClickListener(v -> toggleRadioPower());
        topBar.addView(
                powerButton,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, barH));

        Button menu = new Button(this);
        menu.setText("☰");
        menu.setTextSize(12f);
        menu.setMinHeight(barH);
        menu.setPadding(padH, 0, padH, 0);
        menu.setOnClickListener(v -> openMenu());
        topBar.addView(
                menu,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, barH));
        root.addView(topBar, new FrameLayout.LayoutParams(-1, header));
        videoPane = new FrameLayout(this);
        videoPane.setBackgroundColor(0xff080b0f);
        videoPane.setOnClickListener(v -> {
            if (!videoFirst && activeMode == DrivingMode.RC) prioritizeVideo(true);
        });
        videoHeightCli = Math.round(density * 120f);
        videoSurface = new SurfaceView(this);
        videoSurface.getHolder().addCallback(this);
        videoPane.addView(
                videoSurface,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        osd = new TextView(this);
        // Green bold monospace on a darkened box: readable over any video, columns line up.
        osd.setTextColor(0xff39ff6a);
        osd.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        osd.setTextSize(12f);
        osd.setBackgroundColor(0xb3000000);
        osd.setPadding(
                Math.round(density * 6f), Math.round(density * 4f),
                Math.round(density * 6f), Math.round(density * 4f));
        osd.setText(OsdPresenter.format(new OsdPresenter.Input(0, null, 0, null, null, -1, -1)));
        videoPane.addView(
                osd,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.START | Gravity.TOP));
        statusLine = new TextView(this);
        statusLine.setTextColor(0xffffffff);
        statusLine.setTextSize(11f);
        statusLine.setBackgroundColor(0xb3000000);
        statusLine.setPadding(
                Math.round(density * 6f), Math.round(density * 3f),
                Math.round(density * 6f), Math.round(density * 3f));
        statusLine.setVisibility(View.GONE);
        videoPane.addView(
                statusLine,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.START | Gravity.BOTTOM));
        root.addView(videoPane);
        lcdView = new EdgeTxLcdView(this, null);
        lcdView.bind(control.adapter());
        edgeTxUi.wireLcdTouch(lcdView);
        lcdFrame = new FrameLayout(this);
        lcdFrame.addView(lcdView, new FrameLayout.LayoutParams(-1, -1));
        lcdPreview = new View(this);
        lcdPreview.setContentDescription("Enlarge EdgeTX");
        lcdPreview.setOnClickListener(v -> prioritizeVideo(false));
        lcdFrame.addView(lcdPreview, new FrameLayout.LayoutParams(-1, -1));
        root.addView(lcdFrame);
        refreshPriority();
        lcdNav.setOrientation(LinearLayout.HORIZONTAL);
        lcdNav.setPadding(padH, padV, padH, padV);
        lcdNav.setBackgroundColor(0xffe7edf0);
        edgeTxUi.wireNavKeys(lcdNav, navKeyH);
        edgeTxUi.wireSwitchRow(upper, 0);
        edgeTxUi.wireSwitchRow(lower, 1);
        edgeTxUi.setSwitchConfig(SwitchConfigDialog.load(this));
        rcViews.add(lcdFrame);
        for (View view : new View[]{lcdNav, upper, lower, left, right}) {
            rcViews.add(view);
            root.addView(view);
        }

        cliView = new CliView(this);
        cliView.setLog(GndFullApp.from(this).cliLog());
        // Consoles over the ground USB link (channel 4), not IP.
        cliView.setLink(usbSession.cliUsb());
        cliView.setRcLink(usbSession.rcUsb());
        cliView.setVisibility(View.GONE);
        root.addView(cliView);
        filesView = new FilesView(this);
        // Rover files over the same udpfs console as the CLI's "rov fs".
        filesView.setConsole(cliView.fs(), this::pickUpload);
        filesView.setVisibility(View.GONE);
        root.addView(filesView);
        setContentView(root);
        applySystemBarInsets(root);
        Log.i(
                TAG,
                "EdgeTX ["
                        + EdgeTxAdapterFactory.describe(edgeTx)
                        + "]: "
                        + edgeTx.status().detail());
        ui.post(lcdRefresh);
        ui.post(osdRefresh);
        ui.post(safetyTick);
        updatePowerButton();

        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbEvents, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbEvents, filter);
        }
    }

    private StickClusterView buildStickCluster(boolean leftStick) {
        StickClusterView cluster = new StickClusterView(this, leftStick);
        // Mode 2: left stick Y is throttle, without spring (stays where released).
        cluster.gimbal().setHoldY(leftStick);
        edgeTxUi.wireGimbal(cluster.gimbal(), leftStick);
        edgeTxUi.wireTrim(cluster.hTrim());
        edgeTxUi.wireTrim(cluster.vTrim());
        return cluster;
    }

    private boolean resumed;

    private void updateRadioService() {
        Intent service = new Intent(this, RadioSessionService.class);
        try {
            if (control.radioPowered()) startForegroundService(service);
            else stopService(service);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot change radio foreground service", e);
            showStatus("Background radio unavailable");
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (control != null) control.setInteractive(resumed && focused);
    }

    @Override
    protected void onResume() {
        super.onResume();
        GndFullApp.from(this).refreshMetricsStorage();
        if (control != null) {
            resumed = true;
            control.setInteractive(hasWindowFocus());
            control.setForeground(true);
            updateRadioService();
            updatePowerButton();
            if (lcdView != null) {
                lcdView.setRadioPowered(control.radioPowered());
            }
        }
    }

    @Override
    protected void onPause() {
        if (control != null) {
            resumed = false;
            control.setInteractive(false);
            control.setForeground(false);
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    private void applySystemBarInsets(View root) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    int top = insets.getSystemWindowInsetTop();
                    int bottom = insets.getSystemWindowInsetBottom();
                    v.setPadding(insets.getSystemWindowInsetLeft(), top, insets.getSystemWindowInsetRight(), bottom);
                    return insets;
                });
        root.requestApplyInsets();
    }

    /** "All files access": the storage root in Download/FlyingComputer, visible to the user. */
    private boolean allFilesAccess() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || android.os.Environment.isExternalStorageManager();
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        try {
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (android.content.ActivityNotFoundException e) {
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    private String metricsStorageLabel(GndFullApp app) {
        java.io.File dir = app.csvLog().directory();
        return dir == null ? "Metrics paused · Check Files access and storage"
                : "Metrics storage · " + dir;
    }

    private void chooseMetricsStorage(Button button) {
        if (!allFilesAccess()) {
            requestAllFilesAccess();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        labels.add("Automatic (prefer removable storage)");
        paths.add("auto");
        labels.add("Phone Downloads");
        paths.add("phone");
        if (Build.VERSION.SDK_INT >= 30) {
            android.os.storage.StorageManager manager =
                    getSystemService(android.os.storage.StorageManager.class);
            for (android.os.storage.StorageVolume volume : manager.getStorageVolumes()) {
                java.io.File dir = volume.getDirectory();
                if (volume.isRemovable() && dir != null
                        && android.os.Environment.MEDIA_MOUNTED.equals(volume.getState())) {
                    labels.add(volume.getDescription(this) + " · " + dir);
                    paths.add(dir.getPath());
                }
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Metrics storage")
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                            .putString("metrics_volume", paths.get(index)).apply();
                    GndFullApp app = GndFullApp.from(this);
                    app.refreshMetricsStorage();
                    button.setText(metricsStorageLabel(app));
                })
                .show();
    }

    private void openMenu() {
        control.setMenuOpen(true);
        Button export = new Button(this);
        export.setText("Export metrics (ZIP)");
        export.setOnClickListener(v -> pickMetricsDestination());
        GndFullApp app = GndFullApp.from(this);
        app.refreshMetricsStorage();
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        Button storage = new Button(this);
        storage.setAllCaps(false);
        storage.setText(metricsStorageLabel(app));
        storage.setOnClickListener(v -> chooseMetricsStorage(storage));
        actions.addView(storage);
        actions.addView(export);
        LinearLayout config = new LinearLayout(this);
        for (boolean restore : new boolean[]{false, true}) {
            Button button = new Button(this);
            button.setAllCaps(false);
            button.setText(restore ? "Import config" : "Export config");
            button.setOnClickListener(v -> chooseConfig(restore));
            config.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        actions.addView(config);
        boolean[] handedOff = new boolean[1];
        new AlertDialog.Builder(this)
                .setTitle("Connection & EdgeTX")
                .setView(actions)
                .setMessage(
                        "USB: "
                                + (currentDevice >= 0
                                        ? "ground connected"
                                        : "waiting for the ground (connects when plugged)")
                                + (lastStatus.isEmpty() ? "" : "\nLast: " + lastStatus)
                                + "\nUSB ch0 rtp-h264-v1 video, ch2 rc-v1 MSP (rover_sample 0x4201).\n"
                                + "CLI: USB ch4 cli-v1 ("
                                + (usbSession.cliUsb().isOpen() ? "open" : "not open")
                                + "; rov vs 5092, rov l3 2410, gnd l3 2400, rov fs 2440 on the ground).\n"
                                + "EdgeTX: "
                                + control.adapter().status().detail()
                                + "\n" + physicalSize()
                                + "\nFiles: "
                                + AppStorage.root(this).getAbsolutePath()
                                + " (edgetx/sd, scp)"
                                + (allFilesAccess() ? "" : "\nGrant Files access to see them in Files / on a PC."))
                .setNeutralButton(
                        "Switches",
                        (d, w) -> {
                            handedOff[0] = true;
                            SwitchConfigDialog.show(
                                    this,
                                    edgeTxUi.switchConfig(),
                                    edgeTxUi::setSwitchConfig,
                                    () -> control.setMenuOpen(activeMode != DrivingMode.RC));
                        })
                .setPositiveButton("Close", null)
                .setNegativeButton(allFilesAccess() ? null : "Files access", (d, w) -> requestAllFilesAccess())
                // Driving stays blocked while the CLI (or the switch editor) is shown.
                .setOnDismissListener(
                        d -> {
                            if (!handedOff[0]) {
                                control.setMenuOpen(activeMode != DrivingMode.RC);
                            }
                        })
                .show();
    }

    /**
     * CLI and FILES replace the RC controls below the video (video stays, smaller). Like
     * the menu, they put control in the non-driving state (disarm) while shown.
     */
    private void setMode(DrivingMode m) {
        if (m == activeMode) {
            return;
        }
        activeMode = m;
        boolean on = m != DrivingMode.RC;
        // Driving blocked, but disarmed hold frames keep the rover link and telemetry alive.
        control.setLinkHold(on);
        control.setMenuOpen(on);
        for (View v : rcViews) {
            v.setVisibility(on ? View.GONE : View.VISIBLE);
        }
        cliView.setVisibility(m == DrivingMode.CLI ? View.VISIBLE : View.GONE);
        filesView.setVisibility(m == DrivingMode.FILES ? View.VISIBLE : View.GONE);
        if (m == DrivingMode.FILES) {
            filesView.onShown();
        }
        refreshPriority();
        // The previous panel's keyboard goes with it.
        View focused = getCurrentFocus();
        if (focused != null) {
            ((android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(focused.getWindowToken(), 0);
            focused.clearFocus();
        }
    }

    private void pickMetricsDestination() {
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, "GND-metrics-" + stamp + ".zip");
        try {
            // Keep the menu open and driving blocked until the user closes it.
            startActivityForResult(save, REQUEST_EXPORT_METRICS);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No document picker available", Toast.LENGTH_LONG).show();
        }
    }

    private void exportMetrics(Uri uri) {
        GndFullApp app = GndFullApp.from(this);
        Toast.makeText(app, "Exporting all metrics sessions…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                int count = app.csvLog().exportZip(
                        () -> app.getContentResolver().openOutputStream(uri, "w"));
                new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app,
                        "Saved " + count + " logs to ZIP", Toast.LENGTH_LONG).show());
            } catch (java.io.IOException | RuntimeException e) {
                Log.w(TAG, "Metrics export failed", e);
                new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app,
                        "Metrics export failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "metrics-export").start();
    }

    /** FILES upload: any document; the result goes to the explorer's current directory. */
    private void pickUpload() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        try {
            startActivityForResult(pick, REQUEST_UPLOAD);
        } catch (android.content.ActivityNotFoundException e) {
            showStatus("No document picker");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CONFIG_SAVE || requestCode == CONFIG_OPEN) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
            Uri uri = data.getData();
            if (requestCode == CONFIG_SAVE) transferConfig(uri, false);
            else new AlertDialog.Builder(this)
                    .setTitle("Replace GND and EdgeTX settings?")
                    .setMessage("This replaces the entire active EdgeTX SD folder, including models, "
                            + "scripts and sounds, plus GND switches and preferences. Only import trusted "
                            + "GND backups. Export your current configuration first if you want to keep it.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Replace", (d, w) -> transferConfig(uri, true)).show();
            return;
        }
        if (requestCode == REQUEST_EXPORT_METRICS) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                exportMetrics(data.getData());
            }
            return;
        }
        if (requestCode == REQUEST_UPLOAD && resultCode == RESULT_OK && data != null) {
            filesView.onUploadPicked(data.getData());
        }
    }

    private void chooseConfig(boolean restore) {
        if (control.radioPowered()) {
            new AlertDialog.Builder(this)
                    .setTitle("Turn off EdgeTX first?")
                    .setMessage("Park and disarm the rover. EdgeTX must be off to transfer the complete SD folder. "
                            + "It will stay off until you tap PWR.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Turn off and continue", (d, w) -> {
                        if (control.radioPowered()) toggleRadioPower();
                        if (!control.radioPowered()) chooseConfig(restore);
                    }).show();
            return;
        }
        Intent picker = new Intent(restore ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(restore ? "*/*" : "application/zip");
        if (!restore) {
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
                    .format(new java.util.Date());
            picker.putExtra(Intent.EXTRA_TITLE, "GND-config-" + stamp + ".zip");
        }
        try {
            startActivityForResult(picker, restore ? CONFIG_OPEN : CONFIG_SAVE);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No document picker available", Toast.LENGTH_LONG).show();
        }
    }

    private void transferConfig(Uri uri, boolean restore) {
        GndFullApp app = GndFullApp.from(this);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(restore ? "Restoring GND and EdgeTX" : "Saving GND and EdgeTX")
                .setMessage(restore ? "Opening ZIP…" : "Creating backup…")
                .setCancelable(false);
        if (restore) builder.setNegativeButton("Cancel", null);
        AlertDialog progress = builder.show();
        Handler handler = new Handler(Looper.getMainLooper());
        ConfigTransfer transfer = new ConfigTransfer(app, phase -> handler.post(() -> {
            if (!progress.isShowing()) return;
            progress.setMessage(phase);
            if (phase.equals("Applying configuration"))
                progress.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        }));
        if (restore) progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            if (transfer.cancel()) {
                progress.dismiss();
                Toast.makeText(app, "Restore cancelled. Configuration unchanged.", Toast.LENGTH_LONG).show();
            }
        });
        Runnable watchdog = new Runnable() {
            @Override public void run() {
                if (!progress.isShowing() || isDestroyed() || isFinishing()) return;
                if (transfer.idleMs() >= 60000 && transfer.cancel()) {
                    progress.dismiss();
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Restore timed out")
                            .setMessage(transfer.stage() + "\nNo changes applied. Try a local ZIP in Downloads.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                handler.postDelayed(this, 2000);
            }
        };
        if (restore) handler.postDelayed(watchdog, 2000);
        new Thread(() -> {
            String error = null;
            try {
                transfer.run(uri, restore);
            } catch (Exception failure) {
                Log.e(TAG, "Configuration transfer failed", failure);
                String detail = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                error = restore ? transfer.stage() + "\n" + detail : detail;
            }
            String problem = error;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (isDestroyed() || isFinishing()) return;
                progress.dismiss();
                handler.removeCallbacks(watchdog);
                if (transfer.cancelled()) return;
                if (restore && problem == null) {
                    edgeTxUi.setSwitchConfig(SwitchConfigDialog.load(this));
                    videoFirst = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("video_first", true);
                    refreshPriority();
                }
                new AlertDialog.Builder(this)
                        .setTitle(problem != null ? "Transfer failed" : restore ? "Configuration restored" : "Backup saved")
                        .setMessage(problem != null ? problem : restore
                                ? "Tap PWR to load EdgeTX. Verify the model and controls before driving."
                                : "The ZIP contains GND settings and the entire active EdgeTX SD folder.")
                        .setPositiveButton("OK", null).show();
            });
        }, "configuration-transfer").start();
    }

    private void prioritizeVideo(boolean first) {
        videoFirst = first;
        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("video_first", first).apply();
        refreshPriority();
    }

    private void refreshPriority() {
        videoPane.setContentDescription(videoFirst ? "Video" : "Enlarge video");
        videoPane.requestLayout();
        lcdFrame.requestLayout();
    }

    private void toggleRadioPower() {
        try {
            control.setRadioPower(!control.radioPowered());
            updateRadioService();
            updatePowerButton();
            if (lcdView != null) {
                lcdView.setRadioPowered(control.radioPowered());
            }
        } catch (Exception e) {
            showStatus("Power failed: " + e.getMessage());
        }
    }

    private void updatePowerButton() {
        powerButton.setText(control.radioPowered() ? "PWR ●" : "PWR ○");
    }

    private void submit(Runnable work) {
        try {
            usbSetup.execute(work);
        } catch (RejectedExecutionException ignored) {
            // Activity teardown already owns cleanup.
        }
    }

    private static final long STATUS_MS = 6000;
    private TextView statusLine;
    private String lastStatus = "";
    private final Runnable hideStatus = () -> statusLine.setVisibility(View.GONE);

    /** Any thread: logged, and shown on the video for a few seconds. */
    private void showStatus(String text) {
        Log.i(TAG, text);
        ui.post(
                () -> {
                    if (statusLine == null) {
                        return;
                    }
                    lastStatus = text;
                    statusLine.setText(text);
                    statusLine.setVisibility(View.VISIBLE);
                    ui.removeCallbacks(hideStatus);
                    ui.postDelayed(hideStatus, STATUS_MS);
                });
    }

    /** Connects to the ground P4 whenever it is plugged in; no menu action needed. */
    private void discoverUsb() {
        ui.removeCallbacks(usbRetry);
        if (!surfaceReady) {
            return;
        }
        UsbDevice device = findGround();
        if (device == null) {
            showStatus("P4 not found — use High Speed USB, not CH340");
        } else if (device.getDeviceId() == currentDevice) {
            return;
        } else if (usbManager.hasPermission(device)) {
            connectUsb(device);
        } else if (permissionPending != device.getDeviceId()) {
            permissionPending = device.getDeviceId();
            // Mutable: the system adds the device and the answer to this intent.
            usbManager.requestPermission(
                    device,
                    android.app.PendingIntent.getBroadcast(
                            this,
                            0,
                            new Intent(USB_PERMISSION).setPackage(getPackageName()),
                            Build.VERSION.SDK_INT >= 31
                                    ? android.app.PendingIntent.FLAG_MUTABLE
                                    : 0));
        }
    }

    private UsbDevice findGround() {
        for (UsbDevice device : usbManager.getDeviceList().values()) {
            if (device.getVendorId() == 0x303a && device.getProductId() == 0x4001) {
                return device;
            }
        }
        return null;
    }

    /** After a USB error the ground may still be plugged: try again shortly. */
    private void scheduleUsbRetry() {
        ui.removeCallbacks(usbRetry);
        ui.postDelayed(usbRetry, USB_RETRY_MS);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // singleTask: a USB attach while running lands here (permission comes with the intent).
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            discoverUsb();
        }
    }

    private void connectUsb(UsbDevice device) {
        submit(
                () -> {
                    // Attach broadcast and onNewIntent can both fire for one plug-in.
                    if (device.getDeviceId() == currentDevice) {
                        return;
                    }
                    disconnectUsb();
                    if (!surfaceReady) {
                        return;
                    }
                    showStatus("Connecting USB…");
                    currentDevice = device.getDeviceId();
                    try {
                        usbSession.connect(usbManager, device, videoSurface.getHolder().getSurface());
                    } catch (Exception e) {
                        disconnectUsb();
                        showStatus("Connection failed: " + e.getMessage());
                        ui.post(this::scheduleUsbRetry);
                    }
                });
    }

    private void disconnectUsb() {
        if (usbSession != null) {
            usbSession.close();
        }
        currentDevice = -1;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        discoverUsb();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        submit(this::disconnectUsb);
    }

    @Override
    public void onDestroy() {
        ui.removeCallbacks(lcdRefresh);
        ui.removeCallbacks(osdRefresh);
        ui.removeCallbacks(safetyTick);
        ui.removeCallbacks(usbRetry);
        unregisterReceiver(usbEvents);
        if (cliView != null) {
            cliView.detach();
        }
        surfaceReady = false;
        submit(this::disconnectUsb);
        usbSetup.shutdown();
        super.onDestroy();
    }
}
