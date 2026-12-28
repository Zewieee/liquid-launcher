package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Steady-state video wallpaper decoded straight into a SurfaceView underlay. Frames go from the
 * decoder to the display compositor (HWC) without any GL pass, and the launcher window no longer
 * redraws for every video frame. Transitions stay on {@link WallpaperRenderer}; this class only
 * owns plain muted native looping. All MediaPlayer calls run on one private serial thread.
 */
final class WallpaperDirect implements SurfaceHolder.Callback {
    interface Listener {
        void onFirstFrame(WallpaperDirect direct);
        void onError(WallpaperDirect direct, Exception error);
    }

    private static final String TAG = "WallpaperDirect";
    private static final int STILL_MAX_W = 960, STILL_MAX_H = 540;
    private static final long STOP_WAIT_MS = 500L;
    /** A paused decoder is kept this long so a quick return to Home resumes without a cold 4K restart. */
    private static final long GRACE_MS = 15000L;
    private static final long REATTACH_UNCOVER_MS = 1500L;

    final SurfaceView view;
    final ImageView cover;
    private final FrameLayout root;
    private final File file;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("WallpaperDirect");
    private final Handler codec;

    // UI thread state.
    private boolean closed, surfaceReady, started, shown, firstFrameReported;
    private volatile boolean resumed = true;
    /** Player alive, paused, with no Surface (launcher window hidden). */
    private boolean detached;
    private long resumeStartedAt;
    private String resumeMode = "first";
    private final Runnable graceRelease = () -> {
        if (!closed && !resumed && started) {
            Log.i(TAG, "Direct: released paused decoder after grace");
            stop();
        }
    };
    private int videoW, videoH;
    private int pauseSeq, pausePosSeq = -1, freshStillSeq = -1, pausePos;
    private Bitmap still;
    private volatile int generation;
    /** Position (ms) the cover still shows; a cold start seeks here so the first frame matches it. -1: savedPosition. */
    private volatile int stillPositionMs;

    // Codec thread state.
    private volatile MediaPlayer player;
    private ParcelFileDescriptor descriptor;
    private int rotation = -1;
    private volatile int savedPosition;

