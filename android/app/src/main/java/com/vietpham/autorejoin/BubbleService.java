package com.vietpham.autorejoin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Floating bubble over all apps: tap to open a compact live log panel with
 * START / STOP controls. Requires SYSTEM_ALERT_WINDOW (Display over apps).
 */
public class BubbleService extends Service {

    private static final String CHANNEL_ID = "bubble_overlay";
    private static final int NOTIFICATION_ID = 1002;

    public static volatile boolean running = false;

    private WindowManager wm;
    private View bubbleView;
    private View panelView;
    private TextView tvStatus;
    private TextView tvLog;
    private ScrollView logScroll;
    private WindowManager.LayoutParams bubbleParams;
    private WindowManager.LayoutParams panelParams;
    private boolean expanded = false;
    private String lastLogText = "";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            if (!expanded) return;
            refreshUi();
            handler.postDelayed(this, 500);
        }
    };

    public static void start(Context ctx) {
        if (!Settings.canDrawOverlays(ctx)) return;
        try {
            Intent i = new Intent(ctx, BubbleService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, BubbleService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Bóng nhật ký nổi", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Nút START/STOP và log nổi trên màn hình");
            nm.createNotificationChannel(ch);
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
        } catch (Throwable t) {
            stopSelf();
            return;
        }
        if (!Settings.canDrawOverlays(this) || wm == null) {
            stopSelf();
            return;
        }
        running = true;
        try {
            addBubble();
        } catch (Throwable t) {
            stopSelf();
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("AutoRejoin")
                .setContentText("Bóng nhật ký nổi đang bật")
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            // onCreate failed (no overlay permission / foreground error).
            if (expanded) collapse();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(refreshTask);
        running = false;
        removeView(bubbleView);
        removeView(panelView);
        bubbleView = null;
        panelView = null;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private WindowManager.LayoutParams baseParams(int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.width = w;
        lp.height = h;
        lp.x = 0;
        lp.y = 0;
        return lp;
    }

    private void addBubble() {
        int size = dp(56);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        TextView tv = new TextView(this);
        tv.setText("LOG");
        tv.setTextColor(0xFF04140F);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(0xFF24D3A5);
        oval.setStroke(dp(2), 0xFF04140F);
        tv.setBackground(oval);
        tv.setElevation(dp(6));
        tv.setAlpha(0.92f);

        bubbleParams = baseParams(size, size);
        bubbleParams.x = Math.max(0, screenW - size - dp(12));
        bubbleParams.y = dp(180);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            bubbleParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        final int touchSlop = dp(6);
        tv.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = bubbleParams.x;
                        startY = bubbleParams.y;
                        moved = false;
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!moved && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            moved = true;
                        }
                        if (moved) {
                            bubbleParams.x = startX + (int) dx;
                            bubbleParams.y = startY + (int) dy;
                            try {
                                wm.updateViewLayout(bubbleView, bubbleParams);
                            } catch (Throwable ignored) {
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.92f);
                        if (!moved && e.getActionMasked() == MotionEvent.ACTION_UP) {
                            expand();
                        }
                        return true;
                }
                return false;
            }
        });
        bubbleView = tv;
        wm.addView(bubbleView, bubbleParams);
    }

    private View buildPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0xF210141A);
        bg.setStroke(dp(1), 0xFF2B3B4F);
        panel.setBackground(bg);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("AUTOREJOIN");
        title.setTextColor(0xFF24D3A5);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvStatus = new TextView(this);
        tvStatus.setText("○ Chưa chạy");
        tvStatus.setTextColor(0xFF8B9BB0);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        header.addView(tvStatus);
        panel.addView(header);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(6), 0, dp(6));

        Button btnStart = makeSmallButton("START", 0xFF24D3A5);
        btnStart.setOnClickListener(v -> onPanelStart());
        buttons.addView(btnStart, new LinearLayout.LayoutParams(0, dp(34), 1f));

        Button btnStop = makeSmallButton("STOP", 0xFFE5484D);
        btnStop.setOnClickListener(v -> onPanelStop());
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        stopLp.leftMargin = dp(6);
        buttons.addView(btnStop, stopLp);

        Button btnCollapse = makeSmallButton("ẨN", 0xFF9FB0C3);
        btnCollapse.setOnClickListener(v -> collapse());
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(dp(52), dp(34));
        collapseLp.leftMargin = dp(6);
        buttons.addView(btnCollapse, collapseLp);
        panel.addView(buttons);

        logScroll = new ScrollView(this);
        logScroll.setFillViewport(false);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(190));
        tvLog = new TextView(this);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        tvLog.setTextColor(0xFF9FB0C3);
        tvLog.setText("Chưa có nhật ký.");
        tvLog.setPadding(dp(6), dp(4), dp(6), dp(4));
        GradientDrawable logBg = new GradientDrawable();
        logBg.setCornerRadius(dp(8));
        logBg.setColor(0xFF0B0F14);
        tvLog.setBackground(logBg);
        logScroll.addView(tvLog, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(logScroll, scrollLp);
        return panel;
    }

    private Button makeSmallButton(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(color);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(8));
        bg.setColor(0xFF1A2330);
        bg.setStroke(dp(1), 0xFF2B3B4F);
        b.setBackground(bg);
        return b;
    }

    private void expand() {
        if (expanded || wm == null) return;
        try {
            panelView = buildPanel();
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int panelW = Math.min(screenW - dp(20), dp(320));
            panelParams = baseParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT);
            panelParams.x = Math.max(dp(4), Math.min(bubbleParams.x - panelW + dp(56),
                    screenW - panelW - dp(4)));
            int screenH = getResources().getDisplayMetrics().heightPixels;
            panelParams.y = Math.max(dp(40), Math.min(bubbleParams.y, screenH - dp(360)));
            removeView(bubbleView);
            wm.addView(panelView, panelParams);
            expanded = true;
            lastLogText = "";
            refreshUi();
            handler.removeCallbacks(refreshTask);
            handler.postDelayed(refreshTask, 500);
        } catch (Throwable t) {
            expanded = false;
            try {
                if (panelView != null) {
                    wm.removeView(panelView);
                    panelView = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (bubbleView != null && wm != null) wm.addView(bubbleView, bubbleParams);
            } catch (Throwable ignored) {
            }
        }
    }

    private void collapse() {
        if (!expanded) return;
        handler.removeCallbacks(refreshTask);
        try {
            removeView(panelView);
            panelView = null;
        } catch (Throwable ignored) {
        }
        expanded = false;
        try {
            if (bubbleView != null && wm != null) wm.addView(bubbleView, bubbleParams);
        } catch (Throwable ignored) {
        }
    }

    private void removeView(View v) {
        if (v == null || wm == null) return;
        try {
            wm.removeView(v);
        } catch (Throwable ignored) {
        }
    }

    private void refreshUi() {
        if (tvStatus == null || tvLog == null) return;
        boolean run = RejoinService.running;
        tvStatus.setText(run ? "● ĐANG CHẠY" : "○ Chưa chạy");
        tvStatus.setTextColor(run ? 0xFF24D3A5 : 0xFF8B9BB0);
        StringBuilder sb = new StringBuilder();
        synchronized (RejoinService.LOGS) {
            int n = RejoinService.LOGS.size();
            int from = Math.max(0, n - 40);
            for (int i = from; i < n; i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(RejoinService.LOGS.get(i));
            }
        }
        String text = sb.length() == 0 ? "Chưa có nhật ký." : sb.toString();
        if (!text.equals(lastLogText)) {
            lastLogText = text;
            tvLog.setText(text);
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void onPanelStart() {
        if (RejoinService.running) {
            Toast.makeText(this, "AutoRejoin đang chạy rồi.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            collapse();
        } catch (Throwable t) {
            Toast.makeText(this, "Không mở được AutoRejoin.", Toast.LENGTH_SHORT).show();
        }
    }

    private void onPanelStop() {
        if (!RejoinService.running) {
            Toast.makeText(this, "AutoRejoin chưa chạy.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent stop = new Intent(this, RejoinService.class).setAction(RejoinService.ACTION_STOP);
            startService(stop);
        } catch (Throwable t) {
            try {
                stopService(new Intent(this, RejoinService.class));
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(this, "Đã gửi lệnh STOP.", Toast.LENGTH_SHORT).show();
        handler.postDelayed(this::refreshUi, 600);
    }
}
