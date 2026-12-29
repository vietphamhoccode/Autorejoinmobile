package com.vietpham.autorejoin;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Toggleable localhost HTTP control port.
 *
 * Lua scripts (Delta / Arc http request) or any local tool call:
 *   GET  http://127.0.0.1:<port>/disconnect?pkg=<package>&place=<placeId>
 *   POST http://127.0.0.1:<port>/disconnect   body: pkg=<package>&place=<placeId>
 *                                             or {"pkg":"...","place":123}
 * The listener marks only that package as disconnected; its supervisor in
 * RejoinService force-stops and relaunches that app. The server binds
 * 127.0.0.1 only and can be turned on/off at runtime from MainActivity.
 */
public final class TriggerServer {

    public interface Listener {
        /** Disconnect/offline report. @return true when the package is tracked and queued for rejoin. */
        boolean onTrigger(String pkg, long placeId);

        /** Online heartbeat from the script. @return true when the package is tracked. */
        boolean onOnline(String pkg, long placeId);
    }

    private static final Object LOCK = new Object();
    private static ServerSocket server;
    private static Thread thread;
    private static volatile Listener listener;
    private static volatile int boundPort = 0;
    private static volatile String lastError = "";

    private TriggerServer() {}

    public static void setListener(Listener l) {
        listener = l;
    }

    public static boolean isRunning() {
        synchronized (LOCK) {
            return server != null && !server.isClosed() && thread != null && thread.isAlive();
        }
    }

    public static int port() {
        return boundPort;
    }

    public static String lastError() {
        String e = lastError;
        return e == null ? "" : e;
    }

