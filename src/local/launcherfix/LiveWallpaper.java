package local.launcherfix;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.util.Log;
import android.view.PixelCopy;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.gathin.tvhome.ControlCenter;
import com.gathin.tvhome.MainActivity;
import com.gathin.tvhome.PaperTransition;
import com.gathin.tvhome.WallpaperPlayer;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.Locale;

/** UI ownership of the single GPU wallpaper output. Video frames never pass through a Bitmap. */
public final class LiveWallpaper {
    public static final String TAG = "launcher_live_wallpaper";
    private static WeakReference<MainActivity> home = new WeakReference<>(null);
    private static Host host;
    private static boolean pickingVideo;
    private static long sequence;
    private static final long DIRECT_SETTLE_MS = 800L;

    private LiveWallpaper() {}

    public static Bitmap preview(Activity owner) {
        Host current = host;
        if (current == null || current.activity != owner || current.closed || !current.video) return null;
        if (current.preview != null && !current.preview.isRecycled()) return current.preview;
        if (!current.frameAvailable || current.previewAttempted || !current.output.isAvailable()) return null;
        int width = current.output.getWidth(), height = current.output.getHeight();
        if (width < 1 || height < 1) return null;
        float scale = Math.min(1f, Math.min(480f / width, 270f / height));
        try {
            Bitmap captured = current.output.getBitmap(Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)));
            if (captured != null) {
                current.preview = captured;
                current.previewAttempted = true;
            } else if (!current.output.isAvailable()) {
                current.previewAttempted = true;
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            current.previewAttempted = true;
            Log.w("TvHome.LiveWallpaper", "Could not capture wallpaper preview", error);
        }
        return current.preview;
    }

    /**
     * Drop-in for PixelCopy.request(Window, ...): a window copy never contains a SurfaceView layer,
     * so while the direct video underlay is showing, compose its frame beneath the window copy.
     */
    public static void copyWindow(Window window, Bitmap dest, PixelCopy.OnPixelCopyFinishedListener done,
                                  Handler handler) {
        Host current = host;
        WallpaperDirect direct = current != null && !current.closed ? current.direct : null;
        if (direct != null && window != null && window == current.activity.getWindow()
                && direct.isShowing()) {
            direct.copyWindow(window, dest, done, handler);
        } else {
            PixelCopy.request(window, dest, done, handler);
        }
    }

    public static boolean blocksImages(WallpaperPlayer player) {
        return player != null && player.root != null
            && (LiveWallpaperPicker.isEnabled(player.root.getContext())
                || (pickingVideo && home.get() != null && home.get().wallpaperPlayer == player));
    }

    public static boolean picking() { return pickingVideo; }

    public static boolean isPlaying(Context context, File file) {
        return file != null && host != null && host.activity == owner(context) && !host.closed
            && !host.failed && !host.waitingImage && (host.video || host.pendingVideo)
            && file.getAbsolutePath().equals(host.videoPath);
    }

    public static boolean hasVideoVisual(Context context) {
        MainActivity activity = owner(context);
        return (host != null && host.activity == activity && !host.closed
                && (host.video || host.waitingImage || host.pendingVideo))
            || (context != null && LiveWallpaperPicker.isEnabled(context));
    }

    public static void onResume(MainActivity activity) {
        if (!valid(activity)) return;
        home = new WeakReference<>(activity);
        if (host != null && host.activity != activity) dispose();
        if (host == null && LiveWallpaperPicker.isEnabled(activity) && !pickingVideo)
            requestVideo(activity, false);
        if (host != null) {
            host.renderer.setResumed(true);
            if (host.direct != null) {
                host.direct.resume();
            } else if (host.directFailedPath != null) {
                // A failure is scoped to one resume: retry Direct for a steady GL video.
                host.directFailedPath = null;
                final Host retry = host;
                final long token = retry.token;
                retry.output.postDelayed(() -> retry.enterDirect(token), DIRECT_SETTLE_MS);
            }
            if (host.waitingImage && host.commit == null && !blocksImages(activity.wallpaperPlayer)
                    && activity.wallpaperPlayer.files.isEmpty()) imageFilesChanged(activity.wallpaperPlayer);
        }
    }

    public static void onPause(MainActivity activity) {
        if (host != null && host.activity == activity) {
            host.renderer.setResumed(false);
            if (host.direct != null) host.direct.pause();
        }
    }

    /** Coordinates video wallpaper pause/grace-release when an opaque full-screen dialog hides Home's decorView. */
    public static void onHomeHidden(Activity owner, boolean hidden) {
        MainActivity activity = owner(owner);
        if (activity == null) return;
        if (hidden) {
            onPause(activity);
        } else if (activity.started) {
            onResume(activity);
        }
    }

    public static void onDestroy(MainActivity activity) {
        if (host != null && host.activity == activity) dispose();
        if (home.get() == activity) { home.clear(); pickingVideo = false; }
    }

    public static void refresh(Activity owner) {
        MainActivity activity = owner(owner);
        if (activity == null) return;
        home = new WeakReference<>(activity);
        pickingVideo = false;
        if (LiveWallpaperPicker.isEnabled(activity)) {
            requestVideo(activity, true);
        } else {
            prepareImageSelection(activity);
            WallpaperPlayer player = activity.wallpaperPlayer;
            WallpaperLoads.invalidate(player);
            if (player.active) {
                if (!player.enabled || player.files.isEmpty()) imageFilesChanged(player);
                else player.update();
            }
        }
        changed(activity);
    }

    private static void requestVideo(MainActivity activity, boolean animate) {
        if (host != null && (host.activity != activity || host.failed)) dispose();
        if (host == null) host = new Host(activity);
        Host current = host;
        current.output.setOpaque(false);
        current.waitingImage = false;
        current.commit = null;
        current.pendingVideo = true;
        current.token = ++sequence;
        current.preview = null;
        current.previewAttempted = false;
        current.frameAvailable = false;
        current.animate = animate && animations(activity);
        File videoFile = LiveWallpaperPicker.selectedFile(activity);
        current.videoPath = videoFile == null ? null : videoFile.getAbsolutePath();
        WallpaperPlayer player = activity.wallpaperPlayer;
        WallpaperLoads.invalidate(player);
        player.showCaption(false);
        current.renderer.setResumed(player.active);
        final long token = current.token;
        final boolean animate2 = current.animate;
        final String effect = PaperTransition.chosen(activity);
        current.exitDirect(() -> {
            if (!current.closed && current.token == token) current.renderer.video(videoFile, token, animate2, effect);
        });
    }

    /** Keep the outgoing decoder playing until the chosen image has actually reached the output. */
    public static boolean prepareImageSelection(Context context) {
        MainActivity activity = owner(context);
        if (activity == null || !hasVideoVisual(activity)) return false;
        pickingVideo = false;
        if (host != null && host.activity == activity) {
            host.token = ++sequence;
            host.commit = null;
            host.pendingVideo = false;
            host.waitingImage = true;
            host.renderer.cancelPending();
        }
        return true;
    }

    public static void beginVideoPick(Activity owner) {
        MainActivity activity = owner(owner);
        if (activity == null) return;
        home = new WeakReference<>(activity);
        pickingVideo = true;
        // The renderer pins the old file descriptor. Atomic import cannot change its source.
    }

    public static void cancelVideoPick(Activity owner) {
        cancelVideoPick(owner, true);
    }

    public static void cancelVideoPick(Activity owner, boolean resumeIfActive) {
        MainActivity activity = owner(owner);
        pickingVideo = false;
        if (!resumeIfActive || activity == null || !activity.started || !activity.wallpaperPlayer.active) return;
        onResume(activity);
        if (!LiveWallpaperPicker.isEnabled(activity)) activity.wallpaperPlayer.update();
    }

    public static void imageInvalidated(WallpaperPlayer player) {
        if (host == null || host.activity.wallpaperPlayer != player || !host.waitingImage
                || host.commit == null) return;
        host.token = ++sequence;
        host.commit = null;
        host.renderer.cancelPending();
    }

    public static boolean completeImage(WallpaperPlayer player, Bitmap bitmap, File file,
                                        String previous, long changed, long generation) {
        Host current = host;
        if (current == null || current.activity.wallpaperPlayer != player || !current.waitingImage
                || pickingVideo || LiveWallpaperPicker.isEnabled(current.activity)) return false;
        current.image(bitmap, () -> {
            if (player.closed || generation != player.selectionGeneration
                    || !player.files.contains(file) || blocksImages(player)) return false;
            player.transitioning = true;
            try { WallpaperLoads.publish(player, bitmap, file, previous, changed); }
            finally { player.transitioning = false; }
            return true;
        });
        return true;
    }

    public static void imageFilesChanged(WallpaperPlayer player) {
        Host current = host;
        if (current == null || player == null || current.activity.wallpaperPlayer != player
                || !current.waitingImage || blocksImages(player) || !player.files.isEmpty()) return;
        long generation = player.selectionGeneration;
        current.image(blank(player.backgroundColor), () -> {
            if (player.closed || generation != player.selectionGeneration || blocksImages(player)) return false;
            player.transitioning = true;
            try {
                player.show(null);
                player.root.setBackgroundColor(player.backgroundColor);
                player.showCaption(false);
            } finally { player.transitioning = false; }
            return true;
        });
    }

    private static boolean valid(MainActivity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed()
            && activity.root != null && activity.wallpaperPlayer != null;
    }

    private static MainActivity owner(Context context) {
        MainActivity activity = context instanceof MainActivity ? (MainActivity) context : home.get();
        if (!valid(activity)) activity = home.get();
        return valid(activity) ? activity : null;
    }

    private static boolean animations(MainActivity activity) {
        return activity.started && activity.animations && !activity.reducedMotion;
    }

    private static void changed(MainActivity activity) {
        View clock = activity.root.findViewWithTag(ControlPanelHelper.TAG_CLOCK_PILL);
        if (clock != null) clock.invalidate();
        WallpaperPreview.videoChanged(activity);
    }

    private static Bitmap blank(int color) {
        Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        return bitmap;
    }

    private static Bitmap initial(MainActivity activity) {
        Bitmap current = activity.wallpaperPlayer.current;
        if (current != null && !current.isRecycled()) {
            Bitmap sw = WallpaperLoads.toSoftwareCopy(current);
            if (sw != null && !sw.isRecycled()) {
                try {
                    float scale = Math.min(1f, Math.min(1280f / sw.getWidth(), 720f / sw.getHeight()));
                    Bitmap resized = Bitmap.createScaledBitmap(sw, Math.max(1, Math.round(sw.getWidth() * scale)),
                        Math.max(1, Math.round(sw.getHeight() * scale)), true);
                    if (resized == sw) {
                        return sw != current ? sw : sw.copy(Bitmap.Config.ARGB_8888, false);
                    }
                    if (sw != current && !sw.isRecycled()) sw.recycle();
                    return resized;
                } catch (RuntimeException | OutOfMemoryError error) {
                    if (sw != current && !sw.isRecycled()) sw.recycle();
                    Log.w("TvHome.LiveWallpaper", "Could not seed wallpaper output", error);
                }
            }
        }
        return blank(activity.wallpaperPlayer.backgroundColor);
    }

    private static void dispose() {
        Host previous = host;
        host = null;
        if (previous != null) previous.close();
    }

    private interface Commit { boolean run(); }

    private static final class Host implements WallpaperRenderer.Listener {
        final MainActivity activity;
        final TextureView output;
        final WallpaperRenderer renderer;
        long token;
        boolean video, pendingVideo, waitingImage, closed, failed, frameAvailable, previewAttempted, animate;
        Bitmap preview;
        Commit commit;
        String videoPath;
        WallpaperDirect direct;
        boolean directLive, exiting;
        /** Video whose Direct playback failed in this resume; it stays on GL until the next resume. */
        String directFailedPath;
        final java.util.ArrayList<Runnable> afterExit = new java.util.ArrayList<>();

        Host(MainActivity activity) {
            this.activity = activity;
            output = new TextureView(activity);
            output.setTag(TAG);
            output.setOpaque(false);
            output.setFocusable(false);
            output.setClickable(false);
            output.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            renderer = new WallpaperRenderer(activity, output, this);
            int index = activity.root.indexOfChild(activity.wallpaperPlayer.image);
            activity.root.addView(output, index < 0 ? 0 : index + 1, new FrameLayout.LayoutParams(-1, -1));
            renderer.image(initial(activity), 0, false, PaperTransition.chosen(activity));
        }

        void image(Bitmap target, Commit publish) {
            output.setOpaque(false);
            token = ++sequence;
            commit = publish;
            pendingVideo = false;
            waitingImage = true;
            animate = animations(activity);
            activity.wallpaperPlayer.transitioning = true;
            if (failed) { onComplete(token); return; }
            final long expected = token;
            final boolean animated = animate;
            final String effect = PaperTransition.chosen(activity);
            exitDirect(() -> {
                if (!closed && token == expected) renderer.image(target, expected, animated, effect);
            });
        }

        @Override public void onReady(long value) {
            if (closed || host != this || value != token) return;
            if (pendingVideo) activity.wallpaperPlayer.transitioning = true;
            if (animate) CrystalSoundEngine.playWallpaperApply(activity);
        }

        @Override public void onComplete(long value) {
            if (closed || host != this || value != token) return;
            if (pendingVideo) {
                pendingVideo = false;
                video = true;
                waitingImage = false;
                frameAvailable = true;
                // Only the completed video output guarantees full coverage and alpha=1.
                output.setOpaque(true);
                activity.wallpaperPlayer.transitioning = false;
                changed(activity);
                output.post(() -> {
                    if (closed || host != this || !video) return;
                    WallpaperIcons.refreshFromHome(activity);
                    ControlCenter center = ControlPanelHelper.getActiveCenter();
                    if (center != null && center.open) WallpaperTheme.applyCurrent(center);
                });
                final long completed = value;
                output.postDelayed(() -> enterDirect(completed), DIRECT_SETTLE_MS);
            } else if (commit != null) {
                Commit publish = commit;
                commit = null;
                if (!publish.run()) {
                    activity.wallpaperPlayer.transitioning = false;
                    activity.wallpaperPlayer.update();
                    return;
                }
                video = false;
                waitingImage = false;
                changed(activity);
                // Keep the identical GPU frame until ImageView has drawn the committed image.
                output.postOnAnimation(() -> output.postOnAnimation(() -> {
                    if (!closed && host == this && token == value && !waitingImage && !pendingVideo) dispose();
                }));
            }
        }

        @Override public void onError(long value, Exception error) {
            if (closed || host != this || (value != token && value != 0)) return;
            if (direct != null || directLive) {
                Log.w("TvHome.LiveWallpaper", "GL renderer error ignored while direct playback owns the video", error);
                return;
            }
            Log.w("TvHome.LiveWallpaper", "Wallpaper renderer failed", error);
            failed = true;
            if (waitingImage && commit != null) {
                onComplete(token);
                return;
            }
            LiveWallpaperPicker.disable(activity);
            if (valid(activity)) Toast.makeText(activity, "vi".equals(Locale.getDefault().getLanguage())
                ? "Không phát được video. Đã quay lại hình nền ảnh."
                : "Cannot play this video. Restored image wallpaper.", Toast.LENGTH_LONG).show();
        }

        /** Hand a steady GL video to the SurfaceView underlay; GL keeps only one still frame. */
        void enterDirect(long expected) {
            if (closed || host != this || token != expected || !video || pendingVideo || waitingImage
                    || failed || direct != null || exiting || videoPath == null
                    || videoPath.equals(directFailedPath)
                    || !activity.started || output.getParent() == null || !output.isAvailable()) return;
            int width = output.getWidth(), height = output.getHeight();
            if (width < 1 || height < 1) return;
            float scale = Math.min(1f, Math.min(960f / width, 540f / height));
            Bitmap still;
            try {
                still = output.getBitmap(Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)));
            } catch (RuntimeException | OutOfMemoryError error) {
                still = null;
            }
            if (still == null) return;
            preview = still;
            previewAttempted = true;
            final Bitmap seed = still;
            // MStar VDEC (GRM) preempts an older 4K session when a second one opens, and the
            // victim reports a decoder error. Freeze on this frame and free the GL decoder FIRST.
            final int frozenAt = renderer.estimatedVideoPositionMs();
            renderer.image(seed, 0, false, PaperTransition.chosen(activity));
            direct = new WallpaperDirect(activity.root, output, new File(videoPath), seed,
                frozenAt, new WallpaperDirect.Listener() {
                    @Override public void onFirstFrame(WallpaperDirect d) {
                        if (closed || direct != d) return;
                        directLive = true;
                        // GL already holds only the still; drop the TextureView buffers and hibernate EGLContext.
                        if (output.getParent() instanceof ViewGroup) ((ViewGroup) output.getParent()).removeView(output);
                        renderer.hibernate();
                        Log.i("TvHome.LiveWallpaper", "Direct SurfaceView video playback active");
                    }

                    @Override public void onError(WallpaperDirect d, Exception error) {
                        if (direct != d) return;
                        Log.w("TvHome.LiveWallpaper", "Direct video failed; staying on GL renderer", error);
                        directFailedPath = videoPath;
                        direct = null;
                        directLive = false;
                        exiting = false;
                        Bitmap fallbackSeed = d.still();
                        if (fallbackSeed != null && !fallbackSeed.isRecycled()) {
                            renderer.image(fallbackSeed, 0, false, PaperTransition.chosen(activity));
                        }
                        restoreOutput(d);
                        d.close();
                        if (closed || host != Host.this) return;
                        // A selection queued behind an interrupted exit supersedes restarting this video.
                        if (!afterExit.isEmpty()) runAfterExit();
                        else if (video) requestVideo(activity, false);
                    }
                });
        }

        /** Runs {@code then} once the GL output is back on top (immediately when not direct). */
        void exitDirect(Runnable then) {
            if (direct == null) { then.run(); return; }
            afterExit.add(then);
            if (exiting) return;
            final WallpaperDirect d = direct;
            if (!directLive) {
                direct = null;
                d.close();
                runAfterExit();
                return;
            }
            exiting = true;
            d.captureStill(bitmap -> {
                if (closed) { exiting = false; return; }
                if (direct != d) {
                    // Direct was torn down meanwhile (its onError restores the GL output);
                    // still deliver whatever selection is queued.
                    exiting = false;
                    runAfterExit();
                    return;
                }
                Bitmap seed = bitmap != null ? bitmap : d.still();
                if (seed != null && !seed.isRecycled()) {
                    renderer.image(seed, 0, false, PaperTransition.chosen(activity));
                    preview = seed;
                }
                direct = null;
                directLive = false;
                exiting = false;
                restoreOutput(d);
                // Free VDEC before GL opens its decoder; the cover still stays under the output.
                d.halt();
                // Keep the underlay until the TextureView has latched a frame above it.
                // onSurfaceTextureUpdated runs inside the draw traversal: never mutate the view
                // tree there (ViewGroup.dispatchDraw would read a removed child). Post it.
                renderer.onNextOutputUpdate(() -> output.post(d::close));
                output.postDelayed(d::close, 1500L);
                runAfterExit();
            });
        }

        private void runAfterExit() {
            java.util.ArrayList<Runnable> tasks = new java.util.ArrayList<>(afterExit);
            afterExit.clear();
            for (Runnable task : tasks) task.run();
        }

        private void restoreOutput(WallpaperDirect d) {
            if (output.getParent() != null) return;
            int index = d != null ? activity.root.indexOfChild(d.cover) : -1;
            if (index < 0) index = activity.root.indexOfChild(activity.wallpaperPlayer.image);
            activity.root.addView(output, index < 0 ? 0 : index + 1, new FrameLayout.LayoutParams(-1, -1));
        }

        void close() {
            if (closed) return;
            closed = true;
            commit = null;
            preview = null;
            afterExit.clear();
            if (direct != null) { direct.close(); direct = null; }
            renderer.close();
            if (output.getParent() instanceof ViewGroup) ((ViewGroup) output.getParent()).removeView(output);
        }
    }
}
