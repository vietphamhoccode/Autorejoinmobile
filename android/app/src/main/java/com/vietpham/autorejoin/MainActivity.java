package com.vietpham.autorejoin;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Main configuration screen for AutoRejoin (no root, no ADB, no Shizuku). */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATION = 100;
    private static final int REQ_PROJECTION = 200;
    private static final int REQ_PICK_APK = 300;
    private static final int REQ_STORAGE = 400;
    private static final int REQ_PICK_DIR = 500;
    private static final String ACTION_INSTALL_RESULT = "com.vietpham.autorejoin.INSTALL_RESULT";

    private final BroadcastReceiver installReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    try {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(confirm);
                    } catch (Throwable t) {
                        toast("Không mở được trình cài đặt.");
                    }
                }
                return;
            }
            if (status == PackageInstaller.STATUS_SUCCESS) {
                String pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
                toast("Đã cài đặt" + (pkg != null ? ": " + pkg : "."));
            } else {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    toast("Cài đặt thất bại: " + (msg == null ? "mã " + status : msg));
                }
            }
        }
    };

    private EditText etPackage, etVip, etPlace, etMinutes, etScan, etCooldown;
    private EditText etLuaDir, etPort;
    private Spinner spMode;
    private CheckBox cbAuto;
    private TextView tvStatus, tvLog, tvAccStatus, tvBubbleHint, tvPortHint;
    private Button btnStart, btnStop, btnAccessibility, btnPickApp, btnPickApk, btnBubble, btnLua;
    private Button btnPickDir, btnPresetDelta, btnPresetArc, btnPort;
    private boolean pendingBubble = false;
    private boolean pendingLua = false;

    private static final class AppEntry {
        final String label;
        final String pkg;
        AppEntry(String label, String pkg) { this.label = label; this.pkg = pkg; }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String lastLogText = "";

    private final Runnable logPoller = new Runnable() {
        @Override
        public void run() {
            refreshStatusAndLog();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        etPackage = findViewById(R.id.etPackage);
        etVip = findViewById(R.id.etVip);
        etPlace = findViewById(R.id.etPlace);
        etMinutes = findViewById(R.id.etMinutes);
        spMode = findViewById(R.id.spMode);
        cbAuto = findViewById(R.id.cbAuto);
        etScan = findViewById(R.id.etScan);
        etCooldown = findViewById(R.id.etCooldown);
        btnStart = findViewById(R.id.btnStart);
        btnStop = findViewById(R.id.btnStop);
        btnAccessibility = findViewById(R.id.btnAccessibility);
        btnPickApp = findViewById(R.id.btnPickApp);
        btnPickApk = findViewById(R.id.btnPickApk);
        btnBubble = findViewById(R.id.btnBubble);
        btnLua = findViewById(R.id.btnLua);
        etLuaDir = findViewById(R.id.etLuaDir);
        etPort = findViewById(R.id.etPort);
        btnPickDir = findViewById(R.id.btnPickDir);
        btnPresetDelta = findViewById(R.id.btnPresetDelta);
        btnPresetArc = findViewById(R.id.btnPresetArc);
        btnPort = findViewById(R.id.btnPort);
        tvPortHint = findViewById(R.id.tvPortHint);
        tvBubbleHint = findViewById(R.id.tvBubbleHint);
        tvStatus = findViewById(R.id.tvStatus);
        tvLog = findViewById(R.id.tvLog);
        tvAccStatus = findViewById(R.id.tvAccStatus);

        loadConfig();
        loadLogFile();

        btnStart.setOnClickListener(v -> onStartClicked());
        btnStop.setOnClickListener(v -> onStopClicked());
        btnPickApp.setOnClickListener(v -> showAppPicker());
        btnPickApk.setOnClickListener(v -> pickApkFile());
        btnBubble.setOnClickListener(v -> onBubbleClicked());
        btnLua.setOnClickListener(v -> onLuaClicked());
        btnPickDir.setOnClickListener(v -> pickAutoexecFolder());
        btnPresetDelta.setOnClickListener(v -> setAutoexecDir("/storage/emulated/0/Delta"));
        btnPresetArc.setOnClickListener(v -> setAutoexecDir("/storage/emulated/0/Arc"));
        btnPort.setOnClickListener(v -> onPortClicked());
        btnAccessibility.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                toast("Bật AutoRejoin trong Cài đặt trợ năng rồi quay lại.");
            } catch (Throwable t) {
                toast("Không mở được cài đặt Accessibility.");
            }
        });
        try {
            IntentFilter filter = new IntentFilter(ACTION_INSTALL_RESULT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(installReceiver, filter);
            }
        } catch (Throwable ignored) {
        }
        handler.post(logPoller);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAccessibilityStatus();
        boolean canOverlay = Settings.canDrawOverlays(this);
        if (pendingBubble && canOverlay) {
            pendingBubble = false;
            setBubbleEnabled(true);
            BubbleService.start(this);
            toast("Đã bật bóng log nổi.");
        }
        if (isBubbleEnabled() && canOverlay && !BubbleService.running) {
            BubbleService.start(this);
        }
        if (pendingLua && canWriteStorage()) {
            pendingLua = false;
            generateLuaFromForm();
        }
        if (Config.prefs(this).getBoolean("port_enabled", false) && !TriggerServer.isRunning()) {
            int port = Config.triggerPort(this);
            if (!TriggerServer.start(port)) {
                RejoinService.logLine(this, "LỖI", "Không mở được cổng " + port + ": "
                        + TriggerServer.lastError());
            }
        }
        updateBubbleUi();
        updatePortUi();
    }

    private void pickAutoexecFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_DIR);
        } catch (Throwable t) {
            toast("Máy không có trình chọn thư mục. Nhập tay đường dẫn vào ô.");
        }
    }

    private String treeUriToPath(Uri uri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(uri);
            String[] parts = docId.split(":", 2);
            String vol = parts[0];
            String rel = parts.length > 1 ? parts[1] : "";
            File base;
            if ("primary".equalsIgnoreCase(vol)) {
                base = Environment.getExternalStorageDirectory();
            } else if ("raw".equalsIgnoreCase(vol)) {
                return new File("/" + rel).getAbsolutePath();
            } else {
                base = new File("/storage/" + vol);
            }
            return new File(base, rel).getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private void setAutoexecDir(String dir) {
        if (etLuaDir == null) return;
        etLuaDir.setText(dir);
        Config.setAutoexecDir(this, dir);
        toast("Thư mục Autoexecute: " + dir);
    }

    private void updatePortUi() {
        if (btnPort == null) return;
        boolean wantOn = Config.prefs(this).getBoolean("port_enabled", false);
        boolean running = wantOn && TriggerServer.isRunning();
        int port = Config.triggerPort(this);
        btnPort.setText(running ? "ĐÓNG CỔNG :" + port + " (ON)" : "MỞ CỔNG :" + port + " (OFF)");
        if (running) {
            tvPortHint.setText("Cổng HTTP đang mở tại 127.0.0.1:" + port
                    + ". Acc nào báo disconnect (qua cổng hoặc file trigger) sẽ được đóng & mở lại đúng acc đó.");
        } else if (wantOn) {
            String err = TriggerServer.lastError();
            tvPortHint.setText("Cổng đang bật nhưng chưa mở được" + (err.isEmpty() ? "." : ": " + err));
        } else {
            tvPortHint.setText("Bật để script Lua gửi tín hiệu disconnect qua HTTP 127.0.0.1. Tắt = chỉ dùng file trigger trong thư mục Autoexecute.");
        }
    }

    private void onPortClicked() {
        boolean enabled = Config.prefs(this).getBoolean("port_enabled", false);
        SharedPreferences.Editor ed = Config.prefs(this).edit();
        if (enabled) {
            TriggerServer.stop();
            ed.putBoolean("port_enabled", false).apply();
            RejoinService.logLine(this, "PORT", "Đã đóng cổng điều khiển.");
            toast("Đã đóng cổng.");
            updatePortUi();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
            if (port < 1024 || port > 65535) throw new NumberFormatException();
        } catch (Exception e) {
            toast("Cổng phải là số từ 1024 đến 65535.");
            return;
        }
        ed.putString("trigger_port", String.valueOf(port)).apply();
        if (TriggerServer.start(port)) {
            ed.putBoolean("port_enabled", true).apply();
            RejoinService.logLine(this, "PORT", "Đã mở cổng 127.0.0.1:" + port + " (ON).");
            toast("Đã mở cổng 127.0.0.1:" + port);
        } else {
            ed.putBoolean("port_enabled", false).apply();
            String err = TriggerServer.lastError();
            RejoinService.logLine(this, "LỖI", "Không mở được cổng " + port + ": " + err);
            toast("Không mở được cổng " + port + ": " + err);
        }
        updatePortUi();
    }

    private boolean canWriteStorage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void onLuaClicked() {
        if (!canWriteStorage()) {
            pendingLua = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Throwable t) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Throwable t2) {
                        toast("Không mở được cài đặt quyền truy cập tệp.");
                    }
                }
            } else {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            }
            return;
        }
        generateLuaFromForm();
    }

    private boolean isBubbleEnabled() {
        return Config.prefs(this).getBoolean("bubble_enabled", false);
    }

    private void setBubbleEnabled(boolean enabled) {
        Config.prefs(this).edit().putBoolean("bubble_enabled", enabled).apply();
    }

    private void onBubbleClicked() {
        if (!Settings.canDrawOverlays(this)) {
            pendingBubble = true;
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                toast("Cấp quyền Hiển thị trên ứng dụng khác cho AutoRejoin.");
            } catch (Throwable t) {
                pendingBubble = false;
                toast("Không mở được cài đặt quyền hiển thị.");
            }
            return;
        }
        if (isBubbleEnabled()) {
            setBubbleEnabled(false);
            BubbleService.stop(this);
            toast("Đã tắt bóng log nổi.");
        } else {
            setBubbleEnabled(true);
            BubbleService.start(this);
            toast("Đã bật bóng log nổi. Bấm bóng LOG để mở log + START/STOP.");
        }
        updateBubbleUi();
    }

    private void updateBubbleUi() {
        if (btnBubble == null) return;
        boolean enabled = isBubbleEnabled();
        boolean runningBubble = BubbleService.running;
        btnBubble.setText(enabled ? "TẮT BÓNG LOG NỔI" : "BẬT BÓNG LOG NỔI");
        if (!enabled) {
            tvBubbleHint.setText("Bóng nổi hiện log + nút START/STOP trên mọi ứng dụng. Cần quyền Hiển thị trên ứng dụng khác.");
        } else if (!Settings.canDrawOverlays(this)) {
            tvBubbleHint.setText("Đã bật nhưng thiếu quyền Hiển thị trên ứng dụng khác — bấm lại để cấp quyền.");
        } else {
            tvBubbleHint.setText(runningBubble
                    ? "Bóng LOG đang nổi trên màn hình. Kéo để di chuyển, bấm để mở log + START/STOP."
                    : "Đang khởi động bóng log nổi...");
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(logPoller);
        try {
            unregisterReceiver(installReceiver);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private void pickApkFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/vnd.android.package-archive", "application/octet-stream"});
            startActivityForResult(i, REQ_PICK_APK);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("*/*");
                startActivityForResult(i, REQ_PICK_APK);
            } catch (Throwable t2) {
                toast("Không mở được trình chọn tệp.");
            }
        }
    }

    private void handleApkPicked(Intent data) {
        if (data == null || data.getData() == null) {
            toast("Không nhận được tệp APK.");
            return;
        }
        Uri uri = data.getData();
        btnPickApk.setEnabled(false);
        new Thread(() -> {
            String path = null;
            String label = "";
            String pkg = null;
            String error = null;
            try {
                File out = new File(getCacheDir(), "picked.apk");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    if (in == null) throw new IllegalStateException("Không đọc được tệp");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                }
                path = out.getAbsolutePath();
                PackageManager pm = getPackageManager();
                PackageInfo pi = pm.getPackageArchiveInfo(path, 0);
                if (pi == null || pi.packageName == null) {
                    throw new IllegalStateException("Tệp không phải APK hợp lệ");
                }
                pkg = pi.packageName;
                if (pi.applicationInfo != null) {
                    pi.applicationInfo.sourceDir = path;
                    pi.applicationInfo.publicSourceDir = path;
                    CharSequence l = pm.getApplicationLabel(pi.applicationInfo);
                    if (l != null) label = l.toString().trim();
                }
                Config.validatePackage(pkg);
            } catch (Throwable t) {
                error = t.getMessage() == null ? "Không đọc được APK" : t.getMessage();
            }
            final String fPath = path, fLabel = label, fPkg = pkg, fError = error;
            runOnUiThread(() -> {
                btnPickApk.setEnabled(true);
                if (fError != null || fPkg == null) {
                    toast("Lỗi APK: " + (fError == null ? "không xác định" : fError));
                    return;
                }
                final String title = (fLabel.isEmpty() ? fPkg : fLabel) + "  ·  " + fPkg;
                boolean installed = false;
                try {
                    installed = getPackageManager().getPackageInfo(fPkg, 0) != null;
                } catch (Throwable ignored) {
                }
                AlertDialog.Builder b = new AlertDialog.Builder(this)
                        .setTitle("APK: " + title)
                        .setMessage(installed
                                ? "Ứng dụng đã có trên máy. Thêm vào danh sách theo dõi?"
                                : "Ứng dụng chưa cài trên máy. Cài đặt rồi thêm vào danh sách theo dõi?")
                        .setNegativeButton("HỦY", null);
                if (installed) {
                    b.setPositiveButton("THÊM THEO DÕI", (d, w) -> addPackageToConfig(fPkg));
                } else {
                    b.setPositiveButton("CÀI + THEO DÕI", (d, w) -> {
                        addPackageToConfig(fPkg);
                        installApk(fPath);
                    });
                    b.setNeutralButton("CHỈ THEO DÕI", (d, w) -> addPackageToConfig(fPkg));
                }
                b.show();
            });
        }, "rejoin-apk-pick").start();
    }

    private void addPackageToConfig(String pkg) {
        List<String> oldPkgs = splitComma(etPackage.getText().toString());
        if (oldPkgs.contains(pkg)) {
            toast("Đã có trong danh sách: " + pkg);
            return;
        }
        oldPkgs.add(pkg);
        applyPackageSelection(oldPkgs);
    }

    private void installApk(String path) {
        try {
            PackageManager pm = getPackageManager();
            PackageInstaller installer = pm.getPackageInstaller();
            if (installer == null) {
                toast("Thiết bị không hỗ trợ cài đặt qua ứng dụng.");
                return;
            }
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            File apk = new File(path);
            PackageInstaller.Session session = installer.openSession(sessionId);
            try (FileInputStream in = new FileInputStream(apk);
                 java.io.OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                session.fsync(out);
            }
            Intent status = new Intent(ACTION_INSTALL_RESULT).setPackage(getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(this, sessionId, status, flags);
            session.commit(pi.getIntentSender());
            session.close();
            toast("Đang mở trình cài đặt...");
        } catch (Throwable t) {
            toast("Không cài được APK: " + t.getMessage());
        }
    }

    private void loadConfig() {
        SharedPreferences p = Config.prefs(this);
        etPackage.setText(p.getString("package", "com.roblox.client"));
        etVip.setText(p.getString("vip_link", ""));
        etPlace.setText(p.getString("place_id", "2753915549"));
        etMinutes.setText(p.getString("minutes", "60"));
        etScan.setText(p.getString("scan_seconds", "12"));
        etCooldown.setText(p.getString("cooldown_seconds", "45"));
        cbAuto.setChecked(p.getBoolean("auto_reconnect", true));
        etLuaDir.setText(Config.autoexecDir(this));
        etPort.setText(String.valueOf(Config.triggerPort(this)));
        setSpinner(spMode, p.getString("mode", "loop"));
    }

    private void setSpinner(Spinner sp, String value) {
        for (int i = 0; i < sp.getCount(); i++) {
            if (value.equals(String.valueOf(sp.getItemAtPosition(i)))) {
                sp.setSelection(i);
                return;
            }
        }
    }

    private void loadLogFile() {
        synchronized (RejoinService.LOGS) {
            if (!RejoinService.LOGS.isEmpty()) return;
            File f = new File(getFilesDir(), "log");
            if (!f.isFile()) return;
            List<String> lines = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) lines.add(line);
            } catch (Exception ignored) {
                return;
            }
            int start = Math.max(0, lines.size() - 120);
            for (int i = start; i < lines.size(); i++) RejoinService.LOGS.add(lines.get(i));
        }
    }

    private void showAppPicker() {
        btnPickApp.setEnabled(false);
        new Thread(() -> {
            List<AppEntry> apps = loadInstalledApps();
            runOnUiThread(() -> {
                btnPickApp.setEnabled(true);
                presentAppPicker(apps);
            });
        }, "rejoin-app-picker").start();
    }

    private List<AppEntry> loadInstalledApps() {
        PackageManager pm = getPackageManager();
        Map<String, String> byPkg = new HashMap<>();
        Set<String> seen = new HashSet<>();
        try {
            Intent launcher = new Intent(Intent.ACTION_MAIN);
            launcher.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(launcher, 0);
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                CharSequence l = ri.loadLabel(pm);
                String label = l == null ? "" : l.toString().trim();
                byPkg.put(pkg, label.isEmpty() ? pkg : label);
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse("roblox://placeId=2753915549"));
            List<ResolveInfo> list = pm.queryIntentActivities(view, 0);
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                CharSequence l = ri.loadLabel(pm);
                String label = l == null ? "" : l.toString().trim();
                byPkg.put(pkg, label.isEmpty() ? pkg : label);
            }
        } catch (Throwable ignored) {
        }
        try {
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai == null || ai.packageName == null) continue;
                String pkg = ai.packageName;
                if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && pm.getLaunchIntentForPackage(pkg) == null) continue;
                CharSequence l = ai.loadLabel(pm);
                String label = l == null ? "" : l.toString().trim();
                byPkg.put(pkg, label.isEmpty() ? pkg : label);
            }
        } catch (Throwable ignored) {
        }
        List<AppEntry> apps = new ArrayList<>();
        for (Map.Entry<String, String> e : byPkg.entrySet()) {
            apps.add(new AppEntry(e.getValue(), e.getKey()));
        }
        Collections.sort(apps, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                int c = a.label.compareToIgnoreCase(b.label);
                return c != 0 ? c : a.pkg.compareTo(b.pkg);
            }
        });
        return apps;
    }

    private void presentAppPicker(List<AppEntry> apps) {
        if (apps.isEmpty()) {
            toast("Không tìm thấy ứng dụng nào để chọn.");
            return;
        }
        List<String> oldPkgs = splitComma(etPackage.getText().toString());
        final Set<String> oldSet = new HashSet<>(oldPkgs);
        CharSequence[] items = new CharSequence[apps.size()];
        final boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) {
            AppEntry a = apps.get(i);
            items[i] = a.label + "  ·  " + a.pkg;
            checked[i] = oldSet.contains(a.pkg);
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Chọn ứng dụng theo dõi (chọn 1 hoặc nhiều app)")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNegativeButton("HỦY", null)
                .setPositiveButton("ÁP DỤNG", (d, w) -> {
                    List<String> selected = new ArrayList<>();
                    for (int i = 0; i < apps.size(); i++) {
                        if (checked[i]) selected.add(apps.get(i).pkg);
                    }
                    if (selected.isEmpty()) {
                        toast("Chọn ít nhất 1 ứng dụng.");
                        return;
                    }
                    applyPackageSelection(selected);
                })
                .create();
        dialog.show();
    }

    private List<String> splitComma(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String s : raw.split(",", -1)) {
            String t = s.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private void applyPackageSelection(List<String> selected) {
        List<String> oldPkgs = splitComma(etPackage.getText().toString());
        String vipRaw = etVip.getText().toString().trim();
        Map<String, String> vipByPkg = new HashMap<>();
        if (!oldPkgs.isEmpty() && !vipRaw.isEmpty()) {
            String[] parts = vipRaw.split(",", -1);
            if (parts.length == oldPkgs.size()) {
                for (int i = 0; i < oldPkgs.size(); i++) {
                    vipByPkg.put(oldPkgs.get(i), parts[i].trim());
                }
            }
        }
        List<String> newVips = new ArrayList<>();
        boolean anyVip = false;
        for (String pkg : selected) {
            String v = vipByPkg.containsKey(pkg) ? vipByPkg.get(pkg) : "";
            newVips.add(v);
            if (!v.isEmpty()) anyVip = true;
        }
        etPackage.setText(android.text.TextUtils.join(",", selected));
        if (!anyVip) {
            etVip.setText("");
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < newVips.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(newVips.get(i));
            }
            etVip.setText(sb.toString());
        }
        toast("Đã chọn " + selected.size() + " ứng dụng.");
    }

    private boolean accessibilityEnabledInSettings() {
        try {
            ComponentName expected = new ComponentName(this, RejoinAccessibilityService.class);
            String enabled = Settings.Secure.getString(
                    getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            for (String s : enabled.split(":")) {
                ComponentName c = ComponentName.unflattenFromString(s);
                if (c != null && c.equals(expected)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void refreshAccessibilityStatus() {
        boolean enabled = accessibilityEnabledInSettings();
        boolean ready = enabled && RejoinAccessibilityService.isReady();
        if (ready) {
            tvAccStatus.setText("Trạng thái: ĐÃ BẬT");
            tvAccStatus.setTextColor(0xFF24D3A5);
        } else if (enabled) {
            tvAccStatus.setText("Trạng thái: đã bật trong Cài đặt, chờ dịch vụ kết nối...");
            tvAccStatus.setTextColor(0xFFE0B341);
        } else {
            tvAccStatus.setText("Trạng thái: CHƯA BẬT — bấm nút trên để mở Cài đặt");
            tvAccStatus.setTextColor(0xFFE5484D);
        }
    }

    private void onStartClicked() {
        long placeId;
        int minutes, scan, cooldown;
        try {
            placeId = Long.parseLong(etPlace.getText().toString().trim());
            minutes = Integer.parseInt(etMinutes.getText().toString().trim());
            scan = Integer.parseInt(etScan.getText().toString().trim());
            cooldown = Integer.parseInt(etCooldown.getText().toString().trim());
        } catch (Exception e) {
            toast("Place ID / phút / giây phải là số.");
            return;
        }
        String pkg = etPackage.getText().toString().trim();
        String vip = etVip.getText().toString().trim();
        String mode = String.valueOf(spMode.getSelectedItem());
        boolean auto = cbAuto.isChecked();

        List<Config.Target> parsed;
        try {
            parsed = Config.parse(pkg, vip, placeId, minutes, mode, auto, scan, cooldown);
            if (parsed.isEmpty()) {
                throw new IllegalArgumentException("Chọn package trước khi chạy.");
            }
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "Cấu hình không hợp lệ" : e.getMessage();
            tvStatus.setText("LỖI • " + msg);
            toast(msg);
            return;
        }

        if (RejoinService.running) {
            toast("Đang chạy. Bấm STOP trước khi đổi cấu hình.");
            return;
        }
        if (!accessibilityEnabledInSettings() || !RejoinAccessibilityService.isReady()) {
            refreshAccessibilityStatus();
            toast("Bật Accessibility cho AutoRejoin trước khi chạy.");
            return;
        }
        Config.save(this, pkg, vip, etPlace.getText().toString().trim(),
                etMinutes.getText().toString().trim(), mode, auto,
                etScan.getText().toString().trim(), etCooldown.getText().toString().trim());
        Config.setAutoexecDir(this, etLuaDir.getText().toString());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
            return;
        }
        if (auto) {
            requestProjection();
        } else {
            startRejoinService(0, null);
            toast("Đang khởi động không cần màn hình (Lua trigger/heartbeat)...");
        }
    }

    private void startRejoinService(int resultCode, Intent data) {
        Intent i = new Intent(this, RejoinService.class)
                .setAction(RejoinService.ACTION_START)
                .putExtra(RejoinService.EXTRA_RESULT_CODE, resultCode);
        if (data != null) i.putExtra(RejoinService.EXTRA_RESULT_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        if (isBubbleEnabled() && Settings.canDrawOverlays(this)) {
            BubbleService.start(this);
        }
        toast("Đang khởi động...");
    }

    private void requestProjection() {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                startRejoinService(0, null);
                return;
            }
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
        } catch (Throwable t) {
            toast("Không mở được hộp thoại quay màn hình: " + t.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATION) {
            if (cbAuto.isChecked()) requestProjection();
            else startRejoinService(0, null);
        } else if (requestCode == REQ_STORAGE) {
            if (canWriteStorage()) {
                pendingLua = false;
                generateLuaFromForm();
            } else {
                pendingLua = false;
                toast("Cần quyền truy cập tệp để ghi vào thư mục Autoexecute.");
            }
        }
    }

    private void generateLuaFromForm() {
        long placeId;
        int minutes, scan, cooldown;
        try {
            placeId = Long.parseLong(etPlace.getText().toString().trim());
            minutes = Integer.parseInt(etMinutes.getText().toString().trim());
            scan = Integer.parseInt(etScan.getText().toString().trim());
            cooldown = Integer.parseInt(etCooldown.getText().toString().trim());
        } catch (Exception e) {
            toast("Place ID / phút / giây phải là số.");
            return;
        }
        final List<Config.Target> parsed;
        try {
            parsed = Config.parse(etPackage.getText().toString().trim(),
                    etVip.getText().toString().trim(), placeId, minutes,
                    String.valueOf(spMode.getSelectedItem()), cbAuto.isChecked(), scan, cooldown);
            if (parsed.isEmpty()) throw new IllegalArgumentException("Chọn package trước khi tạo script.");
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "Cấu hình không hợp lệ" : e.getMessage();
            tvStatus.setText("LỖI • " + msg);
            toast(msg);
            return;
        }
        final String autoexecPath = etLuaDir.getText().toString().trim().isEmpty()
                ? Config.DEFAULT_AUTOEXEC_DIR : etLuaDir.getText().toString().trim();
        Config.setAutoexecDir(this, autoexecPath);
        final int triggerPort = Config.triggerPort(this);
        btnLua.setEnabled(false);
        new Thread(() -> {
            List<String> written = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            try {
                File chosen = new File(autoexecPath);
                if (!chosen.isAbsolute()) {
                    throw new IllegalStateException("Đường dẫn phải là đường dẫn tuyệt đối, ví dụ /storage/emulated/0/Delta");
                }
                if (!chosen.isDirectory() && !chosen.mkdirs()) {
                    throw new IllegalStateException("Không tạo được thư mục " + chosen.getAbsolutePath());
                }
                // Write into the chosen folder and any Autoexecute subfolder it already has.
                List<File> dirs = Config.scriptWriteDirs(chosen);
                File triggerFile = new File(chosen, "autorejoin_trigger.txt");
                // Remove stale generated scripts (e.g. older versions that shipped teleport code).
                for (File dir : dirs) {
                    File[] old = dir.listFiles();
                    if (old == null) continue;
                    for (File f : old) {
                        String n = f.getName();
                        if (f.isFile() && n.startsWith("autorejoin_") && n.endsWith(".lua")) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        }
                    }
                }
                for (int i = 0; i < parsed.size(); i++) {
                    Config.Target t = parsed.get(i);
                    String base = "autorejoin_" + (i + 1) + "_" + sanitizeFilePart(t.pkg);
                    for (File dir : dirs) {
                        File targetFile = new File(dir, base + ".lua");
                        String lua = buildLuaScript(t, i + 1, targetFile.getAbsolutePath(),
                                autoexecPath, triggerFile.getAbsolutePath(), triggerPort);
                        try {
                            writeText(targetFile, lua);
                            written.add(targetFile.getAbsolutePath());
                        } catch (Throwable ex) {
                            errors.add(t.pkg + " → " + dir.getAbsolutePath() + ": " + ex.getMessage());
                        }
                    }
                }
            } catch (Throwable ex) {
                errors.add(ex.getMessage() == null ? "Lỗi ghi tệp" : ex.getMessage());
            }
            final List<String> fWritten = written;
            final List<String> fErrors = errors;
            runOnUiThread(() -> {
                btnLua.setEnabled(true);
                if (fWritten.isEmpty()) {
                    toast("Không ghi được script: " + (fErrors.isEmpty() ? "lỗi không xác định" : fErrors.get(0)));
                    return;
                }
                String lower = autoexecPath.toLowerCase();
                String execName = lower.contains("arc") ? "Arc" : (lower.contains("delta") ? "Delta" : "executor");
                StringBuilder msg = new StringBuilder();
                msg.append("Đã tạo ").append(fWritten.size()).append(" tệp:\n");
                for (String p : fWritten) msg.append("• ").append(p).append("\n");
                msg.append("\nĐã ghi vào thư mục Autoexecute: ").append(autoexecPath).append("\n");
                msg.append("Trong ").append(execName).append(": bật Autoexecute và trỏ đúng thư mục trên.\n");
                msg.append("Cổng điều khiển: 127.0.0.1:").append(triggerPort)
                        .append(Config.prefs(MainActivity.this).getBoolean("port_enabled", false) ? " (đang ON)" : " (đang OFF, script dùng file trigger)").append(".\n");
                msg.append("Script chỉ kiểm tra online/disconnect và báo cho app; không teleport. Acc nào còn online thì giữ nguyên, acc nào offline mới tắt & mở lại đúng acc đó.");
                if (!fErrors.isEmpty()) {
                    msg.append("\n\nLỗi:\n");
                    for (String e : fErrors) msg.append("• ").append(e).append("\n");
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Script Lua Auto Rejoin")
                        .setMessage(msg.toString())
                        .setPositiveButton("OK", null)
                        .show();
            });
        }, "rejoin-lua-writer").start();
    }

    private static String sanitizeFilePart(String pkg) {
        String s = pkg.replaceAll("[^A-Za-z0-9_]", "_");
        if (s.length() > 48) s = s.substring(0, 48);
        return s;
    }

    private static void writeText(File f, String content) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
    }

    private static String escapeLua(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String buildLuaScript(Config.Target t, int index, String scriptPath,
                                         String autoexecPath, String triggerFile, int triggerPort) {
        StringBuilder b = new StringBuilder();
        b.append("--[[\n");
        b.append("  AutoRejoin Monitor (generated by AutoRejoin APK)\n");
        b.append("  Acc #").append(index).append(" | package: ").append(t.pkg).append("\n");
        b.append("  Place ID: ").append(t.placeId).append("\n");
        b.append("  Loai: ").append(t.isVip() ? "VIP" : "Cong khai").append("\n");
        b.append("  Thu muc Autoexecute: ").append(autoexecPath).append("\n");
        b.append("  Script CHI kiem tra online/disconnect va bao cho APK; KHONG teleport.\n");
        b.append("  Acc con online: giu nguyen. Acc offline: APK tat & mo lai dung acc do.\n");
        b.append("]]\n\n");
        b.append("local CONFIG = {\n");
        b.append("    PACKAGE = \"").append(escapeLua(t.pkg)).append("\",\n");
        b.append("    PLACE_ID = ").append(t.placeId).append(",\n");
        b.append("    TRIGGER_FILE = \"").append(escapeLua(triggerFile)).append("\",\n");
        b.append("    TRIGGER_PORT = ").append(triggerPort).append(",\n");
        b.append("    SCAN_INTERVAL = 2.5,\n");
        b.append("    HEARTBEAT_INTERVAL = 5.0,\n");
        b.append("    REJOIN_COOLDOWN = 30.0,\n");
        b.append("    REQUIRED_HITS = 2,\n");
        b.append("}\n\n");
        b.append("local genv = (getgenv and getgenv()) or _G\n");
        b.append("if type(genv) ~= \"table\" then genv = _G end\n");
        b.append("if genv.__AutoRejoinMonitorRunning then return end\n");
        b.append("genv.__AutoRejoinMonitorRunning = true\n\n");
        b.append("local function log(msg)\n");
        b.append("    pcall(function() print(\"[AutoRejoin] \" .. tostring(msg)) end)\n");
        b.append("end\n\n");
        b.append("local DISCONNECT_PATTERNS = {\n");
        b.append("    \"disconnected\", \"disconnect\", \"reconnect\", \"reconnecting\",\n");
        b.append("    \"lost connection\", \"connection lost\", \"kicked\", \"error occurred\",\n");
        b.append("    \"error code\", \"server shut down\", \"server has shut down\", \"server closed\",\n");
        b.append("    \"288\",\n");
        b.append("    \"please check your internet\", \"roblox has encountered\",\n");
        b.append("    \"mất kết nối\", \"ngắt kết nối\", \"kết nối lại\", \"không thể kết nối\",\n");
        b.append("    \"bị mời ra\", \"MẤT KẾT NỐI\", \"NGẮT KẾT NỐI\", \"KẾT NỐI LẠI\",\n");
        b.append("    \"KHÔNG THỂ KẾT NỐI\", \"BỊ MỜI RA\",\n");
        b.append("}\n\n");
        b.append("local function textMatches(text)\n");
        b.append("    if type(text) ~= \"string\" or text == \"\" then return false end\n");
        b.append("    local lower = string.lower(text)\n");
        b.append("    for _, pat in ipairs(DISCONNECT_PATTERNS) do\n");
        b.append("        if string.find(lower, pat, 1, true) then return true end\n");
        b.append("    end\n");
        b.append("    return false\n");
        b.append("end\n\n");
        b.append("local function getCoreGui()\n");
        b.append("    local ok, cg = pcall(function() return game:GetService(\"CoreGui\") end)\n");
        b.append("    if ok and cg then return cg end\n");
        b.append("    return nil\n");
        b.append("end\n\n");
        b.append("local function isDisconnected()\n");
        b.append("    local cg = getCoreGui()\n");
        b.append("    if cg then\n");
        b.append("        local ok, descs = pcall(function() return cg:GetDescendants() end)\n");
        b.append("        if ok and descs then\n");
        b.append("            for _, d in ipairs(descs) do\n");
        b.append("                local okType, isText = pcall(function()\n");
        b.append("                    return d:IsA(\"TextLabel\") or d:IsA(\"TextButton\")\n");
        b.append("                end)\n");
        b.append("                if okType and isText then\n");
        b.append("                    local okText, text = pcall(function() return d.Text end)\n");
        b.append("                    if okText and textMatches(text) then return true end\n");
        b.append("                end\n");
        b.append("            end\n");
        b.append("        end\n");
        b.append("    end\n");
        b.append("    return false\n");
        b.append("end\n\n");
        b.append("local function httpCall(path, placeId)\n");
        b.append("    if not CONFIG.TRIGGER_PORT or CONFIG.TRIGGER_PORT <= 0 then return false end\n");
        b.append("    local req = (syn and syn.request) or http_request or (http and http.request) or request\n");
        b.append("    if not req then return false end\n");
        b.append("    local url = \"http://127.0.0.1:\" .. tostring(CONFIG.TRIGGER_PORT) .. path\n");
        b.append("        .. \"?pkg=\" .. CONFIG.PACKAGE .. \"&place=\" .. tostring(placeId or 0)\n");
        b.append("    local ok = pcall(function() req({ Url = url, Method = \"GET\" }) end)\n");
        b.append("    return ok\n");
        b.append("end\n\n");
        b.append("local function onlineFile()\n");
        b.append("    if not CONFIG.TRIGGER_FILE then return nil end\n");
        b.append("    local dir = string.match(CONFIG.TRIGGER_FILE, \"^(.*/)\")\n");
        b.append("    if not dir then return nil end\n");
        b.append("    return dir .. \"autorejoin_online_\" .. CONFIG.PACKAGE .. \".txt\"\n");
        b.append("end\n\n");
        b.append("local function beatOnline(placeId)\n");
        b.append("    local pid = placeId or CONFIG.PLACE_ID or 0\n");
        b.append("    if httpCall(\"/online\", pid) then return true end\n");
        b.append("    local ok = pcall(function()\n");
        b.append("        local f = onlineFile()\n");
        b.append("        if not writefile or not f then error(\"no writefile\") end\n");
        b.append("        writefile(f, tostring(os.time()) .. \"|\" .. CONFIG.PACKAGE .. \"|\" .. tostring(pid))\n");
        b.append("    end)\n");
        b.append("    return ok\n");
        b.append("end\n\n");
        b.append("local function signalFile(placeId)\n");
        b.append("    local ok, err = pcall(function()\n");
        b.append("        if not writefile or not CONFIG.TRIGGER_FILE then error(\"no writefile\") end\n");
        b.append("        writefile(CONFIG.TRIGGER_FILE, tostring(os.time()) .. \"|\" .. CONFIG.PACKAGE .. \"|\" .. tostring(placeId))\n");
        b.append("    end)\n");
        b.append("    return ok, err\n");
        b.append("end\n\n");
        b.append("local function signalApp(placeId)\n");
        b.append("    local pid = placeId or CONFIG.PLACE_ID or 0\n");
        b.append("    if httpCall(\"/disconnect\", pid) then\n");
        b.append("        log(\"Acc offline. Da bao APK qua cong \" .. tostring(CONFIG.TRIGGER_PORT) .. \" (\" .. CONFIG.PACKAGE .. \")\")\n");
        b.append("        return\n");
        b.append("    end\n");
        b.append("    local ok, err = signalFile(pid)\n");
        b.append("    if ok then\n");
        b.append("        log(\"Acc offline. Da bao APK qua file trigger (\" .. CONFIG.PACKAGE .. \")\")\n");
        b.append("    else\n");
        b.append("        log(\"Khong bao duoc APK: \" .. tostring(err))\n");
        b.append("    end\n");
        b.append("end\n\n");
        b.append("local lastAttempt = -1000\n");
        b.append("local lastBeat = -1000\n");
        b.append("local offlineHits = 0\n");
        b.append("log(\"Bat dau theo doi online/disconnect | place \" .. tostring(game.PlaceId))\n");
        b.append("while true do\n");
        b.append("    local ok, disconnected = pcall(isDisconnected)\n");
        b.append("    if ok and disconnected then\n");
        b.append("        offlineHits = offlineHits + 1\n");
        b.append("    else\n");
        b.append("        offlineHits = 0\n");
        b.append("    end\n");
        b.append("    if offlineHits >= CONFIG.REQUIRED_HITS then\n");
        b.append("        local now = os.clock()\n");
        b.append("        if now - lastAttempt > CONFIG.REJOIN_COOLDOWN then\n");
        b.append("            lastAttempt = now\n");
        b.append("            log(\"Phat hien disconnect. Bao APK dong app va mo lai (khong teleport).\")\n");
        b.append("            local pid = game.PlaceId\n");
        b.append("            if not pid or pid == 0 then pid = CONFIG.PLACE_ID end\n");
        b.append("            signalApp(pid)\n");
        b.append("        end\n");
        b.append("    else\n");
        b.append("        local beatNow = os.clock()\n");
        b.append("        if beatNow - lastBeat >= CONFIG.HEARTBEAT_INTERVAL then\n");
        b.append("            lastBeat = beatNow\n");
        b.append("            local pid = game.PlaceId\n");
        b.append("            if not pid or pid == 0 then pid = CONFIG.PLACE_ID end\n");
        b.append("            beatOnline(pid)\n");
        b.append("        end\n");
        b.append("    end\n");
        b.append("    task.wait(CONFIG.SCAN_INTERVAL)\n");
        b.append("end\n");
        return b.toString();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK) {
            if (resultCode == RESULT_OK) handleApkPicked(data);
            return;
        }
        if (requestCode == REQ_PICK_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                String path = treeUriToPath(data.getData());
                if (path == null || path.isEmpty()) {
                    toast("Không đọc được đường dẫn thư mục, hãy nhập tay.");
                } else {
                    setAutoexecDir(path);
                }
            }
            return;
        }
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode != RESULT_OK || data == null) {
            toast("Không chia sẻ màn hình — chạy không màn hình bằng Lua trigger/heartbeat.");
            startRejoinService(0, null);
            return;
        }
        startRejoinService(resultCode, data);
    }

    private void onStopClicked() {
        Intent i = new Intent(this, RejoinService.class).setAction(RejoinService.ACTION_STOP);
        try {
            startService(i);
        } catch (Throwable ignored) {
            stopService(new Intent(this, RejoinService.class));
        }
        toast("Đã dừng.");
    }

    private void refreshStatusAndLog() {
        refreshAccessibilityStatus();
        boolean running = RejoinService.running;
        if (running) {
            tvStatus.setText("● ĐANG CHẠY  •  " + RejoinService.summary);
            tvStatus.setTextColor(0xFF24D3A5);
        } else {
            tvStatus.setText("○ Chưa chạy");
            tvStatus.setTextColor(0xFF8B9BB0);
        }
        btnStop.setEnabled(running);
        btnStop.setAlpha(running ? 1f : 0.5f);

        String text;
        synchronized (RejoinService.LOGS) {
            int n = RejoinService.LOGS.size();
            int from = Math.max(0, n - 150);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < n; i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(RejoinService.LOGS.get(i));
            }
            text = sb.length() == 0 ? "Chưa có nhật ký." : sb.toString();
        }
        if (!text.equals(lastLogText)) {
            lastLogText = text;
            tvLog.setText(text);
        }
        updateBubbleUi();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
