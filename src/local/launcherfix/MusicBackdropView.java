package local.launcherfix;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import java.lang.ref.WeakReference;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Asynchronous off-UI-thread music backdrop compositor (fix.126):
 * - 21-stop C2 quintic smootherstep cover-to-atmosphere dissolve across 62.5% width (zero Mach-band seam)
 * - Luminous, vibrant color-matched atmosphere with rational soft-knee luma shoulder & ambient bloom
 * - 1-track revision cache for 0ms instant sharp backdrop on reopen (evicted on Home stop/trim)
 * - Silky 520ms cubic-bezier crossfade for both track changes and idle-to-cover transitions
 */
final class MusicBackdropView extends View {
    // Keep the full-resolution popup cover close to its 1024px source width; the old 960px
    // canvas was visibly upscaled on the 816dp TV card. One cached 1280x720 ARGB frame is
    // about 3.5MiB; the existing trim/crossfade cleanup still bounds retained frames.
    private static final int MAX_COMPOSED_W = 1280;
    static final int ATMO_W = 240;
    static final int ATMO_H = 135;
    static final int ATMO_BLUR_RADIUS = 8;
    static final int ATMO_BLUR_PASSES = 2;
    static final int FULL_ATMO_BLUR_RADIUS = 14;
    static final int FULL_ATMO_BLUR_PASSES = 2;
    static final int FULL_ATMO_POST_RADIUS = 7;
    static final int FULL_ATMO_POST_PASSES = 2;
    static final float COVER_FADE_START_FRAC = 0.62f;
    static final float RIGHT_VEIL_START_FRAC = 0.50f;
    static final boolean ATMO_ZERO_DARKENING = true;
    static final float LIGHT_BG_LUMA_THRESHOLD = 168f;
    static final long IDLE_CACHE_EVICT_MS = 12_000L;
    private static final int DISSOLVE_STOPS = 21;

    interface LumaListener {
        void onBackdropLuma(float leftLuma, float rightLuma);
    }

    static boolean isLightBackdropLuma(float luma) {
        return luma >= LIGHT_BG_LUMA_THRESHOLD;
    }

