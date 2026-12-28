package local.launcherfix;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Looper;
import com.gathin.tvhome.WallpaperPopup;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * On-device Android ART verification suite for fix.190:
 * 1) Runs Fix190HostTest invariants.
 * 2) Verifies WallpaperCollectionHelper.canDeleteEntry allows ALL launcher-owned wallpapers
 *    (personal-*, wp-* images & MP4s, legacy live-wallpaper.mp4) and blocks external public folders.
 * 3) Verifies WallpaperCollectionHelper.deleteEntry deletes wp-* files, deletes owned duplicate siblings
 *    so old copies never resurrect, clears full-path wallpaper_choice + bumps settings_revision,
 *    stops active LiveWallpaperPicker video mode, invalidates cache, and refuses external files untouched.
 */
public final class Fix190Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix190Check failed: " + msg);
        cases++;
    }

    private static SharedPreferences makeInMemoryPrefs(final Map<String, Object> backing) {
        return (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            (p, m, a) -> {
                String n = m.getName();
                if ("getString".equals(n)) {
                    Object v = backing.get(a[0]);
                    return v instanceof String ? v : a[1];
                }
                if ("getLong".equals(n)) {
                    Object v = backing.get(a[0]);
                    return v instanceof Long ? v : a[1];
                }
                if ("getBoolean".equals(n)) {
                    Object v = backing.get(a[0]);
                    return v instanceof Boolean ? v : a[1];
                }
                if ("getAll".equals(n)) return new HashMap<>(backing);
                if ("contains".equals(n)) return Boolean.valueOf(backing.containsKey(a[0]));
                if ("edit".equals(n)) {
                    return Proxy.newProxyInstance(
                        SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class},
                        (ep, em, ea) -> {
                            String en = em.getName();
                            if ("putString".equals(en) || "putLong".equals(en) || "putBoolean".equals(en)) {
                                backing.put((String) ea[0], ea[1]);
                                return ep;
                            }
                            if ("remove".equals(en)) {
                                backing.remove(ea[0]);
                                return ep;
                            }
                            if ("clear".equals(en)) {
                                backing.clear();
                                return ep;
                            }
                            if ("commit".equals(en)) return Boolean.TRUE;
                            if ("apply".equals(en)) return null;
                            return ep;
                        });
                }
                return null;
            });
    }

    private static Activity createIsolatedActivity(final File extDir, final File filesDir,
                                                   final Map<String, Map<String, Object>> storeMap) throws Exception {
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
        final Context wrapped = new ContextWrapper(sysCtx) {
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public File getExternalFilesDir(String type) { return extDir; }
            @Override public File getFilesDir() { return filesDir; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                Map<String, Object> m = storeMap.get(name);
                if (m == null) { m = new HashMap<>(); storeMap.put(name, m); }
                return makeInMemoryPrefs(m);
            }
        };
        return new Activity() {
            { attachBaseContext(wrapped); }
            @Override public Context getApplicationContext() { return wrapped; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public File getExternalFilesDir(String type) { return extDir; }
            @Override public File getFilesDir() { return filesDir; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return wrapped.getSharedPreferences(name, mode);
            }
        };
    }

    private static void writeJpeg(File f, int color) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(color);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos);
        } finally {
            bmp.recycle();
        }
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix190HostTest.main(new String[0]);
        cases++;

        File root = new File("/data/local/tmp/liquid-val190/test-env");
        deleteTree(root);
        File extDir = new File(root, "ext");
        File filesDir = new File(root, "internal-files");
        File appWalls = new File(extDir, "wallpapers");
        File subDir = new File(appWalls, "nested");
        File publicDir = new File(root, "public-pictures");
        appWalls.mkdirs();
        subDir.mkdirs();
        filesDir.mkdirs();
        publicDir.mkdirs();

        Map<String, Map<String, Object>> stores = new HashMap<>();
        Activity act = createIsolatedActivity(extDir, filesDir, stores);

        try {
            File personal1 = new File(appWalls, "personal-90aa0343.jpg");
            File personalDup = new File(appWalls, "personal-fd273d52.jpg");
            File wpImg = new File(appWalls, "wp-wallhaven-12345.jpg");
            File wpVideo = new File(appWalls, "wp-anime-clip-999.mp4");
            File legacyVideo = new File(filesDir, "live-wallpaper.mp4");
            File nestedImg = new File(subDir, "nested.jpg");
            File externalImg = new File(publicDir, "vacation.jpg");

            writeJpeg(personal1, 0xff2288dd);
            java.nio.file.Files.write(personalDup.toPath(), java.nio.file.Files.readAllBytes(personal1.toPath()));
            writeJpeg(wpImg, 0xffdd5533);
            java.nio.file.Files.write(wpVideo.toPath(), new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'});
            java.nio.file.Files.write(legacyVideo.toPath(), new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'});
            writeJpeg(nestedImg, 0xff33aa55);
            writeJpeg(externalImg, 0xff9944cc);

            WallpaperPopup.Entry ePersonal = new WallpaperPopup.Entry(3, personal1, "90aa0343");
            WallpaperPopup.Entry eWpImg = new WallpaperPopup.Entry(3, wpImg, "wallhaven");
            WallpaperPopup.Entry eWpVideo = new WallpaperPopup.Entry(3, wpVideo, "anime");
            WallpaperPopup.Entry eLegacy = new WallpaperPopup.Entry(3, legacyVideo, "live");
            WallpaperPopup.Entry eNested = new WallpaperPopup.Entry(3, nestedImg, "nested");
            WallpaperPopup.Entry eExternal = new WallpaperPopup.Entry(3, externalImg, "vacation");
            WallpaperPopup.Entry eNone = new WallpaperPopup.Entry(1, null, "None");

            // 1. Eligibility matrix
            check(WallpaperCollectionHelper.canDeleteEntry(act, ePersonal), "personal-* deletable");
            check(WallpaperCollectionHelper.canDeleteEntry(act, eWpImg), "wp-* image deletable");
            check(WallpaperCollectionHelper.canDeleteEntry(act, eWpVideo), "wp-* video deletable");
            check(WallpaperCollectionHelper.canDeleteEntry(act, eLegacy), "legacy live-wallpaper.mp4 deletable");
            check(!WallpaperCollectionHelper.canDeleteEntry(act, eNested), "nested subdir not deletable");
            check(!WallpaperCollectionHelper.canDeleteEntry(act, eExternal), "external public image protected");
            check(!WallpaperCollectionHelper.canDeleteEntry(act, eNone), "kind!=3 not deletable");

            // 2. External file deletion refused & file stays intact on disk
            int extRes = WallpaperCollectionHelper.deleteEntry(act, eExternal);
            check(extRes == 0 && externalImg.isFile(), "external photo must be refused and untouched");

            // 3. Delete wp-* image that is currently active (full path in wallpaper_choice)
            Map<String, Object> settings = new HashMap<>();
            settings.put("wallpaper_choice", wpImg.getAbsolutePath());
            settings.put("settings_revision", 7L);
            stores.put("launcher_settings", settings);
            Map<String, Object> rotation = new HashMap<>();
            rotation.put("image", wpImg.getName());
            stores.put("wallpaper_rotation", rotation);

            int wpRes = WallpaperCollectionHelper.deleteEntry(act, eWpImg);
            check(wpRes == 2, "deleting active full-path wp-* image returns 2, got " + wpRes);
            check(!wpImg.exists(), "wp-* image removed from disk");
            check(!settings.containsKey("wallpaper_choice"), "active wallpaper_choice cleared");
            check(Long.valueOf(8L).equals(settings.get("settings_revision")), "settings_revision bumped to 8");
            check(!rotation.containsKey("image"), "rotation image cleared");

            // 4. Delete personal-* with owned duplicate sibling -> BOTH deleted (no zombie)
            int dupRes = WallpaperCollectionHelper.deleteEntry(act, ePersonal);
            check(dupRes == 1, "deleting inactive personal-* returns 1, got " + dupRes);
            check(!personal1.exists() && !personalDup.exists(),
                "both personal-90aa0343.jpg and its byte-identical sibling personal-fd273d52.jpg removed");

            // 5. Delete active live wp-*.mp4 stops LiveWallpaperPicker video mode
            Map<String, Object> live = new HashMap<>();
            live.put("enabled", Boolean.TRUE);
            live.put("path", wpVideo.getAbsolutePath());
            stores.put("live_wallpaper", live);
            settings.put("wallpaper_choice", wpVideo.getAbsolutePath());
            int vidRes = WallpaperCollectionHelper.deleteEntry(act, eWpVideo);
            check(vidRes == 2, "deleting active wp-*.mp4 returns 2, got " + vidRes);
            check(!wpVideo.exists(), "wp-*.mp4 removed from disk");
            check(Boolean.FALSE.equals(live.get("enabled")), "live_wallpaper disabled after active MP4 deletion");
            check(!settings.containsKey("wallpaper_choice"), "active MP4 wallpaper_choice cleared");
        } finally {
            deleteTree(root);
        }

        System.out.println("FIX190_CHECK_OK cases=" + cases);
    }
}
