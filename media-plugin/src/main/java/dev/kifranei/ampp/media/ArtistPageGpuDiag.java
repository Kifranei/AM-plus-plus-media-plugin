package dev.kifranei.ampp.media;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.VideoView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Diagnostic only: artist-page GPU/scroll investigation.
 * Logs (tag ARTISTGPU, via FileLogger diagnostic export) frame-interval stats,
 * candidate header layers (video / blur / parallax / large image) with sizes,
 * and scroll state. Never modifies any view.
 */
final class ArtistPageGpuDiag implements Application.ActivityLifecycleCallbacks, AutoCloseable {
    private final Application app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<Activity> resumed = new WeakReference<>(null);
    private boolean closed;
    private boolean frameRunning;
    private long lastFrameNanos;
    private long windowStartMs;
    private int frames, over33, over50, over100;
    private double maxFrameMs, sumFrameMs;
    private long lastScrollChangeMs;
    private int lastScrollOffset = Integer.MIN_VALUE;
    private ViewTreeObserver.OnScrollChangedListener scrollListener;
    private WeakReference<View> scrollRoot = new WeakReference<>(null);
    private int tick;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (closed || !frameRunning) return;
            if (lastFrameNanos != 0) {
                double ms = (frameTimeNanos - lastFrameNanos) / 1_000_000.0;
                if (ms > 0 && ms < 5000) {
                    frames++; sumFrameMs += ms;
                    if (ms > maxFrameMs) maxFrameMs = ms;
                    if (ms > 33) over33++;
                    if (ms > 50) over50++;
                    if (ms > 100) over100++;
                }
            }
            lastFrameNanos = frameTimeNanos;
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private final Runnable sampler = new Runnable() {
        @Override public void run() {
            if (closed) return;
            try { sample(); } catch (Throwable t) {
                FileLogger.INSTANCE.log("ARTISTGPU", "sample failed: " + t);
            }
            main.postDelayed(this, 2000);
        }
    };

    private ArtistPageGpuDiag(Application app) { this.app = app; }

    private static ArtistPageGpuDiag instance;
    static synchronized ArtistPageGpuDiag install(Application app) {
        if (instance != null && !instance.closed) return instance;
        ArtistPageGpuDiag diag = new ArtistPageGpuDiag(app);
        instance = diag;
        // 1.4.2.12: diagnostic sampler removed from production path. Its 2s
        // full-tree walk (<=900 views, getLocationOnScreen each) plus the
        // per-frame Choreographer callback were themselves costing frames.
        // Freeze logging in ArtistGpuFix remains (throttled).
        FileLogger.INSTANCE.log("ARTISTGPU", "diagnostic sampler disabled (1.4.2.12)");
        return diag;
    }

    @Override public void close() {
        closed = true;
        frameRunning = false;
        main.removeCallbacks(sampler);
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        detachScroll();
        app.unregisterActivityLifecycleCallbacks(this);
    }

    @Override public void onActivityResumed(Activity activity) {
        resumed = new WeakReference<>(activity);
        if (!frameRunning) {
            frameRunning = true;
            lastFrameNanos = 0;
            resetWindow();
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }
        attachScroll(activity);
    }

    @Override public void onActivityPaused(Activity activity) {
        if (resumed.get() == activity) resumed = new WeakReference<>(null);
        frameRunning = false;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        detachScroll();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}

    private void attachScroll(Activity activity) {
        detachScroll();
        try {
            View root = activity.getWindow().getDecorView();
            scrollRoot = new WeakReference<>(root);
            scrollListener = () -> lastScrollChangeMs = SystemClock.uptimeMillis();
            root.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        } catch (Throwable ignored) {}
    }

    private void detachScroll() {
        try {
            View root = scrollRoot.get();
            if (root != null && scrollListener != null && root.getViewTreeObserver().isAlive()) {
                root.getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
            }
        } catch (Throwable ignored) {}
        scrollListener = null;
        scrollRoot = new WeakReference<>(null);
    }

    private void resetWindow() {
        windowStartMs = SystemClock.uptimeMillis();
        frames = over33 = over50 = over100 = 0;
        maxFrameMs = sumFrameMs = 0;
    }

