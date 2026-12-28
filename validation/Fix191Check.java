package local.launcherfix;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.widget.FrameLayout;
import android.widget.ImageView;
import com.gathin.tvhome.WallpaperPlayer;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * On-device Android ART verification suite for fix.191:
 * 1) Runs Fix191HostTest invariants.
 * 2) Exercises real Bitmap.Config.HARDWARE promotion (WallpaperLoads.promoteForDisplay),
 *    verifying remembered WallpaperTheme.Tone, zero getPixel crash, AvatarStore.normalize compatibility,
 *    and WallpaperLoads.toSoftwareCopy round-trip.
 * 3) Exercises real 1920x1080 JPEG -> 480x270 RGB_565 standby placeholder decode (259,200 bytes = 32x smaller).
 * 4) Exercises full background parking & restore state machine (applyParkedPlaceholder -> isParked ->
 *    isDisplayed=false -> restoreFromBackground -> isRestoring -> invalidate).
 * 5) Exercises ImageCache tightened 320x180 banner & 192x192 icon clamping + MemoryTrimmer public-API flush.
 */
public final class Fix191Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix191Check failed: " + msg);
        cases++;
    }

    private static Context resolveSystemContext() throws Exception {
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
        return (Context) getSysCtx.invoke(thread);
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix191HostTest.main(new String[0]);
        cases++;

        Context ctx = resolveSystemContext();

        // 1. Hardware bitmap promotion + WallpaperTheme remembered tone + AvatarStore + toSoftwareCopy
        Bitmap swSrc = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        swSrc.eraseColor(0xff1e7ad9); // vivid ocean blue
        WallpaperTheme.Tone expectedTone = WallpaperTheme.sample(swSrc);
        Bitmap promoted = WallpaperLoads.promoteForDisplay(swSrc);
        boolean isHw = Build.VERSION.SDK_INT >= 26 && promoted.getConfig() == Bitmap.Config.HARDWARE;
        check(promoted != null && !promoted.isRecycled(), "promoteForDisplay returns live bitmap");
        if (isHw) {
            check(swSrc.isRecycled(), "software source bitmap is recycled after HARDWARE promotion");
        }
        WallpaperTheme.Tone fromPromoted = WallpaperTheme.sample(promoted);
        check(expectedTone.equals(fromPromoted),
            "WallpaperTheme.sample preserves exact tone for promoted/HARDWARE bitmap");

        Bitmap swCopy = WallpaperLoads.toSoftwareCopy(promoted);
        check(swCopy != null && !swCopy.isRecycled() && swCopy.getConfig() == Bitmap.Config.ARGB_8888,
            "toSoftwareCopy produces readable ARGB_8888 software bitmap");
        if (swCopy != promoted) swCopy.recycle();

        Bitmap avatar = AvatarStore.normalize(promoted, 1);
        check(avatar != null && !avatar.isRecycled() && avatar.getWidth() == 256 && avatar.getHeight() == 256,
            "AvatarStore.normalize succeeds on HARDWARE wallpaper bitmap");
        avatar.recycle();

        // 2. Real 1920x1080 JPEG -> 480x270 RGB_565 standby decode (259,200 bytes = 32x reduction)
        File root = new File("/data/local/tmp/liquid-val191/test-env");
        deleteTree(root);
        root.mkdirs();
        Bitmap standby = null;
        try {
            File fullJpeg = new File(root, "wall_1080p.jpg");
            Bitmap full1080 = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
            try (FileOutputStream fos = new FileOutputStream(fullJpeg)) {
                full1080.eraseColor(0xff2a5d9f);
                full1080.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            } finally {
                full1080.recycle();
            }

            standby = WallpaperLoads.decodeStandby(fullJpeg, WallpaperLoads.PARK_WIDTH, WallpaperLoads.PARK_HEIGHT);
            check(standby != null && !standby.isRecycled(), "decodeStandby returns valid standby bitmap");
            check(standby.getWidth() == 480 && standby.getHeight() == 270,
                "standby dimensions must be 480x270, got " + standby.getWidth() + "x" + standby.getHeight());
            check(standby.getConfig() == Bitmap.Config.RGB_565,
                "standby must use compact RGB_565, got " + standby.getConfig());
            check(standby.getAllocationByteCount() == 480 * 270 * 2,
                "standby byte size must be 259200 B, got " + standby.getAllocationByteCount());

            // 3. Full park -> restore -> invalidate state machine on WallpaperPlayer
            WallpaperPlayer player = new WallpaperPlayer(ctx, new FrameLayout(ctx), null);
            player.root = new FrameLayout(ctx);
            player.image = new ImageView(ctx);
            player.root.addView(player.image);
            player.enabled = true;
            player.active = true;
            player.displayed = fullJpeg.getName();
            player.displayedPath = fullJpeg.getAbsolutePath();
            player.current = promoted;
            player.image.setImageBitmap(promoted);

            check(WallpaperLoads.isDisplayed(player, fullJpeg), "full wallpaper reports isDisplayed=true before park");
            check(!WallpaperLoads.isParked(player) && !WallpaperLoads.isRestoring(player), "clean initial state");

            WallpaperLoads.applyParkedPlaceholder(player, promoted, standby, fullJpeg.getAbsolutePath(), expectedTone);
            check(promoted.isRecycled(), "full wallpaper bitmap is recycled immediately upon background park");
            check(player.current == standby && !standby.isRecycled(), "standby placeholder installed on player");
            check(WallpaperLoads.isParked(player), "player marked parked");
            check(!WallpaperLoads.isDisplayed(player, fullJpeg), "parked standby must NOT report isDisplayed=true");
            check(expectedTone.equals(WallpaperTheme.sample(standby)), "parked standby remembers exact theme tone");

            check(WallpaperLoads.restoreFromBackground(player), "restoreFromBackground transitions parked -> restoring");
            check(!WallpaperLoads.isParked(player) && WallpaperLoads.isRestoring(player),
                "player stays in restoring state until full-res reload completes");
            check(player.current == standby && !standby.isRecycled(),
                "standby remains visible during restore (zero black flash)");
            check(!WallpaperLoads.isDisplayed(player, fullJpeg),
                "isDisplayed stays false during restore so update() reloads 1080p");
            check(fullJpeg.getName().equals(player.displayed),
                "player.displayed preserved so wallpaper rotation does not jump");

            WallpaperLoads.invalidate(player);
            check(!WallpaperLoads.isParked(player) && !WallpaperLoads.isRestoring(player),
                "invalidate clears both parked and restoring flags");
        } finally {
            if (standby != null && !standby.isRecycled()) standby.recycle();
            if (!promoted.isRecycled()) promoted.recycle();
            deleteTree(root);
        }

        // 4. ImageCache tightened clamping & MemoryTrimmer public-API flush
        Bitmap b720 = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Bitmap i512 = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        try {
            Drawable dB = ImageCache.clampDrawable(ctx.getResources(), "pkg|1|A|dir|cfg|banner",
                new BitmapDrawable(ctx.getResources(), b720));
            Bitmap cb = ((BitmapDrawable) dB).getBitmap();
            check(cb.getWidth() == 320 && cb.getHeight() == 180, "clamped banner 320x180");

            Drawable dI = ImageCache.clampDrawable(ctx.getResources(), "pkg|1|A|dir|cfg|icon",
                new BitmapDrawable(ctx.getResources(), i512));
            Bitmap ci = ((BitmapDrawable) dI).getBitmap();
            check(ci.getWidth() == 192 && ci.getHeight() == 192, "clamped icon 192x192");

            MemoryTrimmer.flushGpuCaches(20);
            MemoryTrimmer.flushGpuCaches(40);
            cases++;
        } finally {
            b720.recycle();
            i512.recycle();
            ImageCache.trim(20);
        }

        System.out.println("FIX191_CHECK_OK cases=" + cases + " hw_promoted=" + isHw);
    }
}
