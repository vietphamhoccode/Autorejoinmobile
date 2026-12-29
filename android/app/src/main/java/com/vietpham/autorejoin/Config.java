package com.vietpham.autorejoin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Configuration validation and persistence, ported from autorejoin/config.py. */
public final class Config {

    public static final String PREFS = "rejoin_config";
    public static final String DEFAULT_AUTOEXEC_DIR = "/storage/emulated/0/Delta";
    public static final String DEFAULT_TRIGGER_PORT = "8765";
    /** Subfolders executors (Delta, Arc, ...) commonly use for Autoexecute inside their root. */
    public static final String[] AUTOEXEC_SUBDIRS = {
            "Autoexecute", "autoexecute", "AutoExecute", "auto_execute", "autoexec", "AutoExec"
    };

    private static final Pattern PKG = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern LINK = Pattern.compile("https://(?:www\\.)?roblox\\.com/[a-zA-Z0-9_?&=./%-]+");
    private static final Pattern SHARE_PATH = Pattern.compile("/(?:[a-zA-Z-]+/)?share/?");
    private static final Pattern TOKEN = Pattern.compile("[a-zA-Z0-9_-]{1,256}");

    public static final class Target {
        public String link;
        public long placeId;
        public String pkg;
        public int minutes;
        public String mode;
        public boolean autoReconnect;
        public int scanSeconds;
        public int cooldownSeconds;

        public boolean isVip() {
            return link.startsWith("https:");
        }
    }

    private Config() {}

