package com.vietpham.autorejoin;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * No-root helper: tracks the foreground app, dispatches taps for the Reconnect
 * button, and ends the game process through ActivityManager after sending it
 * to the background. Never opens the system App info screen.
 */
public class RejoinAccessibilityService extends AccessibilityService {

    public static volatile RejoinAccessibilityService instance;

    /** pkg -> uptime ms when its window last became the foreground (slow app-switch guard). */
    private static final Map<String, Long> LAST_SEEN = new ConcurrentHashMap<>();

    private volatile String eventPackage;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence p = event.getPackageName();
            if (p != null) {
                eventPackage = p.toString();
                LAST_SEEN.put(eventPackage, SystemClock.uptimeMillis());
            }
        }
    }

    /** Uptime ms when the package's window was last reported as foreground (0 = never). */
    public static long lastSeenMillis(String pkg) {
        if (pkg == null) return 0L;
        Long t = LAST_SEEN.get(pkg);
        return t == null ? 0L : t;
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
            LAST_SEEN.clear();
        }
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (instance == this) {
            instance = null;
            LAST_SEEN.clear();
        }
        return super.onUnbind(intent);
    }

    public static boolean isReady() {
        return instance != null;
    }

    /** Package of the currently active application window, or last seen package. */
    public String currentForegroundPackage() {
        String fallback = eventPackage;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    if (!w.isActive()) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root != null && root.getPackageName() != null) {
                        return root.getPackageName().toString();
                    }
                }
                for (AccessibilityWindowInfo w : windows) {
                    if (!w.isActive()) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root != null && root.getPackageName() != null) {
                        return root.getPackageName().toString();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /** Starts an activity from the accessibility service context (exempt from background launch limits). */
    public static boolean launchActivity(Intent intent) {
        RejoinAccessibilityService s = instance;
        if (s == null) return false;
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            s.startActivity(intent);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean dispatchTap(int x, int y) {
        RejoinAccessibilityService s = instance;
        if (s == null) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 70);
            GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
            return s.dispatchGesture(gesture, null, null);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Ends the package without any UI: sends HOME so the process drops to
     * background importance, then asks ActivityManager to kill it. Does not
     * open Settings/App info, so the screen never jumps to a settings page.
     */
    public static boolean forceStopPackage(String pkg, long timeoutMs) {
        RejoinAccessibilityService s = instance;
        if (s == null) return false;
        return s.doForceStop(pkg, timeoutMs);
    }

    private boolean doForceStop(String pkg, long timeoutMs) {
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
        }
        // Let the activity pause/stop so the process becomes a background process.
        sleepQuiet(500);
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        long deadline = SystemClock.uptimeMillis() + Math.max(1000L, timeoutMs);
        boolean sent = false;
        int attempts = 0;
        while (attempts < 3 && SystemClock.uptimeMillis() < deadline) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                am.killBackgroundProcesses(pkg);
                sent = true;
            } catch (Throwable ignored) {
            }
            attempts++;
            sleepQuiet(200);
        }
        return sent;
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
