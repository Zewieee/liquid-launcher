package local.launcherfix;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;
import com.gathin.tvhome.MainActivity;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified lightweight popup motion & backdrop helper (fix.128):
 * - Single-pass GPU hardware-layer (.withLayer()) floating entrance & exit across all launcher popups
 * - Downscaled 240x135 backdrop capture with pre-baked 0x48000000 veil (eliminates 1080p shader overdraw)
 * - Automatic Bitmap recycling on dialog detach (zero native Bitmap or GPU texture leaks)
 * - SmoothPopupWindow for PopupWindow-hosted panels (All Apps library & Home tile context menus)
 */
public final class PopupOptimizer {
    private static final int CAPTURE_WIDTH = 240;
    private static final int BACKDROP_DIM_COLOR = 0x48000000;

    public static final Interpolator ENTRANCE_EASE = new PathInterpolator(0.16f, 0.88f, 0.24f, 1.0f);
    public static final Interpolator EXIT_EASE = new PathInterpolator(0.36f, 0.0f, 0.56f, 1.0f);

    static final long BACKDROP_FADE_MS = 280L;
    static final long BACKDROP_SHOW_MS = 320L;
    static final long MUSIC_BACKDROP_SHOW_MS = 380L;
    static final long PANEL_SHOW_MS = 360L;
    static final long WALLPAPER_SOLO_SHOW_MS = 350L;
    static final long PLAIN_SHOW_MS = 345L;
    static final long DISMISS_BACKDROP_MS = 250L;
    static final long DISMISS_PANEL_MS = 265L;
    static final long DISMISS_TIMEOUT_MS = 330L;
    static final long POPUP_WINDOW_IN_MS = 330L;
    static final long POPUP_WINDOW_OUT_MS = 250L;
    static final long POPUP_WINDOW_TIMEOUT_MS = 310L;

    private static volatile Handler sMain;
    private static volatile Handler sWorker;
    private static final AtomicInteger sCaptureGen = new AtomicInteger();
    private static final WeakHashMap<Dialog, PopupRecord> RECORDS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> CLOSING_VIEWS = new WeakHashMap<>();

    private static void markClosing(View v, boolean closing) {
        if (v == null) return;
        synchronized (CLOSING_VIEWS) {
            if (closing) CLOSING_VIEWS.put(v, Boolean.TRUE);
            else CLOSING_VIEWS.remove(v);
        }
    }

    private static boolean isViewClosing(View v) {
        if (v == null) return false;
        synchronized (CLOSING_VIEWS) {
            return Boolean.TRUE.equals(CLOSING_VIEWS.get(v));
        }
    }

    private static final class PopupRecord {
        final WeakReference<View> backdropRef;
        final WeakReference<View> panelRef;
        final float shiftSign;
        final boolean customSelfManaged;
        boolean closing;

        PopupRecord(View backdrop, View panel, float shiftSign, boolean customSelfManaged) {
            this.backdropRef = new WeakReference<>(backdrop);
            this.panelRef = new WeakReference<>(panel);
            this.shiftSign = shiftSign;
            this.customSelfManaged = customSelfManaged;
        }
    }

