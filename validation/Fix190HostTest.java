package local.launcherfix;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.190:
 * Unlock long-press delete for ALL launcher-owned wallpapers (both personal-* and wp-* images/videos
 * inside files/wallpapers and legacy live-wallpaper.mp4), while strictly protecting external user folders
 * (/sdcard/Pictures, /sdcard/Download, USB), and fixing cache invalidation / full-path inUse / live video
 * cleanup / owned duplicate-sibling deletion on delete.
 */
public final class Fix190HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix190HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Reflection + behavioral test on WallpaperMedia.isOwnedWallpaperPath
        Method ownedMethod = null;
        try {
            ownedMethod = WallpaperMedia.class.getDeclaredMethod(
                "isOwnedWallpaperPath", String.class, String.class, String.class);
            ownedMethod.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}
        check(ownedMethod != null, "WallpaperMedia.isOwnedWallpaperPath(String,String,String) must exist");

        String appWalls = "/storage/emulated/0/Android/data/com.gathin.tvhome.liquid/files/wallpapers";
        String legacy = "/data/user/0/com.gathin.tvhome.liquid/files/live-wallpaper.mp4";

        String[] deletable = new String[]{
            appWalls + "/personal-90aa0343.jpg",
            appWalls + "/wp-2fb0ecb0 (1)-784719.jpg",
            appWalls + "/wp-wallhaven-zp523j-741728.jpg",
            appWalls + "/wp-Video_2026_12_04-316837.mp4",
            appWalls + "/wp-r1-357491.png",
            legacy
        };
        for (String p : deletable) {
            check(Boolean.TRUE.equals(ownedMethod.invoke(null, p, appWalls, legacy)),
                "launcher-owned wallpaper must be deletable: " + p);
        }

        String[] protectedPaths = new String[]{
            "/storage/emulated/0/Pictures/photo.jpg",
            "/storage/emulated/0/Download/iNiR-Walls/wallhaven-zp523j.jpg",
            "/storage/emulated/0/Download/2fb0ecb0.jpg",
            "/storage/emulated/0/Wallpapers/anime.png",
            appWalls,
            appWalls + "-other/fake.jpg",
            appWalls + "/sub/nested.jpg",
            "/data/user/0/com.gathin.tvhome.liquid/files/other.mp4",
            "",
            null
        };
        for (String p : protectedPaths) {
            check(Boolean.FALSE.equals(ownedMethod.invoke(null, p, appWalls, legacy)),
                "external or non-owned path must NEVER be deletable: " + p);
        }

        // 2. Source & smali wiring invariants
        Path srcDir = Paths.get("src", "local", "launcherfix");
        if (requireFiles || Files.isDirectory(srcDir)) {
            String colSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperCollectionHelper.java")), StandardCharsets.UTF_8);
            check(colSrc.contains("public static boolean canDeleteEntry("),
                "WallpaperCollectionHelper exposes canDeleteEntry");
            check(colSrc.contains("public static int deleteEntry("),
                "WallpaperCollectionHelper exposes deleteEntry");
            check(colSrc.contains("WallpaperIntegrity.forget("),
                "deleteEntry forgets WallpaperIntegrity fingerprint");
            check(colSrc.contains("LiveWallpaperPicker.selectImage("),
                "deleteEntry cleanly stops live video when deleting active MP4");
            check(colSrc.contains("WallpaperMedia.findDuplicateInFolder("),
                "deleteEntry removes owned byte-identical sibling copies to prevent zombie reappear");

            Path popupSmali = Paths.get("work", "smali", "com", "gathin", "tvhome", "WallpaperPopup.smali");
            Path sliceSmali = Paths.get("work", "smali", "com", "gathin", "tvhome", "WallpaperPopup$SliceStrip.smali");
            if (requireFiles || Files.isRegularFile(popupSmali)) {
                String pSmali = new String(Files.readAllBytes(popupSmali), StandardCharsets.UTF_8);
                check(pSmali.contains("WallpaperCollectionHelper;->canDeleteEntry(Landroid/content/Context;Lcom/gathin/tvhome/WallpaperPopup$Entry;)Z"),
                    "WallpaperPopup.hold delegates delete eligibility to WallpaperCollectionHelper.canDeleteEntry");
                check(pSmali.contains("WallpaperCollectionHelper;->deleteEntry(Landroid/app/Activity;Lcom/gathin/tvhome/WallpaperPopup$Entry;)I"),
                    "WallpaperPopup.askDelete delegates deletion to WallpaperCollectionHelper.deleteEntry");
                check(!pSmali.contains("const-string v1, \"personal-\""),
                    "WallpaperPopup.hold removes hardcoded personal- prefix lock");

                String sSmali = new String(Files.readAllBytes(sliceSmali), StandardCharsets.UTF_8);
                check(sSmali.contains("WallpaperCollectionHelper;->canDeleteEntry(Landroid/content/Context;Lcom/gathin/tvhome/WallpaperPopup$Entry;)Z"),
                    "SliceStrip long-press delegates delete eligibility to WallpaperCollectionHelper.canDeleteEntry");
                check(!sSmali.contains("const-string v0, \"personal-\""),
                    "SliceStrip long-press removes hardcoded personal- prefix lock");
            }
        }

        System.out.println("FIX190_HOST_TEST_OK passed=" + passed);
    }
}
