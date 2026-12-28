package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

/**
 * On-device Android ART verification suite for fix.186 (Safe file:// wallpaper import):
 * 1) Runs Fix186HostTest invariants.
 * 2) Copies a real JPEG via file:// URI (simulating WallpaperGallery.scanRoot() on Android 10,
 *    including spaces & parentheses in the filename) into an isolated temp externalFilesDir,
 *    verifying import succeeds and produces a valid wp-*.jpg file.
 * 3) Verifies hostile file:// URIs (sandbox /data/data/..., /proc/..., symlink to /proc/self/cmdline,
 *    file://host/path authority, and http:// remote URLs) are strictly rejected with IOException.
 */
public final class Fix186Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix186Check failed: " + msg);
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
        Method getSysCtx = atClass.getDeclaredMethod("getSystemContext");
        getSysCtx.setAccessible(true);
        Context base = (Context) getSysCtx.invoke(thread);
        final SharedPreferences emptyPrefs = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> {
                String n = method.getName();
                if (n.startsWith("get") && args != null && args.length >= 2) return args[1];
                if ("getAll".equals(n)) return Collections.emptyMap();
                if ("contains".equals(n)) return Boolean.FALSE;
                if ("edit".equals(n)) {
                    return Proxy.newProxyInstance(
                        SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class},
                        (ep, em, ea) -> {
                            String en = em.getName();
                            if ("commit".equals(en)) return Boolean.TRUE;
                            if ("apply".equals(en)) return null;
                            return ep;
                        });
                }
                return null;
            });
        return new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public File getExternalFilesDir(String type) { return extDir; }
            @Override public File getDataDir() { return dataDir; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return emptyPrefs; }
        };
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix186HostTest.main(new String[0]);
        cases++;

        File root = new File("/data/local/tmp/liquid-val186/test-env");
        deleteTree(root);
        File extDir = new File(root, "ext");
        File fakeDataDir = new File(root, "private-sandbox");
        File srcDir = new File(root, "public-download");
        extDir.mkdirs();
        fakeDataDir.mkdirs();
        srcDir.mkdirs();

        Context ctx = resolveIsolatedContext(extDir, fakeDataDir);
        try {
            // 1. Real JPEG with spaces & parentheses (matching real failing TV filename pattern)
            File pubImg = new File(srcDir, "2fb0ecb0 (1)_realcugan_Pro_3.0x_noise0_GPU.jpg");
            Bitmap bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0xff4287f5);
            try (FileOutputStream fos = new FileOutputStream(pubImg)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            } finally {
                bmp.recycle();
            }

            File copied = WallpaperMedia.copy(ctx, Uri.fromFile(pubImg));
            check(copied != null && copied.isFile() && copied.getName().startsWith("wp-")
                    && copied.getName().endsWith(".jpg") && copied.length() == pubImg.length(),
                "file:// public JPEG with spaces/parens imports cleanly: " + copied);

            // 2. Re-importing same file:// JPEG reuses existing wallpaper (dedup)
            File dedup = WallpaperMedia.copy(ctx, Uri.fromFile(pubImg));
            check(dedup != null && dedup.getCanonicalPath().equals(copied.getCanonicalPath()),
                "re-importing identical file:// JPEG reuses existing copy");

            // 3. Hostile file:// inside app dataDir MUST throw IOException
            File secretImg = new File(fakeDataDir, "secret.jpg");
            try (FileOutputStream fos = new FileOutputStream(secretImg)) {
                Bitmap b2 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
                b2.compress(Bitmap.CompressFormat.JPEG, 90, fos);
                b2.recycle();
            }
            boolean blockedSandbox = false;
            try { WallpaperMedia.copy(ctx, Uri.fromFile(secretImg)); }
            catch (IOException expected) { blockedSandbox = true; }
            check(blockedSandbox, "file:// inside app dataDir must be rejected");

            // 4. Symlink inside public folder pointing into app dataDir MUST be blocked
            File evilLink = new File(srcDir, "symlink-to-secret.jpg");
            Os.symlink(secretImg.getAbsolutePath(), evilLink.getAbsolutePath());
            boolean blockedSymlink = false;
            try { WallpaperMedia.copy(ctx, Uri.fromFile(evilLink)); }
            catch (IOException expected) { blockedSymlink = true; }
            check(blockedSymlink, "symlink pointing into app dataDir must be rejected");

            // 5. Hostile file:// URI with authority or /proc/ or http:// scheme MUST be blocked
            for (String bad : new String[]{
                "file://evil.host/storage/emulated/0/Download/a.jpg",
                "file:///proc/self/cmdline",
                "https://example.com/wall.jpg"
            }) {
                boolean rejected = false;
                try { WallpaperMedia.copy(ctx, Uri.parse(bad)); }
                catch (IOException expected) { rejected = true; }
                check(rejected, "hostile URI must be rejected: " + bad);
            }
        } finally {
            deleteTree(root);
        }

        System.out.println("FIX186_CHECK_OK cases=" + cases);
    }
}
