package dev.kifranei.ampp.media;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;


import dev.amenhancer.plugin.api.PluginCall;
import dev.amenhancer.plugin.api.PluginContext;
import dev.amenhancer.plugin.api.PluginHook;
import dev.amenhancer.plugin.api.PluginObservation;
import dev.amenhancer.plugin.api.PluginObserver;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Integrated into AM media plugin (from standalone HD cover 1.0.7): forces streaming artwork to the CDN's highest
 * resolution (2000px long side). Ported from the AMCover module (based on
 * Apple Music 7.0.3/1626; author invited rework / AM++ plugin ports) and
 * adapted to 7.1.0/1635. Dynamic artwork and offline playback are unaffected.
 *
 * Hooks:
 *  - StoreMediaItem.getArtworkUrl(w, h) called with (3000, 3000).
 *  - Obfuscated artwork-URL builder k(url, type, w, h): URL template first
 *    normalized via sibling static b(url, true), then w/h scaled so the long
 *    side is 3000 preserving aspect. Builder class is renamed per host build,
 *    so known pairs are tried and verified reflectively; unresolved hooks are
 *    skipped (fail-open) and reported in the log.
 */
final class HdCoverIntegration {
    private final java.util.function.Consumer<String> diagLog;
    private final boolean homeHd;
    HdCoverIntegration(PluginContext context, boolean homeHd, java.util.function.Consumer<String> diagLog) {
        this.context = context; this.homeHd = homeHd; this.diagLog = diagLog;
    }
    private int minUpscale() { return homeHd ? 500 : 850; }
    /**
     * 1.0.1: cap lowered 3000 -> 2000 and small requests left alone.
     * Upscaling every artwork request (thumbnails, placeholders, dynamic-cover
     * posters) to 3000 caused cache misses and slow loads: on track change to
     * a dynamic cover, the static poster showed white/square while the huge
     * image downloaded, then the video artwork replaced it. 2000 still exceeds
     * phone screen width; requests under MIN_UPSCALE (list thumbnails,
     * placeholders) keep their original size so they load from cache instantly.
     */
    private static final int MAX_SIZE = 1440;
    // Integrated from standalone HD cover 1.0.7: >=500px requests
    // (incl. home cards 600/800) upscaled to 1440.
    // Threshold via minUpscale(): home on >=500, off >=850 (player only).
    /** Crop types never upscaled: va-vd (video/dynamic artwork), blur backgrounds, source size. */
    private static final java.util.Set<String> SKIP_TYPES = new java.util.HashSet<>(
            java.util.Arrays.asList("va", "vb", "vc", "vd",
                    "FLIP_BLUR_HERO", "FLIP_BLUR_NON_HERO", "SOURCE_SIZE"));
    /** {builder class, type class}: 1635 verified in package; 1626 from original AMCover. */
    private static final String[][] KNOWN_BUILDERS = {{"mv8", "q65"}, {"i7.e", "j7.a"}};

    private PluginContext context;
    private Method builderMethod;
    private Method normalizeMethod;
    private Class<?> builderTypeClass;

    // ---- 1.0.4 self diagnostics log ----
    private static final int LOG_MAX_LINES = 300;
    private final java.util.ArrayDeque<String> logBuffer = new java.util.ArrayDeque<>();
    private final Set<String> loggedArtworkCombos = new LinkedHashSet<>();
    private volatile String currentTitle;

    /** Forward to host log. Must be context.log(...), never log(...) recursion. */
    private void log(String message) {
        try { diagLog.accept(message); } catch (Throwable ignored) { }
        try { if (context != null) context.log(message, null); } catch (Throwable ignored) { }
    }

    /** Log each distinct artwork request shape once (type + size -> scaled / skipped). */
    private void logArtworkOnce(String combo) {
        synchronized (loggedArtworkCombos) {
            if (!loggedArtworkCombos.add(combo)) return;
            if (loggedArtworkCombos.size() > 60) return;
        }
        log("artwork " + combo);
    }

    // ---- 1.0.2 next-track artwork prefetch state ----
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<String> prefetched = new LinkedHashSet<>();
    private volatile List<MediaSession.QueueItem> queueItems;
    private volatile long activeQueueItemId = MediaSession.QueueItem.UNKNOWN_ID;
    private volatile String currentMediaId;
    private volatile boolean prefetchLogged;
    private Runnable pendingPrefetch;
    // ---- 1.0.3 cover repair state (reworked in 1.0.6) ----
    private volatile String currentIconUri;
    private java.lang.ref.WeakReference<ImageView> artworkViewRef;
    private volatile String artworkViewEntry;
    private Runnable pendingRepair;
    private String pendingRepairMediaId;
    private String repairedForMediaId;
    private int repairAttempts;
    private String lastBlankLogKey;
    private long lastBlankLogMs;
    // 1.4.2.24: artwork resolution diagnostics (log-only, no display change)
    private volatile String diagLastRequest;
    private volatile String diagLastUrlSize;
    private volatile String diagRefill;
    private volatile String diagStandaloneRequest;
    private volatile String diagStandaloneBitmap;
    private volatile boolean diagStandaloneHooked;
    private String diagLoggedForMediaId;
    private Runnable pendingDiagSummary;

