package com.vietpham.autorejoin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Foreground service running the scheduler and OCR reconnect watchers.
 * Uses only MediaProjection (screen capture) and AccessibilityService (taps /
 * foreground tracking / ending the game process). Never opens Settings App
 * info. No ADB, root or Shizuku.
 */
public class RejoinService extends Service {

    public static final String ACTION_START = "com.vietpham.autorejoin.START";
    public static final String ACTION_STOP = "com.vietpham.autorejoin.STOP";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    private static final String CHANNEL_ID = "rejoin";
    private static final int NOTIFICATION_ID = 1001;

    private static final int STATE_RUNNING = 1;
    private static final int STATE_ABSENT = 2;
    private static final int STATE_UNKNOWN = 0;
    /** Transient foreground (Settings, system bars, screen off): hold state, never an error. */
    private static final int STATE_HOLD = 3;

    private static final Object UI_LOCK = new Object();
    /** Number of workers currently driving system UI (Settings force-stop / launch). */
    private static final AtomicInteger UI_OPS = new AtomicInteger(0);
    /** Uptime until which foreground reads are ignored after a system UI sequence. */
    private static volatile long uiIdleAt = 0L;

    public static volatile boolean running = false;
    public static volatile String summary = "Chưa chạy";
    public static final List<String> LOGS = Collections.synchronizedList(new ArrayList<String>());

    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<Thread> workers = new CopyOnWriteArrayList<>();
    /** pkg -> wall-clock ms when the Lua script reported a disconnect for that app. */
    private final Map<String, Long> luaTriggers = new ConcurrentHashMap<>();
    /** Packages tracked by the current run (set in bootstrap). */
    private volatile List<Config.Target> activeTargets = Collections.emptyList();
    /** pkg -> wall-clock ms of the last online heartbeat from its Lua script. */
    private final Map<String, Long> lastOnline = new ConcurrentHashMap<>();
    /** pkg -> epoch second when the offline signal arrived (ignores stale heartbeat files). */
    private final Map<String, Long> offlineAtSec = new ConcurrentHashMap<>();
    /** pkg -> wall-clock ms of the last launch/relaunch (startup grace window). */
    private final Map<String, Long> launchedAt = new ConcurrentHashMap<>();
    /** Uptime ms of the last kill/launch UI sequence (one relaunch at a time across packages). */
    private static volatile long lastUiLaunchAt = 0L;
    /** Wall-clock epoch second when the current run started; older trigger files are stale. */
    private volatile long startedAtSec = 0L;
    /** Slow phones (UGPhone): heartbeat every 5s can lag well past 15s without being offline. */
    private static final long ONLINE_TTL_MS = 45_000L;
    /** Lua heartbeat older than this (and only while the game is foreground) means a stalled script. */
    private static final long WATCHDOG_LOST_MS = 90_000L;
    /** Give a freshly launched game this long to load and start the Lua script. */
    private static final long WATCHDOG_GRACE_MS = 120_000L;
    /** After a launch never judge the package absent or kill it for this long (slow loading). */
    private static final long LAUNCH_GRACE_MS = 120_000L;
    /** The game must stay away from the screen this long before it is treated as closed. */
    private static final long ABSENT_CONFIRM_MS = 6_000L;
    /** Minimum gap between kill/launch UI sequences so the foreground can settle. */
    private static final long RELAUNCH_GAP_MS = 8_000L;
    /** Accept a Lua disconnect signal no older than this (slow devices deliver it late). */
    private static final long TRIGGER_MAX_AGE_MS = 60_000L;
    /** Wait before retrying a failed launch. */
    private static final long LAUNCH_FAIL_RETRY_MS = 30_000L;
    /** Packages that have sent at least one Lua heartbeat in this run (headless mode eligible). */
    private final Set<String> luaCapable = ConcurrentHashMap.newKeySet();
    /** pkg -> wall-clock ms until which the heartbeat watchdog stays quiet (game loading). */
    private final Map<String, Long> watchdogGraceUntil = new ConcurrentHashMap<>();
    private PowerManager.WakeLock wakeLock;
    private ScreenCaptureManager capture;
    private String homePackage;
    private final Set<String> launcherPackages = new HashSet<>();
    private boolean started = false;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "AutoRejoin", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Roblox auto rejoin scheduler");
            nm.createNotificationChannel(ch);
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                homePackage = ri.activityInfo.packageName;
                launcherPackages.add(homePackage);
            }
            List<ResolveInfo> homes = getPackageManager().queryIntentActivities(home, 0);
            if (homes != null) {
                for (ResolveInfo r : homes) {
                    if (r != null && r.activityInfo != null && r.activityInfo.packageName != null) {
                        launcherPackages.add(r.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopAll();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started) return START_NOT_STICKY;
        started = true;
        int resultCode = intent == null ? 0 : intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent resultData = intent == null ? null : intent.getParcelableExtra(EXTRA_RESULT_DATA);
        try {
            goForeground(resultData != null);
        } catch (Throwable t) {
            logLine("LỖI", "Không khởi động được dịch vụ nền: " + t.getMessage());
            stopAll();
            stopSelf();
            return START_NOT_STICKY;
        }
        startWorker(() -> bootstrap(resultCode, resultData), "rejoin-bootstrap");
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, RejoinService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("AutoRejoin đang chạy")
                .setContentText(summary)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "Dừng", stopPi).build());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private void goForeground(boolean withProjection) {
        Notification n = buildNotification();
        int sdk = Build.VERSION.SDK_INT;
        if (withProjection && sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                            | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else if (withProjection && sdk >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else if (!withProjection && sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private void bootstrap(int resultCode, Intent resultData) {
        if (!RejoinAccessibilityService.isReady()) {
            logLine("LỖI", "Chưa bật Accessibility cho AutoRejoin. Mở Cài đặt trợ năng và bật AutoRejoin.");
            stopAll();
            stopSelf();
            return;
        }
        List<Config.Target> targets;
        try {
            targets = Config.load(this);
        } catch (Exception e) {
            logLine("LỖI", "Kiểm tra config: " + e.getMessage());
            stopAll();
            stopSelf();
            return;
        }
        if (targets.isEmpty()) {
            logLine("LỖI", "Chưa chọn package. Nhập package rồi bấm START.");
            stopAll();
            stopSelf();
            return;
        }
        if (resultData != null) {
            try {
                capture = new ScreenCaptureManager(this, resultCode, resultData);
            } catch (Exception e) {
                capture = null;
                logLine("CẢNH BÁO", "Không tạo được trình quay màn hình: " + e.getMessage());
            }
        }
        if (capture == null) {
            logLine("INFO", "Chạy không cần màn hình: dùng tín hiệu Lua (cổng/file) + heartbeat + Accessibility.");
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoRejoin:worker");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }

        for (Config.Target t : targets) {
            if (stopping.get()) break;
            if (!resolve(t)) {
                logLine("LỖI", t.pkg + " không nhận link. Kiểm tra package và VIP.");
                stopAll();
                stopSelf();
                return;
            }
        }
        if (stopping.get()) return;

        activeTargets = targets;
        TriggerServer.setListener(new TriggerServer.Listener() {
            @Override
            public boolean onTrigger(String pkg, long placeId) {
                if (!isTracked(pkg)) {
                    logLine("PORT", pkg + " · Báo offline nhưng không có trong danh sách theo dõi.");
                    return false;
                }
                lastOnline.remove(pkg);
                offlineAtSec.put(pkg, System.currentTimeMillis() / 1000L);
                luaTriggers.put(pkg, System.currentTimeMillis());
                watchdogGraceUntil.put(pkg, System.currentTimeMillis() + WATCHDOG_GRACE_MS);
                logLine("PORT", pkg + " · Acc offline/disconnect qua cổng " + TriggerServer.port()
                        + " (place " + placeId + ").");
                return true;
            }

            @Override
            public boolean onOnline(String pkg, long placeId) {
                if (!isTracked(pkg)) return false;
                markOnline(pkg);
                return true;
            }
        });

        startedAtSec = System.currentTimeMillis() / 1000L;
        running = true;
        summary = targets.size() + " app • Không root • Place " + targets.get(0).placeId;
        updateNotification();
        logLine("INFO", "Bắt đầu • " + summary);
        for (int i = 0; i < targets.size(); i++) {
            Config.Target t = targets.get(i);
            String tag = targets.size() > 1 ? String.format(Locale.ROOT, "[%02d] ", i + 1) : "";
            logLine("INFO", tag + t.pkg + " · " + (t.isVip() ? "VIP" : "Công khai")
                    + " · " + t.minutes + " phút · " + t.mode
                    + " · Reconnect " + (t.autoReconnect ? "mỗi " + t.scanSeconds + " giây" : "Tắt"));
            startWorker(() -> supervise(t, tag), "supervise-" + i);
            if (t.autoReconnect && capture != null) {
                startWorker(() -> watchOcr(t), "ocr-" + i);
            } else if (t.autoReconnect) {
                logLine("INFO", tag + t.pkg + " · OCR tắt (không có quyền màn hình) — dùng Lua trigger/heartbeat.");
            }
        }
        startWorker(this::watchLuaTrigger, "lua-trigger");
    }

    private boolean isTracked(String pkg) {
        for (Config.Target t : activeTargets) {
            if (t.pkg.equals(pkg)) return true;
        }
        return false;
    }

    /** Record an online heartbeat; only the first transition is logged. */
    private void markOnline(String pkg) {
        boolean wasOnline = isOnline(pkg);
        luaCapable.add(pkg);
        lastOnline.put(pkg, System.currentTimeMillis());
        if (!wasOnline) logLine("ONLINE", pkg + " · Acc đang online — không rejoin.");
    }

    /** True while the account's Lua script is still sending heartbeats (game online). */
    private boolean isOnline(String pkg) {
        Long t = lastOnline.get(pkg);
        return t != null && System.currentTimeMillis() - t <= ONLINE_TTL_MS;
    }

    /**
     * Lua scripts write <epoch_seconds>|<package>|<placeId> to
     * autorejoin_trigger.txt in the chosen Autoexecute folder when they detect
     * a disconnect, and refresh autorejoin_online_<package>.txt every few
     * seconds while the account is online. The supervisor only restarts the
     * package whose account went offline; online accounts are left alone.
     * Watches the chosen folder plus legacy Delta / Arc locations so scripts
     * generated by older builds keep working.
     */
    private void watchLuaTrigger() {
        Map<String, Long> lastEpochByFile = new java.util.HashMap<>();
        while (!stopping.get()) {
            try {
                Set<String> seen = new HashSet<>();
                for (File dir : Config.triggerDirs(this)) {
                    // Offline/disconnect trigger file.
                    File f = new File(dir, "autorejoin_trigger.txt");
                    String key = f.getAbsolutePath();
                    if (seen.add(key) && f.isFile()) {
                        byte[] buf = new byte[512];
                        int n;
                        try (FileInputStream in = new FileInputStream(f)) {
                            n = in.read(buf);
                        }
                        if (n > 0) {
                            String content = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                            String[] parts = content.split("\\|");
                            if (parts.length >= 2) {
                                long epoch = Long.parseLong(parts[0].trim());
                                String pkg = parts[1].trim();
                                long now = System.currentTimeMillis();
                                Long prev = lastEpochByFile.get(key);
                                if ((prev == null || epoch > prev)
                                        && epoch >= startedAtSec
                                        && Math.abs(now - epoch * 1000L) <= TRIGGER_MAX_AGE_MS) {
                                    lastEpochByFile.put(key, epoch);
                                    lastOnline.remove(pkg);
                                    offlineAtSec.put(pkg, now / 1000L);
                                    luaTriggers.put(pkg, now);
                                    watchdogGraceUntil.put(pkg, now + WATCHDOG_GRACE_MS);
                                    logLine("LUA", pkg + " · Script báo offline/disconnect.");
                                }
                            }
                        }
                    }
                    // Online heartbeat files (fallback when the control port is OFF).
                    File[] beats = dir.listFiles((d, name) ->
                            name.startsWith("autorejoin_online_") && name.endsWith(".txt"));
                    if (beats == null) continue;
                    long now = System.currentTimeMillis();
                    for (File bf : beats) {
                        if (!seen.add(bf.getAbsolutePath()) || !bf.isFile()) continue;
                        try {
                            byte[] buf = new byte[256];
                            int n;
                            try (FileInputStream in = new FileInputStream(bf)) {
                                n = in.read(buf);
                            }
                            if (n <= 0) continue;
                            String content = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                            String[] parts = content.split("\\|");
                            if (parts.length < 2) continue;
                            long epoch = Long.parseLong(parts[0].trim());
                            String bpkg = parts[1].trim();
                            Long off = offlineAtSec.get(bpkg);
                            if (off != null && epoch < off) continue;
                            if (Math.abs(now - epoch * 1000L) <= ONLINE_TTL_MS + 5_000L) {
                                markOnline(bpkg);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // Screen-independent watchdog: a package that already proved it runs
            // the Lua heartbeat going silent means the game/script stalled or the
            // clone never reached the game. Reset its task after the grace period.
            // Slow devices (UGPhone): Android freezes background tabs, so a silent
            // heartbeat there is normal. Only judge the package that is on screen,
            // and give it a full grace window whenever it comes back to the front.
            RejoinAccessibilityService acc = RejoinAccessibilityService.instance;
            String fg = acc == null ? null : acc.currentForegroundPackage();
            for (Config.Target t : activeTargets) {
                if (!luaCapable.contains(t.pkg)) continue;
                long now = System.currentTimeMillis();
                if (fg == null || !fg.equals(t.pkg)) {
                    watchdogGraceUntil.put(t.pkg, now + WATCHDOG_GRACE_MS);
                    continue;
                }
                if (inLaunchGrace(t.pkg)) continue;
                if (luaTriggers.containsKey(t.pkg)) continue;
                Long last = lastOnline.get(t.pkg);
                if (last != null && now - last <= WATCHDOG_LOST_MS) continue;
                Long grace = watchdogGraceUntil.get(t.pkg);
                if (grace != null && now < grace) continue;
                watchdogGraceUntil.put(t.pkg, now + WATCHDOG_GRACE_MS);
                lastOnline.remove(t.pkg);
                luaTriggers.put(t.pkg, now);
                logLine("WATCHDOG", t.pkg + " · Mất heartbeat Lua > "
                        + (WATCHDOG_LOST_MS / 1000) + "s — đóng tab và mở lại.");
            }
            if (!sleep(700)) break;
        }
    }

    private void startWorker(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        workers.add(t);
        t.start();
    }

    private boolean sleep(long ms) {
        if (stopping.get()) return false;
        try {
            Thread.sleep(ms);
            return !stopping.get();
        } catch (InterruptedException e) {
            return false;
        }
    }

    private void updateInfo(String pkg, Config.Target t) {
        if ("watch".equals(t.mode)) {
            summary = pkg + " • Place " + t.placeId + " • Tắt lịch định kỳ";
        } else {
            String next = new SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                    .format(new Date(System.currentTimeMillis() + t.minutes * 60_000L));
            summary = pkg + " • Place " + t.placeId + " • Lần tiếp theo lúc " + next;
        }
        updateNotification();
    }

    private void supervise(Config.Target t, String tag) {
        long period = t.minutes * 60_000L;
        long due = System.currentTimeMillis() + period;
        long retry = 0;
        String previous = "unknown";
        boolean onlineSkipLogged = false;
        String targetKind = t.isVip() ? "VIP" : "Công khai";

        if ("watch".equals(t.mode)) {
            logLine("LỊCH", tag + t.pkg + " · Tắt lịch định kỳ");
            updateInfo(t.pkg, t);
        } else {
            logNext(t, tag, period);
        }

        while (!stopping.get()) {
            // Another worker is driving Settings / launching; foreground is transient.
            if (uiBusy()) {
                if (!sleep(300)) break;
                continue;
            }
            Long trig = luaTriggers.get(t.pkg);
            if (trig != null && luaTriggers.remove(t.pkg, trig)) {
                long age = System.currentTimeMillis() - trig;
                Long beat = lastOnline.get(t.pkg);
                if (beat != null && beat > trig) {
                    logLine("LUA", tag + t.pkg + " · Script đã online lại trước khi xử lý — bỏ qua rejoin.");
                } else if (age > TRIGGER_MAX_AGE_MS) {
                    logLine("LỖI", tag + t.pkg + " · Tín hiệu Lua đã cũ (" + (age / 1000) + "s) — bỏ qua.");
                } else {
                    logLine("LUA", tag + t.pkg + " · Đóng app và mở lại ngay (disconnect do script Lua báo).");
                    boolean launched = resetAndLaunch(t, true);
                    lastOnline.remove(t.pkg);
                    if (launched) {
                        logLine("OK", tag + t.pkg + " · Đã tắt và mở lại acc offline.");
                        previous = "starting";
                        retry = 0;
                        due = System.currentTimeMillis() + period;
                        if (!"watch".equals(t.mode)) logNext(t, tag, period);
                    } else {
                        logLine("LỖI", tag + t.pkg + " · Không mở được game sau khi Lua báo disconnect.");
                        retry = System.currentTimeMillis() + LAUNCH_FAIL_RETRY_MS;
                    }
                }
                if (!sleep(1200)) break;
                continue;
            }
            int state = processState(t.pkg);
            if (state == STATE_HOLD) {
                if (!sleep(500)) break;
                continue;
            }
            if (state == STATE_UNKNOWN) {
                // Settings, system bars, keyguard, our own UI and screen-off are
                // transient: poll for a while before calling it an Accessibility error.
                long deadline = SystemClock.uptimeMillis() + 10_000L;
                int settled = STATE_UNKNOWN;
                while (!stopping.get() && SystemClock.uptimeMillis() < deadline) {
                    if (uiBusy() || !screenOn()) {
                        deadline = SystemClock.uptimeMillis() + 10_000L;
                        if (!sleep(300)) break;
                        continue;
                    }
                    settled = processState(t.pkg);
                    if (settled != STATE_UNKNOWN) break;
                    if (!sleep(400)) break;
                }
                if (stopping.get()) break;
                if (settled == STATE_UNKNOWN) {
                    if (!"error".equals(previous)) {
                        logLine("LỖI", tag + t.pkg + " · Không đọc được trạng thái ứng dụng. Kiểm tra Accessibility.");
                    }
                    previous = "error";
                    if (!sleep(2000)) break;
                    continue;
                }
                if (settled == STATE_HOLD) {
                    if (!sleep(500)) break;
                    continue;
                }
                state = settled;
            }
            boolean needStop;
            if (state == STATE_ABSENT) {
                // Slow phones: the game is still loading or the launcher is just
                // transitioning. Never relaunch/kill it inside the startup grace
                // window, otherwise every tab gets killed while still loading.
                if (inLaunchGrace(t.pkg) || System.currentTimeMillis() < retry) {
                    if (!sleep(2000)) break;
                    continue;
                }
                // If the game window changed to the foreground very recently
                // (slow app switch), give it time before calling it absent.
                long seen = RejoinAccessibilityService.lastSeenMillis(t.pkg);
                if (seen > 0 && SystemClock.uptimeMillis() - seen < ABSENT_CONFIRM_MS) {
                    if (!sleep(1000)) break;
                    continue;
                }
                logLine("CHỜ", tag + t.pkg + " · Roblox đã tắt. Kiểm tra lại sau 5 giây.");
                if (!sleep(5000)) break;
                state = processState(t.pkg);
                if (state == STATE_RUNNING) {
                    logLine("OK", tag + t.pkg + " · Hủy mở lại vì Roblox đã chạy.");
                    previous = "running";
                    retry = 0;
                    due = System.currentTimeMillis() + period;
                    if (!"watch".equals(t.mode)) logNext(t, tag, period);
                    continue;
                } else if (state != STATE_ABSENT) {
                    logLine("LỖI", tag + t.pkg + " · Chưa xác nhận được trạng thái. Tạm hoãn.");
                    if (!sleep(3000)) break;
                    continue;
                }
                needStop = false;
                logLine("MỞ", tag + t.pkg + " · Mở lại Roblox • " + targetKind);
            } else {
                if (!"running".equals(previous)) {
                    logLine("OK", tag + t.pkg + " · Roblox đang chạy.");
                }
                previous = "running";
                retry = 0;
                if ("watch".equals(t.mode) || System.currentTimeMillis() < due) {
                    if (!sleep(2000)) break;
                    continue;
                }
                // Just (re)launched and still loading: don't force-stop it now.
                if (inLaunchGrace(t.pkg)) {
                    if (!sleep(2000)) break;
                    continue;
                }
                // Acc nào đang online thì không rejoin: chỉ dời lần kiểm tra sau.
                if (isOnline(t.pkg)) {
                    if (!onlineSkipLogged) {
                        logLine("LỊCH", tag + t.pkg + " · Acc đang online, không rejoin.");
                        onlineSkipLogged = true;
                    }
                    due = System.currentTimeMillis() + 15_000L;
                    if (!sleep(1000)) break;
                    continue;
                }
                onlineSkipLogged = false;
                needStop = true;
                logLine("LỊCH", tag + t.pkg + " · Acc offline — tắt và mở lại acc này.");
            }
            if (stopping.get()) break;

            boolean launched = resetAndLaunch(t, needStop);
            if (launched) {
                logLine("OK", tag + t.pkg + " · Đã gửi lệnh mở game.");
                previous = "starting";
                retry = 0;
                due = System.currentTimeMillis() + period;
                if (!"watch".equals(t.mode)) logNext(t, tag, period);
                if (!sleep(2000)) break;
                continue;
            }
            logLine("LỖI", tag + t.pkg + " · Không mở được game. Thử lại sau " + (LAUNCH_FAIL_RETRY_MS / 1000) + " giây.");
            retry = System.currentTimeMillis() + LAUNCH_FAIL_RETRY_MS;
            due = retry;
            if (!sleep(2000)) break;
        }
    }

    private void logNext(Config.Target t, String tag, long period) {
        String next = new SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                .format(new Date(System.currentTimeMillis() + period));
        logLine("LỊCH", tag + t.pkg + " · Place " + t.placeId + " · Lần tiếp theo lúc " + next);
        updateInfo(t.pkg, t);
    }

    private static boolean uiBusy() {
        return UI_OPS.get() > 0 || SystemClock.uptimeMillis() < uiIdleAt;
    }

    private boolean screenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private static boolean isTransientSystemUi(String fg) {
        return fg.equals("com.android.systemui")
                || fg.equals("com.android.settings")
                || fg.contains("keyguard")
                || fg.contains("permissioncontroller")
                || fg.contains("packageinstaller")
                || fg.equals("android");
    }

    private int processState(String pkg) {
        RejoinAccessibilityService acc = RejoinAccessibilityService.instance;
        if (acc == null) return STATE_UNKNOWN;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return STATE_HOLD;
        String fg = acc.currentForegroundPackage();
        if (fg == null || fg.isEmpty()) return STATE_UNKNOWN;
        if (fg.equals(pkg)) return STATE_RUNNING;
        // Another app (including our own configuration screen) is foreground:
        // the game is assumed to still be running in background.
        if (fg.equals(getPackageName())) return STATE_RUNNING;
        if (isTransientSystemUi(fg)) return STATE_HOLD;
        if (launcherPackages.contains(fg) || (homePackage != null && fg.equals(homePackage))) {
            return STATE_ABSENT;
        }
        if (fg.toLowerCase(Locale.ROOT).contains("launcher")) return STATE_ABSENT;
        return STATE_RUNNING;
    }

    private Intent viewIntent(Config.Target t) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(t.link));
        i.setPackage(t.pkg);
        return i;
    }

    private Intent viewIntent(Config.Target t, String uri) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
        i.setPackage(t.pkg);
        return i;
    }

    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) return null;
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) return pair.substring(eq + 1);
        }
        return null;
    }

    /**
     * Deep-link candidates for a package, best first. Clone builds usually keep
     * the in-app roblox:// scheme but drop the https://www.roblox.com filter
     * (or the reverse), so a link that only matches one of them must be retried
     * in the other form before falling back to the launcher (home screen).
     */
    private List<Intent> linkCandidates(Config.Target t) {
        List<Intent> out = new ArrayList<>();
        out.add(viewIntent(t));
        if (t.link.startsWith("https:")) {
            String code = queryParam(t.link, "privateServerLinkCode");
            if (code == null) code = queryParam(t.link, "code");
            String uri = "roblox://experiences/start?placeId=" + t.placeId;
            if (code != null && !code.isEmpty()) uri += "&linkCode=" + code;
            out.add(viewIntent(t, uri));
            out.add(viewIntent(t, "roblox://placeId=" + t.placeId));
        }
        return out;
    }

    private boolean resolve(Config.Target t) {
        PackageManager pm = getPackageManager();
        for (Intent i : linkCandidates(t)) {
            try {
                ResolveInfo ri = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null) return true;
            } catch (Throwable ignored) {
            }
        }
        // Clone builds without a deep-link handler: fall back to the launcher activity.
        try {
            return pm.getLaunchIntentForPackage(t.pkg) != null;
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean launch(Config.Target t) {
        boolean ok = launchInternal(t);
        if (ok) watchdogGraceUntil.put(t.pkg, System.currentTimeMillis() + WATCHDOG_GRACE_MS);
        return ok;
    }

    /** True while the app is still loading after its last launch (never kill it in this window). */
    private boolean inLaunchGrace(String pkg) {
        Long at = launchedAt.get(pkg);
        return at != null && System.currentTimeMillis() - at < LAUNCH_GRACE_MS;
    }

    /** Record a launch and its startup grace window. */
    private boolean launchTracked(Config.Target t) {
        boolean ok = launch(t);
        if (ok) {
            launchedAt.put(t.pkg, System.currentTimeMillis());
            lastUiLaunchAt = SystemClock.uptimeMillis();
        }
        return ok;
    }

    /** One relaunch at a time: let the foreground settle before touching the next package. */
    private boolean waitLaunchSlot() {
        while (!stopping.get()) {
            long gap = RELAUNCH_GAP_MS - (SystemClock.uptimeMillis() - lastUiLaunchAt);
            if (gap <= 0) return true;
            if (!sleep(Math.min(gap, 1000L))) return false;
        }
        return false;
    }

    private boolean launchInternal(Config.Target t) {
        PackageManager pm = getPackageManager();
        for (Intent view : linkCandidates(t)) {
            try {
                ResolveInfo ri = pm.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri == null || ri.activityInfo == null) continue;
            } catch (Throwable ignored) {
                continue;
            }
            try {
                view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                if (RejoinAccessibilityService.launchActivity(view)) return true;
            } catch (Throwable ignored) {
            }
        }
        // Never fall back to the launcher: that only opens Roblox to the home
        // screen and leaves the account idle. If the clone accepts no deep link,
        // leave the game closed (the caller already killed the tab).
        logLine("LINK", t.pkg + " · App không nhận deep link nào — giữ tab game đã tắt, không mở sảnh Roblox.");
        return false;
    }

    /**
     * Serialized kill/launch sequence: force-stop (optional) then launch the
     * package. Waits for the global relaunch gap so a slow device can settle.
     */
    private boolean resetAndLaunch(Config.Target t, boolean needStop) {
        if (!waitLaunchSlot()) return false;
        UI_OPS.incrementAndGet();
        try {
            synchronized (UI_LOCK) {
                if (stopping.get()) return false;
                if (needStop) {
                    boolean stopped = RejoinAccessibilityService.forceStopPackage(t.pkg, 6000);
                    if (!stopped) {
                        logLine("LỖI", t.pkg + " · Không buộc dừng được qua Cài đặt, mở lại trực tiếp.");
                    }
                }
                return launchTracked(t);
            }
        } finally {
            uiIdleAt = SystemClock.uptimeMillis() + 2500L;
            UI_OPS.decrementAndGet();
        }
    }

    /** Kill the clone tab/task and open the game again from a clean task. */
    private boolean resetAndLaunch(Config.Target t) {
        boolean launched = resetAndLaunch(t, true);
        if (launched) {
            logLine("OK", t.pkg + " · Đã đóng tab cũ và mở lại game.");
        } else {
            logLine("LỖI", t.pkg + " · Không mở lại được game.");
        }
        return launched;
    }

    private void watchOcr(Config.Target t) {
        OcrScanner scanner;
        try {
            scanner = new OcrScanner();
        } catch (Throwable e) {
            logLine("LỖI", t.pkg + " · Không khởi tạo được OCR: " + e.getMessage());
            return;
        }
        int errors = 0;
        try {
            while (!stopping.get()) {
                try {
                    RejoinAccessibilityService acc = RejoinAccessibilityService.instance;
                    if (acc == null) throw new IllegalStateException("accessibility");
                    String fg = acc.currentForegroundPackage();
                    if (fg == null || !fg.equals(t.pkg)) {
                        errors = 0;
                        if (!sleep(t.scanSeconds * 1000L)) break;
                        continue;
                    }
                    ScreenCaptureManager cap = capture;
                    if (cap == null) throw new IllegalStateException("capture");
                    Bitmap first = cap.capture(2500);
                    if (first == null) throw new IllegalStateException("screencap");
                    OcrScanner.ScanResult hit;
                    try {
                        hit = scanner.scan(first);
                    } finally {
                        first.recycle();
                    }
                    if (hit != null && hit.actionable()) {
                        if (!sleep(1000)) break;
                        fg = acc.currentForegroundPackage();
                        if (fg == null || !fg.equals(t.pkg)) continue;
                        Bitmap secondBmp = cap.capture(2500);
                        if (secondBmp == null) throw new IllegalStateException("screencap");
                        OcrScanner.ScanResult second;
                        try {
                            second = scanner.scan(secondBmp);
                        } finally {
                            secondBmp.recycle();
                        }
                        if (hit.serverDown && second != null && second.serverDown && !stopping.get()) {
                            logLine("OCR", t.pkg + " · Lỗi 288 (server shut down) — đóng tab và mở lại game.");
                            resetAndLaunch(t);
                            errors = 0;
                            if (!sleep(t.cooldownSeconds * 1000L)) break;
                            continue;
                        }
                        if (!hit.serverDown && hit.reconnect != null && second != null
                                && OcrScanner.confirm(hit.reconnect, second.reconnect)
                                && !stopping.get()) {
                            if (RejoinAccessibilityService.dispatchTap(hit.reconnect.x, hit.reconnect.y)) {
                                logLine("OCR", t.pkg + " · Đã bấm Reconnect");
                                errors = 0;
                                if (!sleep(t.cooldownSeconds * 1000L)) break;
                                continue;
                            } else {
                                throw new IllegalStateException("tap");
                            }
                        }
                    }
                    errors = 0;
                } catch (Exception e) {
                    if (stopping.get()) break;
                    if (errors % 10 == 0) {
                        logLine("LỖI", t.pkg + " · Lỗi quét Reconnect: " + e.getClass().getSimpleName());
                    }
                    errors++;
                }
                if (!sleep(t.scanSeconds * 1000L)) break;
            }
        } finally {
            scanner.close();
        }
    }

    public static void logLine(Context ctx, String label, String msg) {
        String clock = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        String line = clock + "  " + String.format(Locale.ROOT, "%-5s", label) + "  " + msg;
        synchronized (LOGS) {
            LOGS.add(line);
            while (LOGS.size() > 600) LOGS.remove(0);
        }
        try {
            String full = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                    + "  [" + label + "] " + msg + "\n";
            File f = new File(ctx.getFilesDir(), "log");
            try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                    new FileOutputStream(f, true), StandardCharsets.UTF_8))) {
                pw.print(full);
            }
        } catch (Exception ignored) {
        }
    }

    private void logLine(String label, String msg) {
        logLine(this, label, msg);
    }

    private void stopAll() {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        for (Thread t : workers) {
            t.interrupt();
        }
        workers.clear();
        if (capture != null) {
            try {
                capture.release();
            } catch (Throwable ignored) {
            }
            capture = null;
        }
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) wakeLock.release();
            } catch (Throwable ignored) {
            }
            wakeLock = null;
        }
        TriggerServer.setListener(null);
        activeTargets = Collections.emptyList();
        boolean wasRunning = running;
        running = false;
        summary = "Chưa chạy";
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        if (started) {
            if (wasRunning) logLine("INFO", "Đã dừng toàn bộ app");
            else logLine("INFO", "Đã dừng");
        }
        started = false;
    }

    @Override
    public void onDestroy() {
        stopAll();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