    public static void save(Context ctx, String pkg, String vip, String place, String minutes,
                            String mode, boolean autoReconnect, String scan, String cooldown) {
        SharedPreferences.Editor e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putString("package", pkg);
        e.putString("vip_link", vip);
        e.putString("place_id", place);
        e.putString("minutes", minutes);
        e.putString("mode", mode);
        e.putBoolean("auto_reconnect", autoReconnect);
        e.putString("scan_seconds", scan);
        e.putString("cooldown_seconds", cooldown);
        e.apply();
    }

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** User-chosen executor Autoexecute directory (Delta / Arc / custom), never hardcoded. */
    public static String autoexecDir(Context ctx) {
        String raw = prefs(ctx).getString("autoexec_dir", DEFAULT_AUTOEXEC_DIR);
        if (raw == null) raw = "";
        raw = raw.trim();
        while (raw.length() > 1 && raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        return raw.isEmpty() ? DEFAULT_AUTOEXEC_DIR : raw;
    }

    /** Save the chosen Autoexecute directory; blank resets to Delta. */
    public static void setAutoexecDir(Context ctx, String dir) {
        String d = dir == null ? "" : dir.trim();
        while (d.length() > 1 && d.endsWith("/")) d = d.substring(0, d.length() - 1);
        prefs(ctx).edit().putString("autoexec_dir", d.isEmpty() ? DEFAULT_AUTOEXEC_DIR : d).apply();
    }

    /** Localhost control port used by the Lua script to report a disconnect. */
    public static int triggerPort(Context ctx) {
        String raw = prefs(ctx).getString("trigger_port", DEFAULT_TRIGGER_PORT);
        try {
            int p = Integer.parseInt(raw == null ? "" : raw.trim());
            if (p >= 1024 && p <= 65535) return p;
        } catch (Throwable ignored) {
        }
        return Integer.parseInt(DEFAULT_TRIGGER_PORT);
    }

    /**
     * Directories where generated scripts are written: the chosen directory plus
     * any Autoexecute-style subfolder that already exists inside it.
     */
    public static List<File> scriptWriteDirs(File chosen) {
        List<File> dirs = new ArrayList<>();
        dirs.add(chosen);
        for (String sub : AUTOEXEC_SUBDIRS) {
            File d = new File(chosen, sub);
            if (d.isDirectory()) dirs.add(d);
        }
        return dirs;
    }

    /**
     * Candidate folders for the trigger file: the chosen Autoexecute directory,
     * its Autoexecute subfolders, and legacy Delta/Arc locations so scripts
     * generated with older builds keep signalling the APK.
     */
    public static List<File> triggerDirs(Context ctx) {
        Set<File> out = new LinkedHashSet<>();
        File chosen = new File(autoexecDir(ctx));
        out.add(chosen);
        for (String sub : AUTOEXEC_SUBDIRS) out.add(new File(chosen, sub));
        File ext = Environment.getExternalStorageDirectory();
        for (String root : new String[]{"Delta", "Arc"}) {
            File base = new File(ext, root);
            out.add(base);
            for (String sub : AUTOEXEC_SUBDIRS) out.add(new File(base, sub));
        }
        for (String root : new String[]{"Arceus X", "ArceusX"}) {
            File base = new File(ext, root);
            out.add(base);
            for (String sub : AUTOEXEC_SUBDIRS) out.add(new File(base, sub));
        }
        return new ArrayList<>(out);
    }

    public static List<Target> load(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String rawPkg = p.getString("package", "");
        String vip = p.getString("vip_link", "");
        String place = p.getString("place_id", "2753915549");
        String minutes = p.getString("minutes", "60");
        String mode = p.getString("mode", "loop");
        boolean auto = p.getBoolean("auto_reconnect", true);
        String scan = p.getString("scan_seconds", "12");
        String cooldown = p.getString("cooldown_seconds", "45");
        return parse(rawPkg, vip, parseLong(place, "place_id"), parseInt(minutes, "minutes"),
                mode, auto, parseInt(scan, "scan_seconds"), parseInt(cooldown, "cooldown_seconds"));
    }

    private static long parseLong(String s, String name) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException(name);
        }
    }

    private static int parseInt(String s, String name) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException(name);
        }
    }

    public static String validatePackage(String pkg) {
        if (pkg == null || pkg.length() > 255 || !PKG.matcher(pkg).matches()) {
            throw new IllegalArgumentException("Tên package Android không hợp lệ");
        }
        return pkg;
    }

    private static int number(int value, int lo, int hi, String name) {
        if (value < lo || value > hi) {
            throw new IllegalArgumentException(name);
        }
        return value;
    }

    public static List<Target> parse(String rawPkg, String vip, long placeId, int minutes, String mode,
                                     boolean autoReconnect, int scanSeconds, int cooldownSeconds) {
        if (rawPkg == null || vip == null) {
            throw new IllegalArgumentException("Package và link VIP cần là chuỗi phân cách bằng dấu phẩy");
        }
        number64(placeId, 1, Long.MAX_VALUE, "place_id");
        if (!"once".equals(mode) && !"loop".equals(mode) && !"watch".equals(mode)) {
            throw new IllegalArgumentException("package / mode / auto_reconnect");
        }
        if ("watch".equals(mode) && !autoReconnect) {
            throw new IllegalArgumentException("watch cần auto_reconnect");
        }
        number(minutes, 1, 1440, "minutes");
        number(scanSeconds, 5, 300, "scan_seconds");
        number(cooldownSeconds, 15, 3600, "cooldown_seconds");

        if (rawPkg.trim().isEmpty()) {
            if (!vip.trim().isEmpty()) {
                throw new IllegalArgumentException("Cần cấu hình package trước");
            }
            validateLink("", placeId);
            return new ArrayList<>();
        }

        String[] pkgs = rawPkg.split(",", -1);
        List<String> packages = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String s : pkgs) {
            String p = validatePackage(s.trim());
            if (!seen.add(p)) {
                throw new IllegalArgumentException("Không được nhập trùng package");
            }
            packages.add(p);
        }

        List<String> links = new ArrayList<>();
        if (!vip.trim().isEmpty()) {
            String[] parts = vip.split(",", -1);
            if (parts.length != packages.size()) {
                throw new IllegalArgumentException("Cần " + packages.size() + " vị trí VIP, để trống vị trí chơi công khai");
            }
            for (String s : parts) {
                links.add(s.trim());
            }
        } else {
            for (int i = 0; i < packages.size(); i++) {
                links.add("");
            }
        }

        List<Target> out = new ArrayList<>();
        for (int i = 0; i < packages.size(); i++) {
            Target t = new Target();
            t.placeId = placeId;
            t.pkg = packages.get(i);
            t.link = validateLink(links.get(i), placeId);
            t.minutes = minutes;
            t.mode = mode;
            t.autoReconnect = autoReconnect;
            t.scanSeconds = scanSeconds;
            t.cooldownSeconds = cooldownSeconds;
            out.add(t);
        }
        return out;
    }

    private static void number64(long v, long lo, long hi, String name) {
        if (v < lo || v > hi) {
            throw new IllegalArgumentException(name);
        }
    }

    public static String validateLink(String link, long placeId) {
        if (link == null || link.isEmpty()) {
            return "roblox://placeId=" + placeId;
        }
        if (!LINK.matcher(link).matches()) {
            throw new IllegalArgumentException("vip_link");
        }
        int qIdx = link.indexOf('?');
        String path;
        Map<String, String> query = new LinkedHashMap<>();
        if (qIdx >= 0) {
            path = link.substring(0, qIdx);
            String q = link.substring(qIdx + 1);
            if (q.contains("%")) {
                throw new IllegalArgumentException("vip_link");
            }
            if (!q.isEmpty()) {
                for (String pair : q.split("&", -1)) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        throw new IllegalArgumentException("vip_link");
                    }
                    String key = pair.substring(0, eq);
                    String val = pair.substring(eq + 1);
                    if (query.containsKey(key)) {
                        throw new IllegalArgumentException("vip_link");
                    }
                    query.put(key, val);
                }
            }
        } else {
            path = link;
        }
        String pathPart = path.substring("https://".length());
        int slash = pathPart.indexOf('/');
        if (slash < 0) {
            throw new IllegalArgumentException("Đường dẫn VIP hoặc Place ID không khớp");
        }
        path = pathPart.substring(slash);

        if (SHARE_PATH.matcher(path).matches()) {
            if (query.size() != 2 || !"Server".equals(query.get("type"))) {
                throw new IllegalArgumentException("Cần link share loại Server");
            }
            String code = query.get("code");
            if (code == null || !TOKEN.matcher(code).matches()) {
                throw new IllegalArgumentException("Cần link share loại Server");
            }
        } else {
            Pattern games = Pattern.compile("/(?:[a-zA-Z-]+/)?games/" + placeId + "(?:/[^/]*)?/?");
            if (!games.matcher(path).matches()) {
                throw new IllegalArgumentException("Đường dẫn VIP hoặc Place ID không khớp");
            }
            if (query.size() != 1) {
                throw new IllegalArgumentException("privateServerLinkCode");
            }
            String code = query.get("privateServerLinkCode");
            if (code == null || !TOKEN.matcher(code).matches()) {
                throw new IllegalArgumentException("privateServerLinkCode");
            }
        }
        return link;
    }
}
