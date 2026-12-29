package com.vietpham.autorejoin;

import android.graphics.Bitmap;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** On-device OCR reconnect detection, ported from autorejoin/ocr.py. */
public final class OcrScanner implements AutoCloseable {

    public static final class Point {
        public final int x;
        public final int y;
        public Point(int x, int y) { this.x = x; this.y = y; }
    }

    private static final class Word {
        final String text;
        final int x, y, w, h;
        Word(String text, int x, int y, int w, int h) {
            this.text = text; this.x = x; this.y = y; this.w = w; this.h = h;
        }
    }

    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]");
    private static final String[] TITLES = {
            "disconnected", "matketnoi", "bidisconnect", "loiketnoi",
            "lostconnection", "errorcode277", "errorcode279"
    };

    /** OCR outcome for one frame: reconnect button and/or fatal server-shutdown dialog. */
    public static final class ScanResult {
        public final Point reconnect;
        public final boolean serverDown;

        ScanResult(Point reconnect, boolean serverDown) {
            this.reconnect = reconnect;
            this.serverDown = serverDown;
        }

        public boolean actionable() {
            return reconnect != null || serverDown;
        }
    }

    private final TextRecognizer recognizer;

    public OcrScanner() {
        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    }

    @Override
    public void close() {
        try { recognizer.close(); } catch (Throwable ignored) { }
    }

    public static String normalize(String token) {
        String s = token.toLowerCase(Locale.ROOT).replace("đ", "d");
        s = Normalizer.normalize(s, Normalizer.Form.NFD);
        return NON_ALNUM.matcher(s).replaceAll("");
    }

    private static boolean isTitle(String text) {
        for (String t : TITLES) if (t.equals(text)) return true;
        return false;
    }

    /**
     * Locate the disconnect dialog. Returns null when no disconnect title is on
     * screen. Error 288 ("server shut down") is flagged so the caller can reset
     * the task instead of tapping a Reconnect that will only fail again.
     */
    public static ScanResult locate(List<String> tokens, int[] xs, int[] ys, int[] ws, int[] hs,
                                    int width, int height) {
        int n = tokens.size();
        boolean error288 = false;
        for (int i = 0; i < n; i++) {
            if (normalize(tokens.get(i)).contains("288")) error288 = true;
        }
        List<Integer> titles = new ArrayList<>();
        List<Point> buttons = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int x = xs[i], y = ys[i], h = hs[i];
            String text = "";
            int right = x;
            for (int j = i; j < Math.min(i + 4, n); j++) {
                int a = xs[j], b = ys[j], c = ws[j], d = hs[j];
                if (Math.abs((b + d / 2) - (y + h / 2)) > h * 0.65) break;
                if (!(-h <= a - right && a - right <= 2 * h)) break;
                right = a + c;
                text += normalize(tokens.get(j));
                int cx = (x + right) / 2;
                int cy = y + h / 2;
                if (!(0.12 * width < cx && cx < 0.88 * width && 0.08 * height < cy && cy < 0.94 * height)) {
                    continue;
                }
                if (isTitle(text)) {
                    titles.add(cy);
                }
                if ("reconnect".equals(text) || "ketnoilai".equals(text)) {
                    buttons.add(new Point(cx, cy));
                    break;
                }
            }
        }
        if (titles.isEmpty()) return null;
        Point reconnect = null;
        if (buttons.size() == 1) {
            Point b = buttons.get(0);
            for (int t : titles) {
                if (t + height * 0.035 < b.y) {
                    reconnect = b;
                    break;
                }
            }
        }
        return new ScanResult(reconnect, error288);
    }

    public static boolean confirm(Point first, Point second) {
        if (first == null || second == null) return false;
        return Math.max(Math.abs(first.x - second.x), Math.abs(first.y - second.y)) <= 12;
    }

    private List<Word> recognize(Bitmap bitmap) throws Exception {
        InputImage image = InputImage.fromBitmap(bitmap, 0);
        Text result = Tasks.await(recognizer.process(image), 18, TimeUnit.SECONDS);
        List<Word> words = new ArrayList<>();
        for (Text.TextBlock block : result.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                for (Text.Element el : line.getElements()) {
                    Float conf = el.getConfidence();
                    if (conf != null && conf * 100f < 35f) continue;
                    Rect r = el.getBoundingBox();
                    if (r == null) continue;
                    words.add(new Word(el.getText(), r.left, r.top, r.width(), r.height()));
                }
            }
        }
        return words;
    }

    private static ScanResult locateWords(List<Word> words, int width, int height) {
        List<String> tokens = new ArrayList<>(words.size());
        int[] xs = new int[words.size()], ys = new int[words.size()];
        int[] ws = new int[words.size()], hs = new int[words.size()];
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            tokens.add(w.text);
            xs[i] = w.x; ys[i] = w.y; ws[i] = w.w; hs[i] = w.h;
        }
        return locate(tokens, xs, ys, ws, hs, width, height);
    }

    /** Run OCR on a captured screen bitmap to find the reconnect button or Error 288. */
    public ScanResult scan(Bitmap bitmap) throws IOException {
        if (bitmap == null || bitmap.isRecycled()) return null;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        try {
            List<Word> words = recognize(bitmap);
            ScanResult hit = locateWords(words, width, height);
            if (hit != null && hit.actionable()) return hit;
            if (hit == null) return null;

            // Roblox sometimes renders the reconnect label almost as dark as the dialog.
            int left = width / 2;
            int top = (int) (height * 0.54);
            int right = (int) (width * 0.74);
            int bottom = (int) (height * 0.77);
            left = Math.max(0, Math.min(left, width));
            top = Math.max(0, Math.min(top, height));
            right = Math.max(left, Math.min(right, width));
            bottom = Math.max(top, Math.min(bottom, height));
            int cw = right - left, ch = bottom - top;
            if (cw <= 0 || ch <= 0) return null;
            Bitmap crop = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
            int[] pixels = new int[cw * ch];
            bitmap.getPixels(pixels, 0, cw, left, top, cw, ch);
            for (int i = 0; i < pixels.length; i++) {
                int p = pixels[i];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                int lum = (r * 299 + g * 587 + b * 114) / 1000;
                pixels[i] = lum > 47 ? 0xFFFFFFFF : 0xFF000000;
            }
            crop.setPixels(pixels, 0, cw, 0, 0, cw, ch);
            List<Word> all = new ArrayList<>(words);
            for (Word w : recognize(crop)) {
                all.add(new Word(w.text, w.x + left, w.y + top, w.w, w.h));
            }
            crop.recycle();
            return locateWords(all, width, height);
        } catch (Exception e) {
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("OCR: " + e.getClass().getSimpleName(), e);
        }
    }
}
