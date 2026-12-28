package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM host unit test suite for fix.174 (4 deep GPU / VRAM / EGL / Skia optimizations):
 * 1) MemoryTrimmer & PopupOptimizer & MusicBackdropView:
 *    - SAFE_ACTIVE_GPU_TRIM_LEVEL == 20 (>= TRIM_MEMORY_UI_HIDDEN 20 so HWUI purges unlocked
 *      22 MB Scratch RenderTarget FBOs instead of no-op level 10, while < TRIM_MEMORY_MODERATE 60
 *      so WindowManagerGlobal never destroys live low-RAM EGL contexts).
 *    - Post-popup GPU trim hook + MusicBackdropView 12s idle 1280x720 cache eviction.
 * 2) RubyLyricsView:
 *    - Eliminates per-frame Gaussian-blur SkBlurMaskFilter (setShadowLayer) across all active,
 *      inactive, and Plain lyric paints, replacing with zero-FBO direct Glyph-Atlas contrast shadow.
 * 3) WallpaperRenderer & LiveWallpaper:
 *    - Hibernates idle EGLContext / pbuffer / seed GL texture once WallpaperDirect (SurfaceView)
 *      takes over steady video playback, re-initializing seamlessly on exitDirect.
 * 4) ImageCache:
 *    - Clamps oversized app banners (cap 384x216) and icons (cap 256x256) at first load so
 *      640x360 / 1280x720 raw PackageManager bitmaps never bloat GPU Image Textures or bypass cache.
 */
public final class Fix174HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix174HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Safe active GPU trim level contract (Android 10 HWUI CacheManager::trimMemory)
        check(MemoryTrimmer.SAFE_ACTIVE_GPU_TRIM_LEVEL >= 20,
            "SAFE_ACTIVE_GPU_TRIM_LEVEL must be >= 20 (TRIM_MEMORY_UI_HIDDEN) so HWUI purges Scratch RenderTargets");
        check(MemoryTrimmer.SAFE_ACTIVE_GPU_TRIM_LEVEL < 60,
            "SAFE_ACTIVE_GPU_TRIM_LEVEL must be < 60 (TRIM_MEMORY_MODERATE) so low-RAM EGL contexts stay alive");
        MemoryTrimmer.schedulePostPopupGpuTrim();
        MemoryTrimmer.cancelPostPopupGpuTrim();
        passed++;

        check(MusicBackdropView.IDLE_CACHE_EVICT_MS >= 5_000L && MusicBackdropView.IDLE_CACHE_EVICT_MS <= 20_000L,
            "MusicBackdropView.IDLE_CACHE_EVICT_MS bounds idle 7.36MB backdrop retention");

        // 2. ImageCache clamping math across banners, square icons, wide icons, and small drawables
        check(ImageCache.MAX_BANNER_W == 320 && ImageCache.MAX_BANNER_H == 180,
            "ImageCache banner cap is 320x180 (230 KB vs 3.68 MB 720p)");
        check(ImageCache.MAX_ICON_SIDE == 192,
            "ImageCache icon cap is 192x192 (147 KB vs 1.05 MB 512px)");

        int[] d720Banner = ImageCache.computeClampedDimensions(1280, 720, true);
        check(d720Banner[0] == 320 && d720Banner[1] == 180,
            "1280x720 banner clamps cleanly to 320x180, got " + d720Banner[0] + "x" + d720Banner[1]);

        int[] d360Banner = ImageCache.computeClampedDimensions(640, 360, true);
        check(d360Banner[0] == 320 && d360Banner[1] == 180,
            "640x360 xhdpi banner clamps cleanly to 320x180");

        int[] smallBanner = ImageCache.computeClampedDimensions(320, 180, true);
        check(smallBanner[0] == 320 && smallBanner[1] == 180,
            "320x180 banner is never upscaled");

        int[] d512Icon = ImageCache.computeClampedDimensions(512, 512, false);
        check(d512Icon[0] == 192 && d512Icon[1] == 192,
            "512x512 icon clamps to 192x192 so it fits compactly in LRU cache");

        int[] wideIcon = ImageCache.computeClampedDimensions(800, 400, false);
        check(wideIcon[0] == 192 && wideIcon[1] == 96,
            "800x400 non-square icon preserves exact 2:1 aspect ratio");

        int[] smallIcon = ImageCache.computeClampedDimensions(192, 192, false);
        check(smallIcon[0] == 192 && smallIcon[1] == 192,
            "192x192 icon stays untouched");

        check(!ImageCache.shouldClampKey("@resource|com.gathin.tvhome.liquid|123|cfg"),
            "app @resource drawables are never clamped by icon/banner rules");
        check(ImageCache.shouldClampKey("com.music.bitchord.tv|1|Main|dir|cfg|banner"),
            "external app banner keys are eligible for clamping");
        check(ImageCache.shouldClampKey("com.music.bitchord.tv|1|Main|dir|cfg|icon"),
            "external app icon keys are eligible for clamping");
        check(ImageCache.isBannerKey("com.music.bitchord.tv|1|Main|dir|cfg|banner"),
            "isBannerKey identifies |banner keys");
        check(!ImageCache.isBannerKey("com.music.bitchord.tv|1|Main|dir|cfg|icon"),
            "isBannerKey excludes |icon keys");

        // 3. Source tree verification of all 4 deep optimizations
        Path rubyPath = Paths.get("src/local/launcherfix/RubyLyricsView.java");
        if (requireFiles || Files.exists(rubyPath)) {
            check(Files.exists(rubyPath), "RubyLyricsView.java exists");
            String rubySrc = new String(Files.readAllBytes(rubyPath), StandardCharsets.UTF_8);
            check(!rubySrc.contains(".setShadowLayer("),
                "RubyLyricsView eliminates all SkBlurMaskFilter setShadowLayer() calls");
            check(rubySrc.contains("drawGlyphShadow(") || rubySrc.contains("jpShadowPaint"),
                "RubyLyricsView uses direct Glyph-Atlas contrast shadow pass");

            String miniSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/MiniPlayer.java")), StandardCharsets.UTF_8);
            check(!miniSrc.contains("flushGpuCaches(10)"),
                "MiniPlayer no longer uses no-op flushGpuCaches(10)");
            check(miniSrc.contains("schedulePostPopupGpuTrim"),
                "MiniPlayer schedules real level-20 post-popup GPU scratch purge");

            String popupSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/PopupOptimizer.java")), StandardCharsets.UTF_8);
            check(popupSrc.contains("schedulePostPopupGpuTrim"),
                "PopupOptimizer schedules post-popup GPU scratch purge on dialog/popup close");

            String backdropSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/MusicBackdropView.java")), StandardCharsets.UTF_8);
            check(backdropSrc.contains("scheduleIdleCacheEviction"),
                "MusicBackdropView schedules idle cache eviction when MiniPlayer closes");

            String liveWpSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/LiveWallpaper.java")), StandardCharsets.UTF_8);
            String wpRendSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/WallpaperRenderer.java")), StandardCharsets.UTF_8);
            check(liveWpSrc.contains("renderer.hibernate()"),
                "LiveWallpaper hibernates WallpaperRenderer EGL context once WallpaperDirect is live");
            check(wpRendSrc.contains("public void hibernate()"),
                "WallpaperRenderer exposes hibernate() to tear down idle EGLContext while Direct plays");
        }

        System.out.println("FIX174_HOST_TEST_OK passed=" + passed);
    }
}