    public static boolean start(int port) {
        synchronized (LOCK) {
            stopLocked();
            if (port < 1024 || port > 65535) {
                lastError = "Cổng phải từ 1024 đến 65535";
                return false;
            }
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8);
                server = ss;
                boundPort = port;
                lastError = "";
                Thread t = new Thread(() -> serve(ss), "trigger-port-" + port);
                t.setDaemon(true);
                thread = t;
                t.start();
                return true;
            } catch (Throwable e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                server = null;
                boundPort = 0;
                thread = null;
                return false;
            }
        }
    }

    public static void stop() {
        synchronized (LOCK) {
            stopLocked();
        }
    }

    private static void stopLocked() {
        ServerSocket s = server;
        server = null;
        boundPort = 0;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
        Thread t = thread;
        thread = null;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(500);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private static void serve(ServerSocket ss) {
        while (!ss.isClosed()) {
            Socket client;
            try {
                client = ss.accept();
            } catch (Throwable e) {
                break;
            }
            try {
                handle(client);
            } catch (Throwable ignored) {
            } finally {
                try {
                    client.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void handle(Socket client) throws Exception {
        client.setSoTimeout(3000);
        InputStream in = client.getInputStream();
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String requestLine = br.readLine();
        if (requestLine == null) return;
        String[] first = requestLine.split(" ");
        String method = first.length > 0 ? first[0].toUpperCase(Locale.ROOT) : "";
        String target = first.length > 1 ? first[1] : "/";
        // Some HTTP clients (executors / wrappers) send absolute-form targets:
        // GET http://127.0.0.1:8765/disconnect?... HTTP/1.1
        if (target.startsWith("http://") || target.startsWith("https://")) {
            try {
                java.net.URI u = new java.net.URI(target);
                String p = u.getRawPath();
                String q = u.getRawQuery();
                target = (p == null || p.isEmpty() ? "/" : p) + (q == null ? "" : "?" + q);
            } catch (Throwable ignored) {
            }
        }
        int contentLength = 0;
        String line;
        int headerCount = 0;
        while ((line = br.readLine()) != null && !line.isEmpty() && headerCount++ < 64) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                try {
                    contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                } catch (Throwable ignored) {
                }
            }
        }
        if (contentLength < 0 || contentLength > 8192) contentLength = 0;
        char[] bodyBuf = new char[contentLength];
        int readTotal = 0;
        while (readTotal < contentLength) {
            int r = br.read(bodyBuf, readTotal, contentLength - readTotal);
            if (r <= 0) break;
            readTotal += r;
        }
        String body = new String(bodyBuf, 0, readTotal);

        String path = target;
        String query = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            query = target.substring(q + 1);
        }
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.length() > 1 && path.startsWith("//")) {
            while (path.startsWith("//")) path = path.substring(1);
        }
        try {
            path = URLDecoder.decode(path, "UTF-8");
        } catch (Throwable ignored) {
        }
        int innerQ = path.indexOf('?');
        if (innerQ >= 0) {
            if (query.isEmpty()) query = path.substring(innerQ + 1);
            path = path.substring(0, innerQ);
        }
        path = path.toLowerCase(Locale.ROOT);
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.isEmpty()) path = "/";
        boolean onlineRoute = "/online".equals(path) || "/heartbeat".equals(path) || "/status".equals(path);
        if ("/".equals(path) || "/ping".equals(path)) {
            respond(client, 200, "OK AutoRejoin control port — dung /disconnect?pkg=<package>&place=<placeId> hoac /online?pkg=<package>&place=<placeId>");
            return;
        }
        if (!"/disconnect".equals(path) && !"/rejoin".equals(path) && !onlineRoute) {
            respond(client, 404, "ERR unknown path '" + path + "', dung /disconnect hoac /online voi ?pkg=...&place=...");
            return;
        }
        if (!"GET".equals(method) && !"POST".equals(method)) {
            respond(client, 405, "ERR method, dung GET hoac POST");
            return;
        }

        Map<String, String> args = new HashMap<>();
        parsePairs(query, args);
        parsePairs(body, args);
        if (body.trim().startsWith("{")) parseJsonLoose(body, args);

        String pkg = args.get("pkg");
        if (pkg == null) pkg = args.get("package");
        if (pkg != null) pkg = pkg.trim();
        try {
            Config.validatePackage(pkg);
        } catch (Throwable e) {
            respond(client, 400, "ERR pkg khong hop le");
            return;
        }
        long placeId = 0;
        String placeRaw = args.get("place");
        if (placeRaw == null) placeRaw = args.get("placeId");
        if (placeRaw != null) {
            try {
                placeId = Long.parseLong(placeRaw.trim());
            } catch (Throwable ignored) {
            }
        }

        Listener l = listener;
        if (l == null) {
            respond(client, 503, "ERR AutoRejoin chua chay, bam START truoc");
            return;
        }
        if (onlineRoute) {
            boolean okOnline = l.onOnline(pkg, placeId);
            if (okOnline) respond(client, 200, "OK " + pkg + " online");
            else respond(client, 404, "ERR " + pkg + " khong nam trong danh sach theo doi");
            return;
        }
        boolean ok = l.onTrigger(pkg, placeId);
        if (ok) respond(client, 200, "OK " + pkg + " queued");
        else respond(client, 404, "ERR " + pkg + " khong nam trong danh sach theo doi");
    }

    private static void parsePairs(String raw, Map<String, String> out) {
        if (raw == null || raw.isEmpty()) return;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                if (!out.containsKey(k)) out.put(k, v);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void parseJsonLoose(String body, Map<String, String> out) {
        try {
            Matcher m = Pattern
                    .compile("\"(pkg|package|place|placeId|place_id)\"\\s*:\\s*\"?([^\",}\\s]+)")
                    .matcher(body);
            while (m.find()) {
                String k = m.group(1);
                String v = m.group(2);
                if ("package".equals(k)) k = "pkg";
                if ("placeId".equals(k) || "place_id".equals(k)) k = "place";
                if (!out.containsKey(k)) out.put(k, v);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void respond(Socket client, int code, String text) {
        try {
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);
            String reason;
            switch (code) {
                case 200: reason = "OK"; break;
                case 400: reason = "Bad Request"; break;
                case 405: reason = "Method Not Allowed"; break;
                case 503: reason = "Service Unavailable"; break;
                default: reason = "Not Found"; break;
            }
            String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + payload.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream out = client.getOutputStream();
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            out.write(payload);
            out.flush();
        } catch (Throwable ignored) {
        }
    }
}