    TargetCapabilityInstall install() {
        ClassLoader loader = context.getHostClassLoader();
        int hooked = 0;

        try {
            Class<?> storeItem = loader.loadClass(
                    "com.apple.android.music.playback.model.StoreMediaItem");
            Method getArtworkUrl = storeItem.getDeclaredMethod("getArtworkUrl", int.class, int.class);
            context.getHooks().hook(getArtworkUrl, false, new PluginHook() {
                @Override public void before(PluginCall call) {
                    try {
                        Object[] args = call.getArguments();
                        int w = args[0] instanceof Number ? ((Number) args[0]).intValue() : 0;
                        int h = args[1] instanceof Number ? ((Number) args[1]).intValue() : 0;
                        if (Math.max(w, h) < minUpscale()) {
                            diagLastRequest = "getArtworkUrl " + w + "x" + h + " skip-small";
                            logArtworkOnce(diagLastRequest);
                            return;
                        }
                        int[] scaled = scaledSize(w, h);
                        diagLastRequest = "getArtworkUrl " + w + "x" + h + " -> " + scaled[0] + "x" + scaled[1];
                        logArtworkOnce(diagLastRequest);
                        args[0] = scaled[0];
                        args[1] = scaled[1];
                    } catch (Throwable ignored) {
                    }
                }
            });
            hooked++;
            log("HD cover: hooked StoreMediaItem.getArtworkUrl(int,int)");
        } catch (Throwable e) {
            log("HD cover: StoreMediaItem hook failed" + ": " + e);
        }

        Method[] builder = resolveBuilder(loader);
        if (builder != null) {
            builderMethod = builder[0]; normalizeMethod = builder[1];
            try { builderTypeClass = loader.loadClass(KNOWN_BUILDERS[0][1]); } catch (Throwable ignored) { try { builderTypeClass = loader.loadClass(KNOWN_BUILDERS[1][1]); } catch (Throwable ignored2) {} }
            final Method normalize = builder[1];
            context.getHooks().hook(builder[0], false, new PluginHook() {
                @Override public void before(PluginCall call) {
                    try {
                        Object[] args = call.getArguments();
                        // Dynamic/video artwork and blur backgrounds: leave untouched
                        // so the dynamic cover transition is not delayed.
                        if (args[1] != null && SKIP_TYPES.contains(args[1].toString())) {
                            logArtworkOnce("builder type=" + args[1] + " skip-type");
                            return;
                        }
                        int reqW = args[2] instanceof Number ? ((Number) args[2]).intValue() : 0;
                        int reqH = args[3] instanceof Number ? ((Number) args[3]).intValue() : 0;
                        if (Math.max(reqW, reqH) < minUpscale()) {
                            diagLastRequest = "builder type=" + args[1] + " " + reqW + "x" + reqH + " skip-small";
                            logArtworkOnce(diagLastRequest);
                            return;
                        }
                        if (args[0] instanceof String) {
                            try {
                                Object normalized = normalize.invoke(null, args[0], true);
                                if (normalized instanceof String) args[0] = normalized;
                            } catch (Throwable ignored) {
                            }
                        }
                        int w = args[2] instanceof Number ? ((Number) args[2]).intValue() : 0;
                        int h = args[3] instanceof Number ? ((Number) args[3]).intValue() : 0;
                        int[] scaled = scaledSize(w, h);
                        diagLastRequest = "builder type=" + args[1] + " " + w + "x" + h
                                + " -> " + scaled[0] + "x" + scaled[1];
                        logArtworkOnce(diagLastRequest);
                        args[2] = scaled[0];
                        args[3] = scaled[1];
                    } catch (Throwable ignored) {
                    }
                }
                @Override public void after(PluginCall call) {
                    try {
                        Object r = call.getResult();
                        if (r instanceof String) diagLastUrlSize = urlSizeSegment((String) r);
                    } catch (Throwable ignored) { }
                }
            });
            hooked++;
            log("HD cover: hooked " + builder[0].getDeclaringClass().getName() + ".k");
        } else {
            log("HD cover: artwork builder not found for host "
                    + context.getHostVersionName() + "/" + context.getHostVersionCode());
        }
        installPrefetchObservers();
        installCoverRepairObserver();
        installStandaloneArtworkDiag(loader);
        log("HD cover: fix installed 1.4.2.24 (artwork resolution diagnostics; video-layer guard retained)");
        log("HD cover: active with " + hooked + " hook(s), 1440px, homeHd=" + homeHd + " minUpscale=" + minUpscale() + ", exact-shape prefetch, next-track prefetch + cover repair on");
        return hooked > 0
                ? new TargetCapabilityInstall.Active("已启用（" + hooked + " 个 hook，1440px，" + (homeHd ? "含主页" : "仅播放页") + "）")
                : new TargetCapabilityInstall.Unsupported("未启用：此宿主版本无可用封面 hook");
    }


    /**
     * 1.0.2: prefetch the next queue items' HD artwork into the host Glide
     * cache while the current track plays, so the player does not show the
     * blurry cached thumbnail while the 2000px image downloads after the
     * track change. Queue/current come from framework MediaSession calls
     * (setQueue/setPlaybackState/setMetadata, all used by the host); the
     * next items' iconUri is rewritten to 2000x2000cc and loaded through the
     * host's own Glide (com.bumptech.glide.a.d -> RequestManager.j() =
     * asBitmap, uwh.H = load, uwh.E = into(Target); verified in 1635 dex).
     * Everything is fail-open: any mismatch just skips prefetching.
     */
    private void installPrefetchObservers() {
        try {
            context.getHooks().observe(
                    MediaSession.class.getDeclaredMethod("setQueue", List.class),
                    new PluginObserver() {
                        @Override public void after(PluginObservation call) {
                            Object arg = call.getArguments()[0];
                            if (arg instanceof List) {
                                List<MediaSession.QueueItem> copy = new ArrayList<>();
                                for (Object o : (List<?>) arg) {
                                    if (o instanceof MediaSession.QueueItem) {
                                        copy.add((MediaSession.QueueItem) o);
                                    }
                                }
                                queueItems = copy;
                                schedulePrefetch();
                            }
                        }
                    });
            context.getHooks().observe(
                    MediaSession.class.getDeclaredMethod("setPlaybackState", PlaybackState.class),
                    new PluginObserver() {
                        @Override public void after(PluginObservation call) {
                            Object arg = call.getArguments()[0];
                            if (arg instanceof PlaybackState) {
                                long id = ((PlaybackState) arg).getActiveQueueItemId();
                                if (id != MediaSession.QueueItem.UNKNOWN_ID
                                        && id != activeQueueItemId) {
                                    activeQueueItemId = id;
                                    schedulePrefetch();
                                }
                            }
                        }
                    });
            context.getHooks().observe(
                    MediaSession.class.getDeclaredMethod("setMetadata", MediaMetadata.class),
                    new PluginObserver() {
                        @Override public void after(PluginObservation call) {
                            Object arg = call.getArguments()[0];
                            if (arg instanceof MediaMetadata) {
                                MediaMetadata md = (MediaMetadata) arg;
                                String art = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
                                if (art == null) art = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
                                if (art == null) art = md.getString(MediaMetadata.METADATA_KEY_ART_URI);
                                if (art != null) currentIconUri = art;
                                String id = md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
                                if (id != null && !id.equals(currentMediaId)) {
                                    currentMediaId = id;
                                    currentTitle = md.getString(MediaMetadata.METADATA_KEY_TITLE);
                                    log("track: " + (currentTitle == null ? "(unknown)" : currentTitle)
                                            + ", iconUri=" + (currentIconUri == null ? "none" : "present"));
                                    schedulePrefetch();
                                    // 1.0.6: unconditional post-transition checks.
                                    // Do not rely on blank/small drawable events:
                                    // they repeat during the dissolve and kept
                                    // postponing/cancelling the 1.0.3-1.0.5 repair.
                                    repairAttempts = 0;
                                    diagRefill = null;
                                    diagStandaloneBitmap = null;
                                    scheduleArtworkDiagSummary(id);
                                    scheduleCoverRepair(1700, true);
                                    mainHandler.postDelayed(
                                            () -> scheduleCoverRepair(0, true), 3400);
                                }
                            }
                        }
                    });
            log("HD cover: prefetch observers installed");
        } catch (Throwable e) {
            log("HD cover: prefetch observers failed (prefetch off)" + ": " + e);
        }
    }

