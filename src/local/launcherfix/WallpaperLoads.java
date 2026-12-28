package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.util.Log;
import android.view.View;
import com.gathin.tvhome.MainActivity;
import com.gathin.tvhome.WallpaperPlayer;
import java.io.File;
import java.util.WeakHashMap;

/**
 * Selection identity, HARDWARE bitmap promotion for steady Home still wallpapers,
 * and background parking (480x270 RGB_565 standby placeholder) when Home is hidden.
 */
public final class WallpaperLoads {
    static final int PARK_WIDTH = 480;
    static final int PARK_HEIGHT = 270;

    private static final WeakHashMap<WallpaperPlayer, String> PARKED = new WeakHashMap<>();
    private static final WeakHashMap<WallpaperPlayer, Boolean> RESTORING = new WeakHashMap<>();

    private WallpaperLoads() {}

    public static void invalidate(WallpaperPlayer player) {
        if (player == null) return;
        synchronized (PARKED) {
            PARKED.remove(player);
            RESTORING.remove(player);
        }
        LiveWallpaper.imageInvalidated(player);
        player.selectionGeneration++;
        player.displayedPath = null;
        player.transitioning = false;
    }

    public static boolean isParked(WallpaperPlayer player) {
        if (player == null) return false;
        synchronized (PARKED) {
            return PARKED.containsKey(player);
        }
    }

    public static boolean isRestoring(WallpaperPlayer player) {
        if (player == null) return false;
        synchronized (PARKED) {
            return Boolean.TRUE.equals(RESTORING.get(player));
        }
    }

    public static boolean isDisplayed(WallpaperPlayer player, File file) {
        return player != null && file != null
            && player.current != null && !player.current.isRecycled()
            && !isParked(player) && !isRestoring(player)
            && file.getAbsolutePath().equals(player.displayedPath);
    }

    public static void cancelTransition(WallpaperPlayer player) {
        if (player == null || !player.transitioning) return;
        invalidate(player);
        if (!player.closed && player.active && player.enabled) player.update();
    }

    /**
     * Promotes a decoded software still wallpaper to Bitmap.Config.HARDWARE (API 26+) so Home keeps
     * only one GPU-resident copy instead of duplicating ~8.3 MB in Native Heap + ~8.3 MB in GPU texture.
     * Samples and remembers WallpaperTheme.Tone before recycling the software copy.
     */
    static Bitmap promoteForDisplay(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return bitmap;
        if (Build.VERSION.SDK_INT < 26 || bitmap.getConfig() == Bitmap.Config.HARDWARE) {
            return bitmap;
        }
        WallpaperTheme.Tone tone = WallpaperTheme.sample(bitmap);
        try {
            Bitmap hw = bitmap.copy(Bitmap.Config.HARDWARE, false);
            if (hw != null && hw != bitmap) {
                WallpaperTheme.rememberTone(hw, tone);
                bitmap.recycle();
                return hw;
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            Log.w("TvHome.Wallpaper", "Hardware bitmap promotion unavailable; keeping software", error);
        }
        return bitmap;
    }

    /** Returns an ARGB_8888 software copy when source is a HARDWARE bitmap; callers recycle only if != source. */
    static Bitmap toSoftwareCopy(Bitmap source) {
        if (source == null || source.isRecycled()) return null;
        if (Build.VERSION.SDK_INT >= 26 && source.getConfig() == Bitmap.Config.HARDWARE) {
            try {
                return source.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException | OutOfMemoryError error) {
                Log.w("TvHome.Wallpaper", "Cannot copy HARDWARE wallpaper to software", error);
                return null;
            }
        }
        return source;
    }

    /** Decodes a compact 480x270 RGB_565 standby bitmap (~259 KB) directly from disk with zero 1080p intermediate. */
    static Bitmap decodeStandby(File file, int targetW, int targetH) {
        if (file == null || !file.isFile() || targetW < 1 || targetH < 1) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int srcW = bounds.outWidth;
            int srcH = bounds.outHeight;
            if (srcW <= 0 || srcH <= 0) return null;
            int sample = 1;
            while (sample < 32768 && srcW / (sample * 2) >= targetW && srcH / (sample * 2) >= targetH) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap rough = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (rough == null) return null;
            try {
                int rw = rough.getWidth(), rh = rough.getHeight();
                if (rw <= 0 || rh <= 0) return null;
                float scale = Math.max(targetW / (float) rw, targetH / (float) rh);
                int cropW = Math.min(rw, Math.max(1, Math.round(targetW / scale)));
                int cropH = Math.min(rh, Math.max(1, Math.round(targetH / scale)));
                int cropX = Math.max(0, (rw - cropW) / 2);
                int cropY = Math.max(0, (rh - cropH) / 2);
                Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565);
                Canvas canvas = new Canvas(out);
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                canvas.drawBitmap(rough, new Rect(cropX, cropY, cropX + cropW, cropY + cropH),
                    new Rect(0, 0, targetW, targetH), paint);
                return out;
            } finally {
                if (!rough.isRecycled()) rough.recycle();
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            Log.w("TvHome.Wallpaper", "Standby wallpaper decode skipped", error);
            return null;
        }
    }