    static float pixelLuma(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private static float sampleGridLuma(Bitmap bmp, int w, int h,
                                        float x0Frac, float x1Frac,
                                        float y0Frac, float y1Frac,
                                        int cols, int rows) {
        double sum = 0.0;
        int count = 0;
        for (int r = 0; r < rows; r++) {
            float yf = rows == 1 ? (y0Frac + y1Frac) * 0.5f : y0Frac + (y1Frac - y0Frac) * (r / (float) (rows - 1));
            int y = Math.max(0, Math.min(h - 1, Math.round(yf * (h - 1))));
            for (int c = 0; c < cols; c++) {
                float xf = cols == 1 ? (x0Frac + x1Frac) * 0.5f : x0Frac + (x1Frac - x0Frac) * (c / (float) (cols - 1));
                int x = Math.max(0, Math.min(w - 1, Math.round(xf * (w - 1))));
                sum += pixelLuma(bmp.getPixel(x, y));
                count++;
            }
        }
        return count > 0 ? (float) (sum / count) : 0f;
    }

    /** Fast, zero-allocation region brightness estimate for instant 0ms ink switching on track change. */
    static void estimateRegionLumas(Bitmap art, boolean atmosphereOnly, float[] outLeftRight) {
        if (outLeftRight == null || outLeftRight.length < 2) return;
        if (art == null || art.isRecycled() || art.getWidth() <= 0 || art.getHeight() <= 0) {
            outLeftRight[0] = 0f;
            outLeftRight[1] = 0f;
            return;
        }
        int w = art.getWidth(), h = art.getHeight();
        float left = sampleGridLuma(art, w, h, 0.04f, 0.56f, 0.54f, 0.96f, 8, 6);
        float right = sampleGridLuma(art, w, h, 0.46f, 0.96f, 0.14f, 0.86f, 8, 8);
        if (atmosphereOnly) {
            float global = (left + right) * 0.5f;
            outLeftRight[0] = left * 0.65f + global * 0.35f;
            outLeftRight[1] = right * 0.65f + global * 0.35f;
        } else {
            outLeftRight[0] = left;
            outLeftRight[1] = right;
        }
    }

    /** Exact perceived luma measurement on the real composed backdrop behind left-bottom HUD & right lyrics. */
    static void measureComposedLumas(Bitmap composed, float[] outLeftRight) {
        if (outLeftRight == null || outLeftRight.length < 2) return;
        if (composed == null || composed.isRecycled() || composed.getWidth() <= 0 || composed.getHeight() <= 0) {
            outLeftRight[0] = 0f;
            outLeftRight[1] = 0f;
            return;
        }
        int w = composed.getWidth(), h = composed.getHeight();
        outLeftRight[0] = sampleGridLuma(composed, w, h, 0.04f, 0.54f, 0.54f, 0.96f, 8, 6);
        outLeftRight[1] = sampleGridLuma(composed, w, h, 0.60f, 0.96f, 0.14f, 0.86f, 8, 8);
    }

    private static final int[] DISSOLVE_COLORS = new int[DISSOLVE_STOPS];
    private static final float[] DISSOLVE_POSITIONS = new float[DISSOLVE_STOPS];
    private static final class InterpHolder {
        static final Interpolator SILKY_CROSSFADE = new PathInterpolator(0.33f, 0f, 0.20f, 1f);
    }

    static {
        for (int i = 0; i < DISSOLVE_STOPS; i++) {
            float t = i / (float) (DISSOLVE_STOPS - 1);
            // Quintic smootherstep: zero 1st and 2nd derivatives at both t=0 and t=1 (eliminates Mach bands)
            float s = t * t * t * (t * (t * 6f - 15f) + 10f);
            float alphaFrac = Math.max(0f, 1f - s);
            int a = Math.max(0, Math.min(255, Math.round(255f * alphaFrac)));
            DISSOLVE_COLORS[i] = (a << 24) | 0x00ffffff;
            DISSOLVE_POSITIONS[i] = t;
        }
        DISSOLVE_COLORS[0] = 0xffffffff;
        DISSOLVE_COLORS[DISSOLVE_STOPS - 1] = 0x00ffffff;
    }

    private static volatile Handler sMain;
    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            try {
                Looper l = Looper.getMainLooper();
                if (l != null) {
                    h = new Handler(l);
                    sMain = h;
                }
            } catch (Throwable ignored) {
                return null;
            }
        }
        return h;
    }

    private static final ThreadPoolExecutor WORKER = createWorker();
    private static ThreadPoolExecutor createWorker() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread t = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "music-backdrop");
                t.setDaemon(true);
                return t;
            });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static boolean workerAllowsCoreTimeout() {
        return WORKER.allowsCoreThreadTimeOut();
    }

    // Worker-thread-only reusable scratch buffers (240x135), lazily allocated & released on trimMemory.
    private static volatile int[] sWorkerPx;
    private static volatile int[] sWorkerTmp;

    // UI-thread 1-track full-resolution composed backdrop cache (evicted on Home stop/trim)
    private static WeakReference<MusicBackdropView> sActiveView = new WeakReference<>(null);
    private static String sCachedRevision = "";
    private static Bitmap sCachedComposed;
    private static WallpaperTheme.Tone sCachedTone;
    private static float sCachedLeftLuma;
    private static float sCachedRightLuma;
    private static final Runnable IDLE_EVICT_TASK = MusicBackdropView::evictIfNoActiveView;

    static void cancelIdleCacheEviction() {
        Handler mh = mainHandler();
        if (mh != null) {
            try { mh.removeCallbacks(IDLE_EVICT_TASK); } catch (Throwable ignored) {}
        }
    }

    static void scheduleIdleCacheEviction() {
        Handler mh = mainHandler();
        if (mh != null) {
            try {
                mh.removeCallbacks(IDLE_EVICT_TASK);
                mh.postDelayed(IDLE_EVICT_TASK, IDLE_CACHE_EVICT_MS);
            } catch (Throwable ignored) {}
        }
    }

    static void evictIfNoActiveView() {
        MusicBackdropView active = sActiveView.get();
        if (active != null && !active.released) return;
        trimMemory(20);
        MemoryTrimmer.flushGpuCaches(MemoryTrimmer.SAFE_ACTIVE_GPU_TRIM_LEVEL);
    }

    static boolean hasCachedBackdrop(String revision) {
        return revision != null && !revision.isEmpty()
            && revision.equals(sCachedRevision)
            && sCachedComposed != null && !sCachedComposed.isRecycled();
    }

    static WallpaperTheme.Tone cachedToneFor(String revision) {
        if (revision == null || revision.isEmpty()) return null;
        if (hasCachedBackdrop(revision) || hasCachedBackdrop(revision + "|atmo")) {
            return sCachedTone;
        }
        return null;
    }

    private static boolean isHeldByActiveView(Bitmap bmp) {
        if (bmp == null) return false;
        MusicBackdropView v = sActiveView.get();
        return v != null && (bmp == v.composed || bmp == v.previousComposed || bmp == v.deferredComposed);
    }

    private static void recycleIfUnused(Bitmap bmp) {
        if (bmp != null && bmp != sCachedComposed && !isHeldByActiveView(bmp) && !bmp.isRecycled()) {
            bmp.recycle();
        }
    }

    private static void putCacheMain(String revision, Bitmap built, WallpaperTheme.Tone tone) {
        putCacheMain(revision, built, tone, 0f, 0f);
    }

    private static void putCacheMain(String revision, Bitmap built, WallpaperTheme.Tone tone,
                                     float leftLuma, float rightLuma) {
        if (revision == null || revision.isEmpty() || built == null || built.isRecycled()) return;
        Bitmap old = sCachedComposed;
        sCachedRevision = revision;
        sCachedComposed = built;
        sCachedTone = tone;
        sCachedLeftLuma = leftLuma;
        sCachedRightLuma = rightLuma;
        if (old != null && old != built) {
            recycleIfUnused(old);
        }
    }

    private static void evictCacheMain() {
        Bitmap old = sCachedComposed;
        sCachedRevision = "";
        sCachedComposed = null;
        sCachedTone = null;
        sCachedLeftLuma = 0f;
        sCachedRightLuma = 0f;
        if (old != null) {
            recycleIfUnused(old);
        }
    }

    public static void trimMemory(int level) {
        if (level >= 20 || level == 10 || level == 15) {
            sWorkerPx = null;
            sWorkerTmp = null;
            RustBlur.trim();
            if (Looper.myLooper() == Looper.getMainLooper()) {
                evictCacheMain();
            } else {
                Handler mh = mainHandler();
                if (mh != null) {
                    mh.post(MusicBackdropView::evictCacheMain);
                } else {
                    sCachedRevision = "";
                    sCachedComposed = null;
                    sCachedTone = null;
                    sCachedLeftLuma = 0f;
                    sCachedRightLuma = 0f;
                }
            }
        }
    }

    static int[] dissolveColors() {
        return DISSOLVE_COLORS.clone();
    }

    private final float dp;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fadePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint emblemPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path emblemPath = new Path();
    private final Rect srcRect = new Rect(), dstRect = new Rect();
    private final AtomicInteger requestSeq = new AtomicInteger();

    private WallpaperTheme.Tone tone;
    private LumaListener lumaListener;
    private float composedLeftLuma, composedRightLuma;
    private float deferredLeftLuma, deferredRightLuma;
    private boolean atmosphereOnly;
    private String sourceRevision = "";
    private boolean sourceFullRes;
    private Bitmap sourceArt;
    private int sourceGen = -1;
    private int sourceW = -1, sourceH = -1;
    private Bitmap composed;
    private int composedGen = -1;
    private String composedRevision = "";
    private boolean composedFullRes;
    private boolean composedAtmosphereOnly;
    private Bitmap previousComposed;
    private Bitmap deferredComposed;
    private String deferredRevision = "";
    private boolean deferredFullRes;
    private boolean deferredAnimate;
    private int composedW, composedH;
    private int pendingTargetW, pendingTargetH, pendingGen = -1;
    private boolean pendingAtmosphereOnly;
    private boolean animateNextChange;
    private boolean entranceActive;
    private boolean hasDrawnIdle;
    private boolean fadingFromIdle;
    private boolean released;
    private ValueAnimator crossfadeAnimator;
    private float crossfadeAlpha = 1f;

    // Cached shaders for zero-allocation drawIdleGlass
    private int cachedIdleW = -1, cachedIdleH = -1;
    private WallpaperTheme.Tone cachedIdleTone;
    private LinearGradient cachedIdleLinear;
    private RadialGradient cachedIdleRadial;
    private LinearGradient cachedIdleSheen;

    MusicBackdropView(Context context, float dp, WallpaperTheme.Tone initialTone) {
        super(context);
        this.dp = dp;
        this.tone = initialTone;
        cancelIdleCacheEviction();
        sActiveView = new WeakReference<>(this);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setLumaListener(LumaListener listener) {
        this.lumaListener = listener;
    }

    private void notifyLuma(float leftLuma, float rightLuma) {
        composedLeftLuma = leftLuma;
        composedRightLuma = rightLuma;
        LumaListener listener = lumaListener;
        if (listener != null) {
            listener.onBackdropLuma(leftLuma, rightLuma);
        }
    }

    void setEntranceActive(boolean active) {
        if (entranceActive == active) return;
        entranceActive = active;
        if (!active && deferredComposed != null && !released) {
            Bitmap ready = deferredComposed;
            String rev = deferredRevision;
            boolean full = deferredFullRes;
            boolean anim = deferredAnimate;
            float leftL = deferredLeftLuma;
            float rightL = deferredRightLuma;
            deferredComposed = null;
            deferredRevision = "";
            deferredFullRes = false;
            deferredAnimate = false;
            composedRevision = rev;
            composedFullRes = full;
            commitComposed(ready, anim);
            notifyLuma(leftL, rightL);
            if (full && !rev.isEmpty()) {
                putCacheMain(rev, ready, tone, leftL, rightL);
            }
        }
    }

    void setArtwork(Bitmap art, WallpaperTheme.Tone fallbackTone) {
        setArtwork("", art, fallbackTone, ValueAnimator.areAnimatorsEnabled(), true);
    }

    void setArtwork(Bitmap art, WallpaperTheme.Tone fallbackTone, boolean allowCrossfade) {
        setArtwork("", art, fallbackTone, allowCrossfade, true);
    }

    private static String cacheKeyFor(String revision, boolean atmoOnly) {
        if (revision == null || revision.isEmpty()) return "";
        return atmoOnly ? (revision + "|atmo") : revision;
    }

    void setAtmosphereOnly(boolean enabled, boolean allowCrossfade) {
        if (atmosphereOnly == enabled) return;
        atmosphereOnly = enabled;
        if (released || sourceArt == null || sourceArt.isRecycled()) return;
        String key = cacheKeyFor(sourceRevision, enabled);
        if (!key.isEmpty() && hasCachedBackdrop(key)) {
            Bitmap cached = sCachedComposed;
            float cachedL = sCachedLeftLuma;
            float cachedR = sCachedRightLuma;
            requestSeq.incrementAndGet();
            pendingGen = -1;
            recycleDeferred();
            composedRevision = key;
            composedFullRes = true;
            composedAtmosphereOnly = enabled;
            composedGen = sourceGen;
            commitComposed(cached, allowCrossfade && composed != null);
            notifyLuma(cachedL, cachedR);
            return;
        }
        animateNextChange = allowCrossfade && composed != null && getWidth() > 0 && getHeight() > 0;
        scheduleComposeIfReady();
    }

    void setArtwork(String revision, Bitmap art, WallpaperTheme.Tone fallbackTone,
                    boolean allowCrossfade, boolean fullRes) {
        String safeRev = revision == null ? "" : revision;
        String cacheKey = cacheKeyFor(safeRev, atmosphereOnly);
        if (fallbackTone != null) tone = fallbackTone;

        // Instant 0ms hit if we already cached the sharp full-resolution backdrop for this exact track revision!
        if (!cacheKey.isEmpty() && hasCachedBackdrop(cacheKey)) {
            Bitmap cached = sCachedComposed;
            WallpaperTheme.Tone cachedT = sCachedTone;
            float cachedL = sCachedLeftLuma;
            float cachedR = sCachedRightLuma;
            if (cachedT != null) tone = cachedT;
            requestSeq.incrementAndGet();
            pendingGen = -1;
            recycleDeferred();
            boolean sameFullSource = safeRev.equals(sourceRevision) && sourceFullRes
                && sourceArt != null && !sourceArt.isRecycled();
            if (!sameFullSource || fullRes) {
                sourceRevision = safeRev;
                sourceFullRes = fullRes;
                if (art != null && !art.isRecycled()) {
                    sourceArt = art;
                    sourceGen = art.getGenerationId();
                    sourceW = art.getWidth();
                    sourceH = art.getHeight();
                } else if (!sameFullSource) {
                    sourceArt = null;
                    sourceGen = -1;
                    sourceW = sourceH = -1;
                }
            }
            if (composed != cached) {
                boolean shouldFade = allowCrossfade && (composed != null || hasDrawnIdle);
                if (entranceActive && composed != null && !composed.isRecycled()) {
                    deferredComposed = cached;
                    deferredRevision = cacheKey;
                    deferredFullRes = true;
                    deferredAnimate = shouldFade;
                    deferredLeftLuma = cachedL;
                    deferredRightLuma = cachedR;
                } else {
                    composedRevision = cacheKey;
                    composedFullRes = true;
                    composedAtmosphereOnly = atmosphereOnly;
                    composedGen = sourceGen;
                    commitComposed(cached, shouldFade);
                    notifyLuma(cachedL, cachedR);
                }
            } else {
                notifyLuma(cachedL, cachedR);
            }
            return;
        }

        Bitmap validArt = art != null && !art.isRecycled() ? art : null;
        int nextGen = validArt != null ? validArt.getGenerationId() : -1;
        int nextW = validArt != null ? validArt.getWidth() : -1;
        int nextH = validArt != null ? validArt.getHeight() : -1;
        if (validArt == sourceArt && nextGen == sourceGen && nextW == sourceW && nextH == sourceH
                && safeRev.equals(sourceRevision) && fullRes == sourceFullRes
                && composedAtmosphereOnly == atmosphereOnly) {
            return;
        }
        // Never downgrade an already-displayed sharp backdrop to a low-res pill thumbnail of the same track
        if (!cacheKey.isEmpty() && cacheKey.equals(composedRevision) && composedFullRes && !fullRes
                && composed != null && !composed.isRecycled()) {
            return;
        }

        boolean hadDisplayedVisual = (composed != null && !composed.isRecycled()) || hasDrawnIdle;
        sourceRevision = safeRev;
        sourceFullRes = fullRes;
        sourceArt = validArt;
        sourceGen = nextGen;
        sourceW = nextW;
        sourceH = nextH;

        if (validArt == null) {
            requestSeq.incrementAndGet();
            pendingGen = -1;
            recycleDeferred();
            cancelCrossfade();
            if (composed != null) {
                Bitmap old = composed;
                composed = null;
                composedGen = -1;
                composedRevision = "";
                composedFullRes = false;
                composedW = composedH = 0;
                recycleIfUnused(old);
            }
            notifyLuma(0f, 0f);
            invalidate();
            return;
        }

        animateNextChange = allowCrossfade && hadDisplayedVisual && getWidth() > 0 && getHeight() > 0;
        scheduleComposeIfReady();
        if (composed == null) {
            invalidate();
        }
    }

    private void recycleDeferred() {
        if (deferredComposed != null) {
            Bitmap old = deferredComposed;
            deferredComposed = null;
            recycleIfUnused(old);
        }
        deferredRevision = "";
        deferredFullRes = false;
        deferredAnimate = false;
    }

    private void cancelCrossfade() {
        ValueAnimator oldAnim = crossfadeAnimator;
        crossfadeAnimator = null;
        if (oldAnim != null) {
            oldAnim.cancel();
        }
        crossfadeAlpha = 1f;
        fadingFromIdle = false;
        if (previousComposed != null) {
            Bitmap old = previousComposed;
            previousComposed = null;
            recycleIfUnused(old);
        }
    }

    private void startCrossfade(long durationMs) {
        ValueAnimator oldAnim = crossfadeAnimator;
        crossfadeAlpha = 0f;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(InterpHolder.SILKY_CROSSFADE);
        anim.addUpdateListener(a -> {
            if (crossfadeAnimator == a) {
                crossfadeAlpha = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (crossfadeAnimator == animation) {
                    crossfadeAnimator = null;
                    crossfadeAlpha = 1f;
                    fadingFromIdle = false;
                    if (previousComposed != null) {
                        Bitmap old = previousComposed;
                        previousComposed = null;
                        recycleIfUnused(old);
                    }
                    invalidate();
                }
            }
        });
        crossfadeAnimator = anim;
        if (oldAnim != null) oldAnim.cancel();
        anim.start();
    }

    void release() {
        released = true;
        lumaListener = null;
        entranceActive = false;
        hasDrawnIdle = false;
        requestSeq.incrementAndGet();
        pendingGen = -1;
        recycleDeferred();
        cancelCrossfade();
        sourceArt = null;
        sourceRevision = "";
        sourceFullRes = false;
        sourceGen = -1;
        sourceW = sourceH = -1;
        if (composed != null) {
            Bitmap old = composed;
            composed = null;
            recycleIfUnused(old);
        }
        composedGen = -1;
        composedRevision = "";
        composedFullRes = false;
        composedW = composedH = 0;
        if (sActiveView.get() == this) {
            sActiveView = new WeakReference<>(null);
        }
        scheduleIdleCacheEviction();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        released = false;
        cancelIdleCacheEviction();
        sActiveView = new WeakReference<>(this);
        scheduleComposeIfReady();
    }

    @Override
    protected void onDetachedFromWindow() {
        requestSeq.incrementAndGet();
        pendingGen = -1;
        entranceActive = false;
        hasDrawnIdle = false;
        recycleDeferred();
        cancelCrossfade();
        super.onDetachedFromWindow();
        if (composed != null) {
            Bitmap old = composed;
            composed = null;
            composedGen = -1;
            composedRevision = "";
            composedFullRes = false;
            composedW = composedH = 0;
            recycleIfUnused(old);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recycleDeferred();
        cancelCrossfade();
        scheduleComposeIfReady();
    }

    private void scheduleComposeIfReady() {
        if (released || sourceArt == null || sourceArt.isRecycled()) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            w = Math.round(816f * dp);
            h = Math.round(458f * dp);
        }
        final int targetW = Math.max(4, Math.min(w, MAX_COMPOSED_W));
        final int targetH = Math.max(4, Math.round((float) h * targetW / Math.max(1, w)));
        final Bitmap art = sourceArt;
        final int artGen = sourceGen;
        final boolean atmoOnly = atmosphereOnly;
        final String rev = cacheKeyFor(sourceRevision, atmoOnly);
        final boolean fullRes = sourceFullRes;
        if (composed != null && !composed.isRecycled() && composedGen == artGen
                && composedAtmosphereOnly == atmoOnly
                && composedW == targetW && composedH == targetH && deferredComposed == null) {
            return;
        }
        if (pendingGen == artGen && pendingAtmosphereOnly == atmoOnly
                && pendingTargetW == targetW && pendingTargetH == targetH) {
            return;
        }
        pendingGen = artGen;
        pendingAtmosphereOnly = atmoOnly;
        pendingTargetW = targetW;
        pendingTargetH = targetH;
        final boolean shouldCrossfade = animateNextChange;
        animateNextChange = false;
        final int seq = requestSeq.incrementAndGet();

        WORKER.execute(() -> {
            if (seq != requestSeq.get() || art.isRecycled()) return;
            final Bitmap built = atmoOnly
                ? buildAtmosphereComposedOffThread(art, targetW, targetH, seq, requestSeq)
                : buildComposedOffThread(art, targetW, targetH, seq, requestSeq);
            if (built == null) return;
            final float[] lumas = new float[2];
            measureComposedLumas(built, lumas);
            final float leftLuma = lumas[0];
            final float rightLuma = lumas[1];
            Handler mh = mainHandler();
            if (mh == null) {
                if (!built.isRecycled()) built.recycle();
                return;
            }
            mh.post(() -> {
                if (released || seq != requestSeq.get()) {
                    if (!built.isRecycled()) built.recycle();
                    return;
                }
                pendingGen = -1;
                if (entranceActive && composed != null && !composed.isRecycled()) {
                    recycleDeferred();
                    deferredComposed = built;
                    deferredRevision = rev;
                    deferredFullRes = fullRes;
                    deferredLeftLuma = leftLuma;
                    deferredRightLuma = rightLuma;
                    composedGen = artGen;
                    composedAtmosphereOnly = atmoOnly;
                    deferredAnimate = true;
                    return;
                }
                composedGen = artGen;
                composedRevision = rev;
                composedFullRes = fullRes;
                composedAtmosphereOnly = atmoOnly;
                boolean fadeFromShownIdle = composed == null && hasDrawnIdle && !entranceActive;
                commitComposed(built, shouldCrossfade || fadeFromShownIdle);
                notifyLuma(leftLuma, rightLuma);
                if (fullRes && !rev.isEmpty()) {
                    putCacheMain(rev, built, tone, leftLuma, rightLuma);
                }
            });
        });
    }

    private void commitComposed(Bitmap built, boolean allowCrossfade) {
        if (built == null || built.isRecycled()) return;
        int targetW = built.getWidth();
        int targetH = built.getHeight();
        boolean canAnim = allowCrossfade && ValueAnimator.areAnimatorsEnabled();
        if (canAnim && composed != null && !composed.isRecycled()
                && composed.getWidth() == targetW && composed.getHeight() == targetH) {
            if (previousComposed != null && previousComposed != composed) {
                Bitmap oldPrev = previousComposed;
                previousComposed = null;
                recycleIfUnused(oldPrev);
            }
            fadingFromIdle = false;
            previousComposed = composed;
            composed = built;
            composedW = targetW;
            composedH = targetH;
            hasDrawnIdle = false;
            startCrossfade(520L);
        } else if (canAnim && composed == null && hasDrawnIdle) {
            if (previousComposed != null) {
                Bitmap oldPrev = previousComposed;
                previousComposed = null;
                recycleIfUnused(oldPrev);
            }
            fadingFromIdle = true;
            composed = built;
            composedW = targetW;
            composedH = targetH;
            hasDrawnIdle = false;
            startCrossfade(440L);
        } else {
            cancelCrossfade();
            if (composed != null && composed != built) {
                Bitmap old = composed;
                composed = null;
                recycleIfUnused(old);
            }
            composed = built;
            composedW = targetW;
            composedH = targetH;
            hasDrawnIdle = false;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if ((sourceArt == null || sourceArt.isRecycled()) && (composed == null || composed.isRecycled())) {
            if (crossfadeAnimator != null || previousComposed != null || fadingFromIdle) {
                post(() -> {
                    if ((sourceArt == null || sourceArt.isRecycled()) && (composed == null || composed.isRecycled())) {
                        cancelCrossfade();
                    }
                });
            }
            hasDrawnIdle = true;
            drawIdleGlass(canvas, w, h);
            return;
        }
        if (composed != null && !composed.isRecycled()) {
            dstRect.set(0, 0, w, h);
            if (previousComposed != null && !previousComposed.isRecycled() && crossfadeAlpha < 0.999f) {
                srcRect.set(0, 0, previousComposed.getWidth(), previousComposed.getHeight());
                canvas.drawBitmap(previousComposed, srcRect, dstRect, bitmapPaint);
                srcRect.set(0, 0, composed.getWidth(), composed.getHeight());
                fadePaint.setAlpha(Math.max(0, Math.min(255, Math.round(255f * crossfadeAlpha))));
                canvas.drawBitmap(composed, srcRect, dstRect, fadePaint);
            } else if (fadingFromIdle && crossfadeAlpha < 0.999f) {
                drawIdleGlass(canvas, w, h);
                srcRect.set(0, 0, composed.getWidth(), composed.getHeight());
                fadePaint.setAlpha(Math.max(0, Math.min(255, Math.round(255f * crossfadeAlpha))));
                canvas.drawBitmap(composed, srcRect, dstRect, fadePaint);
            } else {
                srcRect.set(0, 0, composed.getWidth(), composed.getHeight());
                canvas.drawBitmap(composed, srcRect, dstRect, bitmapPaint);
            }
        } else {
            hasDrawnIdle = true;
            drawIdleGlass(canvas, w, h);
        }
    }

    static Bitmap buildComposedOffThread(Bitmap sourceArt, int w, int h, int seq, AtomicInteger activeSeq) {
        if (sourceArt == null || sourceArt.isRecycled() || w < 4 || h < 4) return null;
        Bitmap result = null;
        try {
            result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas out = new Canvas(result);
            Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            Paint dstInPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            dstInPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));

            Bitmap atmosphere = buildAtmosphereOffThread(sourceArt, null, dstInPaint);
            if (atmosphere == null) {
                result.recycle();
                return null;
            }
            try {
                out.drawBitmap(atmosphere,
                    new Rect(0, 0, atmosphere.getWidth(), atmosphere.getHeight()),
                    new Rect(0, 0, w, h), bmpPaint);
            } finally {
                atmosphere.recycle();
            }

            if (activeSeq != null && seq != activeSeq.get()) {
                result.recycle();
                return null;
            }

            // 1. Wide 61.5% cover canvas with 21-stop C2 quintic smootherstep dissolve:
            //    Draw opaque sharp left [0..splitX) directly onto result (zero intermediate Bitmap),
            //    and allocate only the narrow [splitX..artRight) dissolve strip (saves 62% temp RAM).
            int artRight = Math.max(1, Math.round(w * 0.615f));
            int aw = sourceArt.getWidth(), ah = sourceArt.getHeight();
            if (aw < 1 || ah < 1 || sourceArt.isRecycled()) {
                result.recycle();
                return null;
            }
            float scale = Math.max((float) artRight / aw, (float) h / ah);
            float dx = (artRight - aw * scale) * 0.5f;
            float dy = (h - ah * scale) * 0.38f;
            Matrix artMatrix = new Matrix();
            artMatrix.postScale(scale, scale);
            artMatrix.postTranslate(dx, dy);

            int splitX = computeDissolveSplitX(artRight);
            if (splitX > 0) {
                out.save();
                out.clipRect(0, 0, splitX, h);
                out.drawBitmap(sourceArt, artMatrix, bmpPaint);
                out.restore();
            }

            int stripW = Math.max(1, artRight - splitX);
            Bitmap dissolveStrip = Bitmap.createBitmap(stripW, h, Bitmap.Config.ARGB_8888);
            try {
                Canvas stripCanvas = new Canvas(dissolveStrip);
                stripCanvas.translate(-splitX, 0f);
                stripCanvas.drawBitmap(sourceArt, artMatrix, bmpPaint);

                float fadeStart = artRight * COVER_FADE_START_FRAC;
                dstInPaint.setShader(new LinearGradient(fadeStart, 0f, artRight, 0f,
                    DISSOLVE_COLORS, DISSOLVE_POSITIONS, Shader.TileMode.CLAMP));
                stripCanvas.drawRect(splitX, 0f, artRight, h, dstInPaint);
                dstInPaint.setShader(null);

                out.drawBitmap(dissolveStrip, splitX, 0f, bmpPaint);
            } finally {
                dissolveStrip.recycle();
            }

            // 2. Subtle top crystal whisper only (zero darkening veil or bottom dark scrim on the blur)
            shaderPaint.setShader(new LinearGradient(0f, 0f, 0f, h * 0.10f,
                new int[]{0x0affffff, 0x00ffffff},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            out.drawRect(0f, 0f, w, h * 0.10f, shaderPaint);
            shaderPaint.setShader(null);
            return result;
        } catch (RuntimeException | OutOfMemoryError error) {
            if (result != null && !result.isRecycled()) result.recycle();
            return null;
        }
    }

    /** Full-card seamless smoked atmosphere backdrop (for Vinyl stage mode). */
    static Bitmap buildAtmosphereComposedOffThread(Bitmap sourceArt, int w, int h, int seq, AtomicInteger activeSeq) {
        if (sourceArt == null || sourceArt.isRecycled() || w < 4 || h < 4) return null;
        Bitmap result = null;
        try {
            result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas out = new Canvas(result);
            Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

            Bitmap atmosphere = buildFullAtmosphereOffThread(sourceArt, null);
            if (atmosphere == null) {
                result.recycle();
                return null;
            }
            try {
                out.drawBitmap(atmosphere,
                    new Rect(0, 0, atmosphere.getWidth(), atmosphere.getHeight()),
                    new Rect(0, 0, w, h), bmpPaint);
            } finally {
                atmosphere.recycle();
            }

            if (activeSeq != null && seq != activeSeq.get()) {
                result.recycle();
                return null;
            }

            // Subtle top crystal whisper only (zero darkening veil or bottom dark scrim on the blur)
            shaderPaint.setShader(new LinearGradient(0f, 0f, 0f, h * 0.10f,
                new int[]{0x0affffff, 0x00ffffff},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            out.drawRect(0f, 0f, w, h * 0.10f, shaderPaint);
            shaderPaint.setShader(null);
            return result;
        } catch (RuntimeException | OutOfMemoryError error) {
            if (result != null && !result.isRecycled()) result.recycle();
            return null;
        }
    }

    static int computeDissolveSplitX(int artRight) {
        if (artRight <= 1) return 0;
        return Math.max(0, Math.min(artRight - 1, (int) Math.floor(artRight * COVER_FADE_START_FRAC)));
    }

    private static Bitmap buildFullAtmosphereOffThread(Bitmap art, float[] outDomHsv) {
        if (art == null || art.isRecycled()) return null;
        Bitmap small = null;
        boolean returned = false;
        try {
            int aw = art.getWidth(), ah = art.getHeight();
            if (aw < 1 || ah < 1) return null;
            small = Bitmap.createBitmap(ATMO_W, ATMO_H, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(small);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            c.drawBitmap(art, new Rect(0, 0, aw, ah), new Rect(0, 0, ATMO_W, ATMO_H), p);
            // Zero-copy fused dual-stage ARM NEON SIMD blur in libliquid_blur.so (0 Java int[] arrays!)
            if (outDomHsv != null || !RustBlur.tryBlurBackdrop(
                    small, FULL_ATMO_BLUR_RADIUS, FULL_ATMO_BLUR_PASSES, FULL_ATMO_POST_RADIUS, FULL_ATMO_POST_PASSES)) {
                boxBlurAndToneMapWorker(small, FULL_ATMO_BLUR_RADIUS, FULL_ATMO_BLUR_PASSES, outDomHsv);
                boxBlurOnlyWorker(small, FULL_ATMO_POST_RADIUS, FULL_ATMO_POST_PASSES);
            }
            returned = true;
            return small;
        } finally {
            if (!returned && small != null && !small.isRecycled()) {
                small.recycle();
            }
        }
    }

    private static void boxBlurOnlyWorker(Bitmap small, int radius, int passes) {
        int w = small.getWidth(), h = small.getHeight();
        int len = w * h;
        if (w < 3 || h < 3 || radius < 1) return;
        int[] px, tmp;
        if (len == ATMO_W * ATMO_H && Thread.currentThread().getName().equals("music-backdrop")) {
            px = sWorkerPx; if (px == null) { px = new int[len]; sWorkerPx = px; }
            tmp = sWorkerTmp; if (tmp == null) { tmp = new int[len]; sWorkerTmp = tmp; }
        } else {
            px = new int[len];
            tmp = new int[len];
        }
        small.getPixels(px, 0, w, 0, 0, w, h);
        runSeparableBoxBlur(px, tmp, w, h, radius, passes);
        small.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static Bitmap buildAtmosphereOffThread(Bitmap art, float[] outDomHsv, Paint dstInPaint) {
        if (art == null || art.isRecycled()) return null;
        Bitmap small = null;
        boolean returned = false;
        try {
            small = Bitmap.createBitmap(ATMO_W, ATMO_H, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(small);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            int aw = art.getWidth(), ah = art.getHeight();
            if (aw < 1 || ah < 1) return null;
            c.drawBitmap(art, new Rect(0, 0, aw, ah), new Rect(0, 0, ATMO_W, ATMO_H), p);

            Bitmap rightSample = Bitmap.createBitmap(ATMO_W, ATMO_H, Bitmap.Config.ARGB_8888);
            try {
                Canvas rc = new Canvas(rightSample);
                int srcLeft = Math.max(0, Math.round(aw * 0.38f));
                rc.drawBitmap(art, new Rect(srcLeft, 0, aw, ah), new Rect(0, 0, ATMO_W, ATMO_H), p);
                dstInPaint.setShader(new LinearGradient(ATMO_W * 0.22f, 0f, ATMO_W * 0.78f, 0f,
                    new int[]{0x00ffffff, 0x38ffffff, 0x88ffffff, 0xd0ffffff, 0xf0ffffff},
                    new float[]{0f, 0.25f, 0.52f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                rc.drawRect(0f, 0f, ATMO_W, ATMO_H, dstInPaint);
                dstInPaint.setShader(null);
                c.drawBitmap(rightSample, 0f, 0f, p);
            } finally {
                dstInPaint.setShader(null);
                rightSample.recycle();
            }

            // Zero-copy ARM NEON SIMD blur in libliquid_blur.so (0 Java int[] arrays!)
            if (outDomHsv != null || !RustBlur.tryBlurBackdrop(small, ATMO_BLUR_RADIUS, ATMO_BLUR_PASSES, 0, 0)) {
                boxBlurAndToneMapWorker(small, ATMO_BLUR_RADIUS, ATMO_BLUR_PASSES, outDomHsv);
            }
            returned = true;
            return small;
        } finally {
            if (!returned && small != null && !small.isRecycled()) {
                small.recycle();
            }
        }
    }

    /** Runs strictly on WORKER (or isolated test with local buffers): zero per-call heap allocations. */
    static void boxBlurAndToneMapWorker(Bitmap small, int radius, int passes, float[] outDomHsv) {
        int w = small.getWidth(), h = small.getHeight();
        int len = w * h;
        int[] px, tmp;
        if (len == ATMO_W * ATMO_H && Thread.currentThread().getName().equals("music-backdrop")) {
            px = sWorkerPx;
            if (px == null) { px = new int[len]; sWorkerPx = px; }
            tmp = sWorkerTmp;
            if (tmp == null) { tmp = new int[len]; sWorkerTmp = tmp; }
        } else {
            px = new int[len];
            tmp = new int[len];
        }

        small.getPixels(px, 0, w, 0, 0, w, h);
        if (w >= 3 && h >= 3 && radius >= 1) {
            runSeparableBoxBlur(px, tmp, w, h, radius, passes);
        }

        if (outDomHsv != null) {
            toneMapPixelsFast(px, outDomHsv);
        }
        small.setPixels(px, 0, w, 0, 0, w, h);
    }

    static void javaReferenceBlurForTest(Bitmap bmp, int r1, int p1, int r2, int p2) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        runSeparableBoxBlur(px, tmp, w, h, r1, p1);
        if (r2 > 0 && p2 > 0) {
            runSeparableBoxBlur(px, tmp, w, h, r2, p2);
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    static void boxBlurAndToneMapWorkerJavaForBench(Bitmap bmp, int r1, int p1, int r2, int p2, float[] outHsv) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        runSeparableBoxBlur(px, tmp, w, h, r1, p1);
        toneMapPixelsFast(px, outHsv);
        bmp.setPixels(px, 0, w, 0, 0, w, h);
        if (r2 > 0 && p2 > 0) {
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            runSeparableBoxBlur(px, tmp, w, h, r2, p2);
            bmp.setPixels(px, 0, w, 0, 0, w, h);
        }
    }

    private static void runSeparableBoxBlur(int[] px, int[] tmp, int w, int h, int radius, int passes) {
        int div = radius * 2 + 1;
        for (int pass = 0; pass < passes; pass++) {
            for (int y = 0; y < h; y++) {
                int row = y * w, rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = px[row + Math.max(0, Math.min(w - 1, i))];
                    rSum += (c >> 16) & 255; gSum += (c >> 8) & 255; bSum += c & 255;
                }
                for (int x = 0; x < w; x++) {
                    tmp[row + x] = 0xff000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                    int outIdx = Math.max(0, x - radius);
                    int inIdx = Math.min(w - 1, x + radius + 1);
                    int cOut = px[row + outIdx], cIn = px[row + inIdx];
                    rSum += ((cIn >> 16) & 255) - ((cOut >> 16) & 255);
                    gSum += ((cIn >> 8) & 255) - ((cOut >> 8) & 255);
                    bSum += (cIn & 255) - (cOut & 255);
                }
            }
            for (int x = 0; x < w; x++) {
                int rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = tmp[Math.max(0, Math.min(h - 1, i)) * w + x];
                    rSum += (c >> 16) & 255; gSum += (c >> 8) & 255; bSum += c & 255;
                }
                for (int y = 0; y < h; y++) {
                    px[y * w + x] = 0xff000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                    int outIdx = Math.max(0, y - radius);
                    int inIdx = Math.min(h - 1, y + radius + 1);
                    int cOut = tmp[outIdx * w + x], cIn = tmp[inIdx * w + x];
                    rSum += ((cIn >> 16) & 255) - ((cOut >> 16) & 255);
                    gSum += ((cIn >> 8) & 255) - ((cOut >> 8) & 255);
                    bSum += (cIn & 255) - (cOut & 255);
                }
            }
        }
    }

    static void toneMapPixelsFast(int[] px, float[] outDomHsv) {
        // Zero darkening: preserve 100% original blurred pixel brightness and colors; only sample dominant hue/saturation.
        if (outDomHsv == null || outDomHsv.length < 2) return;
        int n = px.length;
        double sumCos = 0, sumSin = 0, sumS = 0, weightSum = 0;
        final float inv255 = 1f / 255f;

        for (int i = 0; i < n; i += 3) {
            int c = px[i];
            float rf = ((c >> 16) & 255) * inv255;
            float gf = ((c >> 8) & 255) * inv255;
            float bf = (c & 255) * inv255;
            float max = rf > gf ? (rf > bf ? rf : bf) : (gf > bf ? gf : bf);
            if (max < 0.04f || max > 0.97f) continue;
            float min = rf < gf ? (rf < bf ? rf : bf) : (gf < bf ? gf : bf);
            float delta = max - min;
            float s = delta / max;
            float h;
            if (delta <= 1e-6f) {
                h = 0f;
            } else if (max == rf) {
                h = 60f * (((gf - bf) / delta) % 6f);
            } else if (max == gf) {
                h = 60f * (((bf - rf) / delta) + 2f);
            } else {
                h = 60f * (((rf - gf) / delta) + 4f);
            }
            if (h < 0f) h += 360f;
            double wt = 0.15 + s * 0.85;
            double rad = h * (Math.PI / 180.0);
            sumCos += Math.cos(rad) * wt;
            sumSin += Math.sin(rad) * wt;
            sumS += s * wt;
            weightSum += wt;
        }

        float domH = 212f, domS = 0.14f;
        if (weightSum > 0.001) {
            domH = (float) ((Math.toDegrees(Math.atan2(sumSin, sumCos)) + 360.0) % 360.0);
            domS = (float) (sumS / weightSum);
            if (domS < 0.08f) {
                domH = WallpaperTheme.calibrateHue(domH);
            }
        }
        outDomHsv[0] = domH;
        outDomHsv[1] = domS;
    }

    static int hsvToRgbInt(float h, float s, float v) {
        if (s <= 0f) {
            int gray = Math.max(0, Math.min(255, Math.round(v * 255f)));
            return 0xff000000 | (gray << 16) | (gray << 8) | gray;
        }
        float hp = (h / 60f) % 6f;
        if (hp < 0f) hp += 6f;
        int sector = (int) hp;
        float f = hp - sector;
        float p = v * (1f - s);
        float q = v * (1f - s * f);
        float t = v * (1f - s * (1f - f));
        float r1, g1, b1;
        switch (sector) {
            case 0: r1 = v; g1 = t; b1 = p; break;
            case 1: r1 = q; g1 = v; b1 = p; break;
            case 2: r1 = p; g1 = v; b1 = t; break;
            case 3: r1 = p; g1 = q; b1 = v; break;
            case 4: r1 = t; g1 = p; b1 = v; break;
            default: r1 = v; g1 = p; b1 = q; break;
        }
        int r = Math.max(0, Math.min(255, Math.round(r1 * 255f)));
        int g = Math.max(0, Math.min(255, Math.round(g1 * 255f)));
        int b = Math.max(0, Math.min(255, Math.round(b1 * 255f)));
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private void drawIdleGlass(Canvas canvas, int w, int h) {
        WallpaperTheme.Tone t = tone != null ? tone : WallpaperTheme.sample(null);
        float cx = w * 0.28f, cy = h * 0.42f, rad = Math.max(1f, Math.min(w, h) * 0.58f);
        if (cachedIdleW != w || cachedIdleH != h || cachedIdleTone == null
                || cachedIdleTone.hue != t.hue || cachedIdleTone.accent != t.accent
                || cachedIdleLinear == null || cachedIdleRadial == null || cachedIdleSheen == null) {
            cachedIdleW = w;
            cachedIdleH = h;
            cachedIdleTone = t;
            int topSmoked = hsvToRgbInt(t.hue, 0.24f, 0.40f) & 0x00ffffff;
            int midSmoked = hsvToRgbInt(t.hue, 0.30f, 0.28f) & 0x00ffffff;
            int botSmoked = hsvToRgbInt(t.hue, 0.36f, 0.18f) & 0x00ffffff;
            cachedIdleLinear = new LinearGradient(0f, 0f, w, h,
                new int[]{topSmoked | 0xd2000000, midSmoked | 0xdc000000, botSmoked | 0xe8000000},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
            int accentRgb = t.accent & 0x00ffffff;
            cachedIdleRadial = new RadialGradient(cx, cy, rad,
                new int[]{accentRgb | 0x38000000, accentRgb | 0x16000000, 0x00000000},
                new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP);
            cachedIdleSheen = new LinearGradient(0f, 0f, 0f, h * 0.12f,
                new int[]{0x0cffffff, 0x00ffffff},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
        fillPaint.setShader(cachedIdleLinear);
        canvas.drawRect(0f, 0f, w, h, fillPaint);
        fillPaint.setShader(cachedIdleRadial);
        canvas.drawRect(0f, 0f, w, h, fillPaint);
        fillPaint.setShader(cachedIdleSheen);
        canvas.drawRect(0f, 0f, w, h * 0.16f, fillPaint);
        fillPaint.setShader(null);

        float s = 82f * dp;
        canvas.save();
        canvas.translate(cx - s * 0.5f, cy - s * 0.56f);
        canvas.scale(s / 24f, s / 24f);
        emblemPaint.setColor(0x36ffffff);
        emblemPath.reset();
        emblemPath.moveTo(8f, 6f); emblemPath.lineTo(19f, 3f);
        emblemPath.lineTo(19f, 7f); emblemPath.lineTo(8f, 10f); emblemPath.close();
        canvas.drawPath(emblemPath, emblemPaint);
        canvas.drawRect(8f, 7f, 10f, 18f, emblemPaint);
        canvas.drawRect(17f, 5f, 19f, 15f, emblemPaint);
        canvas.drawOval(3f, 16f, 10f, 21f, emblemPaint);
        canvas.drawOval(12f, 13f, 19f, 18f, emblemPaint);
        canvas.restore();
    }
}