    private void schedulePrefetch() {
        mainHandler.post(() -> {
            if (pendingPrefetch != null) mainHandler.removeCallbacks(pendingPrefetch);
            pendingPrefetch = this::prefetchNext;
            mainHandler.postDelayed(pendingPrefetch, 50);
        });
    }

    private void prefetchNext() {
        try {
            List<MediaSession.QueueItem> items = queueItems;
            if (items == null || items.isEmpty()) {
                logPrefetchOnce("HD cover: prefetch skipped, no queue from host");
                return;
            }
            int current = -1;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).getQueueId() == activeQueueItemId) { current = i; break; }
            }
            if (current < 0 && currentMediaId != null) {
                for (int i = 0; i < items.size(); i++) {
                    if (currentMediaId.equals(items.get(i).getDescription().getMediaId())) {
                        current = i; break;
                    }
                }
            }
            if (current < 0) {
                logPrefetchOnce("HD cover: prefetch skipped, current item not in queue");
                return;
            }
            Uri curIcon = items.get(current).getDescription().getIconUri();
            if (curIcon != null) currentIconUri = curIcon.toString();
            int done = 0;
            // 1.0.7: prefetch current + next 3, in the exact request shapes
            // the player actually uses. 1.0.6 prefetched only 2000x2000cc,
            // but the player requests e.g. BOUNDED_BOX 1272 -> ...bb and
            // SPECIFIC_RECTANGLE 900x1200 -> ...sr: different CDN URLs, so
            // Glide cache missed and the HD image downloaded after the
            // smart transition started (~5s blurry). Generating URLs via
            // the host builder itself guarantees identical suffixes.
            for (int i = current; i < items.size() && i <= current + 3; i++) {
                Uri icon = items.get(i).getDescription().getIconUri();
                if (icon == null) continue;
                done += prefetchShapes(icon.toString());
            }
            if (done > 0) {
                log("HD cover: prefetched " + done + " exact-shape artwork(s) current+next3");
            } else {
                logPrefetchOnce("HD cover: prefetch skipped, next items have no usable iconUri");
            }
        } catch (Throwable e) {
            logPrefetchOnce("HD cover: prefetch failed: " + e);
        }
    }

    private void logPrefetchOnce(String message) {
        if (!prefetchLogged) {
            prefetchLogged = true;
            log(message);
        }
    }

    /** Rewrite an artwork URL (template or sized) to the 2000px player variant. */
    static String hdArtworkUrl(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return null;
        String out = url.replace("{w}x{h}{c}", MAX_SIZE + "x" + MAX_SIZE + "cc")
                .replace("{w}x{h}", MAX_SIZE + "x" + MAX_SIZE);
        if (!out.equals(url)) return out;
        out = url.replaceFirst("/[0-9]+x[0-9]+[a-z]{2}(\\.[a-z]+)(\\?.*)?$",
                "/" + MAX_SIZE + "x" + MAX_SIZE + "cc$1$2");
        if (!out.equals(url)) return out;
        out = url.replaceFirst("/[0-9]+x[0-9]+", "/" + MAX_SIZE + "x" + MAX_SIZE);
        return out.equals(url) ? null : out;
    }

    /** Observed player request shapes: {typeName, reqW, reqH, decodeSize}. */
    private static final Object[][] PREFETCH_SHAPES = {
            {"BOUNDED_BOX", 1272, 1272, 1272},
            {"SQUARE_CENTER_CROP", 600, 600, 1272},
            {"SPECIFIC_RECTANGLE", 900, 1200, 1200},
            {null, 600, 600, 1272},
    };

    private int prefetchShapes(String iconUrl) {
        int done = 0;
        for (Object[] shape : PREFETCH_SHAPES) {
            String url = null;
            try {
                if (builderMethod != null && normalizeMethod != null) {
                    Object template = normalizeMethod.invoke(null, iconUrl, true);
                    Object type = null;
                    if (shape[0] != null && builderTypeClass != null && builderTypeClass.isEnum()) {
                        @SuppressWarnings({"unchecked","rawtypes"})
                        Object e = Enum.valueOf((Class) builderTypeClass, (String) shape[0]);
                        type = e;
                    }
                    if (template instanceof String && (shape[0] == null || type != null)) {
                        Object built = builderMethod.invoke(null, template, type,
                                shape[1], shape[2]);
                        if (built instanceof String) url = (String) built;
                    }
                }
            } catch (Throwable ignored) { }
            if (url == null) url = hdArtworkUrl(iconUrl);
            if (url == null) continue;
            int decode = (Integer) shape[3];
            String key = url + "@" + decode;
            synchronized (prefetched) {
                if (!prefetched.add(key)) continue;
                if (prefetched.size() > 192) {
                    java.util.Iterator<String> it = prefetched.iterator();
                    it.next(); it.remove();
                }
            }
            if (glidePreload(url, decode)) done++;
        }
        return done;
    }

    /** Load url through the host Glide into a throwaway Target (warms disk/memory cache). */
    private boolean glidePreload(String url, int decodeSize) {
        try {
            ClassLoader loader = context.getHostClassLoader();
            Context app = context.getApplication();
            Class<?> glide = loader.loadClass("com.bumptech.glide.a");
            Object requestManager = glide.getDeclaredMethod("d", Context.class).invoke(null, app);
            Object builder = requestManager.getClass().getDeclaredMethod("j").invoke(requestManager);
            builder = builder.getClass().getDeclaredMethod("H", Object.class).invoke(builder, url);

            Class<?> targetClass = loader.loadClass("i3l");
            int size = decodeSize > 0 ? decodeSize
                    : app.getResources().getDisplayMetrics().widthPixels;
            final int targetSize = size;
            final Object[] requestHolder = new Object[1];
            Object target = Proxy.newProxyInstance(loader, new Class<?>[]{targetClass},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "g": // getSize(SizeReadyCallback): report player-ish size
                                if (args != null && args.length == 1 && args[0] != null) {
                                    try {
                                        args[0].getClass().getDeclaredMethod("c", int.class, int.class)
                                                .invoke(args[0], targetSize, targetSize);
                                    } catch (Throwable ignored) {
                                    }
                                }
                                return null;
                            case "getRequest":
                                return requestHolder[0];
                            case "h": // setRequest
                                requestHolder[0] = args == null ? null : args[0];
                                return null;
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == (args == null ? null : args[0]);
                            case "toString":
                                return "HdCoverPrefetchTarget";
                            default:
                                return null;
                        }
                    });
            Object executor;
            try {
                executor = loader.loadClass("nj7").getDeclaredField("a").get(null);
            } catch (Throwable e) {
                executor = (java.util.concurrent.Executor) mainHandler::post;
            }
            Method into = null;
            for (Method m : builder.getClass().getDeclaredMethods()) {
                if (m.getName().equals("E") && m.getParameterCount() == 4) { into = m; break; }
            }
            if (into == null) return false;
            into.setAccessible(true);
            into.invoke(builder, target, null, builder, executor);
            return true;
        } catch (Throwable e) {
            logPrefetchOnce("HD cover: Glide preload failed: " + e);
            return false;
        }
    }


    /**
     * 1.0.3: compatibility with cover-transition animations (e.g. Tcrrry
     * smart-mix dissolve). That animation captures the FIRST drawable the
     * host sets on track change (often the blurry cached thumbnail, since
     * the 2000px image is still downloading), blocks/overwrites later sets
     * during its ~1.45s dissolve, and at animation end writes the captured
     * blurry drawable back over the HD image that arrived meanwhile. The
     * host never re-sets it, so the cover stays blurry. Same race leaves a
     * white placeholder on dynamic-cover tracks.
     * Repair: observe the large artwork ImageView; if it ends up blank or
     * with a small bitmap, after the transition window reload the current
     * track's HD artwork (prefetched, so cache-warm) through host Glide
     * and set it. Fail-open; dynamic video artwork itself is untouched
     * (only a blank/small static poster is replaced).
     */
    /** Unwrap layer/transition drawables to the topmost real drawable. */
    private static Drawable topDrawable(Drawable d) {
        int guard = 0;
        while (d instanceof LayerDrawable && guard++ < 4) {
            LayerDrawable layer = (LayerDrawable) d;
            if (layer.getNumberOfLayers() == 0) break;
            Drawable top = layer.getDrawable(layer.getNumberOfLayers() - 1);
            if (top == null || top == d) break;
            d = top;
        }
        return d;
    }

    private static int bitmapWidth(Drawable d) {
        d = topDrawable(d);
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            if (b != null) return b.getWidth();
        }
        return -1;
    }

    /** Blank/white placeholder or a bitmap too small for the player view. */
    private static boolean needsRepair(Drawable d) {
        if (d == null) return true;
        Drawable top = topDrawable(d);
        if (top == null || top instanceof ColorDrawable) return true;
        int bw = bitmapWidth(d);
        if (bw >= 0) return bw < 900;
        return top.getIntrinsicWidth() <= 1;
    }

    private static String describeDrawable(Drawable d) {
        if (d == null) return "null";
        Drawable top = topDrawable(d);
        return d.getClass().getSimpleName()
                + (top != d ? ">" + top.getClass().getSimpleName() : "")
                + " iw=" + d.getIntrinsicWidth() + " bmpW=" + bitmapWidth(d);
    }


    // 1.4.2.20: blank cover with a good 1272 BitmapDrawable, vis=0, alpha=1
    // (2026-12-22 23:39 log/screenshot). The drawable was present but not
    // shown: something outside the ImageView itself (parent card/container
    // alpha or visibility, imageAlpha, drawable alpha, near-zero scale or
    // off-screen translation) hid it, and the 1.4.2.15 verify only checked
    // the view's own visibility/alpha/drawable, so it never restored.
    private static String entryName(View v) {
        try { return v.getResources().getResourceEntryName(v.getId()); }
        catch (Throwable ignored) { return v.getClass().getSimpleName(); }
    }

    private static String describeChain(ImageView view) {
        StringBuilder sb = new StringBuilder();
        sb.append("shown=").append(view.isShown())
          .append(" attached=").append(view.isAttachedToWindow())
          .append(" imgAlpha=").append(view.getImageAlpha())
          .append(" dAlpha=").append(view.getDrawable() == null ? -1 : view.getDrawable().getAlpha())
          .append(" scale=").append(view.getScaleX()).append("x").append(view.getScaleY())
          .append(" trans=").append(view.getTranslationX()).append(",").append(view.getTranslationY());
        android.view.ViewParent parent = view.getParent();
        for (int i = 0; i < 3 && parent instanceof View; i++) {
            View pv = (View) parent;
            sb.append(" <").append(entryName(pv))
              .append(" vis=").append(pv.getVisibility())
              .append(" alpha=").append(pv.getAlpha())
              .append(" scale=").append(pv.getScaleX()).append(">");
            parent = pv.getParent();
        }
        return sb.toString();
    }

    private static boolean isHostManagedContainer(String name) {
        return "player_container".equals(name) || "fullplayerSongImage".equals(name);
    }


    // 1.4.2.23: motion artwork / MV cover. The host hides the static
    // artwork_image itself (INVISIBLE+alpha=0, good HD drawable) while a
    // sibling TextureView/SurfaceView plays the video (cardigan MV,
    // 2026-12-23 14:51). .22 only exempted the parent containers, so
    // restoreChain revived the static frame over the video. Guard both
    // signals: a visible video layer near the cover, or the cover itself
    // host-hidden with an already-HD drawable. The true blank-cover case
    // (.20: vis=0 but alpha=1) is NOT exempted and still restores.
    private static boolean hasVideoLayerNear(View view) {
        try {
            View node = view;
            for (int up = 0; up < 4 && node != null; up++) {
                android.view.ViewParent parent = node.getParent();
                if (!(parent instanceof ViewGroup)) break;
                ViewGroup group = (ViewGroup) parent;
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (isVideoLayer(group.getChildAt(i), 2)) return true;
                }
                node = group;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static boolean isVideoLayer(View v, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.05f) return false;
        if (v instanceof TextureView || v instanceof SurfaceView) return true;
        String name = v.getClass().getName();
        if (name.contains("Video") && (name.contains("View") || name.contains("Surface"))) return true;
        if (depth > 0 && v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (isVideoLayer(g.getChildAt(i), depth - 1)) return true;
            }
        }
        return false;
    }

    /** Non-null reason to skip repair/restore: host is showing video. */
    private static String videoGuardReason(ImageView view) {
        if (hasVideoLayerNear(view)) return "video-layer-near";
        if (view.getVisibility() != View.VISIBLE && view.getAlpha() < 0.05f
                && !needsRepair(view.getDrawable())) return "host-hidden-hd";
        return null;
    }

    /** Why a present cover would not be seen, or null if it should show. */
    private static String hiddenReason(ImageView view) {
        if (needsRepair(view.getDrawable())) return "drawable";
        if (view.getVisibility() != View.VISIBLE) return "view-vis";
        if (view.getAlpha() < 0.05f) return "view-alpha";
        if (view.getImageAlpha() < 16) return "imageAlpha";
        Drawable d = view.getDrawable();
        if (d != null && d.getAlpha() < 16) return "drawableAlpha";
        if (view.getScaleX() < 0.1f || view.getScaleY() < 0.1f) return "view-scale";
        if (Math.abs(view.getTranslationX()) > Math.max(1, view.getWidth())
                || Math.abs(view.getTranslationY()) > Math.max(1, view.getHeight()))
            return "view-translation";
        android.view.ViewParent parent = view.getParent();
        for (int i = 0; i < 3 && parent instanceof View; i++) {
            View pv = (View) parent;
            // 1.4.2.21: player_container is the whole cover-page
            // container; the host legitimately GONEs/fades it while
            // the lyrics page is up. .20 restored it (11:02:09 /
            // 11:04:09 logs: parent-vis:player_container, restoring),
            // bringing cover title/progress/play chrome back over
            // the lyrics. Never treat it as hidden-cover damage.
            // 1.4.2.22: fullplayerSongImage is likewise host-managed:
            // dynamic-cover mode sets it INVISIBLE+alpha=0 (11:41:48
            // Treacherous), lyrics mode shrinks it (scale~0.09).
            // Restoring it revived the static card over the dynamic
            // cover (11:41:49 restoring -> 11:41:54 screenshot).
            if (isHostManagedContainer(entryName(pv))) { parent = pv.getParent(); continue; }
            if (pv.getVisibility() != View.VISIBLE) return "parent-vis:" + entryName(pv);
            if (pv.getAlpha() < 0.05f) return "parent-alpha:" + entryName(pv);
            if (pv.getScaleX() < 0.1f || pv.getScaleY() < 0.1f)
                return "parent-scale:" + entryName(pv);
            parent = pv.getParent();
        }
        return null;
    }

    /** Undo only near-zero hiding; normal sheet/play-pause animation values untouched. */
    private static void restoreChain(ImageView view) {
        view.setVisibility(View.VISIBLE);
        if (view.getAlpha() < 0.05f) view.setAlpha(1f);
        if (view.getImageAlpha() < 16) view.setImageAlpha(255);
        Drawable d = view.getDrawable();
        if (d != null && d.getAlpha() < 16) d.setAlpha(255);
        if (view.getScaleX() < 0.1f) view.setScaleX(1f);
        if (view.getScaleY() < 0.1f) view.setScaleY(1f);
        if (Math.abs(view.getTranslationX()) > Math.max(1, view.getWidth()))
            view.setTranslationX(0f);
        if (Math.abs(view.getTranslationY()) > Math.max(1, view.getHeight()))
            view.setTranslationY(0f);
        android.view.ViewParent parent = view.getParent();
        for (int i = 0; i < 3 && parent instanceof View; i++) {
            View pv = (View) parent;
            if (isHostManagedContainer(entryName(pv))) { parent = pv.getParent(); continue; }
            if (pv.getVisibility() != View.VISIBLE) pv.setVisibility(View.VISIBLE);
            if (pv.getAlpha() < 0.05f) pv.setAlpha(1f);
            if (pv.getScaleX() < 0.1f) pv.setScaleX(1f);
            if (pv.getScaleY() < 0.1f) pv.setScaleY(1f);
            pv.invalidate();
            parent = pv.getParent();
        }
        view.invalidate();
    }

    private void installCoverRepairObserver() {
        try {
            PluginObserver observer = new PluginObserver() {
                @Override public void after(PluginObservation call) {
                    try {
                        if (!(call.getReceiver() instanceof ImageView)) return;
                        ImageView view = (ImageView) call.getReceiver();
                        if (view.getWidth() < 700 || view.getHeight() < 700) return;
                        String entry = "";
                        try { entry = view.getResources().getResourceEntryName(view.getId()); }
                        catch (Throwable ignored) { }
                        if (!(entry.contains("artwork") || entry.contains("album")
                                || entry.contains("cover"))) return;
                        artworkViewRef = new java.lang.ref.WeakReference<>(view);
                        artworkViewEntry = entry;
                        Drawable d = view.getDrawable();
                        String videoGuard = videoGuardReason(view);
                        if (videoGuard != null) {
                            long nowMs = System.currentTimeMillis();
                            String key = "video|" + currentMediaId + "|" + videoGuard;
                            if (!key.equals(lastBlankLogKey) || nowMs - lastBlankLogMs > 3000) {
                                lastBlankLogKey = key;
                                lastBlankLogMs = nowMs;
                                log("cover view video guard [" + entry + " " + videoGuard
                                        + "], skip repair/restore (motion artwork)");
                            }
                            return;
                        }
                        if (needsRepair(d)) {
                            // 1.4.2.15: a blank set after a successful repair
                            // (host/dissolve overwrote us) must re-arm repair;
                            // repairedForMediaId previously blocked it forever.
                            if (currentMediaId != null
                                    && currentMediaId.equals(repairedForMediaId)) {
                                repairedForMediaId = null;
                                if (repairAttempts >= 4) repairAttempts = 3;
                            }
                            // Throttle: this fires repeatedly during the
                            // dissolve (null/placeholder sets). 1.0.5 logged
                            // and re-scheduled every time, postponing the
                            // repair forever; now keep the earliest timer.
                            String key = currentMediaId + "|" + describeDrawable(d);
                            long now = System.currentTimeMillis();
                            if (!key.equals(lastBlankLogKey) || now - lastBlankLogMs > 3000) {
                                lastBlankLogKey = key;
                                lastBlankLogMs = now;
                                log("cover view needs-repair [" + entry + " "
                                        + view.getWidth() + "x" + view.getHeight() + " "
                                        + describeDrawable(d) + "] on track " + currentTitle);
                            }
                            scheduleCoverRepair(600, false); // 1.4.2.21: refill sooner; collapse rebind null left blank ~5s
                        }
                        if (!needsRepair(d) && hiddenReason(view) != null) {
                            log("cover view hidden [" + entry + " " + hiddenReason(view)
                                    + " " + describeChain(view) + "] on track " + currentTitle);
                            scheduleCoverRepair(800, false);
                        }
                        // NOTE: a good-looking drawable must NOT cancel the
                        // pending check (1.0.5 bug): the dissolve can show
                        // HD mid-animation and still write the captured
                        // blurry/white image back at the end. The check
                        // itself decides and logs its verdict.
                    } catch (Throwable ignored) {
                    }
                }
            };
            context.getHooks().observe(
                    ImageView.class.getDeclaredMethod("setImageDrawable", Drawable.class), observer);
            context.getHooks().observe(
                    ImageView.class.getDeclaredMethod("setImageBitmap", Bitmap.class), observer);
            log("HD cover: cover repair observer installed");
        } catch (Throwable e) {
            log("HD cover: cover repair observer failed (repair off)" + ": " + e);
        }
    }

    /**
     * Schedule a post-transition repair check. Repeated requests for the
     * same track never postpone an already pending check (force=true, used
     * on track change, replaces it with the new track's check).
     */
    private void scheduleCoverRepair(long delayMs, boolean force) {
        // 1.4.2.12: hard cap. Blank-drawable observer events kept scheduling
        // repair checks after attempts were exhausted (660 repair log lines
        // in one export); track change resets repairAttempts to 0 first.
        if (repairAttempts >= 4) return;
        final String mediaId = currentMediaId;
        if (pendingRepair != null && !force
                && java.util.Objects.equals(mediaId, pendingRepairMediaId)) {
            return; // keep earliest deadline
        }
        if (pendingRepair != null) mainHandler.removeCallbacks(pendingRepair);
        pendingRepairMediaId = mediaId;
        pendingRepair = () -> {
            pendingRepair = null;
            pendingRepairMediaId = null;
            repairCover(mediaId);
        };
        mainHandler.postDelayed(pendingRepair, delayMs);
    }

    private void repairCover(String mediaId) {
        if (repairAttempts >= 4) return;
        try {
            if (mediaId != null && !mediaId.equals(currentMediaId)) {
                log("repair check skipped: track moved on");
                return;
            }
            ImageView view = artworkViewRef == null ? null : artworkViewRef.get();
            if (mediaId != null && mediaId.equals(repairedForMediaId) && view != null
                    && !needsRepair(view.getDrawable())
                    && hiddenReason(view) == null) return;
            if (view == null) {
                log("repair check: no artwork view captured yet, retry in 1.5s");
                if (++repairAttempts < 4) scheduleCoverRepair(1500, true);
                return;
            }
            String videoGuard = videoGuardReason(view);
            if (videoGuard != null) {
                log("repair check skipped: video guard " + videoGuard
                        + " (motion artwork/MV, static cover stays host-hidden)");
                return;
            }
            // 1.4.2.42: wide artwork slot (1272x715/750) is an MV slot
            // before the video layer becomes visible; refilling it with
            // the square 1272x1272 HD cover + restoreChain left the
            // square frame around the 16:9 video after auto-fullscreen
            // was blocked (2026-12-26 14:47:03 repaired 1272x1272).
            // Never square-refill a wide slot.
            if (view.getWidth() > view.getHeight() * 1.2f) {
                log("repair check skipped: wide MV slot "
                        + view.getWidth() + "x" + view.getHeight());
                return;
            }
            Drawable d = view.getDrawable();
            log("repair check [" + artworkViewEntry + " " + view.getWidth() + "x"
                    + view.getHeight() + " vis=" + view.getVisibility() + " "
                    + describeDrawable(d) + "] track=" + currentTitle
                    + " iconUri=" + (currentIconUri == null ? "none" : "present")
                    + " alpha=" + view.getAlpha()
                    + " attempt=" + (repairAttempts + 1)
                    + " chain[" + describeChain(view) + "] hidden=" + hiddenReason(view));
            if (hiddenReason(view) != null && !needsRepair(d)) {
                log("repair check: cover present but hidden, restoring chain");
                restoreChain(view);
            }
            String topName = d == null ? "null" : topDrawable(d).getClass().getSimpleName();
            if (topName.contains("Animated") || topName.contains("Gif")
                    || topName.contains("Video")) {
                log("repair check ok: dynamic drawable " + topName + ", no refill");
                return;
            }
            // 1.0.7: bmpW cannot prove sharpness (a 600px thumbnail decoded
            // into the 1272 view reports bmpW=1272; 1.0.6 false-negative).
            // Always refill once per track from the exact-shape prefetched
            // cache; Glide coalesces with the host request if still loading.
            if (!needsRepair(d)) {
                log("repair check: forcing HD refill (bmpW cannot prove sharpness)");
            }
            String url = hdArtworkUrl(currentIconUri);
            if (url == null) {
                log("repair skipped: no usable current artwork uri, retry in 1.5s");
                if (++repairAttempts < 4) scheduleCoverRepair(1500, true);
                return;
            }
            repairAttempts++;
            if (glideLoadInto(view, url, mediaId)) {
                log("repair refill started via Glide");
                // Verify shortly after; retry if the dissolve/host
                // overwrote us again. repairedForMediaId is only set in
                // the Glide callback once the bitmap is actually applied.
                // 1.4.2.15: verify AFTER the Glide callback can land
                // (was 1800ms, callback arrived at ~1980ms in the blank-cover
                // log, so verify saw the host bitmap and never rechecked).
                // Also catch alpha/visibility blanking: drawable stayed a
                // 1272 BitmapDrawable while the screen showed no cover.
                for (long verifyDelay : new long[]{800, 3500, 7000, 12000}) {
                    mainHandler.postDelayed(() -> {
                        if (mediaId == null || mediaId.equals(currentMediaId)) {
                            ImageView v = artworkViewRef == null ? null : artworkViewRef.get();
                            String reason = v == null ? null : hiddenReason(v);
                            if (v != null && videoGuardReason(v) != null) {
                                log("repair verify skipped: video guard "
                                        + videoGuardReason(v) + " (motion artwork)");
                            } else if (v != null && reason != null) {
                                log("repair verify: blank/hidden reason=" + reason
                                        + " " + describeDrawable(v.getDrawable())
                                        + " chain[" + describeChain(v) + "], restoring");
                                restoreChain(v);
                                if (needsRepair(v.getDrawable())) {
                                    repairedForMediaId = null;
                                    if (repairAttempts >= 4) repairAttempts = 3;
                                    scheduleCoverRepair(300, true);
                                }
                            }
                        }
                    }, verifyDelay);
                }
            } else {
                log("repair refill failed to start");
                if (repairAttempts < 4) scheduleCoverRepair(1500, true);
            }
        } catch (Throwable e) {
            log("HD cover: repair failed: " + e);
        }
    }

    /** Host Glide load whose result bitmap is set on the artwork view. */
    private boolean glideLoadInto(ImageView view, String url, String mediaId) {
        try {
            ClassLoader loader = context.getHostClassLoader();
            Context app = context.getApplication();
            Class<?> glide = loader.loadClass("com.bumptech.glide.a");
            Object requestManager = glide.getDeclaredMethod("d", Context.class).invoke(null, app);
            Object builder = requestManager.getClass().getDeclaredMethod("j").invoke(requestManager);
            builder = builder.getClass().getDeclaredMethod("H", Object.class).invoke(builder, url);
            Class<?> targetClass = loader.loadClass("i3l");
            int size = 1272;
            final Object[] requestHolder = new Object[1];
            Object target = Proxy.newProxyInstance(loader, new Class<?>[]{targetClass},
                    (proxy, method, args) -> {
                        if ("g".equals(method.getName()) && args != null && args.length == 1
                                && args[0] != null) {
                            try {
                                args[0].getClass().getDeclaredMethod("c", int.class, int.class)
                                        .invoke(args[0], size, size);
                            } catch (Throwable ignored) { }
                            return null;
                        }
                        if ("getRequest".equals(method.getName())) return requestHolder[0];
                        if ("h".equals(method.getName())) {
                            requestHolder[0] = args == null ? null : args[0];
                            return null;
                        }
                        if (args != null && args.length >= 1 && args[0] instanceof Bitmap) {
                            Bitmap bmp = (Bitmap) args[0];
                            mainHandler.post(() -> {
                                if (mediaId != null && !mediaId.equals(currentMediaId)) {
                                    log("repair refill arrived after track change, dropped");
                                    return;
                                }
                                if (videoGuardReason(view) != null) {
                                    log("repair refill dropped: video guard "
                                            + videoGuardReason(view) + " (motion artwork)");
                                    return;
                                }
                                if (view.getWidth() > view.getHeight() * 1.2f) {
                                    log("repair refill dropped: wide MV slot");
                                    return;
                                }
                                Drawable cur = view.getDrawable();
                                if (needsRepair(cur) || bitmapWidth(cur) <= bmp.getWidth()) {
                                    view.setImageBitmap(bmp);
                                    restoreChain(view);
                                    repairedForMediaId = mediaId;
                                    diagRefill = bmp.getWidth() + "x" + bmp.getHeight();
                                    log("HD cover: repaired cover with HD artwork "
                                            + diagRefill);
                                } else {
                                    log("repair refill not needed, current cover already HD");
                                }
                            });
                            return null;
                        }
                        if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                        if ("equals".equals(method.getName())) return proxy == (args == null ? null : args[0]);
                        if ("toString".equals(method.getName())) return "HdCoverRepairTarget";
                        return null;
                    });
            Object executor;
            try {
                executor = loader.loadClass("nj7").getDeclaredField("a").get(null);
            } catch (Throwable e) {
                executor = (java.util.concurrent.Executor) mainHandler::post;
            }
            Method into = null;
            for (Method m : builder.getClass().getDeclaredMethods()) {
                if (m.getName().equals("E") && m.getParameterCount() == 4) { into = m; break; }
            }
            if (into == null) return false;
            into.setAccessible(true);
            into.invoke(builder, target, null, builder, executor);
            return true;
        } catch (Throwable e) {
            log("HD cover: repair Glide load failed: " + e);
            return false;
        }
    }


    /** Extract only the size segment (e.g. 1440x1440cc) from an artwork URL; never log the URL itself. */
    static String urlSizeSegment(String url) {
        if (url == null) return "none";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/(\\d+x\\d+[a-z]{0,3})(?:\\.|/|\\?|$)").matcher(url);
        String found = null;
        while (m.find()) found = m.group(1);
        if (found != null) return found;
        if (url.contains("{w}x{h}")) return "{w}x{h}template";
        return "unknown";
    }

    private void scheduleArtworkDiagSummary(String mediaId) {
        mainHandler.post(() -> {
            if (pendingDiagSummary != null) mainHandler.removeCallbacks(pendingDiagSummary);
            pendingDiagSummary = () -> {
                pendingDiagSummary = null;
                try {
                    if (mediaId != null && mediaId.equals(diagLoggedForMediaId)) return;
                    if (mediaId != null && !mediaId.equals(currentMediaId)) return;
                    diagLoggedForMediaId = mediaId;
                    ImageView view = artworkViewRef == null ? null : artworkViewRef.get();
                    String nativePart;
                    if (view == null) {
                        nativePart = "nativeView=none nativeBitmap=none";
                    } else {
                        Drawable d = topDrawable(view.getDrawable());
                        String bmp = "none";
                        if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                            Bitmap b = ((BitmapDrawable) d).getBitmap();
                            bmp = b.getWidth() + "x" + b.getHeight();
                        }
                        nativePart = "nativeView=" + (artworkViewEntry == null ? "?" : artworkViewEntry)
                                + " " + view.getWidth() + "x" + view.getHeight()
                                + " nativeBitmap=" + bmp;
                    }
                    String standalone = diagStandaloneHooked
                            ? "standaloneRequest=" + (diagStandaloneRequest == null ? "none-seen" : diagStandaloneRequest)
                              + " standaloneBitmap=" + (diagStandaloneBitmap == null ? "none-seen" : diagStandaloneBitmap)
                            : "standalone artwork size unavailable";
                    log("artwork resolution diag: track=" + (currentTitle == null ? "(unknown)" : currentTitle)
                            + " " + nativePart
                            + " lastRequest=" + (diagLastRequest == null ? "none-seen" : diagLastRequest)
                            + " urlSize=" + (diagLastUrlSize == null ? urlSizeSegment(currentIconUri) : diagLastUrlSize)
                            + " iconUrlSize=" + urlSizeSegment(currentIconUri)
                            + " refill=" + (diagRefill == null ? "none" : diagRefill)
                            + " " + standalone);
                } catch (Throwable ignored) { }
            };
            mainHandler.postDelayed(pendingDiagSummary, 1700);
        });
    }

    /**
     * 1.4.2.24: AM++ 1.7.6 standalone (Compose) player artwork entry points,
     * verified in that APK: StandaloneArtworkKt.sizedArtwork(String,int)
     * returns the sized URL, PlayerArtworkState.getBitmap() returns the
     * decoded cover bitmap. Observe-only; absent on older AM++ (log
     * unavailable in the summary). Try several classloaders because the
     * module classes may not live in the host loader.
     */
    private void installStandaloneArtworkDiag(ClassLoader hostLoader) {
        ClassLoader[] loaders = {hostLoader, getClass().getClassLoader(),
                Thread.currentThread().getContextClassLoader(),
                context.getApplication() == null ? null
                        : context.getApplication().getClassLoader()};
        for (ClassLoader loader : loaders) {
            if (loader == null) continue;
            try {
                Class<?> kt = loader.loadClass("dev.amenhancer.module.hook.StandaloneArtworkKt");
                Method sized = kt.getDeclaredMethod("sizedArtwork", String.class, int.class);
                sized.setAccessible(true);
                context.getHooks().observe(sized, new PluginObserver() {
                    @Override public void after(PluginObservation call) {
                        try {
                            Object[] a = call.getArguments();
                            int px = a.length > 1 && a[1] instanceof Number
                                    ? ((Number) a[1]).intValue() : -1;
                            Object r = call.getResult();
                            diagStandaloneRequest = px + "px urlSize="
                                    + (r instanceof String ? urlSizeSegment((String) r) : "unknown");
                        } catch (Throwable ignored) { }
                    }
                });
                Class<?> state = loader.loadClass(
                        "dev.amenhancer.player.contract.PlayerArtworkState");
                Method getBitmap = state.getDeclaredMethod("getBitmap");
                getBitmap.setAccessible(true);
                context.getHooks().observe(getBitmap, new PluginObserver() {
                    @Override public void after(PluginObservation call) {
                        try {
                            Object r = call.getResult();
                            if (r instanceof Bitmap) {
                                Bitmap b = (Bitmap) r;
                                diagStandaloneBitmap = b.getWidth() + "x" + b.getHeight();
                            }
                        } catch (Throwable ignored) { }
                    }
                });
                diagStandaloneHooked = true;
                log("HD cover: standalone artwork diag hooked (sizedArtwork+getBitmap)");
                return;
            } catch (Throwable ignored) { }
        }
        log("HD cover: standalone artwork size unavailable (no standalone player entry)");
    }

    private Method[] resolveBuilder(ClassLoader loader) {
        for (String[] pair : KNOWN_BUILDERS) {
            try {
                Class<?> builderClass = loader.loadClass(pair[0]);
                Class<?> typeClass = loader.loadClass(pair[1]);
                Method build = builderClass.getDeclaredMethod(
                        "k", String.class, typeClass, int.class, int.class);
                if (build.getReturnType() != String.class) continue;
                Method normalize = builderClass.getDeclaredMethod(
                        "b", String.class, boolean.class);
                if (normalize.getReturnType() != String.class) continue;
                builderTypeClass = typeClass;
                build.setAccessible(true);
                normalize.setAccessible(true);
                return new Method[]{build, normalize};
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Scale so the long side is MAX_SIZE, preserving aspect; degenerate sizes become square. */
    static int[] scaledSize(int width, int height) {
        if (width <= 0 || height <= 0) return new int[]{MAX_SIZE, MAX_SIZE};
        double scale = (double) MAX_SIZE / Math.max(width, height);
        return new int[]{
                Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale))};
    }

}
