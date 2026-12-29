package com.vietpham.autorejoin;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** MediaProjection screen capture with no root or ADB. */
public final class ScreenCaptureManager {

    private final Context context;
    private final MediaProjection projection;
    private final HandlerThread thread;
    private final Handler handler;
    private final Object lock = new Object();

    private ImageReader reader;
    private VirtualDisplay display;
    private int width, height, density;
    private Bitmap lastBitmap;
    private Bitmap pendingBitmap;
    private CountDownLatch pending;
    private volatile boolean stopped;

    public ScreenCaptureManager(Context context, int resultCode, Intent data) {
        this.context = context.getApplicationContext();
        MediaProjectionManager mpm = (MediaProjectionManager) this.context.getSystemService(
                Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) throw new IllegalStateException("MediaProjection không khả dụng");
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) throw new IllegalStateException("Chưa được cấp quyền quay màn hình");
        thread = new HandlerThread("rejoin-capture");
        thread.start();
        handler = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopped = true;
            }
        }, handler);
        synchronized (lock) {
            createDisplayLocked();
        }
    }

    private void readMetrics(int[] out) {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        if (wm != null && wm.getDefaultDisplay() != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        }
        out[0] = Math.max(1, dm.widthPixels);
        out[1] = Math.max(1, dm.heightPixels);
        out[2] = dm.densityDpi > 0 ? dm.densityDpi : DisplayMetrics.DENSITY_DEFAULT;
    }

    private void createDisplayLocked() {
        int[] m = new int[3];
        readMetrics(m);
        width = m[0];
        height = m[1];
        density = m[2];
        if (reader != null) {
            try {
                reader.setOnImageAvailableListener(null, null);
                reader.close();
            } catch (Throwable ignored) {
            }
        }
        if (display != null) {
            try {
                display.release();
            } catch (Throwable ignored) {
            }
        }
        if (lastBitmap != null) {
            try {
                lastBitmap.recycle();
            } catch (Throwable ignored) {
            }
            lastBitmap = null;
        }
        if (pendingBitmap != null) {
            try {
                pendingBitmap.recycle();
            } catch (Throwable ignored) {
            }
            pendingBitmap = null;
        }
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onImageAvailable, handler);
        display = projection.createVirtualDisplay("AutoRejoinCapture", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
    }

    private void ensureSizeLocked() {
        int[] m = new int[3];
        readMetrics(m);
        if (m[0] != width || m[1] != height || m[2] != density) {
            createDisplayLocked();
        }
    }

    private void onImageAvailable(ImageReader r) {
        synchronized (lock) {
            if (pending == null || stopped) return;
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                Bitmap b = convert(img);
                if (b != null) {
                    pendingBitmap = b;
                    CountDownLatch l = pending;
                    pending = null;
                    l.countDown();
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) {
                    try {
                        img.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static Bitmap convert(Image image) {
        int w = image.getWidth();
        int h = image.getHeight();
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * w;
        int paddedWidth = w + rowPadding / pixelStride;
        Bitmap bmp = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(buffer);
        if (rowPadding == 0) return bmp;
        Bitmap cropped = Bitmap.createBitmap(bmp, 0, 0, w, h);
        bmp.recycle();
        return cropped;
    }

    private Bitmap acquireLocked() {
        if (reader == null) return null;
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null) return null;
            return convert(img);
        } catch (Throwable t) {
            return null;
        } finally {
            if (img != null) {
                try {
                    img.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private Bitmap rememberLocked(Bitmap b) {
        if (lastBitmap != null) {
            try {
                lastBitmap.recycle();
            } catch (Throwable ignored) {
            }
        }
        lastBitmap = b;
        return b.copy(Bitmap.Config.ARGB_8888, false);
    }

    /** Returns a fresh copy of the current screen, or null if capture is unavailable. */
    public Bitmap capture(long timeoutMs) {
        if (stopped) return null;
        CountDownLatch latch;
        synchronized (lock) {
            ensureSizeLocked();
            Bitmap b = acquireLocked();
            if (b != null) return rememberLocked(b);

            latch = new CountDownLatch(1);
            pending = latch;
            pendingBitmap = null;
            // A frame may already be queued before the listener was armed.
            b = acquireLocked();
            if (b != null) {
                pending = null;
                return rememberLocked(b);
            }
        }
        // Wait without holding the lock so the listener can deliver the next frame.
        try {
            latch.await(Math.max(100, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (lock) {
            if (pending != null) pending = null;
            Bitmap b = pendingBitmap;
            pendingBitmap = null;
            if (b != null) return rememberLocked(b);
            if (lastBitmap != null && !lastBitmap.isRecycled()) {
                return lastBitmap.copy(Bitmap.Config.ARGB_8888, false);
            }
            return null;
        }
    }

    public void release() {
        stopped = true;
        synchronized (lock) {
            if (pending != null) {
                pending.countDown();
                pending = null;
            }
            if (reader != null) {
                try {
                    reader.setOnImageAvailableListener(null, null);
                    reader.close();
                } catch (Throwable ignored) {
                }
                reader = null;
            }
            if (display != null) {
                try {
                    display.release();
                } catch (Throwable ignored) {
                }
                display = null;
            }
            if (lastBitmap != null) {
                try {
                    lastBitmap.recycle();
                } catch (Throwable ignored) {
                }
                lastBitmap = null;
            }
            if (pendingBitmap != null) {
                try {
                    pendingBitmap.recycle();
                } catch (Throwable ignored) {
                }
                pendingBitmap = null;
            }
        }
        try {
            projection.stop();
        } catch (Throwable ignored) {
        }
        thread.quitSafely();
    }
}
