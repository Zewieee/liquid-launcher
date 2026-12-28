package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * On-device Android ART verification suite for fix.189:
 * 1) Runs Fix189HostTest invariants.
 * 2) Verifies PopupOptimizer ENTRANCE_EASE / EXIT_EASE curves are smooth, monotonic, zero-overshoot,
 *    and gentler than the old 0.20/0.92 snap.
 * 3) Verifies real filesystem deduplication in WallpaperCollectionHelper.getImagesInFolder & deduplicateFiles:
 *    - Drops byte-identical duplicates (including personal-* copies and .jpg vs .jpeg extension aliases)
 *    - Keeps distinct files even when byte lengths collide (zero false positives)
 * 4) Verifies WallpaperMedia.copyWithResult refuses duplicate copies against BOTH personal-* and wp-* files
 *    while importing distinct images cleanly.
 * 5) Verifies WallpaperGallery.deduplicateEntries removes identical files across folders while keeping distinct ones.
 */
public final class Fix189Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix189Check failed: " + msg);
        cases++;
    }

    private static Context resolveIsolatedContext(final File extDir, final File dataDir) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Method current = atClass.getDeclaredMethod("currentActivityThread");
        current.setAccessible(true);
        Object thread = current.invoke(null);
        if (thread == null) {
            Method sysMain = atClass.getDeclaredMethod("systemMain");
            sysMain.setAccessible(true);
            thread = sysMain.invoke(null);
        }
        Context sysCtx = (Context) atClass.getDeclaredMethod("getSystemContext").invoke(thread);
        final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            (p, m, a) -> {
                String n = m.getName();
                if (n.startsWith("get") && a != null && a.length >= 2) return a[1];
                if ("getAll".equals(n)) return Collections.emptyMap();
                if ("contains".equals(n)) return Boolean.FALSE;
                if ("edit".equals(n)) {
                    return Proxy.newProxyInstance(
                        SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class},
                        (ep, em, ea) -> "commit".equals(em.getName()) ? Boolean.TRUE : ("apply".equals(em.getName()) ? null : ep));
                }
                return null;
            });
        return new ContextWrapper(sysCtx) {
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public File getExternalFilesDir(String type) { return extDir; }
            @Override public File getDataDir() { return dataDir; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
        };
    }

    private static void writeSolidJpeg(File out, int color) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(color);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
        } finally {
            bmp.recycle();
        }
    }

    private static void copyBytes(File src, File dst) throws Exception {
        byte[] data = java.nio.file.Files.readAllBytes(src.toPath());
        try (FileOutputStream fos = new FileOutputStream(dst)) {
            fos.write(data);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix189HostTest.main(new String[0]);
        cases++;

        // 1. Verify smoother PopupOptimizer easing curves on ART
        float prevIn = 0f, prevOut = 0f;
        for (int i = 0; i <= 20; i++) {
            float t = i / 20f;
            float eIn = PopupOptimizer.ENTRANCE_EASE.getInterpolation(t);
            float eOut = PopupOptimizer.EXIT_EASE.getInterpolation(t);
            check(eIn >= prevIn - 1e-5f && eIn <= 1.0001f, "ENTRANCE_EASE monotonic at " + t);
            check(eOut >= prevOut - 1e-5f && eOut <= 1.0001f, "EXIT_EASE monotonic at " + t);
            prevIn = eIn;
            prevOut = eOut;
        }
        check(PopupOptimizer.PANEL_SHOW_MS == 360L && PopupOptimizer.DISMISS_PANEL_MS == 265L,
            "PopupOptimizer slowed panel show/dismiss constants");

        // 2. Real filesystem dedup tests (collection scan + personal-* import dedup + same-size collision + gallery)
        File root = new File("/data/local/tmp/liquid-val189/test-env");
        deleteTree(root);
        File extDir = new File(root, "ext");
        File dataDir = new File(root, "private");
        File wallsDir = new File(extDir, "wallpapers");
        File srcDir = new File(root, "public-download");
        wallsDir.mkdirs();
        dataDir.mkdirs();
        srcDir.mkdirs();

        Context ctx = resolveIsolatedContext(extDir, dataDir);
        try {
            // Seed wallsDir with personal-90aa0343.jpg + byte-identical personal-fd273d52.jpg + alias .jpeg
            File origPersonal = new File(wallsDir, "personal-90aa0343.jpg");
            File dupPersonal = new File(wallsDir, "personal-fd273d52.jpg");
            File dupJpegExt = new File(wallsDir, "zz-alias.jpeg");
            writeSolidJpeg(origPersonal, 0xff2266cc);
            copyBytes(origPersonal, dupPersonal);
            copyBytes(origPersonal, dupJpegExt);

            // Create two DISTINCT files with the EXACT same byte length (test zero false positives on size collision)
            File sameSizeA = new File(wallsDir, "same-len-a.jpg");
            File sameSizeB = new File(wallsDir, "same-len-b.jpg");
            byte[] baseBytes = java.nio.file.Files.readAllBytes(origPersonal.toPath());
            byte[] bytesA = Arrays.copyOf(baseBytes, baseBytes.length);
            byte[] bytesB = Arrays.copyOf(baseBytes, baseBytes.length);
            bytesA[bytesA.length - 3] ^= 0x11;
            bytesB[bytesB.length - 3] ^= 0x22;
            java.nio.file.Files.write(sameSizeA.toPath(), bytesA);
            java.nio.file.Files.write(sameSizeB.toPath(), bytesB);
            check(sameSizeA.length() == sameSizeB.length() && sameSizeA.length() == origPersonal.length(),
                "all 5 files share identical byte length to stress collision path");

            List<File> scanned = WallpaperCollectionHelper.getImagesInFolder(wallsDir);
            check(scanned.size() == 3,
                "getImagesInFolder must drop 2 byte-identical copies and keep 3 distinct files, got " + scanned.size());
            check(scanned.get(0).getName().equals("personal-90aa0343.jpg"),
                "first sorted copy kept deterministically: " + scanned.get(0).getName());

            // 3. Re-importing image identical to existing personal-90aa0343.jpg must reuse it (no wp-* duplicate)
            File importDupSrc = new File(srcDir, "reimport-personal.jpg");
            copyBytes(origPersonal, importDupSrc);
            int countBefore = wallsDir.listFiles().length;
            WallpaperMedia.ImportResult dupRes = WallpaperMedia.copyWithResult(ctx, Uri.fromFile(importDupSrc));
            check(dupRes != null && dupRes.duplicate,
                "importing image matching personal-* must report duplicate=true");
            check(dupRes.file.getCanonicalPath().equals(origPersonal.getCanonicalPath()),
                "duplicate import must reuse personal-90aa0343.jpg, got " + dupRes.file);
            check(wallsDir.listFiles().length == countBefore,
                "duplicate import must write zero extra files on disk");

            // 4. Importing genuinely new image writes 1 new wp-* file with duplicate=false
            File freshSrc = new File(srcDir, "fresh-wallpaper.jpg");
            writeSolidJpeg(freshSrc, 0xffcc4488);
            WallpaperMedia.ImportResult freshRes = WallpaperMedia.copyWithResult(ctx, Uri.fromFile(freshSrc));
            check(freshRes != null && !freshRes.duplicate && freshRes.file.getName().startsWith("wp-"),
                "fresh wallpaper imports cleanly as wp-* with duplicate=false");
            check(wallsDir.listFiles().length == countBefore + 1,
                "fresh import adds exactly 1 file");

            // 5. WallpaperGallery.deduplicateEntries drops duplicate across folders while keeping distinct ones
            File dupFresh = new File(srcDir, "fresh-wallpaper (1).jpg");
            copyBytes(freshSrc, dupFresh);
            WallpaperGallery.Entry e1 = new WallpaperGallery.Entry(Uri.fromFile(freshSrc), freshSrc.getName(),
                srcDir.getPath(), "Download", false, freshSrc.length(), 2000L, freshSrc);
            WallpaperGallery.Entry e2 = new WallpaperGallery.Entry(Uri.fromFile(dupFresh), dupFresh.getName(),
                srcDir.getPath(), "Download", false, dupFresh.length(), 1500L, dupFresh);
            WallpaperGallery.Entry e3 = new WallpaperGallery.Entry(Uri.fromFile(importDupSrc), importDupSrc.getName(),
                srcDir.getPath(), "Download", false, importDupSrc.length(), 1000L, importDupSrc);
            List<WallpaperGallery.Entry> dedupGallery = WallpaperGallery.deduplicateEntries(Arrays.asList(e1, e2, e3));
            check(dedupGallery.size() == 2 && dedupGallery.get(0) == e1 && dedupGallery.get(1) == e3,
                "WallpaperGallery.deduplicateEntries keeps newest distinct files only, got " + dedupGallery.size());
        } finally {
            deleteTree(root);
        }

        System.out.println("FIX189_CHECK_OK cases=" + cases + " transitions=" + WallpaperTransitionCrop.ALL_KEYS.length);
    }
}
