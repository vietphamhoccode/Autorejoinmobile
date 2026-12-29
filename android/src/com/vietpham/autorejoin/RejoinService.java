package com.vietpham.autorejoin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RejoinService extends Service {
    public static volatile boolean running = false;
    private static final String CHANNEL_ID = "rejoin_channel";
    private static final Deque<String> LOGS = new ArrayDeque<>();
    private static final String[] LOBBY_WORDS = {
        "home", "trang chu", "charts", "bang xep hang", "avatar",
        "hinh dai dien", "discover", "kham pha", "marketplace",
        "continue", "tiep tuc", "friends", "ban be", "recommended", "de xuat"
    };
    private static final String[] DISCONNECT_WORDS = {
        "disconnected", "mat ket noi", "bi disconnect", "loi ket noi",
        "lost connection", "error code 277", "error code 279"
    };
    private static final Pattern BOUNDS_PAT = Pattern.compile(
        "(?:Reconnect|Kết nối lại).*?bounds=\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]",
        Pattern.CASE_INSENSITIVE
    );

    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean stopRequested = false;

    public static synchronized String getLogText() {
        if (LOGS.isEmpty()) return "Sẵn sàng. Bấm START để chạy.";
        StringBuilder sb = new StringBuilder();
        for (String line : LOGS) sb.append(line).append('\n');
        return sb.toString();
    }

    private synchronized void addLog(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LOGS.addLast(ts + "  " + msg);
        while (LOGS.size() > 60) LOGS.removeFirst();
        sendBroadcast(new Intent(MainActivity.ACTION_LOG).setPackage(getPackageName()));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        stopRequested = false;
        createChannel();
        startForeground(1, buildNotification("Đang chạy Roblox Auto Rejoin"));

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Autorejoinmobile::Lock");
            wakeLock.acquire();
        }

        if (worker == null || !worker.isAlive()) {
            worker = new Thread(this::loop, "RejoinWorker");
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        running = false;
        if (worker != null) worker.interrupt();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        addLog("Đã dừng service.");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void loop() {
        SharedPreferences sp = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        String[] pkgs = sp.getString("packages", "com.roblox.client").split(",");
        long placeId = sp.getLong("place_id", 2753915549L);
        String rawVip = sp.getString("vip_links", "").trim();
        String[] vips = rawVip.isEmpty() ? new String[0] : rawVip.split(",", -1);
        int minutes = sp.getInt("minutes", 60);
        boolean autoKill = sp.getBoolean("auto_kill", true);

        List<String> targets = new ArrayList<>();
        List<String> links = new ArrayList<>();
        for (int i = 0; i < pkgs.length; i++) {
            String p = pkgs[i].trim();
            if (p.isEmpty()) continue;
            targets.add(p);
            String vip = (i < vips.length) ? vips[i].trim() : "";
            links.add(vip.isEmpty() ? ("roblox://placeId=" + placeId) : vip);
        }

        boolean hasRoot = checkRoot();
        addLog(hasRoot ? "Kết nối: ROOT (su)" : "Kết nối: Non-root (Intent)");

        long periodMs = minutes * 60_000L;
        long[] nextDue = new long[targets.size()];
        long[] startedAt = new long[targets.size()];
        long now = System.currentTimeMillis();
        for (int i = 0; i < targets.size(); i++) {
            nextDue[i] = now + periodMs;
            startedAt[i] = now;
        }

        while (!stopRequested && !Thread.currentThread().isInterrupted()) {
            now = System.currentTimeMillis();
            for (int i = 0; i < targets.size(); i++) {
                String pkg = targets.get(i);
                String link = links.get(i);

                if (hasRoot) {
                    boolean alive = isRunningRoot(pkg);
                    if (!alive) {
                        addLog(pkg + " đã tắt → mở lại game");
                        launchRoot(pkg, link, false);
                        startedAt[i] = System.currentTimeMillis();
                        nextDue[i] = startedAt[i] + periodMs;
                        continue;
                    }
                    if (now >= nextDue[i]) {
                        addLog(pkg + " đến lịch → kill tab game & mở lại");
                        launchRoot(pkg, link, true);
                        startedAt[i] = System.currentTimeMillis();
                        nextDue[i] = startedAt[i] + periodMs;
                        continue;
                    }
                    if (autoKill && (now - startedAt[i]) > 20_000L) {
                        String uiState = inspectUiRoot(pkg);
                        if ("LOBBY".equals(uiState) || "KICK".equals(uiState)) {
                            sleepMs(1500);
                            if (uiState.equals(inspectUiRoot(pkg))) {
                                addLog(pkg + " bị văng sảnh/mất kết nối → kill tab & mở lại");
                                launchRoot(pkg, link, true);
                                startedAt[i] = System.currentTimeMillis();
                                nextDue[i] = startedAt[i] + periodMs;
                            }
                        }
                    }
                } else {
                    if (now >= nextDue[i]) {
                        addLog(pkg + " đến lịch → mở lại link game");
                        launchIntent(pkg, link);
                        nextDue[i] = System.currentTimeMillis() + periodMs;
                    }
                }
            }
            sleepMs(4000);
        }
    }

    private boolean checkRoot() {
        String out = runSu("id -u");
        return out != null && out.trim().equals("0");
    }

    private boolean isRunningRoot(String pkg) {
        String out = runSu("pidof " + pkg);
        return out != null && !out.trim().isEmpty();
    }

    private void launchRoot(String pkg, String link, boolean forceKill) {
        if (forceKill) {
            runSu("am force-stop --user current " + pkg);
            sleepMs(1000);
        }
        runSu("am start --user current -a android.intent.action.VIEW -d '" + link + "' -p " + pkg);
    }

    private void launchIntent(String pkg, String link) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        i.setPackage(pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            addLog("Lỗi mở " + pkg + ": " + e.getMessage());
        }
    }

    private String inspectUiRoot(String pkg) {
        String focus = runSu("dumpsys window | grep 'mCurrentFocus='");
        if (focus == null || !focus.contains(" " + pkg + "/")) return "BG";
        String xml = runSu("uiautomator dump /data/local/tmp/rejoin_ui.xml >/dev/null 2>&1 && cat /data/local/tmp/rejoin_ui.xml");
        if (xml == null || xml.isEmpty()) return "OK";

        String norm = Normalizer.normalize(xml.toLowerCase(Locale.US).replace('đ', 'd'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");

        boolean hasDisconnect = false;
        for (String w : DISCONNECT_WORDS) {
            if (norm.contains(w)) {
                hasDisconnect = true;
                break;
            }
        }
        if (hasDisconnect) {
            Matcher m = BOUNDS_PAT.matcher(xml);
            if (m.find()) {
                int x = (Integer.parseInt(m.group(1)) + Integer.parseInt(m.group(3))) / 2;
                int y = (Integer.parseInt(m.group(2)) + Integer.parseInt(m.group(4))) / 2;
                runSu("input tap " + x + " " + y);
                addLog(pkg + " bấm Reconnect (" + x + "," + y + ")");
                sleepMs(8000);
                return "OK";
            }
            return "KICK";
        }

        int lobbyHits = 0;
        for (String w : LOBBY_WORDS) {
            if (norm.contains(w)) lobbyHits++;
            if (lobbyHits >= 2) return "LOBBY";
        }
        return "OK";
    }

    private String runSu(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor(10, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Autorejoinmobile", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("#VIETPHAM • Autorejoinmobile")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_rotate)
                .setContentIntent(pi)
                .build();
    }
}
