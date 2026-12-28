package local.launcherfix;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.CornerPathEffect;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.gathin.tvhome.Backdrop;
import com.gathin.tvhome.MainActivity;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * Compact 816x458dp borderless floating editorial music card (fix.179):
 * - Seamless color-matched atmospheric blur across the 26dp-rounded floating card
 * - Clean unobstructed rounded-square album poster on the left (zero play/pause overlay on poster)
 * - Left-aligned track title & artist directly beneath the poster
 * - 3-tier editorial lyrics stage on the right (bold main lyric + borderless frosted romaji capsule +
 *   translation sub-line + cached ARM NEON optical Depth-of-Field bokeh on inactive lines)
 * - Auto-resting minimal Liquid Glass remote HUD
 */
public final class MiniPlayer {
    public static final String TAG = "dock_mini_player";
    static final int ARTWORK_DECODE_CAP = 768;
    static final int DARK_INK_COLOR = 0xff0e1014;
    static final int CARD_WIDTH_DP = 816;
    static final int CARD_HEIGHT_DP = 458;
    static final int CARD_CORNER_DP = 26;
    static final int LEFT_COL_PAD_V_DP = 18;
    static final boolean HUD_APPLE_MINIMAL = true;
    static final boolean FORCE_WHITE_INK = true;
    static final float TIMELINE_IDLE_RADIUS_DP = 2.1f;
    static final float TIMELINE_FOCUS_RADIUS_DP = 2.6f;
    static final float SUBTITLE_MAX_WIDTH_FRAC = 0.44f;
    private static final long HUD_IDLE_MS = 4200L;
    private static final long AUDIO_LATENCY_LEAD_MS = 65L;
    private static WeakReference<Session> active = new WeakReference<>(null);

    private static final class InterpHolder {
        static final Interpolator ENTRANCE_EASE = new PathInterpolator(0.16f, 0.88f, 0.24f, 1.0f);
        static final Interpolator EXIT_EASE = new PathInterpolator(0.36f, 0.0f, 0.56f, 1.0f);
        static final Interpolator HUD_WAKE_EASE = new PathInterpolator(0.18f, 0.90f, 0.26f, 1.0f);
        static final Interpolator HUD_REST_EASE = new PathInterpolator(0.30f, 0.0f, 0.20f, 1.0f);
        static final Interpolator FOCUS_EASE = new PathInterpolator(0.18f, 0.88f, 0.24f, 1.0f);
    }

    private MiniPlayer() {}

    static int computeCardWidth(int availW, float dp) {
        float safeDp = dp > 0f ? dp : 1f;
        int targetW = Math.round(CARD_WIDTH_DP * safeDp);
        if (availW > 0) {
            targetW = Math.min(targetW, Math.max(Math.round(560f * safeDp), availW - Math.round(48f * safeDp)));
        }
        return targetW;
    }

    static int computeCardHeight(int availH, float dp) {
        float safeDp = dp > 0f ? dp : 1f;
        int targetH = Math.round(CARD_HEIGHT_DP * safeDp);
        if (availH > 0) {
            targetH = Math.min(targetH, Math.max(Math.round(340f * safeDp), availH - Math.round(36f * safeDp)));
        }
        return targetH;
    }

    static int computeEditorialCoverSize(int cardW, int cardH, float dp) {
        float safeDp = dp > 0f ? dp : 1f;
        int w = cardW > 0 ? cardW : Math.round(CARD_WIDTH_DP * safeDp);
        int h = cardH > 0 ? cardH : Math.round(CARD_HEIGHT_DP * safeDp);
        int byW = Math.round(w * 0.312f);
        int byH = Math.round(h * 0.555f);
        int raw = Math.min(byW, byH);
        int minPx = Math.round(168f * safeDp);
        int maxPx = Math.round(320f * safeDp);
        return Math.max(minPx, Math.min(maxPx, raw));
    }

    /**
     * Vertical glide applied to the poster+title showcase when controlsHud fades out at rest,
     * centering leftShowcase inside the 458dp floating card symmetrically.
     */
    static float computeRestShowcaseShift(int controlsHudHeightPx, int controlsTopMarginPx, float dp) {
        float safeDp = dp > 0f ? dp : 1f;
        if (controlsHudHeightPx <= 0) {
            return Math.round(37f * safeDp);
        }
        float occupied = Math.max(0, controlsHudHeightPx) + Math.max(0, controlsTopMarginPx);
        return Math.min(64f * safeDp, Math.round(occupied * 0.5f));
    }

    /**
     * Vertical translation aligning the Vinyl stage overlay center with the actual laid-out
     * coverCard center (handling 1-line and 2-line titles cleanly with zero shader rebuilds).
     */
    static float computeVinylBaseOffsetY(int panelW, int panelH, int coverTopInPanelPx, int coverHeightPx) {
        if (panelW <= 0 || panelH <= 0 || coverHeightPx <= 0) return 0f;
        float defaultCy = MusicStageEngine.vinylGeometry(panelW, panelH)[1];
        float actualCoverCy = coverTopInPanelPx + coverHeightPx * 0.5f;
        return actualCoverCy - defaultCy;
    }

    /** Policy resolver: locks Music Player ink to always-white when FORCE_WHITE_INK is enabled (fix.185). */
    static boolean resolveAdaptiveDarkInk(float regionLuma) {
        return !FORCE_WHITE_INK && MusicBackdropView.isLightBackdropLuma(regionLuma);
    }

    /**
     * Unified source arbitration (fix.180):
     * - Full synced network lyrics always win.
     * - While network lookup is "loading", hold back single-line appLive to prevent mid-song style flashes.
     * - Once lookup finishes without synced lyrics, fall back cleanly to appLive or Plain lyrics.
     */
    static Lyrics selectEffectiveLyrics(Lyrics netLyrics, String netStatus, Lyrics appLive) {
        if (netLyrics != null && netLyrics.isSynced()) return netLyrics;
        if ("loading".equals(netStatus)) return null;
        if (netLyrics != null && netLyrics.size() > 0) return netLyrics;
        if (appLive != null && appLive.size() > 0) return appLive;
        return netLyrics;
    }

    public static View create(Activity owner, View dock, float dp, Typeface font, boolean vi) {
        final View[] ref = new View[1];
        View pill = DockMusicPill.create(owner, dp, font, vi,
            new Glyph(Math.round(12 * dp), 0), () -> show(owner, ref[0], vi));
        ref[0] = pill;
        return pill;
    }

    private static void show(Activity owner, View origin, boolean vi) {
        if (owner.isFinishing() || owner.isDestroyed() || CrystalSoundEngine.isAmbientActive()) return;
        Session previous = active.get();
        if (previous != null && previous.dialog.isShowing()) {
            if (!previous.closing) return;
            previous.finishDismiss();
        }
        MemoryTrimmer.trimBeforePopup(owner);
        Session session = new Session(owner, origin, vi);
        active = new WeakReference<>(session);
        session.show();
    }

    public static boolean dismiss(Activity owner) { return dismiss(owner, true); }
    public static boolean dismissFromBack(Activity owner) {
        Session session = active.get();
        if (session == null || session.owner != owner || session.closed || session.closing) return false;
        CrystalSoundEngine.playClose(owner);
        session.dismissAnimated();
        return true;
    }

    private static boolean dismiss(Activity owner, boolean lifecycle) {
        Session session = active.get();
        if (session == null || session.owner != owner) return false;
        session.lifecycleClose = lifecycle;
        session.finishDismiss();
        return true;
    }

    static final class ConfirmPress {
        int key = -1;
        long down;
        void reset() { key = -1; }
        boolean accept(int code, int action, long time, int repeat, boolean canceled) {
            if (action == KeyEvent.ACTION_DOWN && repeat == 0) { key = code; down = time; }
            if (action != KeyEvent.ACTION_UP) return false;
            boolean accepted = key == code && down == time && !canceled;
            reset();
            return accepted;
        }
    }

    static <T extends ViewGroup> T unclipped(T group) {
        if (group != null) {
            group.setClipChildren(false);
            group.setClipToPadding(false);
        }
        return group;
    }

    static float timelineFocusPadDp() {
        return 7.0f;
    }

    static float timelineThumbGlowRadiusDp() {
        return 6.8f;
    }

    private static final class Session {
        final Activity owner;
        final Dialog dialog;
        final FrameLayout panel;
        final MusicBackdropView backdrop;
        final MusicStageEffectView stageEffect;
        final LinearLayout leftColumn;
        final LinearLayout leftShowcase;
        final FrameLayout coverCard;
        final ImageView coverArtView;
        final ImageView coverIdleGlyph;
        final TextView stageStyleButton;
        final LinearLayout trackHeader;
        final MusicVisualizerView visualizer;
        final LinearLayout controlsHud;
        final LinearLayout timeRow;
        final LinearLayout actionRow;
        final LinearLayout utilityRow;
        final View previousBtn, play, nextBtn;
        final TextView title, subtitle, sourceButton, openAppButton;
        final TextView elapsed, total;
        final Timeline timeline;
        final FrameLayout rightStage;
        final RubyLyricsView rubyStage;
        final ScrollView plainScroll;
        final GradientDrawable plainFocusBg;
        final RubyLyricsView.Plain plainView;
        final float[] lumaScratch = new float[2];

