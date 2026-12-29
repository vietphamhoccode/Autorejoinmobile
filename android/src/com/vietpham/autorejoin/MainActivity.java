package com.vietpham.autorejoin;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {
    public static final String PREFS = "rejoin_prefs";
    public static final String ACTION_LOG = "com.vietpham.autorejoin.LOG";

    private EditText etPackages;
    private EditText etPlaceId;
    private EditText etVipLinks;
    private EditText etMinutes;
    private CheckBox cbAutoKill;
    private TextView tvLog;
    private Button btnToggle;

    private final BroadcastReceiver logReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshLog();
            refreshButton();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 101);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(24), pad, pad);

        TextView title = new TextView(this);
        title.setText("#VIETPHAM • ROBLOX AUTO REJOIN");
        title.setTextColor(Color.parseColor("#58A6FF"));
        title.setTextSize(18);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("APK Controller • Auto Kill Tab & Rejoin");
        sub.setTextColor(Color.parseColor("#8B949E"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(2), 0, dp(14));
        root.addView(sub);

        etPackages = addField(root, "Package Roblox (cách nhau dấu phẩy)", "com.roblox.client");
        etPlaceId = addField(root, "Place ID", "2753915549");
        etVipLinks = addField(root, "Link VIP (tùy chọn, cách nhau dấu phẩy)", "");
        etMinutes = addField(root, "Thời gian rejoin (phút)", "60");

        cbAutoKill = new CheckBox(this);
        cbAutoKill.setText("Tự phát hiện văng sảnh / mất kết nối → Kill tab & mở lại");
        cbAutoKill.setTextColor(Color.parseColor("#E6EDF3"));
        cbAutoKill.setChecked(true);
        root.addView(cbAutoKill);

        LinearLayout rowBtns = new LinearLayout(this);
        rowBtns.setOrientation(LinearLayout.HORIZONTAL);
        rowBtns.setPadding(0, dp(12), 0, dp(10));

        Button btnScan = new Button(this);
        btnScan.setText("DÒ PACKAGE");
        btnScan.setBackgroundColor(Color.parseColor("#21262D"));
        btnScan.setTextColor(Color.WHITE);
        btnScan.setOnClickListener(v -> detectPackages());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(8);
        rowBtns.addView(btnScan, lp1);

        btnToggle = new Button(this);
        btnToggle.setTextColor(Color.WHITE);
        btnToggle.setOnClickListener(v -> toggleService());
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rowBtns.addView(btnToggle, lp2);

        root.addView(rowBtns);

        tvLog = new TextView(this);
        tvLog.setBackgroundColor(Color.parseColor("#161B22"));
        tvLog.setTextColor(Color.parseColor("#C9D1D9"));
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextSize(11);
        tvLog.setPadding(dp(10), dp(10), dp(10), dp(10));
        tvLog.setMinLines(10);
        root.addView(tvLog);

        scroll.addView(root);
        setContentView(scroll);

        loadPrefs();
        refreshButton();
        refreshLog();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(ACTION_LOG);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(logReceiver, f, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(logReceiver, f);
        }
        refreshButton();
        refreshLog();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(logReceiver);
        } catch (IllegalArgumentException ignored) {}
    }

    private EditText addField(LinearLayout parent, String label, String def) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#8B949E"));
        tv.setTextSize(12);
        tv.setPadding(0, dp(6), 0, dp(2));
        parent.addView(tv);

        EditText et = new EditText(this);
        et.setText(def);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#484F58"));
        et.setBackgroundColor(Color.parseColor("#161B22"));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        et.setSingleLine(true);
        parent.addView(et);
        return et;
    }

    private void detectPackages() {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("roblox://placeId=2753915549"));
        List<ResolveInfo> list = getPackageManager().queryIntentActivities(probe, 0);
        Set<String> pkgs = new LinkedHashSet<>();
        for (ResolveInfo ri : list) {
            if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                pkgs.add(ri.activityInfo.packageName);
            }
        }
        if (pkgs.isEmpty()) {
            Toast.makeText(this, "Không tìm thấy app Roblox nào", Toast.LENGTH_SHORT).show();
            return;
        }
        etPackages.setText(TextUtils.join(",", pkgs));
        savePrefs();
        Toast.makeText(this, "Tìm thấy " + pkgs.size() + " package", Toast.LENGTH_SHORT).show();
    }

    private void toggleService() {
        if (RejoinService.running) {
            stopService(new Intent(this, RejoinService.class));
            refreshButton();
            return;
        }
        if (!savePrefs()) return;
        Intent svc = new Intent(this, RejoinService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        refreshButton();
    }

    private boolean savePrefs() {
        String pkgs = etPackages.getText().toString().trim();
        String place = etPlaceId.getText().toString().trim();
        String vips = etVipLinks.getText().toString().trim();
        String minsStr = etMinutes.getText().toString().trim();
        if (pkgs.isEmpty()) {
            Toast.makeText(this, "Nhập ít nhất 1 package", Toast.LENGTH_SHORT).show();
            return false;
        }
        long placeId;
        int mins;
        try {
            placeId = Long.parseLong(place);
            mins = Integer.parseInt(minsStr.isEmpty() ? "60" : minsStr);
            if (placeId <= 0 || mins < 1 || mins > 1440) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            Toast.makeText(this, "Place ID hoặc số phút (1–1440) không hợp lệ", Toast.LENGTH_SHORT).show();
            return false;
        }
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        sp.edit()
                .putString("packages", pkgs)
                .putLong("place_id", placeId)
                .putString("vip_links", vips)
                .putInt("minutes", mins)
                .putBoolean("auto_kill", cbAutoKill.isChecked())
                .apply();
        return true;
    }

    private void loadPrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        etPackages.setText(sp.getString("packages", "com.roblox.client"));
        etPlaceId.setText(String.valueOf(sp.getLong("place_id", 2753915549L)));
        etVipLinks.setText(sp.getString("vip_links", ""));
        etMinutes.setText(String.valueOf(sp.getInt("minutes", 60)));
        cbAutoKill.setChecked(sp.getBoolean("auto_kill", true));
    }

    private void refreshButton() {
        if (RejoinService.running) {
            btnToggle.setText("STOP");
            btnToggle.setBackgroundColor(Color.parseColor("#DA3633"));
        } else {
            btnToggle.setText("START");
            btnToggle.setBackgroundColor(Color.parseColor("#238636"));
        }
    }

    private void refreshLog() {
        tvLog.setText(RejoinService.getLogText());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