    WallpaperDirect(FrameLayout root, View above, File file, Bitmap still,
                    int startPositionMs, Listener listener) {
        this.root = root;
        this.file = file;
        this.still = still;
        this.stillPositionMs = Math.max(0, startPositionMs);
        this.listener = listener;
        thread.start();
        codec = new Handler(thread.getLooper());

        view = new SurfaceView(root.getContext()) {
            // Do not declare a transparent-region hole. Otherwise SurfaceFlinger crops the
            // launcher window to the bounds of its drawn UI (e.g. [112,0,1808,1080]); the MStar
            // HWC cannot place such a partial OSD layer and falls back to GPU (CLIENT) for both
            // the UI and the video every frame. The punched pixels stay alpha 0 either way.
            @Override public boolean gatherTransparentRegion(android.graphics.Region region) {
                return false;
            }
        };
        view.setFocusable(false);
        view.setClickable(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.getHolder().addCallback(this);

        cover = new ImageView(root.getContext());
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setFocusable(false);
        cover.setClickable(false);
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (still != null && !still.isRecycled()) cover.setImageBitmap(still);

        int index = above != null ? root.indexOfChild(above) : -1;
        if (index < 0) index = 0;
        root.addView(view, index, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(cover, index + 1, new FrameLayout.LayoutParams(-1, -1));
    }

    Bitmap still() { return still; }

    boolean isShowing() { return !closed && shown && surfaceReady; }

    void pause() {
        if (closed || !resumed) return;
        resumed = false;
        final int seq = ++pauseSeq;
        if (shown) {
            captureStill(bitmap -> {
                if (bitmap == null || closed) return; // noisy/failed: keep the last good still and its position
                setStill(bitmap);
                if (pausePosSeq == seq) stillPositionMs = pausePos;
                else freshStillSeq = seq;
            });
        }
        if (!started) return;
        // Pause, do not release: a quick return resumes instantly. Released after GRACE_MS.
        final int gen = generation;
        codec.post(() -> {
            MediaPlayer p = player;
            if (gen != generation || p == null) return;
            try {
                if (p.isPlaying()) p.pause();
                final int position = Math.max(0, p.getCurrentPosition());
                savedPosition = position;
                ui.post(() -> {
                    pausePos = position;
                    pausePosSeq = seq;
                    if (freshStillSeq == seq) {
                        stillPositionMs = position;
                        freshStillSeq = -1;
                    }
                });
            } catch (RuntimeException error) {
                ui.post(() -> dropPlayer(gen));
            }
        });
        ui.removeCallbacks(graceRelease);
        ui.postDelayed(graceRelease, GRACE_MS);
    }

    /** Release the decoder now (cover still stays up). Used before GL opens its own decoder. */
    void halt() {
        if (!closed) stop();
    }

    void resume() {
        if (closed || resumed) return;
        resumed = true;
        ui.removeCallbacks(graceRelease);
        resumeStartedAt = SystemClock.uptimeMillis();
        if (started && !detached && surfaceReady) {
            // Same Surface (e.g. a translucent activity was on top): just continue.
            resumeMode = "keep";
            final int gen = generation;
            codec.post(() -> {
                MediaPlayer p = player;
                if (gen != generation || p == null) return;
                try { p.start(); } catch (RuntimeException error) { ui.post(() -> restartCold(gen)); }
            });
            Log.i(TAG, "Direct resume: mode=keep");
        } else if (started && detached) {
            resumeMode = "reattach";
            if (surfaceReady) reattach();
        } else {
            resumeMode = "cold";
            start();
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        started = false;
        shown = false;
        ++generation;
        ui.removeCallbacksAndMessages(null);
        view.getHolder().removeCallback(this);
        cover.setVisibility(View.VISIBLE);
        // Release on the codec thread, then detach the views: never block the UI thread, and
        // never destroy the Surface while the decoder may still be writing into it.
        boolean queued = thread.isAlive() && codec.post(() -> {
            closeDescriptor();
            ui.post(this::detachViews);
            thread.quitSafely();
        });
        if (!queued) {
            closeDescriptor();
            detachViews();
        }
    }

    private void detachViews() {
        if (view.getParent() == root) root.removeView(view);
        if (cover.getParent() == root) root.removeView(cover);
    }

    /**
     * MStar decoders may hand frames to the video plane in a private tiled/compressed layout
     * (seen with 4K MFDEC output). The display path shows them correctly, but a GPU readback
     * (PixelCopy) can return colour noise — on this TV some 4K readbacks are clean and others
     * noise. Each readback is judged by its content; noisy ones are dropped.
     */
    private boolean surfaceReadable() {
        return videoW > 0 && videoH > 0;
    }

    /** True when this readback is colour noise rather than a picture; the last good still is kept. */
    private boolean rejectNoise(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || !looksLikeNoise(bitmap)) return false;
        Log.i(TAG, "Video plane readback is noise; keeping last good still");
        return true;
    }

    /**
     * Natural frames change little between pixels a few apart; decoder-layout noise changes
     * almost randomly (mean channel difference ~85). Samples a 24x14 grid at a 4px offset.
     */
    static boolean looksLikeNoise(Bitmap bitmap) {
        return noiseScore(bitmap) > 50f;
    }

    static float noiseScore(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        if (w < 16 || h < 16) return 0f;
        long sum = 0;
        int samples = 0;
        for (int gy = 0; gy < 14; gy++) {
            int y = 2 + (h - 8) * gy / 13;
            for (int gx = 0; gx < 24; gx++) {
                int x = 2 + (w - 8) * gx / 23;
                int a = bitmap.getPixel(x, y), b = bitmap.getPixel(x + 4, y + 4);
                sum += Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                    + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
                    + Math.abs((a & 255) - (b & 255));
                samples += 3;
            }
        }
        return samples > 0 ? sum / (float) samples : 0f;
    }

    /** UI thread: one still of the current frame (full video frame, aspect preserved). */
    void captureStill(Consumer<Bitmap> done) {
        if (closed || !shown || !surfaceReady || !surfaceReadable()) { done.accept(null); return; }
        float scale = Math.min(1f, Math.min(STILL_MAX_W / (float) videoW, STILL_MAX_H / (float) videoH));
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(Math.max(1, Math.round(videoW * scale)),
                Math.max(1, Math.round(videoH * scale)), Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError error) {
            done.accept(null);
            return;
        }
        try {
            PixelCopy.request(view, bitmap, result -> {
                boolean good = result == PixelCopy.SUCCESS && !rejectNoise(bitmap);
                done.accept(good ? bitmap : null);
            }, ui);
        } catch (RuntimeException error) {
            done.accept(null);
        }
    }

    /**
     * Window PixelCopy never includes a SurfaceView layer. Copy both concurrently and draw the
     * window (transparent where the video shows through) over the video frame.
     */
    void copyWindow(Window window, Bitmap dest, PixelCopy.OnPixelCopyFinishedListener done, Handler handler) {
        View decor = window.getDecorView();
        int dw = decor.getWidth(), dh = decor.getHeight();
        int vw = view.getWidth(), vh = view.getHeight();
        if (!isShowing() || dw < 1 || dh < 1 || vw < 1 || vh < 1) {
            PixelCopy.request(window, dest, done, handler);
            return;
        }
        if (!surfaceReadable()) {
            // The video plane cannot be read back: compose the last good still under the window.
            final Bitmap known = still;
            PixelCopy.request(window, dest, result -> {
                if (result == PixelCopy.SUCCESS && known != null && !known.isRecycled()) {
                    composeUnder(known, centerCrop(known, dest.getWidth(), dest.getHeight()),
                        new Rect(0, 0, dest.getWidth(), dest.getHeight()), dest);
                }
                done.onPixelCopyFinished(result);
            }, handler != null ? handler : ui);
            return;
        }
        float sx = dest.getWidth() / (float) dw, sy = dest.getHeight() / (float) dh;
        int[] location = new int[2];
        view.getLocationInWindow(location);
        final Rect target = new Rect(Math.round(location[0] * sx), Math.round(location[1] * sy),
            Math.round((location[0] + vw) * sx), Math.round((location[1] + vh) * sy));
        final Bitmap frame;
        try {
            frame = Bitmap.createBitmap(Math.max(1, Math.min(target.width(), 1920)),
                Math.max(1, Math.min(target.height(), 1080)), Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError error) {
            PixelCopy.request(window, dest, done, handler);
            return;
        }
        final Handler callback = handler != null ? handler : ui;
        final int[] results = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        final Runnable finish = () -> {
            int windowResult = results[0], frameResult = results[1];
            if (windowResult == PixelCopy.SUCCESS) {
                Bitmap known = still;
                if (frameResult == PixelCopy.SUCCESS && !rejectNoise(frame)) {
                    composeUnder(frame, null, target, dest);
                } else if (known != null && !known.isRecycled()) {
                    composeUnder(known, centerCrop(known, dest.getWidth(), dest.getHeight()),
                        new Rect(0, 0, dest.getWidth(), dest.getHeight()), dest);
                }
            }
            frame.recycle();
            done.onPixelCopyFinished(windowResult);
        };
        PixelCopy.OnPixelCopyFinishedListener onWindow = result -> {
            results[0] = result;
            if (results[1] != Integer.MIN_VALUE) finish.run();
        };
        PixelCopy.OnPixelCopyFinishedListener onFrame = result -> {
            results[1] = result;
            if (results[0] != Integer.MIN_VALUE) finish.run();
        };
        try {
            PixelCopy.request(view, frame, onFrame, callback);
        } catch (RuntimeException error) {
            results[1] = PixelCopy.ERROR_UNKNOWN;
        }
        PixelCopy.request(window, dest, onWindow, callback);
    }

    /** Draws {@code frame} (optionally cropped by {@code src}) into {@code target} behind the window copy in {@code dest}. */
    private static void composeUnder(Bitmap frame, Rect src, Rect target, Bitmap dest) {
        try {
            Paint behind = new Paint(Paint.FILTER_BITMAP_FLAG);
            behind.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OVER));
            new Canvas(dest).drawBitmap(frame, src, target, behind);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not compose video into window capture", error);
        }
    }

    /** Source rect of {@code bitmap} that CENTER_CROPs it to a {@code w}x{@code h} target. */
    private static Rect centerCrop(Bitmap bitmap, int w, int h) {
        int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        if (w < 1 || h < 1 || bw < 1 || bh < 1) return null;
        float scale = Math.max(w / (float) bw, h / (float) bh);
        int cw = Math.min(bw, Math.round(w / scale)), ch = Math.min(bh, Math.round(h / scale));
        int left = (bw - cw) / 2, top = (bh - ch) / 2;
        return new Rect(left, top, left + cw, top + ch);
    }

    // SurfaceHolder.Callback (UI thread)

    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (closed) return;
        surfaceReady = true;
        if (started && detached) {
            if (resumed) reattach();
        } else {
            start();
        }
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (closed) return;
        shown = false;
        cover.setVisibility(View.VISIBLE);
        if (!started || detached) return;
        // The decoder must stop using this Surface before the callback returns. Keep the
        // player itself (paused, no Surface) so a quick return skips a cold restart.
        final int gen = generation;
        final boolean[] kept = {false};
        CountDownLatch latch = new CountDownLatch(1);
        boolean posted = thread.isAlive() && codec.post(() -> {
            try {
                MediaPlayer p = player;
                if (gen == generation && p != null) {
                    if (p.isPlaying()) p.pause();
                    savedPosition = Math.max(0, p.getCurrentPosition());
                    p.setSurface(null);
                    kept[0] = true;
                }
            } catch (RuntimeException error) {
                releasePlayer();
            } finally {
                latch.countDown();
            }
        });
        if (posted) {
            try { latch.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if (kept[0]) {
            detached = true;
            if (!resumed) {
                ui.removeCallbacks(graceRelease);
                ui.postDelayed(graceRelease, GRACE_MS);
            }
        } else {
            stop();
        }
    }

    // Internals

    private void setStill(Bitmap bitmap) {
        still = bitmap;
        cover.setImageBitmap(bitmap);
    }

    private void start() {
        if (closed || !resumed || !surfaceReady || started) return;
        started = true;
        detached = false;
        final int gen = ++generation;
        final Surface surface = view.getHolder().getSurface();
        if (resumeStartedAt == 0L) resumeStartedAt = SystemClock.uptimeMillis();
        codec.post(() -> open(gen, surface));
    }

    private void stop() {
        ui.removeCallbacks(graceRelease);
        if (!started && !shown) return;
        started = false;
        shown = false;
        detached = false;
        cover.setVisibility(View.VISIBLE);
        ++generation;
        codec.post(this::releasePlayer);
    }

    /** Give the kept (paused) player the new Surface and render a fresh frame at the paused position. */
    private void reattach() {
        detached = false;
        final int gen = generation;
        final Surface surface = view.getHolder().getSurface();
        // Resume on the frame the cover shows: a stale cover (unreadable 4K plane) means rewinding
        // to it, otherwise the picture would jump when the cover lifts.
        final int coverAt = stillPositionMs;
        final int target = coverAt >= 0 ? coverAt : savedPosition;
        Log.i(TAG, "Direct reattach: seek " + target + " ms (cover " + (coverAt >= 0 ? coverAt + " ms" : "= paused frame") + ")");
        codec.post(() -> {
            MediaPlayer p = player;
            if (gen != generation || p == null) return;
            try {
                p.setSurface(surface);
                p.setOnSeekCompleteListener(s -> {
                    s.setOnSeekCompleteListener(null);
                    if (s != player || gen != generation) return;
                    if (resumed) s.start();
                    // The seeked frame is now queued to the new Surface; lift the cover on it.
                    ui.post(() -> onRendered(gen));
                });
                p.seekTo(target, MediaPlayer.SEEK_CLOSEST);
            } catch (RuntimeException error) {
                ui.post(() -> restartCold(gen));
            }
        });
        // Not every player reports rendering start after a reattach: uncover anyway.
        ui.postDelayed(() -> {
            if (!closed && gen == generation && !shown && resumed && surfaceReady) onRendered(gen);
        }, REATTACH_UNCOVER_MS);
    }

    private void restartCold(int gen) {
        if (closed || gen != generation) return;
        stop();
        resumeMode = "cold";
        if (resumed && surfaceReady) start();
    }

    /** Forget a player that broke while paused/hidden; the next resume cold-starts. */
    private void dropPlayer(int gen) {
        if (closed || gen != generation) return;
        stop();
    }

    private void onPlayerError(int gen, Exception error) {
        if (closed || gen != generation) return;
        if (!resumed || !surfaceReady || detached) {
            // Typically GRM handing the VDEC to the foreground app: not a playback failure.
            Log.i(TAG, "Direct: decoder lost while hidden; cold start on return (" + error.getMessage() + ")");
            dropPlayer(gen);
            return;
        }
        fail(gen, error);
    }

    private void stopSync() {
        started = false;
        shown = false;
        cover.setVisibility(View.VISIBLE);
        ++generation;
        if (!thread.isAlive()) return;
        CountDownLatch latch = new CountDownLatch(1);
        if (!codec.post(() -> { releasePlayer(); latch.countDown(); })) return;
        try { latch.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private void onRendered(int gen) {
        if (closed || gen != generation || shown) return;
        shown = true;
        if (resumeStartedAt != 0L) {
            Log.i(TAG, "Direct resume: mode=" + resumeMode + " first frame after "
                + (SystemClock.uptimeMillis() - resumeStartedAt) + " ms");
            resumeStartedAt = 0L;
        }
        // Wait until the SurfaceView frame is composed before uncovering it.
        view.postOnAnimation(() -> view.postOnAnimation(() -> {
            if (closed || gen != generation) return;
            cover.setVisibility(View.GONE);
            if (!firstFrameReported) {
                firstFrameReported = true;
                listener.onFirstFrame(this);
            }
        }));
    }

    private void onVideoSize(int gen, int width, int height) {
        if (closed || gen != generation || width < 1 || height < 1) return;
        videoW = width;
        videoH = height;
        int rw = root.getWidth(), rh = root.getHeight();
        FrameLayout.LayoutParams params;
        if (rw < 1 || rh < 1) {
            params = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        } else {
            // CENTER_CROP: oversize the surface; the compositor clips it to the screen.
            float scale = Math.max(rw / (float) width, rh / (float) height);
            params = new FrameLayout.LayoutParams(Math.max(rw, Math.round(width * scale)),
                Math.max(rh, Math.round(height * scale)), Gravity.CENTER);
        }
        view.setLayoutParams(params);
    }

    private void fail(int gen, Exception error) {
        if (closed || gen != generation) return;
        stop();
        listener.onError(this, error);
    }

    // Codec thread

    private void open(int gen, Surface surface) {
        if (gen != generation) return;
        releasePlayer();
        try {
            if (surface == null || !surface.isValid()) throw new IOException("Wallpaper surface unavailable");
            if (descriptor == null) {
                if (!WallpaperIntegrity.deepCheck(root.getContext(), file))
                    throw new IOException("Wallpaper file was modified outside the launcher");
                // Pin the inode: an import may atomically replace this file name.
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            if (rotation < 0) rotation = readRotation();
            MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setSurface(surface);
            mp.setDataSource(descriptor.getFileDescriptor());
            mp.setVolume(0f, 0f);
            mp.setLooping(true);
            mp.setScreenOnWhilePlaying(false);
            mp.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && p == player)
                    ui.post(() -> onRendered(gen));
                return false;
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (p == player) ui.post(() -> onPlayerError(gen, new IOException("Video decoder error " + what + "/" + extra)));
                return true;
            });
            mp.setOnPreparedListener(p -> {
                if (p != player || gen != generation) return;
                try {
                    int w = p.getVideoWidth(), h = p.getVideoHeight();
                    boolean turned = rotation == 90 || rotation == 270;
                    final int dw = turned ? h : w, dh = turned ? w : h;
                    ui.post(() -> onVideoSize(gen, dw, dh));
                    p.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                    int duration = p.getDuration();
                    int coverAt = stillPositionMs;
                    int target = coverAt >= 0 ? coverAt : savedPosition;
                    Log.i(TAG, "Direct open: seek " + target + " ms (cover " + (coverAt >= 0 ? coverAt + " ms" : "= paused frame") + ")");
                    if (target > 0 && duration > 0) {
                        p.setOnSeekCompleteListener(s -> {
                            s.setOnSeekCompleteListener(null);
                            if (s == player && gen == generation) s.start();
                        });
                        p.seekTo((long) (target % duration), MediaPlayer.SEEK_CLOSEST);
                    } else {
                        p.start();
                    }
                } catch (RuntimeException error) {
                    ui.post(() -> fail(gen, error));
                }
            });
            mp.prepareAsync();
        } catch (IOException | RuntimeException error) {
            releasePlayer();
            ui.post(() -> fail(gen, error));
        }
    }

    private int readRotation() {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(descriptor.getFileDescriptor());
            String value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return value == null ? 0 : ((Integer.parseInt(value.trim()) % 360) + 360) % 360;
        } catch (RuntimeException error) {
            return 0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    private void releasePlayer() {
        MediaPlayer previous = player;
        player = null;
        if (previous == null) return;
        try {
            int position = previous.getCurrentPosition();
            if (position > 0) savedPosition = position;
        } catch (RuntimeException ignored) {}
        try { previous.reset(); } catch (RuntimeException ignored) {}
        try { previous.release(); } catch (RuntimeException error) { Log.w(TAG, "Could not release player", error); }
    }

    private void closeDescriptor() {
        releasePlayer();
        if (descriptor != null) {
            try { descriptor.close(); } catch (IOException ignored) {}
            descriptor = null;
        }
    }
}