        final SpotifyMetadata metadata;
        final LiveLyrics lyrics;
        final AppLiveLyrics appLiveLyrics;
        final ArrayList<View> mediaButtons = new ArrayList<>(3);
        final ArrayList<ConfirmPress> presses = new ArrayList<>(3);
        final Handler clock = new Handler(Looper.getMainLooper());
        final Runnable clockTick = this::renderPlayback;
        final Runnable restHudTask = this::restHud;
        final WeakReference<View> origin;
        final float dp;
        final boolean vi;

        WallpaperTheme.Tone baseTone;
        WallpaperTheme.Tone activeTone;
        android.graphics.Bitmap currentArtBitmap;
        int currentArtGen = -1;
        int lastCoverSizePx;
        boolean leftDarkInk;
        boolean rightDarkInk;
        SpotifyMetadata.Response currentMedia;
        String activeSourcePackage = "";
        int stageStyle;
        Dialog sourceDialog;
        Lyrics lyricData;
        Lyrics appLiveData;
        int appLiveIndex = -1;
        boolean usingAppLive;
        Lyrics displayedSyncedLyrics;
        String lyricStatus = "waiting";
        int lyricIndex = Integer.MIN_VALUE;
        MusicPlayback playback = MusicPlayback.UNKNOWN;
        boolean commandPending;
        boolean motionReported;
        boolean mainFocused;
        boolean focusedWindow;
        boolean entranceActive;
        boolean hudAwake = true;
        int absorbedWakeKey = -1;
        int playGlyph = 1;
        boolean closing, closed, lifecycleClose;

