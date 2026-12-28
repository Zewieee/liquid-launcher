package local.launcherfix;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.191 (4 RAM & GPU optimizations):
 * 1) Background Home wallpaper parking (480x270 RGB_565 standby placeholder ~259 KB on onStop + 1.5s,
 *    recycling full 1080p wallpaper and restoring cleanly on onResume without black flash or rotation jump).
 * 2) Bitmap.Config.HARDWARE promotion for steady Home still wallpapers (eliminates duplicate 8.3 MB
 *    Native Heap copy while preserving 32-bit quality and full safety across WallpaperTheme,
 *    PaperTransition GL upload, AvatarStore, and LiveWallpaper).
 * 3) Tightened ImageCache caps aligned with 1080p TV tiles (banner 320x180, icon 192x192, LRU 2 MiB).
 * 4) Removal of blocked Android 10 hidden-API reflection (WindowManagerGlobal.trimMemory) in MemoryTrimmer,
 *    replaced with sanctioned public-API cache/bitmap release.
 */
public final class Fix191HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix191HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Tightened ImageCache caps (320x180 Leanback banner, 192x192 icon, 2 MiB LRU)
        check(ImageCache.MAX_BANNER_W == 320 && ImageCache.MAX_BANNER_H == 180,
            "ImageCache banner cap must be 320x180, got " + ImageCache.MAX_BANNER_W + "x" + ImageCache.MAX_BANNER_H);
        check(ImageCache.MAX_ICON_SIDE == 192,
            "ImageCache icon cap must be 192, got " + ImageCache.MAX_ICON_SIDE);
        Field limitField = ImageCache.class.getDeclaredField("LIMIT");
        limitField.setAccessible(true);
        int cacheLimit = limitField.getInt(null);
        check(cacheLimit == 2 * 1024 * 1024,
            "ImageCache LIMIT must be 2 MiB (2097152), got " + cacheLimit);

        int[] d720 = ImageCache.computeClampedDimensions(1280, 720, true);
        check(d720[0] == 320 && d720[1] == 180, "1280x720 banner clamps to 320x180, got " + d720[0] + "x" + d720[1]);
        int[] d360 = ImageCache.computeClampedDimensions(640, 360, true);
        check(d360[0] == 320 && d360[1] == 180, "640x360 banner clamps to 320x180, got " + d360[0] + "x" + d360[1]);
        int[] dSmallBanner = ImageCache.computeClampedDimensions(240, 135, true);
        check(dSmallBanner[0] == 240 && dSmallBanner[1] == 135, "small banner never upscaled");
        int[] d512 = ImageCache.computeClampedDimensions(512, 512, false);
        check(d512[0] == 192 && d512[1] == 192, "512x512 icon clamps to 192x192, got " + d512[0] + "x" + d512[1]);
        int[] dWide = ImageCache.computeClampedDimensions(800, 400, false);
        check(dWide[0] == 192 && dWide[1] == 96, "800x400 icon preserves 2:1 aspect at 192x96, got " + dWide[0] + "x" + dWide[1]);
        int[] dSmallIcon = ImageCache.computeClampedDimensions(160, 160, false);
        check(dSmallIcon[0] == 160 && dSmallIcon[1] == 160, "160x160 icon never upscaled");

        // 2. WallpaperLoads parking geometry constants
        Field parkW = WallpaperLoads.class.getDeclaredField("PARK_WIDTH");
        Field parkH = WallpaperLoads.class.getDeclaredField("PARK_HEIGHT");
        parkW.setAccessible(true);
        parkH.setAccessible(true);
        check(parkW.getInt(null) == 480 && parkH.getInt(null) == 270,
            "WallpaperLoads park dimensions must be 480x270");

        // 3. MemoryTrimmer public-API contract (no blocked hidden API)
        check(MemoryTrimmer.SAFE_ACTIVE_GPU_TRIM_LEVEL == 20,
            "SAFE_ACTIVE_GPU_TRIM_LEVEL stays 20");
        MemoryTrimmer.flushGpuCaches();
        MemoryTrimmer.flushGpuCaches(20);
        passed++;

        // 4. Source & smali invariants across all 4 optimizations
        Path srcDir = Paths.get("src", "local", "launcherfix");
        if (requireFiles || Files.isDirectory(srcDir)) {
            String trimmerSrc = new String(Files.readAllBytes(srcDir.resolve("MemoryTrimmer.java")), StandardCharsets.UTF_8);
            check(!trimmerSrc.contains("WindowManagerGlobal"),
                "MemoryTrimmer must remove blocked Android 10 hidden-API WindowManagerGlobal reflection");
            check(trimmerSrc.contains("WallpaperLoads.parkForBackground("),
                "MemoryTrimmer parks Home wallpaper when launcher moves to background");
            check(trimmerSrc.contains("WallpaperLoads.restoreFromBackground("),
                "MemoryTrimmer restores parked Home wallpaper on resume");

            String loadsSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperLoads.java")), StandardCharsets.UTF_8);
            check(loadsSrc.contains("Bitmap.Config.HARDWARE"),
                "WallpaperLoads promotes steady Home still wallpaper to Bitmap.Config.HARDWARE");
            check(loadsSrc.contains("Bitmap.Config.RGB_565"),
                "WallpaperLoads uses compact RGB_565 for 480x270 background standby placeholder");
            check(loadsSrc.contains("WallpaperTheme.rememberTone("),
                "WallpaperLoads caches software tone before HARDWARE promotion");
            check(loadsSrc.contains("toSoftwareCopy("),
                "WallpaperLoads exposes toSoftwareCopy for software/GL consumers");

            String themeSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperTheme.java")), StandardCharsets.UTF_8);
            check(themeSrc.contains("rememberTone(") && themeSrc.contains("Bitmap.Config.HARDWARE"),
                "WallpaperTheme caches and guards HARDWARE bitmaps against getPixel crash");

            String transSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperTransitionCrop.java")), StandardCharsets.UTF_8);
            check(transSrc.contains("public static void uploadTexture(") && transSrc.contains("Bitmap.Config.HARDWARE"),
                "WallpaperTransitionCrop.uploadTexture safely converts HARDWARE bitmaps for GLUtils.texImage2D");

            String avatarSrc = new String(Files.readAllBytes(srcDir.resolve("AvatarStore.java")), StandardCharsets.UTF_8);
            check(avatarSrc.contains("WallpaperLoads.toSoftwareCopy("),
                "AvatarStore safely handles HARDWARE wallpaper bitmap");

            String liveSrc = new String(Files.readAllBytes(srcDir.resolve("LiveWallpaper.java")), StandardCharsets.UTF_8);
            check(liveSrc.contains("WallpaperLoads.toSoftwareCopy("),
                "LiveWallpaper.initial safely handles HARDWARE wallpaper bitmap");

            String helperSrc = new String(Files.readAllBytes(srcDir.resolve("ControlPanelHelper.java")), StandardCharsets.UTF_8);
            check(helperSrc.contains("WallpaperLoads.isRestoring("),
                "ControlPanelHelper skips crossfade flash when restoring parked wallpaper");

            Path mainSmali = Paths.get("work", "smali", "com", "gathin", "tvhome", "MainActivity.smali");
            Path paperSmali = Paths.get("work", "smali", "com", "gathin", "tvhome", "PaperTransition.smali");
            if (requireFiles || Files.isRegularFile(mainSmali)) {
                String mSmali = new String(Files.readAllBytes(mainSmali), StandardCharsets.UTF_8);
                check(mSmali.contains("Llocal/launcherfix/MemoryTrimmer;->onResume(Lcom/gathin/tvhome/MainActivity;)V"),
                    "MainActivity.smali invokes MemoryTrimmer.onResume before wallpaperPlayer.update()");

                String pSmali = new String(Files.readAllBytes(paperSmali), StandardCharsets.UTF_8);
                check(pSmali.contains("Llocal/launcherfix/WallpaperTransitionCrop;->uploadTexture(ILandroid/graphics/Bitmap;)V"),
                    "PaperTransition.upload delegates to WallpaperTransitionCrop.uploadTexture");
            }
        }

        System.out.println("FIX191_HOST_TEST_OK passed=" + passed);
    }
}