    /**
     * Releases the 1080p Home wallpaper when MainActivity is hidden in the background, swapping in a
     * 480x270 RGB_565 standby placeholder (~259 KB) so returning Home never flashes black.
     */
    public static boolean parkForBackground(final MainActivity activity) {
        if (activity == null || activity.started || activity.isDestroyed() || activity.isFinishing()) return false;
        final WallpaperPlayer player = activity.wallpaperPlayer;
        if (player == null || player.closed || !player.enabled || player.transitioning
                || LiveWallpaper.blocksImages(player) || isParked(player)) {
            return false;
        }
        final Bitmap full = player.current;
        if (full == null || full.isRecycled()) return false;
        if (full.getWidth() <= PARK_WIDTH && full.getHeight() <= PARK_HEIGHT) return false;

        final String path = player.displayedPath;
        final long gen = player.selectionGeneration;
        final WallpaperTheme.Tone tone = WallpaperTheme.sample(full);
        final File sourceFile = (path != null && !path.isEmpty()) ? new File(path) : null;

        if (sourceFile != null && sourceFile.isFile()
                && player.decoder != null && !player.decoder.isShutdown() && player.root != null) {
            try {
                player.decoder.execute(() -> {
                    final Bitmap standby = decodeStandby(sourceFile, PARK_WIDTH, PARK_HEIGHT);
                    player.root.post(() -> {
                        if (activity.started || activity.isDestroyed() || activity.isFinishing()
                                || player.closed || !player.enabled || player.transitioning
                                || LiveWallpaper.blocksImages(player)
                                || player.selectionGeneration != gen || player.current != full || isParked(player)) {
                            if (standby != null && !standby.isRecycled()) standby.recycle();
                            return;
                        }
                        applyParkedPlaceholder(player, full, standby, path, tone);
                    });
                });
                return true;
            } catch (RuntimeException ignored) {}
        }
        applyParkedPlaceholder(player, full, null, path, tone);
        return true;
    }

    static void applyParkedPlaceholder(WallpaperPlayer player, Bitmap full, Bitmap standby,
                                       String path, WallpaperTheme.Tone tone) {
        if (player == null) {
            if (standby != null && !standby.isRecycled()) standby.recycle();
            return;
        }
        if (player.root != null) {
            View overlay = player.root.findViewWithTag("wallpaper_transition_overlay");
            if (overlay != null) {
                overlay.animate().cancel();
                if (overlay instanceof android.widget.ImageView) {
                    ((android.widget.ImageView) overlay).setImageDrawable(null);
                }
                player.root.removeView(overlay);
            }
        }
        if (standby != null && !standby.isRecycled()) {
            if (tone != null) WallpaperTheme.rememberTone(standby, tone);
            player.current = standby;
            if (player.image != null) player.image.setImageBitmap(standby);
        } else {
            player.current = null;
            if (player.image != null) player.image.setImageDrawable(null);
            if (player.root != null) player.root.setBackgroundColor(player.backgroundColor);
        }
        synchronized (PARKED) {
            PARKED.put(player, path != null ? path : "");
            RESTORING.remove(player);
        }
        if (full != null && full != standby && !full.isRecycled()) {
            full.recycle();
        }
    }

    /**
     * Marks a parked player for seamless full-res reload on MainActivity resume.
     * Keeps the 480x270 standby image visible until the full 1080p decode finishes (zero black flash)
     * and leaves player.displayed untouched so wallpaper rotation never skips ahead.
     */
    public static boolean restoreFromBackground(WallpaperPlayer player) {
        if (player == null) return false;
        synchronized (PARKED) {
            if (PARKED.remove(player) == null) return false;
            RESTORING.put(player, Boolean.TRUE);
            return true;
        }
    }

    public static boolean commitTransition(WallpaperPlayer player, Bitmap bitmap, File file, long generation) {
        if (player.closed || !player.transitioning || generation != player.selectionGeneration
                || !player.files.contains(file) || bitmap == null || bitmap.isRecycled()) return false;
        synchronized (PARKED) {
            PARKED.remove(player);
            RESTORING.remove(player);
        }
        Bitmap displayBitmap = promoteForDisplay(bitmap);
        player.displayed = file.getName();
        player.displayedPath = file.getAbsolutePath();
        player.enabled = true;
        LiveWallpaperPicker.rememberImage(player.root.getContext(), file);
        player.preferences.edit().putString("image", player.displayed).putLong("changed", System.currentTimeMillis()).apply();
        // The shader already transitioned; publish preview/colors without another crossfade.
        try {
            player.show(displayBitmap);
            player.showCaption(true);
        } finally {
            player.transitioning = false;
        }
        return true;
    }

    public static void complete(WallpaperPlayer player, Bitmap bitmap, File file,
                                String previous, long changed, long generation) {
        player.loading = false;
        if (player.closed || player.transitioning || !player.active || !player.enabled
                || LiveWallpaper.blocksImages(player)
                || generation != player.selectionGeneration || !player.files.contains(file)) {
            if (bitmap != null) bitmap.recycle();
            if (!player.closed && player.active && player.enabled) player.update();
            return;
        }
        if (bitmap == null) {
            player.files.remove(file);
            Log.w("TvHome.Wallpaper", "Skipping unreadable image: " + file.getName());
            LiveWallpaper.imageFilesChanged(player);
            player.update();
            return;
        }
        if (LiveWallpaper.completeImage(player, bitmap, file, previous, changed, generation)) return;
        publish(player, bitmap, file, previous, changed);
    }

    /** Shared final publication, also used after a video/image shader handoff. */
    static void publish(WallpaperPlayer player, Bitmap bitmap, File file, String previous, long changed) {
        LiveWallpaperPicker.rememberImage(player.root.getContext(), file);
        Bitmap displayBitmap = promoteForDisplay(bitmap);
        try {
            player.show(displayBitmap);
        } finally {
            synchronized (PARKED) {
                PARKED.remove(player);
                RESTORING.remove(player);
            }
        }
        player.displayed = file.getName();
        player.displayedPath = file.getAbsolutePath();
        player.showCaption(true);
        if (!player.displayed.equals(previous) || changed == 0) {
            player.preferences.edit().putString("image", player.displayed)
                .putLong("changed", System.currentTimeMillis()).apply();
        }
    }
}