        Session(Activity owner, View anchor, boolean vi) {
            this.owner = owner;
            this.vi = vi;
            dp = owner.getResources().getDisplayMetrics().density;
            origin = new WeakReference<>(anchor);
            baseTone = WallpaperTheme.sample(owner instanceof MainActivity
                && ((MainActivity) owner).wallpaperPlayer != null ? ((MainActivity) owner).wallpaperPlayer.current : null);
            activeTone = baseTone;

            dialog = new Dialog(owner) {
                @Override
                public void onWindowFocusChanged(boolean focused) {
                    super.onWindowFocusChanged(focused);
                    mainFocused = focused && !closed && !closing;
                    if (!focused) {
                        resetPresses();
                        resetLyricMotion();
                        clock.removeCallbacks(restHudTask);
                    }
                    boolean live = !closed && !closing;
                    if (metadata != null && live) {
                        if (focused) metadata.start(this); else metadata.stop(this);
                    }
                    syncWindowActivity();
                }

                @Override
                public void onBackPressed() {
                    dismissAnimated();
                }

                @Override
                public boolean dispatchKeyEvent(KeyEvent event) {
                    if (closing || closed) return true;
                    int action = event.getAction();
                    int code = event.getKeyCode();
                    if (action == KeyEvent.ACTION_DOWN) owner.onUserInteraction();

                    if (absorbedWakeKey != -1) {
                        if (code == absorbedWakeKey && action == KeyEvent.ACTION_UP) {
                            absorbedWakeKey = -1;
                            return true;
                        }
                        if (action == KeyEvent.ACTION_DOWN) absorbedWakeKey = -1;
                    }

                    if (isVolumeKey(code)) {
                        return super.dispatchKeyEvent(event);
                    }

                    if (!hudAwake) {
                        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                            return super.dispatchKeyEvent(event);
                        }
                        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
                                || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                            if (action == KeyEvent.ACTION_UP && event.getRepeatCount() == 0 && !event.isCanceled()) {
                                sendSelected(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                            }
                            return true;
                        }
                        if (isDirectionalDpad(code)) {
                            if (action == KeyEvent.ACTION_DOWN) {
                                absorbedWakeKey = code;
                                wakeHud(true);
                                View focused = getCurrentFocus();
                                if (focused == null || !focused.isShown()) play.requestFocus();
                            }
                            return true;
                        }
                        if (action == KeyEvent.ACTION_DOWN) {
                            wakeHud(true);
                        }
                    } else if (action == KeyEvent.ACTION_DOWN) {
                        scheduleHudRest();
                    }
                    return super.dispatchKeyEvent(event);
                }
            };
            dialog.setOwnerActivity(owner);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            final int cardRadius = px(CARD_CORNER_DP);
            panel = new FrameLayout(owner) {
                @Override
                protected void onMeasure(int widthSpec, int heightSpec) {
                    int availW = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        ? MeasureSpec.getSize(widthSpec) : 0;
                    int availH = MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED
                        ? MeasureSpec.getSize(heightSpec) : 0;
                    int targetW = computeCardWidth(availW, dp);
                    int targetH = computeCardHeight(availH, dp);
                    updateResponsiveGeometry(targetW, targetH);
                    super.onMeasure(
                        MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY)
                    );
                }
            };
            panel.setTag("music_popup");
            panel.setClipChildren(true);
            panel.setClipToPadding(true);
            panel.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cardRadius);
                }
            });
            panel.setClipToOutline(true);

            // 1. Seamless color-matched atmospheric blur across the entire floating 816x458dp card.
            stageStyle = MusicStageEffectView.loadSavedStyle(owner);
            backdrop = new MusicBackdropView(owner, dp, baseTone);
            backdrop.setAtmosphereOnly(true, false);
            backdrop.setLumaListener((leftLuma, rightLuma) -> {
                if (!closed) {
                    applyAdaptiveInk(
                        resolveAdaptiveDarkInk(leftLuma),
                        resolveAdaptiveDarkInk(rightLuma)
                    );
                }
            });
            panel.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

            // 1b. Optional Liquid Glass stage visual layer (Vinyl turntable).
            stageEffect = new MusicStageEffectView(owner, dp);
            stageEffect.setTag("music_stage_effect");
            stageEffect.setStyle(stageStyle);
            panel.addView(stageEffect, new FrameLayout.LayoutParams(-1, -1));

            // 2. Left editorial showcase column: clean rounded-square poster + title/artist + auto-resting HUD.
            int initialCardW = px(CARD_WIDTH_DP);
            int initialCardH = px(CARD_HEIGHT_DP);
            int initialCover = computeEditorialCoverSize(initialCardW, initialCardH, dp);
            lastCoverSizePx = initialCover;

            leftColumn = unclipped(new LinearLayout(owner));
            leftColumn.setOrientation(LinearLayout.VERTICAL);
            leftColumn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            leftColumn.setPadding(px(28), px(LEFT_COL_PAD_V_DP), px(10), px(LEFT_COL_PAD_V_DP));
            FrameLayout.LayoutParams leftColLp = new FrameLayout.LayoutParams(
                Math.max(px(380), initialCover + px(92)), -1, Gravity.START | Gravity.TOP);
            panel.addView(leftColumn, leftColLp);
            leftColumn.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncVinylAnchor(false));

            leftShowcase = unclipped(new LinearLayout(owner));
            leftShowcase.setOrientation(LinearLayout.VERTICAL);
            leftShowcase.setGravity(Gravity.START | Gravity.TOP);
            leftColumn.addView(leftShowcase, new LinearLayout.LayoutParams(-1, -2));

            final int coverRadius = px(11);
            coverCard = new FrameLayout(owner);
            coverCard.setTag("music_cover_card");
            coverCard.setBackgroundColor(0x1e000000);
            coverCard.setElevation(px(8));
            coverCard.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), coverRadius);
                }
            });
            coverCard.setClipToOutline(true);

            coverArtView = new ImageView(owner);
            coverArtView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            coverCard.addView(coverArtView, new FrameLayout.LayoutParams(-1, -1));

            coverIdleGlyph = new ImageView(owner);
            coverIdleGlyph.setScaleType(ImageView.ScaleType.CENTER);
            coverIdleGlyph.setImageDrawable(new Glyph(px(48), 0, 0x42ffffff));
            coverCard.addView(coverIdleGlyph, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

            LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(initialCover, initialCover);
            leftShowcase.addView(coverCard, coverLp);
            syncCoverVisibilityForStyle(false);

            trackHeader = new LinearLayout(owner);
            trackHeader.setOrientation(LinearLayout.HORIZONTAL);
            trackHeader.setGravity(Gravity.BOTTOM | Gravity.START);
            trackHeader.setBaselineAligned(true);
            title = text(vi ? "Nhạc" : "Music", 16, Color.WHITE);
            title.setTextSize(16.5f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.START);
            title.setSingleLine(true);
            title.setShadowLayer(px(3.5f), 0f, px(1f), 0x64000000);
            trackHeader.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

            subtitle = text(vi ? "Điều khiển ứng dụng đang phát" : "Control your media app", 11, 0xb8ffffff);
            subtitle.setTextSize(11.5f);
            subtitle.setGravity(Gravity.END);
            subtitle.setSingleLine(true);
            subtitle.setMaxWidth(Math.round(initialCover * SUBTITLE_MAX_WIDTH_FRAC));
            subtitle.setShadowLayer(px(2.8f), 0f, px(0.8f), 0x58000000);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
            subLp.setMarginStart(px(10));
            trackHeader.addView(subtitle, subLp);

            visualizer = new MusicVisualizerView(owner, dp, MusicVisualizerView.MODE_STAGE);
            visualizer.setTag("music_visualizer");
            visualizer.setVisibility(View.GONE);

            LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(initialCover, -2);
            headerLp.topMargin = px(14);
            leftShowcase.addView(trackHeader, headerLp);

            controlsHud = unclipped(new LinearLayout(owner));
            controlsHud.setOrientation(LinearLayout.VERTICAL);
            controlsHud.setGravity(Gravity.START);
            LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(-1, -2);
            hudLp.topMargin = px(10);
            leftColumn.addView(controlsHud, hudLp);

            timeline = new Timeline(owner, dp);
            timeline.setId(View.generateViewId());
            timeline.setTag("music_timeline");
            timeline.setFocusable(false);
            timeline.setContentDescription(vi ? "Thanh tiến trình; dùng trái phải để tua 10 giây" : "Playback timeline; use left and right to seek 10 seconds");
            timeline.setOnFocusChangeListener((v, f) -> v.invalidate());
            timeline.setOnKeyListener((v, code, event) -> {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        sendSelected(code == KeyEvent.KEYCODE_DPAD_RIGHT
                            ? KeyEvent.KEYCODE_MEDIA_FAST_FORWARD : KeyEvent.KEYCODE_MEDIA_REWIND);
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                        || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
                    if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0 && !event.isCanceled()) {
                        sendSelected(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                    }
                    return true;
                }
                return false;
            });
            controlsHud.addView(timeline, new LinearLayout.LayoutParams(initialCover, px(16)));

            timeRow = new LinearLayout(owner);
            timeRow.setOrientation(LinearLayout.HORIZONTAL);
            timeRow.setGravity(Gravity.CENTER_VERTICAL);
            elapsed = text("--:--", 10, 0xb0ffffff);
            elapsed.setTextSize(10.5f);
            elapsed.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            elapsed.setFontFeatureSettings("tnum");
            elapsed.setShadowLayer(px(2.5f), 0f, px(0.8f), 0x58000000);
            total = text("--:--", 10, 0xb0ffffff);
            total.setTextSize(10.5f);
            total.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            total.setFontFeatureSettings("tnum");
            total.setShadowLayer(px(2.5f), 0f, px(0.8f), 0x58000000);
            timeRow.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1f));
            timeRow.addView(total, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(initialCover, px(14));
            timeLp.topMargin = -px(2);
            controlsHud.addView(timeRow, timeLp);

            actionRow = unclipped(new LinearLayout(owner));
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setGravity(Gravity.CENTER);
            actionRow.setBaselineAligned(false);
            previousBtn = button(2, KeyEvent.KEYCODE_MEDIA_PREVIOUS, vi ? "Bài trước" : "Previous track", false);
            play = button(1, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, vi ? "Phát / tạm dừng" : "Play / pause", true);
            nextBtn = button(3, KeyEvent.KEYCODE_MEDIA_NEXT, vi ? "Bài sau" : "Next track", false);
            actionRow.addView(previousBtn);
            actionRow.addView(play);
            actionRow.addView(nextBtn);
            LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(initialCover, px(46));
            actLp.topMargin = px(6);
            controlsHud.addView(actionRow, actLp);

            utilityRow = unclipped(new LinearLayout(owner));
            utilityRow.setOrientation(LinearLayout.HORIZONTAL);
            utilityRow.setGravity(Gravity.CENTER);
            utilityRow.setBaselineAligned(false);

            sourceButton = pillButton(vi ? "Nguồn ▾" : "Source ▾", "music_source",
                vi ? "Chọn nguồn phát nhạc" : "Choose media source", this::chooseSource);
            sourceButton.setTextSize(10f);
            sourceButton.setTextColor(0x9effffff);
            sourceButton.setPadding(px(7), 0, px(7), 0);
            sourceButton.setMaxWidth(px(96));
            utilityRow.addView(sourceButton, new LinearLayout.LayoutParams(-2, px(26)));

            stageStyleButton = pillButton(MusicStageEngine.pillLabel(stageStyle, vi), "music_stage_style",
                vi ? "Đổi hiệu ứng nền phát nhạc" : "Cycle stage visual style", this::cycleStageStyle);
            stageStyleButton.setTextSize(10f);
            stageStyleButton.setTextColor(0x9effffff);
            stageStyleButton.setPadding(px(7), 0, px(7), 0);
            LinearLayout.LayoutParams styleLp = new LinearLayout.LayoutParams(-2, px(26));
            styleLp.setMarginStart(px(4));
            utilityRow.addView(stageStyleButton, styleLp);

            openAppButton = pillButton(vi ? "↗ Mở app" : "↗ Open", "music_open_app",
                vi ? "Mở ứng dụng nhạc đang phát" : "Open active music app", this::openMusicApp);
            openAppButton.setTextSize(10f);
            openAppButton.setTextColor(0x9effffff);
            openAppButton.setPadding(px(7), 0, px(7), 0);
            openAppButton.setVisibility(View.GONE);
            LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(-2, px(26));
            openLp.setMarginStart(px(4));
            utilityRow.addView(openAppButton, openLp);

            LinearLayout.LayoutParams utilLp = new LinearLayout.LayoutParams(initialCover, px(26));
            utilLp.topMargin = px(2);
            controlsHud.addView(utilityRow, utilLp);

            // 3. Right 3-tier editorial lyric stage (bold main + frosted romaji pill + translation + NEON DoF bokeh).
            rightStage = new FrameLayout(owner);
            rightStage.setClipChildren(true);
            rightStage.setClipToPadding(false);
            FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(-1, -1);
            rightLp.setMarginStart(Math.max(Math.round(initialCardW * 0.422f), px(28) + initialCover + px(36)));
            rightLp.setMarginEnd(px(26));
            panel.addView(rightStage, rightLp);

            rubyStage = new RubyLyricsView(owner, dp, vi);
            rubyStage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            rightStage.addView(rubyStage, new FrameLayout.LayoutParams(-1, -1));

            plainScroll = new ScrollView(owner);
            plainScroll.setId(View.generateViewId());
            plainScroll.setTag("music_plain_lyrics");
            plainScroll.setFocusable(true);
            plainScroll.setVerticalScrollBarEnabled(false);
            plainScroll.setClipToPadding(false);
            plainScroll.setPadding(px(4), px(12), px(4), px(16));
            plainScroll.setVisibility(View.GONE);
            StateListDrawable plainFocus = new StateListDrawable();
            plainFocusBg = new GradientDrawable();
            plainFocusBg.setColor(0x14ffffff);
            plainFocusBg.setCornerRadius(px(12));
            plainFocus.addState(new int[]{android.R.attr.state_focused}, plainFocusBg);
            plainFocus.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
            plainScroll.setBackground(plainFocus);
            plainScroll.setContentDescription(vi ? "Lời chưa đồng bộ; dùng lên xuống để đọc từng dòng" : "Unsynced lyrics; use up and down to move between lines");
            plainScroll.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                int delta = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    scheduleHudRest();
                    return rubyStage.scrollPlain(delta, motionEnabled());
                }
                return rubyStage.canScrollPlain(delta);
            });
            plainView = new RubyLyricsView.Plain(owner, dp);
            plainScroll.addView(plainView, new ScrollView.LayoutParams(-1, -2));
            rightStage.addView(plainScroll, new FrameLayout.LayoutParams(-1, -1));

            applyControlTint(activeTone);
            wireFocus();

            appLiveLyrics = new AppLiveLyrics(vi, (data, idx, appended) -> {
                if (closed) return;
                appLiveData = data;
                appLiveIndex = idx;
                syncLyricsStage(appended);
            });
            LiveLyrics.cancelPrefetch();
            lyrics = new LiveLyrics(owner, (data, status) -> {
                if (closed) return;
                lyricData = data;
                lyricStatus = status;
                syncLyricsStage(false);
            });
            rubyStage.setLyrics(null, "waiting");

            Backdrop.wrap(owner, dialog, panel, true, 0);

            metadata = new SpotifyMetadata(owner, (response, connected) -> {
                if (closed || closing) return;
                applyMetadataResponse(response, connected, null, motionEnabled(), true);
            }, 2000L, ARTWORK_DECODE_CAP);
            metadata.wakeForInteractiveOpen();

            DockMusicPill.Snapshot seeded = DockMusicPill.latestSnapshot(owner);
            if (seeded != null && seeded.response != null) {
                applyMetadataResponse(seeded.response, seeded.connected, seeded.tone, false, false);
            }
            dialog.setOnDismissListener(ignored -> close());
        }

        private void updateResponsiveGeometry(int targetW, int targetH) {
            int coverSize = computeEditorialCoverSize(targetW, targetH, dp);
            if (coverSize == lastCoverSizePx) return;
            lastCoverSizePx = coverSize;

            ViewGroup.LayoutParams cLp = coverCard.getLayoutParams();
            if (cLp != null) {
                cLp.width = coverSize;
                cLp.height = coverSize;
            }
            ViewGroup.LayoutParams hLp = trackHeader.getLayoutParams();
            if (hLp != null) {
                hLp.width = coverSize;
            }
            subtitle.setMaxWidth(Math.round(coverSize * SUBTITLE_MAX_WIDTH_FRAC));
            for (View row : new View[]{timeline, timeRow, actionRow, utilityRow}) {
                ViewGroup.LayoutParams rLp = row.getLayoutParams();
                if (rLp != null) rLp.width = coverSize;
            }
            FrameLayout.LayoutParams leftLp = (FrameLayout.LayoutParams) leftColumn.getLayoutParams();
            if (leftLp != null) {
                leftLp.width = Math.max(px(380), coverSize + px(92));
            }
            FrameLayout.LayoutParams rightLp = (FrameLayout.LayoutParams) rightStage.getLayoutParams();
            if (rightLp != null) {
                int idealStart = Math.max(Math.round(targetW * 0.422f), px(28) + coverSize + px(36));
                rightLp.setMarginStart(idealStart);
                rightLp.setMarginEnd(px(26));
            }
        }

        private void syncCoverVisibilityForStyle(boolean animate) {
            boolean showSquareCover = stageStyle != MusicStageEngine.STYLE_VINYL;
            coverCard.animate().cancel();
            if (showSquareCover) {
                coverCard.setVisibility(View.VISIBLE);
                if (animate && motionEnabled()) {
                    coverCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
                } else {
                    coverCard.setAlpha(1f);
                    coverCard.setScaleX(1f);
                    coverCard.setScaleY(1f);
                }
            } else {
                if (animate && motionEnabled()) {
                    coverCard.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(200L)
                        .setInterpolator(InterpHolder.HUD_REST_EASE)
                        .withEndAction(() -> {
                            if (stageStyle == MusicStageEngine.STYLE_VINYL) {
                                coverCard.setVisibility(View.INVISIBLE);
                            }
                        }).start();
                } else {
                    coverCard.setAlpha(0f);
                    coverCard.setVisibility(View.INVISIBLE);
                }
            }
        }

        private void applyMetadataResponse(SpotifyMetadata.Response response, boolean connected,
                                           WallpaperTheme.Tone preSampledTone, boolean allowBackdropCrossfade,
                                           boolean fullResArtwork) {
            String name = response.title, artist = response.artist, album = response.album, spotifyId = response.spotifyId;
            android.graphics.Bitmap bitmap = response.art;
            MusicPlayback state = response.playback;

            title.setText(name.isEmpty() ? (vi ? "Nhạc" : "Music") : name);
            subtitle.setText(!connected ? (vi ? "Chưa kết nối thông tin nhạc" : "Music info disconnected")
                : name.isEmpty() ? (vi ? "Mở ứng dụng nhạc và phát một bài" : "Play a track in your music app")
                : artist.isEmpty() ? response.sourceLabel() : artist);
            currentMedia = connected && fullResArtwork ? response : null;
            activeSourcePackage = connected && response != null && MediaSources.validPackage(response.source) ? response.source : "";

            String sourceLabel = response.sourceLabel();
            String shortSource = sourceLabel.isEmpty() ? (vi ? "Nguồn" : "Source") : sourceLabel;
            sourceButton.setText((metadataAutomatic() ? "" : "✓ ") + shortSource + " ▾");
            boolean showOpenApp = !activeSourcePackage.isEmpty();
            if (!showOpenApp && openAppButton.hasFocus()) play.requestFocus();
            openAppButton.setVisibility(showOpenApp ? View.VISIBLE : View.GONE);
            if (connected && !response.source.isEmpty() && state.playing()) {
                RecentApps.record(owner, response.source);
            }

            for (View control : mediaButtons) {
                int key = Integer.parseInt(control.getTag().toString().substring("music_control_".length()));
                control.setAlpha(currentMedia != null && MediaSources.supports(response.actions, key, state.playing()) ? 1f : .35f);
            }
            boolean canSeek = currentMedia != null && state.duration > 0
                && MediaSources.supports(response.actions, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, state.playing());
            if (!canSeek && timeline.hasFocus()) play.requestFocus();
            timeline.setFocusable(canSeek);

            WallpaperTheme.Tone cachedTone = connected ? MusicBackdropView.cachedToneFor(response.revision) : null;
            WallpaperTheme.Tone nextTone = cachedTone != null ? cachedTone
                : preSampledTone != null ? preSampledTone
                : (bitmap != null && !bitmap.isRecycled() ? WallpaperTheme.sample(bitmap) : baseTone);
            if (!sameTone(nextTone, activeTone)) {
                activeTone = nextTone;
                applyControlTint(activeTone);
            }
            android.graphics.Bitmap nextArt = connected && bitmap != null && !bitmap.isRecycled() ? bitmap : null;
            int nextArtGen = nextArt != null ? nextArt.getGenerationId() : -1;
            if (nextArt != currentArtBitmap || nextArtGen != currentArtGen) {
                currentArtBitmap = nextArt;
                currentArtGen = nextArtGen;
                coverArtView.setImageBitmap(currentArtBitmap);
                coverIdleGlyph.setVisibility(currentArtBitmap == null ? View.VISIBLE : View.GONE);
                MusicBackdropView.estimateRegionLumas(currentArtBitmap, true, lumaScratch);
                applyAdaptiveInk(
                    resolveAdaptiveDarkInk(lumaScratch[0]),
                    resolveAdaptiveDarkInk(lumaScratch[1])
                );
            }
            backdrop.setArtwork(connected ? response.revision : "", currentArtBitmap,
                activeTone, allowBackdropCrossfade, fullResArtwork);
            stageEffect.setArtwork(currentArtBitmap);
            boolean hasTrack = connected && !name.isEmpty();
            trackShown = hasTrack;
            String trackSeed = hasTrack ? (response.revision.isEmpty() ? name + "|" + artist : response.revision) : "";
            visualizer.setTrackSeed(trackSeed);
            stageEffect.setTrackSeed(trackSeed);

            playback = connected ? state : MusicPlayback.UNKNOWN;
            if (!playback.playing()) resetLyricMotion();
            appLiveLyrics.update(connected, response.source, sourceLabel, name, artist,
                response.youtubeId, playback.duration, response.liveLyric);
            lyrics.setTrack(connected ? name : "", connected ? artist : "", connected ? album : "",
                connected ? spotifyId : "", connected ? response.youtubeId : "", playback.duration);
            if (metadata != null) metadata.setFastPoll(showingAppLive() && playback.playing());
            wireFocus();
            renderPlayback();
        }

        private static boolean sameTone(WallpaperTheme.Tone a, WallpaperTheme.Tone b) {
            if (a == b) return true;
            if (a == null || b == null) return false;
            return a.accent == b.accent && a.hue == b.hue && a.top == b.top
                && a.middle == b.middle && a.bottom == b.bottom
                && a.tile == b.tile && a.focus == b.focus && a.hairline == b.hairline;
        }

        private static void dismissQuietly(Dialog d) {
            if (d == null) return;
            try {
                if (d.isShowing()) d.dismiss();
            } catch (Throwable ignored) {}
        }

        private void syncWindowActivity() {
            boolean activeFocus = !closed && !closing && mainFocused;
            focusedWindow = activeFocus;
            if (lyrics != null && !closed && !closing) {
                if (activeFocus) lyrics.start(); else lyrics.stop();
            }
            clock.removeCallbacks(clockTick);
            if (rubyStage != null) rubyStage.removeCallbacks(clockTick);
            syncVisualizerState();
            if (timeline != null && activeFocus) {
                renderPlayback();
                if (mainFocused && hudAwake) scheduleHudRest();
            }
        }

        private static boolean isDirectionalDpad(int code) {
            return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        }

        private static boolean isVolumeKey(int code) {
            return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_CAPTIONS;
        }

        private boolean hasChildDialog() {
            return sourceDialog != null && sourceDialog.isShowing();
        }

        private void scheduleHudRest() {
            clock.removeCallbacks(restHudTask);
            if (!closed && mainFocused) {
                clock.postDelayed(restHudTask, HUD_IDLE_MS);
            }
        }

        private float currentRestShift() {
            int hudMarginTop = controlsHud.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                ? ((ViewGroup.MarginLayoutParams) controlsHud.getLayoutParams()).topMargin : px(8);
            return computeRestShowcaseShift(controlsHud.getHeight(), hudMarginTop, dp);
        }

        private float currentVinylBaseOffsetY() {
            return computeVinylBaseOffsetY(
                panel.getWidth(),
                panel.getHeight(),
                leftColumn.getTop() + leftShowcase.getTop() + coverCard.getTop(),
                coverCard.getHeight()
            );
        }

        private void syncVinylAnchor(boolean animate) {
            if (closed || closing) return;
            float targetY = currentVinylBaseOffsetY() + (hudAwake ? 0f : currentRestShift());
            stageEffect.animate().cancel();
            if (animate && motionEnabled()) {
                stageEffect.animate().setStartDelay(hudAwake ? 0L : 50L).translationY(targetY)
                    .setDuration(hudAwake ? 240L : 300L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
            } else {
                stageEffect.setTranslationY(targetY);
            }
        }

        private void wakeHud(boolean animate) {
            clock.removeCallbacks(restHudTask);
            if (!hudAwake) {
                hudAwake = true;
                rubyStage.setHudAwake(true);
                leftShowcase.animate().cancel();
                controlsHud.animate().cancel();
                stageEffect.animate().cancel();
                float vinylY = currentVinylBaseOffsetY();
                if (animate && motionEnabled()) {
                    leftShowcase.animate().setStartDelay(0L).translationY(0f).setDuration(310L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
                    stageEffect.animate().setStartDelay(0L).translationY(vinylY).setDuration(310L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
                    controlsHud.setTranslationY(px(8));
                    controlsHud.animate().setStartDelay(65L).alpha(1f).translationY(0f).setDuration(285L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
                } else {
                    leftShowcase.setTranslationY(0f);
                    stageEffect.setTranslationY(vinylY);
                    controlsHud.setAlpha(1f);
                    controlsHud.setTranslationY(0f);
                }
            }
            scheduleHudRest();
        }

        private void restHud() {
            clock.removeCallbacks(restHudTask);
            if (closed || closing || !mainFocused || !hudAwake) return;
            if (hasChildDialog() || (plainScroll.getVisibility() == View.VISIBLE && plainScroll.hasFocus())) {
                scheduleHudRest();
                return;
            }
            hudAwake = false;
            rubyStage.setHudAwake(false);
            float showcaseShift = currentRestShift();
            float vinylY = currentVinylBaseOffsetY() + showcaseShift;
            leftShowcase.animate().cancel();
            controlsHud.animate().cancel();
            stageEffect.animate().cancel();
            if (motionEnabled()) {
                controlsHud.animate().setStartDelay(0L).alpha(0f).translationY(px(8)).setDuration(310L).setInterpolator(InterpHolder.HUD_REST_EASE).start();
                leftShowcase.animate().setStartDelay(60L).translationY(showcaseShift).setDuration(380L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
                stageEffect.animate().setStartDelay(60L).translationY(vinylY).setDuration(380L).setInterpolator(InterpHolder.HUD_WAKE_EASE).start();
            } else {
                leftShowcase.setTranslationY(showcaseShift);
                stageEffect.setTranslationY(vinylY);
                controlsHud.setAlpha(0f);
                controlsHud.setTranslationY(px(8));
            }
        }

        private void applyAdaptiveInk(boolean nextLeftDark, boolean nextRightDark) {
            if (FORCE_WHITE_INK) {
                nextLeftDark = false;
                nextRightDark = false;
            }
            if (nextLeftDark != leftDarkInk) {
                leftDarkInk = nextLeftDark;
                int ink = leftDarkInk ? DARK_INK_COLOR : Color.WHITE;
                title.setTextColor(ink);
                title.setShadowLayer(leftDarkInk ? px(2f) : px(3f), 0f,
                    leftDarkInk ? px(0.5f) : px(1f), leftDarkInk ? 0x48ffffff : 0x54000000);
                subtitle.setTextColor(leftDarkInk ? 0xb20e1014 : 0xb2ffffff);
                subtitle.setShadowLayer(leftDarkInk ? px(1.8f) : px(2.5f), 0f,
                    leftDarkInk ? px(0.5f) : px(0.8f), leftDarkInk ? 0x40ffffff : 0x48000000);
                int timeColor = leftDarkInk ? 0xa80e1014 : 0xa8ffffff;
                int timeShadow = leftDarkInk ? 0x3cffffff : 0x48000000;
                float timeRad = leftDarkInk ? px(1.8f) : px(2.5f);
                float timeDy = leftDarkInk ? px(0.5f) : px(0.8f);
                elapsed.setTextColor(timeColor);
                elapsed.setShadowLayer(timeRad, 0f, timeDy, timeShadow);
                total.setTextColor(timeColor);
                total.setShadowLayer(timeRad, 0f, timeDy, timeShadow);
                timeline.setDarkInk(leftDarkInk);
                visualizer.setDarkInk(leftDarkInk);
                for (int i = 0; i < mediaButtons.size(); i++) {
                    View btn = mediaButtons.get(i);
                    if (btn instanceof ImageView) {
                        Drawable d = ((ImageView) btn).getDrawable();
                        if (d instanceof Glyph) {
                            ((Glyph) d).setInkColor(ink);
                        }
                    }
                }
                int pillText = leftDarkInk ? 0x9e0e1014 : 0x9effffff;
                int pillShadow = leftDarkInk ? 0x38ffffff : 0x44000000;
                float pillRad = leftDarkInk ? px(1.8f) : px(2.5f);
                float pillDy = leftDarkInk ? px(0.5f) : px(0.8f);
                for (TextView pill : new TextView[]{sourceButton, stageStyleButton, openAppButton}) {
                    pill.setTextColor(pillText);
                    pill.setShadowLayer(pillRad, 0f, pillDy, pillShadow);
                }
                applyControlTint(activeTone);
            }
            if (nextRightDark != rightDarkInk) {
                rightDarkInk = nextRightDark;
                rubyStage.setDarkInk(rightDarkInk);
                plainView.setDarkInk(rightDarkInk);
                plainFocusBg.setColor(rightDarkInk ? 0x140e1014 : 0x14ffffff);
                plainScroll.invalidate();
            }
        }

        private static Drawable adaptiveWash(float radius, WallpaperTheme.Tone tone, boolean pressed, boolean darkInk) {
            if (darkInk) {
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{pressed ? 0x480e1014 : 0x340e1014, pressed ? 0x300e1014 : 0x200e1014});
                bg.setCornerRadius(radius);
                return bg;
            }
            Drawable d = WallpaperTheme.focusWash(radius, tone, pressed);
            d.setAlpha(pressed ? 196 : 220);
            return d;
        }

        private void applyControlTint(WallpaperTheme.Tone tone) {
            for (int i = 0; i < mediaButtons.size(); i++) {
                View btn = mediaButtons.get(i);
                boolean primary = btn == play;
                float rad = px(primary ? 46 : 42) * 0.5f;
                StateListDrawable bg = new StateListDrawable();
                Drawable pressed = adaptiveWash(rad, tone, true, leftDarkInk);
                Drawable focused = adaptiveWash(rad, tone, false, leftDarkInk);
                GradientDrawable idle = new GradientDrawable();
                idle.setCornerRadius(rad);
                idle.setColor(Color.TRANSPARENT);
                bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
                bg.addState(new int[]{android.R.attr.state_focused}, focused);
                bg.addState(new int[]{}, idle);
                btn.setBackground(bg);
            }
            stylePill(sourceButton, px(13), tone, Color.TRANSPARENT, leftDarkInk);
            stylePill(stageStyleButton, px(13), tone, Color.TRANSPARENT, leftDarkInk);
            stylePill(openAppButton, px(13), tone, Color.TRANSPARENT, leftDarkInk);
            visualizer.setTone(tone);
            stageEffect.setTone(tone);
        }

        private void stylePill(View pill, int radius, WallpaperTheme.Tone tone, int idleColor) {
            stylePill(pill, radius, tone, idleColor, false);
        }

        private void stylePill(View pill, int radius, WallpaperTheme.Tone tone, int idleColor, boolean darkInk) {
            StateListDrawable bg = new StateListDrawable();
            Drawable pressed = adaptiveWash(radius, tone, true, darkInk);
            Drawable focused = adaptiveWash(radius, tone, false, darkInk);
            GradientDrawable idle = new GradientDrawable();
            idle.setCornerRadius(radius);
            idle.setColor(idleColor);
            bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
            bg.addState(new int[]{android.R.attr.state_focused}, focused);
            bg.addState(new int[]{}, idle);
            pill.setBackground(bg);
        }

        private void wireFocus() {
            boolean plainVisible = plainScroll.getVisibility() == View.VISIBLE;
            boolean canSeek = timeline.isFocusable();
            int actionUpId = canSeek ? timeline.getId() : 0;

            if (canSeek) {
                timeline.setNextFocusLeftId(timeline.getId());
                timeline.setNextFocusRightId(plainVisible ? plainScroll.getId() : timeline.getId());
                timeline.setNextFocusDownId(play.getId());
                timeline.setNextFocusUpId(timeline.getId());
            }

            ArrayList<View> utils = new ArrayList<>(3);
            utils.add(sourceButton);
            utils.add(stageStyleButton);
            if (openAppButton.getVisibility() == View.VISIBLE) utils.add(openAppButton);

            // Row 1: centered transport icons (Prev <-> Play <-> Next)
            previousBtn.setNextFocusLeftId(previousBtn.getId());
            previousBtn.setNextFocusRightId(play.getId());
            previousBtn.setNextFocusUpId(actionUpId != 0 ? actionUpId : previousBtn.getId());
            previousBtn.setNextFocusDownId(sourceButton.getId());

            play.setNextFocusLeftId(previousBtn.getId());
            play.setNextFocusRightId(nextBtn.getId());
            play.setNextFocusUpId(actionUpId != 0 ? actionUpId : play.getId());
            play.setNextFocusDownId(stageStyleButton.getId());

            nextBtn.setNextFocusLeftId(play.getId());
            nextBtn.setNextFocusRightId(plainVisible ? plainScroll.getId() : nextBtn.getId());
            nextBtn.setNextFocusUpId(actionUpId != 0 ? actionUpId : nextBtn.getId());
            nextBtn.setNextFocusDownId(utils.get(utils.size() - 1).getId());

            // Row 2: centered minimal utility row (Source <-> Glass/Vinyl <-> Open)
            for (int i = 0; i < utils.size(); i++) {
                View cur = utils.get(i);
                View left = i == 0 ? cur : utils.get(i - 1);
                View right = i == utils.size() - 1 ? (plainVisible ? plainScroll : cur) : utils.get(i + 1);
                cur.setNextFocusLeftId(left.getId());
                cur.setNextFocusRightId(right.getId());
                cur.setNextFocusUpId(i == 0 ? previousBtn.getId() : (i == 1 ? play.getId() : nextBtn.getId()));
                cur.setNextFocusDownId(cur.getId());
            }
            if (plainVisible) {
                plainScroll.setNextFocusLeftId(nextBtn.getId());
                plainScroll.setNextFocusRightId(plainScroll.getId());
            }
        }

        void cycleStageStyle() {
            if (closed || closing) return;
            wakeHud(false);
            stageStyle = MusicStageEngine.nextStyle(stageStyle);
            MusicStageEffectView.saveStyle(owner, stageStyle);
            stageStyleButton.setText(MusicStageEngine.pillLabel(stageStyle, vi));
            syncCoverVisibilityForStyle(true);
            stageEffect.setStyle(stageStyle);
            syncVisualizerState();
        }

        void openMusicApp() {
            String pkg = currentMedia != null && !currentMedia.source.isEmpty() ? currentMedia.source : activeSourcePackage;
            if (closed || pkg.isEmpty()) return;
            android.content.pm.PackageManager pm = owner.getPackageManager();
            android.content.Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (intent == null) intent = pm.getLaunchIntentForPackage(pkg);
            if (intent == null) {
                Toast.makeText(owner, vi ? "Không tìm thấy màn hình chính của ứng dụng này"
                    : "Cannot open this media app directly", Toast.LENGTH_SHORT).show();
                return;
            }
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                RecentApps.record(owner, pkg);
                lifecycleClose = true;
                close();
                dismissQuietly(dialog);
                owner.startActivity(intent);
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(owner, vi ? "Không mở được ứng dụng nhạc" : "Could not open media app", Toast.LENGTH_SHORT).show();
            }
        }

        boolean metadataAutomatic() { return metadata == null || metadata.automatic(); }

        void chooseSource() {
            if (closed || sourceDialog != null) return;
            wakeHud(false);
            SpotifyMetadata.Response snapshot = currentMedia;
            Dialog picker = new Dialog(owner);
            picker.setOwnerActivity(owner);
            picker.requestWindowFeature(Window.FEATURE_NO_TITLE);
            sourceDialog = picker;
            LinearLayout content = new LinearLayout(owner);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(px(20), px(16), px(20), px(16));
            content.setBackground(WallpaperTheme.glass(dp, activeTone));
            TextView heading = text(vi ? "Nguồn phát nhạc" : "Media source", 16, Color.WHITE);
            heading.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            content.addView(heading, new LinearLayout.LayoutParams(-1, px(36)));
            ScrollView scroll = new ScrollView(owner);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout rows = new LinearLayout(owner);
            rows.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(rows);
            int count = snapshot == null ? 0 : snapshot.sources.length;
            View focused = sourceRow(rows, picker, "", vi ? "Tự động · ưu tiên ứng dụng đang phát" : "Auto · prefer the playing app", metadata.automatic());
            if (snapshot != null) {
                for (SpotifyMetadata.Source source : snapshot.sources) {
                    String status = source.state == 3 ? (vi ? "Đang phát" : "Playing")
                        : source.state == 2 ? (vi ? "Tạm dừng" : "Paused") : "";
                    boolean selected = !metadata.automatic() && source.id.equals(snapshot.sessionId);
                    View row = sourceRow(rows, picker, source.id, source.label + (status.isEmpty() ? "" : " · " + status), selected);
                    if (selected) focused = row;
                }
            }
            if (count == 0) {
                TextView empty = text(vi ? "Phát nhạc trong ứng dụng để hiện ở đây" : "Play media in an app to see it here", 11, 0x99ffffff);
                empty.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                rows.addView(empty, new LinearLayout.LayoutParams(-1, px(40)));
            }
            content.addView(scroll, new LinearLayout.LayoutParams(px(360), px(Math.min(300, (count + 1) * 46 + (count == 0 ? 40 : 0)))));
            Backdrop.wrap(owner, picker, content, true, 0);
            picker.setOnDismissListener(ignored -> {
                sourceDialog = null;
                if (!closed) {
                    wakeHud(false);
                    sourceButton.requestFocus();
                }
            });
            picker.show();
            picker.getWindow().setLayout(-1, -1);
            focused.requestFocus();
        }

        View sourceRow(LinearLayout rows, Dialog picker, String id, String label, boolean selected) {
            TextView row = text((selected ? "✓  " : "") + label, 12, Color.WHITE);
            row.setId(View.generateViewId());
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setPadding(px(12), 0, px(12), 0);
            row.setFocusable(true);
            row.setClickable(true);
            row.setTag("music_source_" + (id.isEmpty() ? "auto" : id));
            stylePill(row, px(10), activeTone, Color.TRANSPARENT);
            row.setOnClickListener(view -> {
                if (closed) return;
                currentMedia = null;
                activeSourcePackage = "";
                if (openAppButton.hasFocus()) play.requestFocus();
                openAppButton.setVisibility(View.GONE);
                playback = MusicPlayback.UNKNOWN;
                appLiveLyrics.clear();
                lyrics.setTrack("", "", "", "", 0);
                for (View control : mediaButtons) control.setAlpha(.35f);
                wireFocus();
                metadata.select(id);
                PopupOptimizer.dismissAnimated(picker, false);
            });
            rows.addView(row, new LinearLayout.LayoutParams(-1, px(46)));
            return row;
        }

        void sendSelected(int key) {
            if (closed || commandPending) return;
            SpotifyMetadata.Response source = currentMedia;
            if (source == null || !MediaSources.supports(source.actions, key, source.playback.playing())) {
                Toast.makeText(owner, vi ? "Nguồn này chưa hỗ trợ thao tác đó" : "This source does not support that action", Toast.LENGTH_SHORT).show();
                return;
            }
            commandPending = true;
            metadata.control(source.sessionId, key, sent -> {
                commandPending = false;
                if (sent && (key == KeyEvent.KEYCODE_MEDIA_REWIND || key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                    resetLyricMotion();
                }
                if (!sent) Toast.makeText(owner, vi ? "Nguồn phát đã đổi hoặc chưa nhận lệnh" : "Media source changed or did not accept the command", Toast.LENGTH_SHORT).show();
            });
        }

        private boolean homeHidden;
        private void scheduleHomeHide(final int attempt) {
            clock.postDelayed(() -> {
                if (closed || closing || homeHidden) return;
                if (!entranceActive && focusedWindow && backdropCovers()) setHomeHidden(true);
                else if (attempt < 20) scheduleHomeHide(attempt + 1);
            }, 200L);
        }
        private boolean backdropCovers() {
            View content = dialog.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup) || ((ViewGroup) content).getChildCount() == 0) return false;
            View root = ((ViewGroup) content).getChildAt(0);
            if (!(root instanceof ViewGroup) || ((ViewGroup) root).getChildCount() == 0) return false;
            View flat = ((ViewGroup) root).getChildAt(0);
            if (!(flat instanceof ViewGroup) || ((ViewGroup) flat).getChildCount() == 0) return false;
            View image = ((ViewGroup) flat).getChildAt(0);
            return image instanceof ImageView
                && ((ImageView) image).getDrawable() != null
                && image.getAlpha() >= 0.99f && flat.getAlpha() >= 0.99f && root.getAlpha() >= 0.99f
                && flat.getWidth() >= root.getWidth() && flat.getHeight() >= root.getHeight()
                && image.getVisibility() == View.VISIBLE && flat.getVisibility() == View.VISIBLE;
        }
        private View homeDecor() {
            Window w = owner.getWindow();
            return w == null ? null : w.getDecorView();
        }
        private void setHomeHidden(boolean hidden) {
            View decor = homeDecor();
            if (decor == null || homeHidden == hidden) return;
            homeHidden = hidden;
            if (hidden) {
                LiveWallpaper.onHomeHidden(owner, true);
                decor.setVisibility(View.INVISIBLE);
            } else {
                decor.setVisibility(View.VISIBLE);
                LiveWallpaper.onHomeHidden(owner, false);
            }
            android.util.Log.i("MiniPlayer", "Home hidden=" + hidden);
        }
        private void revealHomeThen(Runnable then) {
            View decor = homeDecor();
            if (!homeHidden || decor == null) { then.run(); return; }
            setHomeHidden(false);
            final boolean[] done = {false};
            final Runnable once = () -> { if (!done[0]) { done[0] = true; then.run(); } };
            decor.postOnAnimation(() -> decor.postOnAnimation(() -> decor.postOnAnimation(once)));
            clock.postDelayed(once, 150L);
        }

        private Lyrics effectiveLyrics() {
            return selectEffectiveLyrics(lyricData, lyricStatus, appLiveData);
        }

        private boolean showingAppLive() {
            return appLiveData != null && appLiveData.size() > 0 && effectiveLyrics() == appLiveData;
        }

        private long lyricClockPosition() {
            long raw = playback.positionAt(SystemClock.elapsedRealtime());
            if (raw < 0) return raw;
            if (playback.playing()) {
                long lead = raw + AUDIO_LATENCY_LEAD_MS;
                return playback.duration > 0 ? Math.min(playback.duration, lead) : lead;
            }
            return raw;
        }

        private void syncLyricsStage(boolean liveAppended) {
            Lyrics shown = effectiveLyrics();
            boolean liveNow = shown != null && shown == appLiveData;
            boolean modeChanged = liveNow != usingAppLive;
            usingAppLive = liveNow;
            renderPlain(shown);
            if (liveNow) {
                displayedSyncedLyrics = null;
                boolean animate = liveAppended && !modeChanged && playback.playing() && focusedWindow && motionEnabled();
                lyricIndex = appLiveIndex;
                rubyStage.updateLiveLyrics(appLiveData, appLiveIndex, animate);
            } else if (shown != null && shown.isSynced() && displayedSyncedLyrics != null && !modeChanged) {
                displayedSyncedLyrics = shown;
                long pos = lyricClockPosition();
                lyricIndex = pos >= 0 ? shown.indexAt(pos) : Integer.MIN_VALUE;
                rubyStage.upgradeLyrics(shown, lyricStatus, pos);
            } else {
                displayedSyncedLyrics = (shown != null && shown.isSynced()) ? shown : null;
                lyricIndex = Integer.MIN_VALUE;
                rubyStage.setLyrics(shown, lyricStatus);
            }
            if (metadata != null) metadata.setFastPoll(liveNow && playback.playing());
            wireFocus();
            renderPlayback();
        }

        void renderPlain(Lyrics data) {
            boolean plain = data != null && !data.isSynced();
            if (!plain && plainScroll.hasFocus()) play.requestFocus();
            plainScroll.setVisibility(plain ? View.VISIBLE : View.GONE);
            rubyStage.setVisibility(View.VISIBLE);
            plainView.setLyrics(null);
        }

        void renderPlayback() {
            clock.removeCallbacks(clockTick);
            rubyStage.removeCallbacks(clockTick);
            if (closed) return;
            long position = playback.positionAt(SystemClock.elapsedRealtime());
            long lyricPos = lyricClockPosition();
            String elapsedText = MusicPlayback.time(position);
            String totalText = MusicPlayback.time(playback.duration > 0 ? playback.duration : -1);
            if (!TextUtils.equals(elapsed.getText(), elapsedText)) elapsed.setText(elapsedText);
            if (!TextUtils.equals(total.getText(), totalText)) total.setText(totalText);
            timeline.setPosition(position, playback.duration);

            boolean appLive = showingAppLive();
            if (!appLive && (lyricData == null || lyricData.isSynced())) {
                int index = lyricData == null ? Integer.MIN_VALUE + 1 : lyricData.indexAt(lyricPos);
                boolean animate = lyricData != null && lyricIndex >= -1 && index == lyricIndex + 1
                    && playback.playing() && focusedWindow && motionEnabled();
                lyricIndex = index;
                boolean stepped = rubyStage.updatePlayback(index, lyricPos, Double.NaN, Double.NaN, animate);
                if (stepped && !motionReported) {
                    motionReported = true;
                    android.util.Log.i("LiveLyrics", "Line motion active duration=460ms cascade=true");
                }
            }

            boolean playing = playback.playing();
            int glyph = playing ? 4 : 1;
            if (glyph != playGlyph) {
                ((ImageView) play).setImageDrawable(new Glyph(px(26), glyph, leftDarkInk ? DARK_INK_COLOR : Color.WHITE));
                playGlyph = glyph;
            }
            String playLabel = playing ? (vi ? "Tạm dừng" : "Pause") : (vi ? "Phát" : "Play");
            if (!TextUtils.equals(play.getContentDescription(), playLabel)) play.setContentDescription(playLabel);
            syncVisualizerState();
            if (focusedWindow && playing && position >= 0) {
                long mediaDelay = appLive || lyricData == null ? 1000L : lyricData.nextLineDelay(lyricIndex, lyricPos);
                clock.postDelayed(clockTick, Math.max(1L, Math.round(mediaDelay / (double) playback.effectiveSpeed())));
            }
        }

        boolean trackShown;

        void syncVisualizerState() {
            if (visualizer == null) return;
            boolean hasTrack = trackShown;
            boolean allowMotion = !closed && !closing && focusedWindow && !entranceActive && hasTrack && motionEnabled();
            visualizer.setState(false, false);
            if (stageEffect != null) {
                stageEffect.setState(hasTrack && playback.playing(), allowMotion);
            }
        }

        boolean motionEnabled() {
            return ValueAnimator.areAnimatorsEnabled() && (!(owner instanceof MainActivity)
                || (((MainActivity) owner).animations && !((MainActivity) owner).reducedMotion));
        }

        void resetLyricMotion() {
            rubyStage.resetMotion();
        }

        int px(float value) { return Math.round(value * dp); }

        TextView text(String value, int size, int color) {
            TextView text = new TextView(owner);
            text.setText(value);
            text.setTextSize(size);
            text.setTextColor(color);
            text.setGravity(Gravity.CENTER);
            text.setSingleLine(true);
            text.setIncludeFontPadding(false);
            text.setEllipsize(TextUtils.TruncateAt.END);
            return text;
        }

        TextView pillButton(String label, String tag, String description, Runnable action) {
            TextView pill = text(label, 10, 0xeaffffff);
            pill.setTextSize(10.5f);
            pill.setShadowLayer(px(3), 0f, px(1f), 0x58000000);
            pill.setId(View.generateViewId());
            pill.setTag(tag);
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(px(11), 0, px(11), 0);
            pill.setContentDescription(description);
            attachMusicFocus(pill, 1.045f);
            pill.setOnClickListener(v -> action.run());
            return pill;
        }

        private void attachMusicFocus(final View view, final float scale) {
            if (view == null) return;
            view.setOnFocusChangeListener((target, focused) -> {
                target.animate().cancel();
                if (focused && motionEnabled()) {
                    target.animate().scaleX(scale).scaleY(scale).translationY(-px(1.5f)).translationZ(px(4f))
                        .setDuration(200L).setInterpolator(InterpHolder.FOCUS_EASE).withLayer().start();
                } else {
                    target.animate().scaleX(1f).scaleY(1f).translationY(0f).translationZ(0f)
                        .setDuration(motionEnabled() ? 150L : 0L)
                        .setInterpolator(InterpHolder.FOCUS_EASE).withLayer().start();
                }
            });
        }

        View button(int glyph, int key, String label, boolean primary) {
            ImageView button = new ImageView(owner);
            button.setId(View.generateViewId());
            button.setFocusable(true);
            button.setClickable(true);
            button.setContentDescription(label);
            button.setTag("music_control_" + key);
            button.setImageDrawable(new Glyph(px(primary ? 26 : 22), glyph));
            button.setScaleType(ImageView.ScaleType.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(primary ? 46 : 42), px(primary ? 46 : 42));
            if (primary) {
                lp.setMarginStart(px(16));
                lp.setMarginEnd(px(16));
            }
            button.setLayoutParams(lp);
            ConfirmPress press = new ConfirmPress();
            presses.add(press);
            button.setOnFocusChangeListener((view, focused) -> {
                press.reset();
                view.animate().cancel();
                if (focused && motionEnabled()) {
                    view.animate().scaleX(primary ? 1.08f : 1.06f).scaleY(primary ? 1.08f : 1.06f)
                        .translationY(-px(1.5f)).translationZ(px(4f)).setDuration(200L)
                        .setInterpolator(InterpHolder.FOCUS_EASE).withLayer().start();
                } else {
                    view.animate().scaleX(1f).scaleY(1f).translationY(0f).translationZ(0f)
                        .setDuration(motionEnabled() ? 150L : 0L)
                        .setInterpolator(InterpHolder.FOCUS_EASE).withLayer().start();
                }
            });
            button.setOnKeyListener((view, code, event) -> {
                if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                        && code != KeyEvent.KEYCODE_NUMPAD_ENTER && code != KeyEvent.KEYCODE_BUTTON_A) return false;
                if (press.accept(code, event.getAction(), event.getDownTime(), event.getRepeatCount(), event.isCanceled())) {
                    view.performClick();
                }
                return true;
            });
            mediaButtons.add(button);
            button.setOnClickListener(view -> sendSelected(key));
            return button;
        }

        private View resolveAnimTarget() {
            return (panel.getParent() instanceof View
                && CrystalSoundEngine.TAG_POPUP_SHELL.equals(((View) panel.getParent()).getTag()))
                ? (View) panel.getParent() : panel;
        }

        void show() {
            boolean animate = motionEnabled();
            final View animTarget = resolveAnimTarget();
            panel.setAlpha(1f);
            panel.setScaleX(1f);
            panel.setScaleY(1f);
            panel.setTranslationY(0f);

            if (animate) {
                entranceActive = true;
                backdrop.setEntranceActive(true);
                syncVisualizerState();
                animTarget.animate().cancel();
                animTarget.setAlpha(0f);
                animTarget.setScaleX(0.948f);
                animTarget.setScaleY(0.948f);
                animTarget.setTranslationY(px(14));
            } else {
                entranceActive = false;
                animTarget.animate().cancel();
                animTarget.setAlpha(1f);
                animTarget.setScaleX(1f);
                animTarget.setScaleY(1f);
                animTarget.setTranslationY(0f);
            }
            dialog.show();
            dialog.getWindow().setLayout(-1, -1);
            play.requestFocus();
            scheduleHudRest();
            scheduleHomeHide(0);
            if (animate) {
                animTarget.postOnAnimation(() -> {
                    if (closed || closing || !animTarget.isAttachedToWindow()) {
                        entranceActive = false;
                        backdrop.setEntranceActive(false);
                        syncVisualizerState();
                        return;
                    }
                    animTarget.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setDuration(420L)
                        .setInterpolator(InterpHolder.ENTRANCE_EASE)
                        .withLayer()
                        .withEndAction(() -> {
                            if (!closed) {
                                entranceActive = false;
                                backdrop.setEntranceActive(false);
                                syncVisualizerState();
                            }
                        })
                        .start();
                });
                clock.postDelayed(() -> {
                    if (!closed && entranceActive) {
                        entranceActive = false;
                        backdrop.setEntranceActive(false);
                        syncVisualizerState();
                    }
                }, 490L);
            }
        }

        void dismissAnimated() {
            if (closed || closing) return;
            if (!motionEnabled() || !panel.isAttachedToWindow() || owner.isFinishing() || owner.isDestroyed()) {
                finishDismiss();
                return;
            }
            closing = true;
            mainFocused = false;
            focusedWindow = false;
            entranceActive = false;
            clock.removeCallbacks(clockTick);
            rubyStage.removeCallbacks(clockTick);
            clock.removeCallbacks(restHudTask);
            metadata.setFastPoll(false);
            metadata.stopAll();
            lyrics.stop();
            resetPresses();
            resetLyricMotion();
            backdrop.setEntranceActive(false);
            syncVisualizerState();
            revealHomeThen(this::runExitAnimation);
        }

        private void runExitAnimation() {
            if (closed) return;
            final View animTarget = resolveAnimTarget();
            View flatView = null;
            if (animTarget.getParent() instanceof ViewGroup) {
                ViewGroup root = (ViewGroup) animTarget.getParent();
                if (root.getChildCount() > 0 && root.getChildAt(0) != animTarget) {
                    flatView = root.getChildAt(0);
                }
            }
            if (flatView != null) {
                flatView.setTag(Boolean.TRUE);
                flatView.animate().cancel();
                flatView.animate()
                    .alpha(0f)
                    .setDuration(290L)
                    .setInterpolator(InterpHolder.EXIT_EASE)
                    .start();
            }
            animTarget.animate().cancel();
            animTarget.animate()
                .alpha(0f)
                .scaleX(0.962f)
                .scaleY(0.962f)
                .translationY(px(10))
                .setDuration(290L)
                .setInterpolator(InterpHolder.EXIT_EASE)
                .withLayer()
                .withEndAction(this::finishDismiss)
                .start();
            clock.postDelayed(this::finishDismiss, 355L);
        }

        void finishDismiss() {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Throwable ignored) {}
            if (!closed) {
                close();
            }
            if (!owner.isFinishing() && !owner.isDestroyed()) {
                MemoryTrimmer.schedulePostPopupGpuTrim();
            }
        }

        void resetPresses() { for (ConfirmPress press : presses) press.reset(); }

        void close() {
            if (closed) return;
            setHomeHidden(false);
            closed = true;
            closing = false;
            mainFocused = false;
            focusedWindow = false;
            entranceActive = false;
            clock.removeCallbacksAndMessages(null);
            rubyStage.removeCallbacks(clockTick);
            visualizer.setState(false, false);
            stageEffect.release();
            metadata.close();
            appLiveLyrics.close();
            lyrics.close();
            resetPresses();
            resetLyricMotion();
            if (panel.getParent() instanceof View) {
                ((View) panel.getParent()).animate().cancel();
            }
            panel.animate().cancel();
            stageEffect.animate().cancel();
            leftShowcase.animate().cancel();
            coverCard.animate().cancel();
            trackHeader.animate().cancel();
            controlsHud.animate().cancel();
            coverArtView.setImageDrawable(null);
            currentArtBitmap = null;
            displayedSyncedLyrics = null;
            backdrop.release();
            dismissQuietly(sourceDialog);
            sourceDialog = null;
            if (active.get() == this) active = new WeakReference<>(null);
            if (!lifecycleClose && !owner.isFinishing() && !owner.isDestroyed()) {
                owner.onUserInteraction();
                CrystalSoundEngine.scheduleAmbientCheck(owner);
                View anchor = origin.get();
                if (anchor != null && anchor.isAttachedToWindow()) anchor.requestFocus();
                MemoryTrimmer.schedulePostPopupGpuTrim();
            }
        }
    }

    private static final class Timeline extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF bounds = new RectF();
        final float density;
        float progress;
        boolean darkInk;

        Timeline(Context context, float density) { super(context); this.density = density; }

        void setDarkInk(boolean dark) {
            if (this.darkInk == dark) return;
            this.darkInk = dark;
            invalidate();
        }

        void setPosition(long position, long duration) {
            float next = duration > 0 && position >= 0 ? Math.max(0f, Math.min(1f, position / (float) duration)) : 0f;
            if (next != progress) { progress = next; invalidate(); }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            boolean focused = isFocused();
            float pad = focused ? timelineFocusPadDp() * density : 0f;
            float left = pad, right = Math.max(left + 1f, getWidth() - pad);
            float trackW = right - left;
            float radius = (focused ? TIMELINE_FOCUS_RADIUS_DP : TIMELINE_IDLE_RADIUS_DP) * density;
            float middle = getHeight() / 2f;
            bounds.set(left, middle - radius, right, middle + radius);
            paint.setColor(darkInk
                ? (focused ? 0x480e1014 : 0x2e0e1014)
                : (focused ? 0x5cffffff : 0x44ffffff));
            canvas.drawRoundRect(bounds, radius, radius, paint);
            float filledRight = left + trackW * progress;
            if (progress > 0f) {
                bounds.set(left, middle - radius, Math.max(left + radius * 2f, filledRight), middle + radius);
                paint.setColor(darkInk
                    ? (focused ? DARK_INK_COLOR : 0xf20e1014)
                    : (focused ? 0xffffffff : 0xfaffffff));
                canvas.drawRoundRect(bounds, radius, radius, paint);
            }
            if (focused) {
                float cx = Math.max(left, Math.min(right, filledRight));
                paint.setColor(darkInk ? 0x340e1014 : 0x48ffffff);
                canvas.drawCircle(cx, middle, timelineThumbGlowRadiusDp() * density, paint);
                paint.setColor(darkInk ? DARK_INK_COLOR : 0xffffffff);
                canvas.drawCircle(cx, middle, 4.4f * density, paint);
            }
        }
    }

    private static final class Glyph extends Drawable {
        private static final CornerPathEffect PLAY_CORNER = new CornerPathEffect(2.4f);
        private static final CornerPathEffect CHEVRON_CORNER = new CornerPathEffect(1.8f);
        final int size, kind;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();

        Glyph(int size, int kind) { this(size, kind, Color.WHITE); }
        Glyph(int size, int kind, int color) { this.size = size; this.kind = kind; paint.setColor(color); }

        void setInkColor(int color) {
            if (paint.getColor() == color) return;
            paint.setColor(color);
            invalidateSelf();
        }

        int inkColor() {
            return paint.getColor();
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float s = Math.min(size, Math.min(b.width(), b.height()));
            canvas.save();
            canvas.translate(b.exactCenterX() - s / 2f, b.exactCenterY() - s / 2f);
            canvas.scale(s / 24f, s / 24f);
            path.reset();
            if (kind == 0) {
                paint.setPathEffect(null);
                path.moveTo(8, 6); path.lineTo(19, 3); path.lineTo(19, 7); path.lineTo(8, 10); path.close();
                canvas.drawPath(path, paint);
                canvas.drawRect(8, 7, 10, 18, paint);
                canvas.drawRect(17, 5, 19, 15, paint);
                canvas.drawOval(3, 16, 10, 21, paint);
                canvas.drawOval(12, 13, 19, 18, paint);
            } else if (kind == 1) {
                paint.setPathEffect(PLAY_CORNER);
                path.moveTo(6.2f, 3.2f); path.lineTo(20.8f, 12f); path.lineTo(6.2f, 20.8f); path.close();
                canvas.drawPath(path, paint);
                paint.setPathEffect(null);
            } else if (kind == 4) {
                paint.setPathEffect(null);
                canvas.drawRoundRect(5.6f, 3.6f, 10.2f, 20.4f, 2.0f, 2.0f, paint);
                canvas.drawRoundRect(13.8f, 3.6f, 18.4f, 20.4f, 2.0f, 2.0f, paint);
            } else {
                if (kind == 2) { canvas.translate(24, 0); canvas.scale(-1, 1); }
                paint.setPathEffect(CHEVRON_CORNER);
                path.moveTo(2.2f, 5.2f); path.lineTo(12.4f, 12f); path.lineTo(2.2f, 18.8f); path.close();
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(11.4f, 5.2f); path.lineTo(21.6f, 12f); path.lineTo(11.4f, 18.8f); path.close();
                canvas.drawPath(path, paint);
                paint.setPathEffect(null);
            }
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
