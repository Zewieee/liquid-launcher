package local.launcherfix;

import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Looper;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import com.gathin.tvhome.LiquidLensKernel$Geometry;
import com.gathin.tvhome.Shamsi;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Isolated ART verification suite for fix.150:
 * Liquid Glass retirement, parallel thumb/lyrics pipelines, video rotation metadata,
 * dynamic volume ring, live wallpaper theme fallback, and off-UI folder persistence.
 */
public final class Fix150Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix150Check failed: " + msg);
        cases++;
    }

    private static final class MapPrefs implements SharedPreferences {
        final Map<String, Object> data = new HashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String k, String d) { Object v = data.get(k); return v instanceof String ? (String) v : d; }
        @SuppressWarnings("unchecked")
        @Override public Set<String> getStringSet(String k, Set<String> d) { Object v = data.get(k); return v instanceof Set ? (Set<String>) v : d; }
        @Override public int getInt(String k, int d) { Object v = data.get(k); return v instanceof Integer ? (Integer) v : d; }
        @Override public long getLong(String k, long d) { Object v = data.get(k); return v instanceof Long ? (Long) v : d; }
        @Override public float getFloat(String k, float d) { Object v = data.get(k); return v instanceof Float ? (Float) v : d; }
        @Override public boolean getBoolean(String k, boolean d) { Object v = data.get(k); return v instanceof Boolean ? (Boolean) v : d; }
        @Override public boolean contains(String k) { return data.containsKey(k); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public Editor edit() {
            return new Editor() {
                final Map<String, Object> staged = new HashMap<>();
                final Set<String> removed = new HashSet<>();
                boolean cleared;
                @Override public Editor putString(String k, String v) { staged.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { staged.put(k, v); return this; }
                @Override public Editor putInt(String k, int v) { staged.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { staged.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { staged.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { staged.put(k, v); return this; }
                @Override public Editor remove(String k) { removed.add(k); staged.remove(k); return this; }
                @Override public Editor clear() { cleared = true; return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    if (cleared) data.clear();
                    for (String r : removed) data.remove(r);
                    data.putAll(staged);
                }
            };
        }
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Liquid Glass lens pipeline retired cleanly with zero-allocation no-ops
        FastPixelOps.trimMemory(20);
        Bitmap src = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        src.eraseColor(0xFF336699);
        Bitmap dst = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        dst.eraseColor(0x00000000);
        LiquidLensKernel$Geometry geom = new LiquidLensKernel$Geometry(8, 8, 8f, 8f, 2f, 2f, -0.65f, -0.76f);
        FastPixelOps.fillGeometry(geom);
        FastPixelOps.renderLens(src, dst, 0f, 0f, 8f, 8f, 2f, 2f, 1.5f, 0.5f);
        check(Shamsi.sourceBitmap == null, "renderLens never retains sourceBitmap");
        check(Shamsi.sourcePixels == null || Shamsi.sourcePixels.length == 0, "renderLens never allocates sourcePixels");
        check(Shamsi.resultPixels == null || Shamsi.resultPixels.length == 0, "renderLens never allocates resultPixels");
        check(dst.getPixel(4, 4) == 0, "renderLens is a pure no-op on dest bitmap");
        src.recycle();
        dst.recycle();

        // 2. RustPixels removed lensNative/lens while icon recolour stays intact
        boolean hasLensNative = false;
        for (Method m : RustPixels.class.getDeclaredMethods()) {
            if ("lensNative".equals(m.getName()) || "lens".equals(m.getName())) {
                hasLensNative = true;
            }
        }
        check(!hasLensNative, "RustPixels removed lens and lensNative methods");
        int[] iconPx = new int[]{0xFF224466, 0xFFCCDDEE};
        IconMaterialRenderer$Plate plate = new IconMaterialRenderer$Plate(false, 0, 0, 0);
        FastPixelOps.recolour(iconPx, 2, 1, 0xFF88AAFF, true, true, plate);
        check((iconPx[0] >>> 24) > 0 && (iconPx[1] >>> 24) > 0, "icon recolour stays operational after lens removal");

        // 3. SingleMode migrates legacy dock_style/tile_style/clock_style == 0 -> 1, preserves 2 (No band/Transparent)
        SingleMode.initialize(null);
        cases++;
        final MapPrefs legacyPrefs = new MapPrefs();
        legacyPrefs.data.put(SingleMode.MIGRATION_KEY, 1);
        legacyPrefs.data.put("dock_style", 0);
        legacyPrefs.data.put("tile_style", 0);
        legacyPrefs.data.put("clock_style", 0);
        legacyPrefs.data.put("settings_revision", 5L);
        ContextWrapper legacyCtx = new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return legacyPrefs; }
        };
        SingleMode.initialize(legacyCtx);
        check(legacyPrefs.getInt("dock_style", -1) == 1, "SingleMode migrates dock_style 0 -> 1");
        check(legacyPrefs.getInt("tile_style", -1) == 1, "SingleMode migrates tile_style 0 -> 1");
        check(legacyPrefs.getInt("clock_style", -1) == 1, "SingleMode migrates clock_style 0 -> 1");
        check(legacyPrefs.getInt(SingleMode.MIGRATION_KEY, 0) == 2, "SingleMode bumps migration to 2");
        check(legacyPrefs.getLong("settings_revision", 0L) == 6L, "SingleMode increments settings_revision");

        final MapPrefs clearPrefs = new MapPrefs();
        clearPrefs.data.put(SingleMode.MIGRATION_KEY, 1);
        clearPrefs.data.put("dock_style", 2);
        clearPrefs.data.put("tile_style", 2);
        clearPrefs.data.put("clock_style", 2);
        ContextWrapper clearCtx = new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return clearPrefs; }
        };
        SingleMode.initialize(clearCtx);
        check(clearPrefs.getInt("dock_style", -1) == 2 && clearPrefs.getInt("tile_style", -1) == 2
            && clearPrefs.getInt("clock_style", -1) == 2, "SingleMode preserves explicit style 2");

        // 4. WallpaperVideo rotation quarter-turn detection & null safety
        check(WallpaperVideo.isQuarterTurn(90), "90 deg is quarter turn");
        check(WallpaperVideo.isQuarterTurn(270), "270 deg is quarter turn");
        check(WallpaperVideo.isQuarterTurn(-90), "-90 deg is quarter turn");
        check(WallpaperVideo.isQuarterTurn(450), "450 deg is quarter turn");
        check(!WallpaperVideo.isQuarterTurn(0), "0 deg is not quarter turn");
        check(!WallpaperVideo.isQuarterTurn(180), "180 deg is not quarter turn");
        check(!WallpaperVideo.isQuarterTurn(360), "360 deg is not quarter turn");
        check(WallpaperVideo.readRotation(null) == 0, "readRotation(null) returns 0");

        // 5. LyricCandidates parallel SEARCH_IO pool allows core thread timeout
        check(LyricCandidates.searchIoAllowsCoreTimeout(), "LyricCandidates SEARCH_IO allows core timeout");

        // 6. WallpaperThumbLoader bounded parallel decoding + stat-keyed fast cache
        check(WallpaperThumbLoader.MAX_IN_FLIGHT >= 2 && WallpaperThumbLoader.MAX_IN_FLIGHT <= 3,
            "WallpaperThumbLoader MAX_IN_FLIGHT bounded in [2, 3]");
        File tmpDir = new File("/data/local/tmp");
        File tmp = tmpDir.isDirectory()
            ? File.createTempFile("wallthumb150-", ".jpg", tmpDir)
            : File.createTempFile("wallthumb150-", ".jpg");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) { fos.write(new byte[]{1, 2, 3}); }
            String id1 = WallpaperThumbLoader.fastCacheId(tmp);
            try (FileOutputStream fos = new FileOutputStream(tmp)) { fos.write(new byte[]{1, 2, 3, 4, 5, 6}); }
            String id2 = WallpaperThumbLoader.fastCacheId(tmp);
            check(!id1.equals(id2), "fastCacheId invalidates when same path changes size/mtime");
        } finally {
            tmp.delete();
        }

        // 7. LiveWallpaper preview null-safety for WallpaperTheme / WallpaperIcons fallback
        check(LiveWallpaper.preview(null) == null, "LiveWallpaper.preview(null) returns null safely");

        System.out.println("FIX150_CHECK_OK cases=" + cases);
    }
}