    private static final class Layer {
        String kind; View view; int x, y;
    }

    private void sample() {
        Activity activity = resumed.get();
        long now = SystemClock.uptimeMillis();
        long windowMs = Math.max(1, now - windowStartMs);
        double fps = frames * 1000.0 / windowMs;
        double avg = frames > 0 ? sumFrameMs / frames : 0;
        String frameStats = String.format(Locale.US,
                "frames=%d fps=%.1f avgMs=%.1f maxMs=%.1f over33=%d over50=%d over100=%d",
                frames, fps, avg, maxFrameMs, over33, over50, over100);
        resetWindow();
        if (activity == null) return;
        View root = activity.getWindow().getDecorView();
        int screenW = root.getWidth(), screenH = root.getHeight();
        if (screenW <= 0 || screenH <= 0) return;

        List<Layer> layers = new ArrayList<>();
        List<View> scrollables = new ArrayList<>();
        int[] counts = new int[3]; // visited, artistHints, composeViews
        int[] loc = new int[2];
        walk(root, 0, screenW, screenH, layers, scrollables, counts, loc);

        boolean scrolling = now - lastScrollChangeMs < 400;
        int offset = scrollables.isEmpty() ? 0 : safeScrollOffset(scrollables.get(0));
        if (offset != lastScrollOffset) {
            if (lastScrollOffset != Integer.MIN_VALUE) scrolling = true;
            lastScrollOffset = offset;
        }
        boolean headerVisible = false;
        for (Layer l : layers) {
            if (l.y + l.view.getHeight() > 0 && l.y < screenH / 2) { headerVisible = true; break; }
        }
        // Likely artist page: artist hint text/desc, or a big top header + scrollable.
        boolean candidate = counts[1] > 0 || (!layers.isEmpty() && !scrollables.isEmpty());
        tick++;
        if (!candidate && tick % 5 != 0) return; // baseline every ~10s elsewhere

        StringBuilder sb = new StringBuilder();
        sb.append(candidate ? "artist-candidate" : "baseline")
          .append(" screen=").append(screenW).append('x').append(screenH)
          .append(' ').append(frameStats)
          .append(" scrolling=").append(scrolling)
          .append(" scrollOffset=").append(offset)
          .append(" headerVisible=").append(headerVisible)
          .append(" visited=").append(counts[0])
          .append(" artistHints=").append(counts[1])
          .append(" compose=").append(counts[2])
          .append(" scrollables=").append(scrollables.size());
        for (View s : scrollables) {
            if (sb.length() > 3500) break;
            s.getLocationOnScreen(loc);
            sb.append(" | scroll:").append(shortName(s.getClass().getName()))
              .append(' ').append(s.getWidth()).append('x').append(s.getHeight())
              .append(" @").append(loc[0]).append(',').append(loc[1])
              .append(" off=").append(safeScrollOffset(s))
              .append(" range=").append(safeScrollRange(s))
              .append(" children=").append(s instanceof ViewGroup ? ((ViewGroup) s).getChildCount() : -1);
        }
        int shown = 0;
        for (Layer l : layers) {
            if (shown++ >= 14 || sb.length() > 6000) break;
            View v = l.view;
            sb.append(" | ").append(l.kind).append(':').append(shortName(v.getClass().getName()))
              .append(" id=").append(idName(v))
              .append(' ').append(v.getWidth()).append('x').append(v.getHeight())
              .append(" @").append(l.x).append(',').append(l.y)
              .append(String.format(Locale.US, " alpha=%.2f scale=%.2fx%.2f transY=%.0f layer=%d",
                      v.getAlpha(), v.getScaleX(), v.getScaleY(), v.getTranslationY(), v.getLayerType()));
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    Object effect = View.class.getMethod("getRenderEffect").invoke(v);
                    if (effect != null) sb.append(" renderEffect=").append(effect);
                } catch (Throwable ignored) {}
            }
            Drawable bg = v.getBackground();
            if (bg != null) sb.append(" bg=").append(shortName(bg.getClass().getName()))
                    .append(' ').append(bg.getIntrinsicWidth()).append('x').append(bg.getIntrinsicHeight());
            if (v instanceof ImageView) {
                Drawable d = ((ImageView) v).getDrawable();
                if (d != null) {
                    sb.append(" drawable=").append(shortName(d.getClass().getName()))
                      .append(' ').append(d.getIntrinsicWidth()).append('x').append(d.getIntrinsicHeight());
                    if (d instanceof BitmapDrawable) {
                        Bitmap b = ((BitmapDrawable) d).getBitmap();
                        if (b != null) sb.append(" bmp=").append(b.getWidth()).append('x').append(b.getHeight())
                                .append('/').append(b.getConfig());
                    }
                }
                sb.append(" scaleType=").append(((ImageView) v).getScaleType());
            }
            CharSequence desc = v.getContentDescription();
            if (desc != null && desc.length() > 0 && desc.length() < 60) sb.append(" desc=\"").append(desc).append('"');
        }
        FileLogger.INSTANCE.log("ARTISTGPU", sb.toString());
    }

    private void walk(View v, int depth, int screenW, int screenH,
                      List<Layer> layers, List<View> scrollables, int[] counts, int[] loc) {
        if (v == null || counts[0] >= 900 || depth > 14) return;
        if (v.getVisibility() != View.VISIBLE) return;
        counts[0]++;
        String cls = v.getClass().getName();
        String low = cls.toLowerCase(Locale.US);
        if (low.contains("composeview")) counts[2]++;
        String id = idName(v);
        CharSequence desc = v.getContentDescription();
        String hint = (id + " " + (desc == null ? "" : desc)).toLowerCase(Locale.US);
        if (hint.contains("artist")) counts[1]++;

        v.getLocationOnScreen(loc);
        int x = loc[0], y = loc[1];
        int w = v.getWidth(), h = v.getHeight();
        boolean big = w >= screenW * 0.7 && h >= screenH * 0.15;
        boolean topArea = y < screenH * 0.6 && y + h > 0;

        String kind = null;
        if (v instanceof TextureView || v instanceof SurfaceView || v instanceof VideoView
                || low.contains("video") || low.contains("motionartwork") || low.contains("animatedartwork")) {
            if (w > screenW * 0.3 && h > screenH * 0.08) kind = "video";
        } else if (low.contains("blur") || low.contains("frost") || low.contains("backdrop")
                || id.contains("blur") || id.contains("frost") || id.contains("backdrop")) {
            if (w > screenW * 0.3 && h > 40) kind = "blur";
        } else if (big && topArea && (v instanceof ImageView || depth <= 6)) {
            kind = v instanceof ImageView ? "header-image" : "header-layer";
        }
        if (kind != null && layers.size() < 24) {
            Layer l = new Layer();
            l.kind = kind; l.view = v; l.x = x; l.y = y;
            layers.add(l);
        }
        if ((v instanceof ScrollView || low.contains("recyclerview") || low.contains("nestedscroll")
                || low.contains("lazycolumn") || low.contains("listview"))
                && w >= screenW * 0.7 && h >= screenH * 0.4 && scrollables.size() < 4) {
            scrollables.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walk(g.getChildAt(i), depth + 1, screenW, screenH, layers, scrollables, counts, loc);
                if (counts[0] >= 900) break;
            }
        }
    }

    private static int safeScrollOffset(View v) {
        try { java.lang.reflect.Method m = View.class.getDeclaredMethod("computeVerticalScrollOffset"); m.setAccessible(true); return (Integer) m.invoke(v); } catch (Throwable t) { return v.getScrollY(); }
    }

    private static int safeScrollRange(View v) {
        try { java.lang.reflect.Method m = View.class.getDeclaredMethod("computeVerticalScrollRange"); m.setAccessible(true); return (Integer) m.invoke(v); } catch (Throwable t) { return -1; }
    }

    private static String idName(View v) {
        try {
            return v.getId() == View.NO_ID ? "-" : v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable t) { return String.valueOf(v.getId()); }
    }

    private static String shortName(String cls) {
        int i = cls.lastIndexOf('.');
        return i >= 0 ? cls.substring(i + 1) : cls;
    }
}
