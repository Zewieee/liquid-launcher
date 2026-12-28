package local.launcherfix;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import com.gathin.tvhome.LiquidGlassRoot;
import com.gathin.tvhome.MainActivity;
import java.lang.ref.WeakReference;
import java.util.HashMap;

/**
 * Coordinates memory shedding when UI is hidden, after popups close, or under system pressure.
 * Uses only sanctioned public Android APIs and explicit Bitmap/cache release (no blocked hidden APIs).
 */
public final class MemoryTrimmer {
    static final int SAFE_ACTIVE_GPU_TRIM_LEVEL = 20;
    private static final long POST_POPUP_TRIM_DELAY_MS = 260L;
    private static final long BACKGROUND_PARK_DELAY_MS = 1500L;

    private static volatile Handler sMain;
    private static boolean trimmed;
    private static Runnable sDeferredBackgroundPark;
    private static Runnable sPostPopupGpuTrim;

    private MemoryTrimmer() {}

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

    public static LiquidGlassRoot findInTree(View view) {
        if (view == null) return null;
        if (view instanceof LiquidGlassRoot) return (LiquidGlassRoot) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                LiquidGlassRoot res = findInTree(group.getChildAt(i));
                if (res != null) return res;
            }
        }
        return null;
    }

    private static void cancelDeferredBackgroundPark() {
        Handler mh = mainHandler();
        if (sDeferredBackgroundPark != null && mh != null) {
            mh.removeCallbacks(sDeferredBackgroundPark);
        }
        sDeferredBackgroundPark = null;
    }

    public static void onResume(MainActivity activity) {
        cancelDeferredBackgroundPark();
        if (activity != null && activity.wallpaperPlayer != null) {
            WallpaperLoads.restoreFromBackground(activity.wallpaperPlayer);
        }
    }

    public static void cancelPostPopupGpuTrim() {
        Handler mh = mainHandler();
        if (sPostPopupGpuTrim != null && mh != null) {
            try { mh.removeCallbacks(sPostPopupGpuTrim); } catch (Throwable ignored) {}
        }
        sPostPopupGpuTrim = null;
    }

    /**
     * Schedules a debounced post-popup cleanup 260ms after any Dialog or PopupWindow closes.
     */
    public static void schedulePostPopupGpuTrim() {
        Handler mh = mainHandler();
        if (mh == null) return;
        try {
            if (sPostPopupGpuTrim != null) {
                mh.removeCallbacks(sPostPopupGpuTrim);
            }
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    if (sPostPopupGpuTrim == this) sPostPopupGpuTrim = null;
                    flushGpuCaches(SAFE_ACTIVE_GPU_TRIM_LEVEL);
                }
            };
            sPostPopupGpuTrim = task;
            mh.postDelayed(task, POST_POPUP_TRIM_DELAY_MS);
        } catch (Throwable ignored) {}
    }

    /**
     * Shed idle off-screen caches before allocating a full-screen popup surface on low-RAM TVs
     * while preserving active Home surfaces and cached lyrics/backdrop.
     */
    public static void trimBeforePopup(Activity activity) {
        cancelPostPopupGpuTrim();
        if (activity == null) return;
        try {
            WallpaperThumbLoader.trimMemory(20);
            ControlPanelHelper.trimMemory(20);
            AvatarStore.trim(20);
            FastPixelOps.trimMemory(20);
            WallpaperTheme.trimCache();
            if (activity instanceof MainActivity) {
                MainActivity ma = (MainActivity) activity;
                if (ma.heroArtCache != null) {
                    ma.heroArtCache.clear();
                }
                ma.heroArtKey = null;
            }
            flushGpuCaches(SAFE_ACTIVE_GPU_TRIM_LEVEL);
        } catch (Throwable ignored) {}
    }

    public static void trim(MainActivity activity, int level) {
        if (activity == null) return;

        // 1. Trim ImageCache LRU
        ImageCache.trim(level);

        // 2. Trim LiquidGlassRoot bitmaps and Shamsi pixel buffers
        LiquidGlassRoot glass = null;
        if (activity.root instanceof LiquidGlassRoot) {
            glass = (LiquidGlassRoot) activity.root;
        }
        if (glass == null) {
            View content = activity.findViewById(android.R.id.content);
            glass = findInTree(content);
        }
        if (glass != null) {
            trimGlass(glass, level);
        }

        // 3. Trim ControlCenter cached backdrop/panel if parked/closed
        ControlPanelHelper.trimMemory(level);

        // 4. Trim thumbnail, avatar, backdrop, theme, lyrics, and pixel buffers
        WallpaperThumbLoader.trimMemory(level);
        CrystalSoundEngine.trimMemory(level);
        AvatarStore.trim(level);
        FastPixelOps.trimMemory(level);
        PopupOptimizer.trimMemory(level);
        MusicBackdropView.trimMemory(level);
        if (level >= 20 || level == 10 || level == 15) {
            WallpaperTheme.trimCache();
        }
        LiveLyrics.trimMemory(level);
        SpotifyMetadata.trimMemory(level);

        if (!activity.started && (level >= 20 || level == 10 || level == 15)) {
            if (activity.heroArtCache != null) {
                activity.heroArtCache.clear();
            }
            activity.heroArtKey = null;
            if (level >= 60) {
                cancelDeferredBackgroundPark();
                WallpaperLoads.parkForBackground(activity);
            } else {
                scheduleDeferredBackgroundPark(activity);
            }
        } else if (activity.started && level >= 60) {
            cancelDeferredBackgroundPark();
            flushGpuCaches(40);
        }

        trimmed = true;
    }

    private static void scheduleDeferredBackgroundPark(MainActivity activity) {
        Handler mh = mainHandler();
        if (mh == null) return;
        if (sDeferredBackgroundPark != null) {
            mh.removeCallbacks(sDeferredBackgroundPark);
        }
        final WeakReference<MainActivity> ref = new WeakReference<>(activity);
        Runnable task = new Runnable() {
            @Override
            public void run() {
                if (sDeferredBackgroundPark == this) sDeferredBackgroundPark = null;
                MainActivity act = ref.get();
                if (act == null || act.started || act.isDestroyed() || act.isFinishing()) return;
                Window window = act.getWindow();
                View decor = window == null ? null : window.getDecorView();
                if (decor != null && decor.getWindowVisibility() != View.VISIBLE) {
                    WallpaperLoads.parkForBackground(act);
                    ControlPanelHelper.trimMemory(40);
                }
            }
        };
        sDeferredBackgroundPark = task;
        mh.postDelayed(task, BACKGROUND_PARK_DELAY_MS);
    }

    public static void onStop(final MainActivity activity) {
        if (activity == null) return;
        try {
            trim(activity, 20);
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void putHeroArt(HashMap cache, Object key, Object bitmap) {
        if (cache == null || key == null || bitmap == null) return;
        if (!cache.containsKey(key) && cache.size() >= 10) {
            cache.clear();
        }
        cache.put(key, bitmap);
    }

    public static void flushGpuCaches() {
        flushGpuCaches(SAFE_ACTIVE_GPU_TRIM_LEVEL);
    }

    /** Public-API cache/buffer cleanup without hidden-API reflection. */
    public static void flushGpuCaches(int trimLevel) {
        if (trimLevel < SAFE_ACTIVE_GPU_TRIM_LEVEL) return;
        try {
            FastPixelOps.trimMemory(trimLevel);
            WallpaperTheme.trimCache();
            if (trimLevel >= 40) {
                ImageCache.trim(trimLevel);
                WallpaperThumbLoader.trimMemory(trimLevel);
                ControlPanelHelper.trimMemory(trimLevel);
                AvatarStore.trim(trimLevel);
            }
        } catch (Throwable ignored) {}
    }

    public static void trimGlass(LiquidGlassRoot glass, int level) {
        if (glass == null) return;
        if (level >= 20 || level == 10 || level == 15) {
            glass.trimMemory(level);
        }
    }

    public static boolean wasTrimmed() {
        return trimmed;
    }

    public static void reset() {
        trimmed = false;
    }
}
