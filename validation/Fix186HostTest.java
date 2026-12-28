package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.186 (Safe file:// wallpaper import on Android 10):
 * 1) WallpaperMedia.isAllowedLocalFilePath / isBlockedInternalPath allow public storage & USB
 *    paths (/storage/emulated/0/Download/..., /sdcard/..., /mnt/media_rw/..., /data/media/0/...)
 *    while blocking private app sandboxes (/data/data/, /data/user/, /data/user_de/, dataDir),
 *    system directories (/data/system/, /data/misc/), and pseudo-filesystems (/proc/, /sys/, /dev/).
 * 2) Source invariants confirming WallpaperMedia.copy supports both content:// and sandbox-checked
 *    file:// URIs while still running post-open fd verification (verifyNotAppInternalFd + S_ISREG).
 */
public final class Fix186HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix186HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        final String pkg = "com.gathin.tvhome.liquid";
        final String dataCanon = "/data/user/0/" + pkg;

        // 1. Public storage & USB wallpaper paths MUST be allowed
        String[] allowed = {
            "/storage/emulated/0/Download/2fb0ecb07a84676e0f46bab4e2048a68 (1)_realcugan_Pro_3.0x_noise0_GPU.jpg",
            "/storage/emulated/0/Pictures/anime.png",
            "/storage/emulated/0/Wallpapers/loop.mp4",
            "/sdcard/Download/photo.webp",
            "/mnt/runtime/default/emulated/0/Download/photo.jpg",
            "/mnt/media_rw/1A2B-3C4D/wallpapers/4k.mp4",
            "/data/media/0/Download/photo.jpg"
        };
        for (String p : allowed) {
            check(WallpaperMedia.isAllowedLocalFilePath(p, dataCanon, pkg),
                "public wallpaper path must be allowed: " + p);
            check(!WallpaperMedia.isBlockedInternalPath(p, dataCanon, pkg),
                "public wallpaper path must not be blocked: " + p);
        }

        // 2. Private app sandboxes, system dirs, pseudo-fs & malformed paths MUST be blocked
        String[] blocked = {
            "",
            "relative/path.jpg",
            "/storage/emulated/0/Download/bad\0.jpg",
            "/data/user/0/com.gathin.tvhome.liquid",
            "/data/user/0/com.gathin.tvhome.liquid/shared_prefs/launcher_settings.xml",
            "/data/user/0/com.other.app/files/secret.png",
            "/data/user_de/0/com.gathin.tvhome.liquid/files/x.jpg",
            "/data/data/com.gathin.tvhome.liquid/files/live-wallpaper.mp4",
            "/data/data/com.android.providers.settings/databases/settings.db",
            "/data/system/users/0/settings_secure.xml",
            "/data/misc/wifi/WifiConfigStore.xml",
            "/proc/self/environ",
            "/sys/kernel/debug/x",
            "/dev/zero"
        };
        for (String p : blocked) {
            check(!WallpaperMedia.isAllowedLocalFilePath(p, dataCanon, pkg),
                "sensitive/invalid path must be blocked: " + p);
        }

        // 3. Source invariants
        Path mediaSrc = Paths.get("src", "local", "launcherfix", "WallpaperMedia.java");
        if (requireFiles || Files.isRegularFile(mediaSrc)) {
            String wm = new String(Files.readAllBytes(mediaSrc), StandardCharsets.UTF_8);
            check(wm.contains("\"file\".equals(scheme)"),
                "WallpaperMedia.copy explicitly handles file:// URIs from Android 10 gallery scans");
            check(wm.contains("verifyNotAppInternalFd("),
                "WallpaperMedia.copy retains post-open fd verification against symlink/TOCTOU");
            check(wm.contains("OsConstants.S_ISREG"),
                "WallpaperMedia.copy enforces regular-file check on opened file:// fd");
        }

        System.out.println("FIX186_HOST_TEST_OK passed=" + passed);
    }
}