    private PopupOptimizer() {}

    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            Looper l = Looper.getMainLooper();
            if (l != null) {
                h = new Handler(l);
                sMain = h;
            }
        }
        return h;
    }

    public static synchronized Handler worker() {
        if (sWorker == null) {
            HandlerThread ht = new HandlerThread("popup-backdrop", Process.THREAD_PRIORITY_BACKGROUND);
            ht.setDaemon(true);
            ht.start();
            sWorker = new Handler(ht.getLooper());
        }
        return sWorker;
    }

    public static Activity unwrapActivity(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            Context next = ((ContextWrapper) ctx).getBaseContext();
            if (next == ctx) break;
            ctx = next;
        }
        return null;
    }

    public static boolean isActivityInactive(Context ctx) {
        Activity act = unwrapActivity(ctx);
        if (act == null) return false;
        if (act.isFinishing() || act.isDestroyed()) return true;
        if (act instanceof MainActivity) {
            return !((MainActivity) act).started;
        }
        return false;
    }

    public static boolean motionEnabled(Context ctx) {
        if (!ValueAnimator.areAnimatorsEnabled()) return false;
        Activity act = unwrapActivity(ctx);
        if (act instanceof MainActivity) {
            MainActivity ma = (MainActivity) act;
            return ma.animations && !ma.reducedMotion;
        }
        return true;
    }

    public static int captureWidth() {
        return CAPTURE_WIDTH;
    }

    public static int captureHeight(int screenW, int screenH) {
        int w = Math.max(1, screenW);
        int h = Math.max(1, screenH);
        return Math.max(1, Math.min(CAPTURE_WIDTH * 3, Math.round((h * (float) CAPTURE_WIDTH) / w)));
    }

    public static void blurAndDimInPlace(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return;
        try {
            if (RustBlur.tryBlurAndDim(bitmap, BACKDROP_DIM_COLOR)) return;
            FastPixelOps.blur(bitmap);
            Canvas c = new Canvas(bitmap);
            c.drawColor(BACKDROP_DIM_COLOR);
        } catch (Throwable ignored) {}
    }

    public static void captureBackdrop(Activity activity, final ImageView target, final int screenW, final int screenH) {
        if (activity == null || target == null || activity.isFinishing() || activity.isDestroyed()) return;
        target.setColorFilter(null);
        Window window = activity.getWindow();
        if (window == null) return;

        int h = captureHeight(screenW, screenH);
        final Bitmap shot;
        try {
            shot = Bitmap.createBitmap(CAPTURE_WIDTH, h, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError oom) {
            return;
        }

        final int gen = sCaptureGen.get();
        try {
            LiveWallpaper.copyWindow(window, shot, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int copyResult) {
                    if (copyResult != PixelCopy.SUCCESS || sCaptureGen.get() != gen) {
                        if (!shot.isRecycled()) shot.recycle();
                        return;
                    }
                    blurAndDimInPlace(shot);
                    Handler mh = mainHandler();
                    if (mh == null || sCaptureGen.get() != gen) {
                        if (!shot.isRecycled()) shot.recycle();
                        return;
                    }
                    mh.post(new Runnable() {
                        @Override
                        public void run() {
                            if (sCaptureGen.get() != gen) {
                                if (!shot.isRecycled()) shot.recycle();
                                return;
                            }
                            bindBackdropBitmap(target, shot, screenW, screenH, true);
                        }
                    });
                }
            }, worker());
        } catch (IllegalArgumentException | IllegalStateException error) {
            if (!shot.isRecycled()) shot.recycle();
        }
    }

    private static void bindBackdropBitmap(final ImageView imageView, final Bitmap bitmap,
                                           final int screenW, final int screenH, boolean allowDefer) {
        if (bitmap == null || bitmap.isRecycled()) return;
        if (imageView == null) {
            bitmap.recycle();
            return;
        }
        if (!imageView.isAttachedToWindow()) {
            Handler mh = mainHandler();
            if (allowDefer && imageView.getParent() != null && mh != null) {
                mh.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        bindBackdropBitmap(imageView, bitmap, screenW, screenH, false);
                    }
                }, 48L);
            } else {
                bitmap.recycle();
            }
            return;
        }
        View parent = imageView.getParent() instanceof View ? (View) imageView.getParent() : null;
        if (parent != null && isViewClosing(parent)) {
            bitmap.recycle();
            return;
        }
        Matrix matrix = new Matrix();
        matrix.setScale(screenW / (float) bitmap.getWidth(), screenH / (float) bitmap.getHeight());
        imageView.setColorFilter(null);
        imageView.setImageMatrix(matrix);
        imageView.setImageBitmap(bitmap);

        imageView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeOnAttachStateChangeListener(this);
                imageView.animate().cancel();
                imageView.setImageDrawable(null);
                if (!bitmap.isRecycled()) {
                    bitmap.recycle();
                }
            }
        });

        if (motionEnabled(imageView.getContext())) {
            imageView.animate().cancel();
            imageView.animate().alpha(1f).setDuration(BACKDROP_FADE_MS).setInterpolator(ENTRANCE_EASE).start();
        } else {
            imageView.setAlpha(1f);
        }
    }

    public static void registerDialog(Dialog dialog, View backdrop, View panel, float shiftSign, boolean customSelfManaged) {
        if (dialog == null || panel == null) return;
        synchronized (RECORDS) {
            RECORDS.put(dialog, new PopupRecord(backdrop, panel, shiftSign, customSelfManaged));
        }
    }

    private static PopupRecord getOrResolveRecord(Dialog dialog) {
        if (dialog == null) return null;
        synchronized (RECORDS) {
            PopupRecord existing = RECORDS.get(dialog);
            if (existing != null) return existing;
        }
        Window w = dialog.getWindow();
        if (w == null) return null;
        View content = w.findViewById(android.R.id.content);
        View panel = content;
        if (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0) {
            panel = ((ViewGroup) content).getChildAt(0);
        }
        if (panel == null) return null;
        PopupRecord fallback = new PopupRecord(null, panel, 1f, false);
        synchronized (RECORDS) {
            RECORDS.put(dialog, fallback);
        }
        return fallback;
    }

    public static boolean isClosing(Dialog dialog) {
        if (dialog == null) return false;
        synchronized (RECORDS) {
            PopupRecord rec = RECORDS.get(dialog);
            return rec != null && rec.closing;
        }
    }

    public static boolean shouldInterceptBack(Dialog dialog) {
        if (dialog == null || !dialog.isShowing()) return false;
        synchronized (RECORDS) {
            PopupRecord rec = RECORDS.get(dialog);
            if (rec != null && rec.customSelfManaged) return false;
        }
        if (ControlPanelHelper.ownsControlCenterDialog(dialog)) return false;
        if (FolderUi.ownsDialog(dialog)) return false;
        return true;
    }

    public static void onBackdropShow(final FrameLayout flat, final View shell, DialogInterface dialogInterface) {
        if (flat == null || shell == null) return;
        MemoryTrimmer.cancelPostPopupGpuTrim();
        boolean animate = motionEnabled(shell.getContext());
        boolean customPanelAnim = hasMusicPopupChild(shell);
        float shiftSign = 1f;
        if (shell.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            int grav = ((FrameLayout.LayoutParams) shell.getLayoutParams()).gravity & Gravity.VERTICAL_GRAVITY_MASK;
            if (grav == Gravity.TOP) shiftSign = -1f;
        }
        if (dialogInterface instanceof Dialog) {
            registerDialog((Dialog) dialogInterface, flat, shell, shiftSign, customPanelAnim);
        }
        markClosing(flat, false);

        if (!animate) {
            flat.animate().cancel();
            flat.setAlpha(1f);
            if (!customPanelAnim) {
                shell.animate().cancel();
                shell.setAlpha(1f);
                shell.setScaleX(1f);
                shell.setScaleY(1f);
                shell.setTranslationY(0f);
            }
            return;
        }

        float dp = shell.getResources().getDisplayMetrics().density;
        flat.animate().cancel();
        flat.setAlpha(0f);
        if (!customPanelAnim) {
            shell.animate().cancel();
            shell.setAlpha(0f);
            shell.setScaleX(0.956f);
            shell.setScaleY(0.956f);
            shell.setTranslationY(shiftSign * Math.round(11f * dp));
        }

        final long flatDuration = customPanelAnim ? MUSIC_BACKDROP_SHOW_MS : BACKDROP_SHOW_MS;
        flat.postOnAnimation(new Runnable() {
            @Override
            public void run() {
                if (!flat.isAttachedToWindow() || isViewClosing(flat)) return;
                flat.animate()
                    .alpha(1f)
                    .setDuration(flatDuration)
                    .setInterpolator(ENTRANCE_EASE)
                    .start();
                if (!customPanelAnim && shell.isAttachedToWindow()) {
                    shell.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setDuration(PANEL_SHOW_MS)
                        .setInterpolator(ENTRANCE_EASE)
                        .withLayer()
                        .start();
                }
            }
        });
    }

    public static void showWallpaperDialog(final Dialog dialog, final View root) {
        if (dialog == null || root == null) return;
        MemoryTrimmer.cancelPostPopupGpuTrim();
        Context ctx = root.getContext();
        CrystalSoundEngine.attachDialog(ctx, dialog);
        View card = root;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            if (vg.getChildCount() >= 2) {
                card = vg.getChildAt(vg.getChildCount() - 1);
            }
        }
        final View animCard = card;
        final View animBg = animCard != root ? root : null;
        registerDialog(dialog, animBg, animCard, 1f, false);
        markClosing(root, false);

        if (!motionEnabled(ctx)) {
            root.setAlpha(1f);
            animCard.setAlpha(1f);
            animCard.setScaleX(1f);
            animCard.setScaleY(1f);
            animCard.setTranslationY(0f);
            dialog.show();
            return;
        }

        float dp = root.getResources().getDisplayMetrics().density;
        root.setAlpha(0f);
        if (animCard != root) {
            animCard.setAlpha(0f);
            animCard.setScaleX(0.956f);
            animCard.setScaleY(0.956f);
            animCard.setTranslationY(Math.round(11f * dp));
        } else {
            root.setScaleX(0.962f);
            root.setScaleY(0.962f);
            root.setTranslationY(Math.round(10f * dp));
        }

        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                root.postOnAnimation(new Runnable() {
                    @Override
                    public void run() {
                        if (!root.isAttachedToWindow() || isViewClosing(root)) return;
                        if (animCard != root) {
                            root.animate()
                                .alpha(1f)
                                .setDuration(BACKDROP_SHOW_MS)
                                .setInterpolator(ENTRANCE_EASE)
                                .start();
                            animCard.animate()
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .translationY(0f)
                                .setDuration(PANEL_SHOW_MS)
                                .setInterpolator(ENTRANCE_EASE)
                                .withLayer()
                                .start();
                        } else {
                            root.animate()
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .translationY(0f)
                                .setDuration(WALLPAPER_SOLO_SHOW_MS)
                                .setInterpolator(ENTRANCE_EASE)
                                .withLayer()
                                .start();
                        }
                    }
                });
            }
        });
        dialog.show();
    }

    public static void showPlainDialog(final Activity activity, final Dialog dialog) {
        if (dialog == null) return;
        MemoryTrimmer.cancelPostPopupGpuTrim();
        if (activity != null) {
            CrystalSoundEngine.attachDialog(activity, dialog);
        }
        Window w = dialog.getWindow();
        View content = w == null ? null : w.findViewById(android.R.id.content);
        final View card = (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0)
            ? ((ViewGroup) content).getChildAt(0) : content;
        if (card != null) {
            registerDialog(dialog, null, card, 1f, false);
            if (motionEnabled(card.getContext())) {
                float dp = card.getResources().getDisplayMetrics().density;
                card.setAlpha(0f);
                card.setScaleX(0.956f);
                card.setScaleY(0.956f);
                card.setTranslationY(Math.round(10f * dp));
                dialog.setOnShowListener(new DialogInterface.OnShowListener() {
                    @Override
                    public void onShow(DialogInterface d) {
                        card.postOnAnimation(new Runnable() {
                            @Override
                            public void run() {
                                if (!card.isAttachedToWindow() || isClosing(dialog)) return;
                                card.animate()
                                    .alpha(1f)
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .translationY(0f)
                                    .setDuration(PLAIN_SHOW_MS)
                                    .setInterpolator(ENTRANCE_EASE)
                                    .withLayer()
                                    .start();
                            }
                        });
                    }
                });
            }
        }
        dialog.show();
    }

    public static void dismissForAction(Dialog dialog, Object afterRunnable) {
        if (dialog == null || !dialog.isShowing()) return;
        if (afterRunnable != null) {
            dismissImmediate(dialog, false);
        } else {
            CrystalSoundEngine.playClose(dialog.getContext());
            dismissAnimated(dialog, false);
        }
    }

    public static void dismissImmediate(Dialog dialog, boolean asCancel) {
        if (dialog == null) return;
        PopupRecord rec;
        synchronized (RECORDS) {
            rec = RECORDS.remove(dialog);
        }
        if (rec != null) {
            rec.closing = false;
            View bg = rec.backdropRef.get();
            View pn = rec.panelRef.get();
            markClosing(bg, false);
            if (bg != null) bg.animate().cancel();
            if (pn != null) pn.animate().cancel();
        }
        try {
            if (dialog.isShowing()) {
                if (asCancel) dialog.cancel();
                else dialog.dismiss();
            }
        } catch (Throwable ignored) {}
        MemoryTrimmer.schedulePostPopupGpuTrim();
    }

    public static boolean dismissAnimated(final Dialog dialog, final boolean asCancel) {
        if (dialog == null || !dialog.isShowing()) return false;
        final PopupRecord rec = getOrResolveRecord(dialog);
        if (rec == null) {
            dismissImmediate(dialog, asCancel);
            return true;
        }
        synchronized (RECORDS) {
            if (rec.closing) return true;
        }
        final View panel = rec.panelRef.get();
        final View backdrop = rec.backdropRef.get();
        Context ctx = panel != null ? panel.getContext() : dialog.getContext();
        if (panel == null || !panel.isAttachedToWindow() || !motionEnabled(ctx) || isActivityInactive(ctx)) {
            dismissImmediate(dialog, asCancel);
            return true;
        }
        synchronized (RECORDS) {
            rec.closing = true;
        }

        try {
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && panel.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(panel.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}

        float dp = panel.getResources().getDisplayMetrics().density;
        if (backdrop != null && backdrop != panel) {
            markClosing(backdrop, true);
            backdrop.animate().cancel();
            backdrop.animate()
                .alpha(0f)
                .setDuration(DISMISS_BACKDROP_MS)
                .setInterpolator(EXIT_EASE)
                .start();
        }

        panel.animate().cancel();
        panel.animate()
            .alpha(0f)
            .scaleX(0.964f)
            .scaleY(0.964f)
            .translationY(rec.shiftSign * Math.round(8f * dp))
            .setDuration(DISMISS_PANEL_MS)
            .setInterpolator(EXIT_EASE)
            .withLayer()
            .withEndAction(new Runnable() {
                @Override
                public void run() {
                    finishDialogDismiss(dialog, rec, asCancel);
                }
            })
            .start();

        Handler mh = mainHandler();
        if (mh != null) {
            mh.postDelayed(new Runnable() {
                @Override
                public void run() {
                    finishDialogDismiss(dialog, rec, asCancel);
                }
            }, DISMISS_TIMEOUT_MS);
        }
        return true;
    }

    private static void finishDialogDismiss(Dialog dialog, PopupRecord rec, boolean asCancel) {
        synchronized (RECORDS) {
            if (RECORDS.get(dialog) != rec) return;
            if (rec != null) rec.closing = false;
            RECORDS.remove(dialog);
        }
        if (rec != null) {
            markClosing(rec.backdropRef.get(), false);
        }
        try {
            if (dialog != null && dialog.isShowing()) {
                if (asCancel) dialog.cancel();
                else dialog.dismiss();
            }
        } catch (Throwable ignored) {}
        MemoryTrimmer.schedulePostPopupGpuTrim();
    }

    public static void animatePopupWindowIn(final View panel, boolean reducedMotion) {
        if (panel == null) return;
        MemoryTrimmer.cancelPostPopupGpuTrim();
        Context ctx = panel.getContext();
        if (reducedMotion || !motionEnabled(ctx)) {
            panel.animate().cancel();
            panel.setAlpha(1f);
            panel.setScaleX(1f);
            panel.setScaleY(1f);
            panel.setTranslationY(0f);
            return;
        }
        float dp = panel.getResources().getDisplayMetrics().density;
        panel.animate().cancel();
        panel.setAlpha(0f);
        panel.setScaleX(0.962f);
        panel.setScaleY(0.962f);
        panel.setTranslationY(Math.round(10f * dp));
        panel.postOnAnimation(new Runnable() {
            @Override
            public void run() {
                if (!panel.isAttachedToWindow()) return;
                panel.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(POPUP_WINDOW_IN_MS)
                    .setInterpolator(ENTRANCE_EASE)
                    .withLayer()
                    .start();
            }
        });
    }

    public static void dismissPopupImmediate(PopupWindow popup) {
        if (popup == null) return;
        if (popup instanceof SmoothPopupWindow) {
            ((SmoothPopupWindow) popup).dismissImmediate();
        } else {
            try {
                if (popup.isShowing()) popup.dismiss();
            } catch (Throwable ignored) {}
        }
    }

    public static final class SmoothPopupWindow extends PopupWindow {
        private boolean bypassAnim;
        private boolean closing;

        public SmoothPopupWindow(View contentView, int width, int height, boolean focusable) {
            super(contentView, width, height, focusable);
        }

        public void dismissImmediate() {
            bypassAnim = true;
            closing = false;
            View content = getContentView();
            if (content != null) content.animate().cancel();
            try {
                if (isShowing()) super.dismiss();
            } catch (Throwable ignored) {}
            MemoryTrimmer.schedulePostPopupGpuTrim();
        }

        private void finishSuperDismiss() {
            bypassAnim = false;
            closing = false;
            try {
                if (isShowing()) super.dismiss();
            } catch (Throwable ignored) {}
            MemoryTrimmer.schedulePostPopupGpuTrim();
        }

        @Override
        public void dismiss() {
            if (bypassAnim || !isShowing()) {
                finishSuperDismiss();
                return;
            }
            if (closing) return;
            View content = getContentView();
            Context ctx = content == null ? null : content.getContext();
            if (content == null || !content.isAttachedToWindow() || !motionEnabled(ctx)
                    || AppLibraryBridge.launchedFromLibrary || isActivityInactive(ctx)) {
                finishSuperDismiss();
                return;
            }
            closing = true;
            CrystalSoundEngine.playClose(ctx);
            float dp = content.getResources().getDisplayMetrics().density;
            content.animate().cancel();
            content.animate()
                .alpha(0f)
                .scaleX(0.964f)
                .scaleY(0.964f)
                .translationY(Math.round(8f * dp))
                .setDuration(POPUP_WINDOW_OUT_MS)
                .setInterpolator(EXIT_EASE)
                .withLayer()
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        finishSuperDismiss();
                    }
                })
                .start();
            Handler mh = mainHandler();
            if (mh != null) {
                mh.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (closing) finishSuperDismiss();
                    }
                }, POPUP_WINDOW_TIMEOUT_MS);
            }
        }
    }

    private static boolean hasMusicPopupChild(View shell) {
        if ("music_popup".equals(shell.getTag())) return true;
        if (shell instanceof FrameLayout) {
            FrameLayout group = (FrameLayout) shell;
            for (int i = 0; i < group.getChildCount(); i++) {
                if ("music_popup".equals(group.getChildAt(i).getTag())) return true;
            }
        }
        return false;
    }

    public static void trimMemory(int level) {
        if (level >= 20) {
            sCaptureGen.incrementAndGet();
        }
    }
}
