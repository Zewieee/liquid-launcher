package local.launcherfix;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.view.View;

/**
 * Zero-permission, zero-per-frame-allocation Liquid Glass stage overlay renderer for MiniPlayer.
 * Renders STYLE_VINYL (rotating record + album label + pivoting tonearm) and STYLE_STARFIELD
 * (breathing glass halo rings + 36 floating bokeh motes clearing the lyrics corridor).
 */
final class MusicStageEffectView extends View {
    private static final String PREFS_NAME = "liquid_music_stage";
    private static final String KEY_STYLE_LEGACY = "stage_style";
    private static final String KEY_STYLE = "stage_style_v2";

    static int loadSavedStyle(Context context) {
        if (context == null) return MusicStageEngine.STYLE_GLASS;
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (sp.contains(KEY_STYLE)) {
                return MusicStageEngine.normalizeStyle(sp.getInt(KEY_STYLE, MusicStageEngine.STYLE_GLASS));
            }
            if (sp.contains(KEY_STYLE_LEGACY)) {
                int migrated = MusicStageEngine.migrateLegacyStyle(sp.getInt(KEY_STYLE_LEGACY, MusicStageEngine.STYLE_GLASS));
                sp.edit().putInt(KEY_STYLE, migrated).apply();
                return migrated;
            }
            return MusicStageEngine.STYLE_GLASS;
        } catch (Throwable ignored) {
            return MusicStageEngine.STYLE_GLASS;
        }
    }

    static void saveStyle(Context context, int style) {
        if (context == null) return;
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putInt(KEY_STYLE, MusicStageEngine.normalizeStyle(style)).apply();
        } catch (Throwable ignored) {}
    }

    static final class Renderer {
        final float dp;
        final MusicStageEngine engine;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint armPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint motePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Matrix artMatrix = new Matrix();
        private final Matrix moteMatrix = new Matrix();
        private final Matrix sheenMatrix = new Matrix();

        // Cached shaders (rebuilt strictly on dimension, color-bucket, style, or artwork-gen changes)
        private int cachedW = -1, cachedH = -1, cachedRgb = -1, cachedStyle = -1;
        private RadialGradient vinylHaloShader;
        private RadialGradient vinylBodyShader;
        private SweepGradient vinylSheenShader;
        private RadialGradient moteShader;

        private Bitmap cachedArt;
        private int cachedArtGen = -1;
        private int cachedArtW = -1, cachedArtH = -1;
        private BitmapShader artShader;

        int shaderRebuilds;

        Renderer(float dp, MusicStageEngine engine) {
            this.dp = dp;
            this.engine = engine;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            armPaint.setStyle(Paint.Style.STROKE);
            armPaint.setStrokeCap(Paint.Cap.ROUND);
            armPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setArtwork(Bitmap art) {
            Bitmap valid = art != null && !art.isRecycled() ? art : null;
            int gen = valid != null ? valid.getGenerationId() : -1;
            int aw = valid != null ? valid.getWidth() : -1;
            int ah = valid != null ? valid.getHeight() : -1;
            if (valid == cachedArt && gen == cachedArtGen && aw == cachedArtW && ah == cachedArtH) {
                return;
            }
            cachedArt = valid;
            cachedArtGen = gen;
            cachedArtW = aw;
            cachedArtH = ah;
            artShader = valid != null ? new BitmapShader(valid, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
        }

        void clearArtwork() {
            cachedArt = null;
            cachedArtGen = -1;
            cachedArtW = cachedArtH = -1;
            artShader = null;
        }

        private static int blendWithWhite(int rgb, float whiteWeight) {
            int r = (rgb >> 16) & 255;
            int g = (rgb >> 8) & 255;
            int b = rgb & 255;
            int nr = Math.min(255, Math.round(r + (255 - r) * whiteWeight));
            int ng = Math.min(255, Math.round(g + (255 - g) * whiteWeight));
            int nb = Math.min(255, Math.round(b + (255 - b) * whiteWeight));
            return (nr << 16) | (ng << 8) | nb;
        }

        private void ensureShaders(int w, int h, int accentRgb, int style) {
            int quantRgb = accentRgb & 0x00fcfcfc;
            if (w == cachedW && h == cachedH && quantRgb == cachedRgb && style == cachedStyle) {
                return;
            }
            cachedW = w;
            cachedH = h;
            cachedRgb = quantRgb;
            cachedStyle = style;
            shaderRebuilds++;

            int softWhite = blendWithWhite(quantRgb, 0.52f);
            int pearl = blendWithWhite(quantRgb, 0.78f);

            if (style == MusicStageEngine.STYLE_VINYL) {
                float[] g = MusicStageEngine.vinylGeometry(w, h);
                float cx = g[0], cy = g[1], r = g[2];
                vinylHaloShader = new RadialGradient(cx, cy, r * 1.42f,
                    new int[]{0x48000000 | quantRgb, 0x22000000 | quantRgb, 0x00000000},
                    new float[]{0.55f, 0.78f, 1f}, Shader.TileMode.CLAMP);
                vinylBodyShader = new RadialGradient(cx, cy, Math.max(1f, r),
                    new int[]{0xff1c202a, 0xff12151c, 0xff0d1016, 0xff191e28},
                    new float[]{0f, 0.56f, 0.90f, 1f}, Shader.TileMode.CLAMP);
                vinylSheenShader = new SweepGradient(cx, cy,
                    new int[]{
                        0x00ffffff, 0x24000000 | pearl, 0x00ffffff,
                        0x00ffffff, 0x1c000000 | softWhite, 0x00ffffff
                    },
                    new float[]{0f, 0.11f, 0.24f, 0.50f, 0.61f, 0.76f});
            } else if (style == MusicStageEngine.STYLE_STARFIELD) {
                moteShader = new RadialGradient(0f, 0f, 1f,
                    new int[]{0xf0000000 | pearl, 0x72000000 | quantRgb, 0x00000000 | quantRgb},
                    new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
            }
        }

        void draw(Canvas canvas, int w, int h) {
            int style = engine.style;
            if (w <= 0 || h <= 0 || style == MusicStageEngine.STYLE_GLASS) return;
            int accentRgb = engine.currentAccentRgb();
            ensureShaders(w, h, accentRgb, style);
            if (style == MusicStageEngine.STYLE_VINYL) {
                drawVinyl(canvas, w, h, accentRgb);
            } else if (style == MusicStageEngine.STYLE_STARFIELD) {
                drawStarfield(canvas, w, h, accentRgb);
            }
        }

        private void drawVinyl(Canvas canvas, int w, int h, int accentRgb) {
            float[] g = MusicStageEngine.vinylGeometry(w, h);
            float cx = g[0], cy = g[1], r = g[2];
            float act = engine.activity;

            // 1. Soft cover-tinted ambient halo + grounded elevation shadow
            if (vinylHaloShader != null) {
                fillPaint.setShader(vinylHaloShader);
                fillPaint.setAlpha(Math.min(255, Math.round(135f + 115f * act)));
                canvas.drawCircle(cx, cy, r * 1.42f, fillPaint);
                fillPaint.setShader(null);
            }
            fillPaint.setColor(0x52000000);
            canvas.drawCircle(cx, cy + 4.5f * dp, r * 1.015f, fillPaint);

            // 2. Pressed lacquer disc body
            fillPaint.setShader(vinylBodyShader);
            fillPaint.setAlpha(255);
            canvas.drawCircle(cx, cy, r, fillPaint);
            fillPaint.setShader(null);

            // 3. Fine concentric micro-grooves
            strokePaint.setStrokeWidth(Math.max(0.75f, 0.72f * dp));
            for (int i = 0; i < 11; i++) {
                float frac = 0.50f + i * 0.043f;
                int a = (i % 3 == 0) ? 28 : 15;
                strokePaint.setColor((a << 24) | 0x00ffffff);
                canvas.drawCircle(cx, cy, r * frac, strokePaint);
            }

            // 4. Anisotropic vinyl sheen catching cover accent
            if (vinylSheenShader != null) {
                sheenMatrix.reset();
                float shimmer = (float) Math.sin(engine.phaseSec * 0.55) * 6f - 28f;
                sheenMatrix.setRotate(shimmer, cx, cy);
                vinylSheenShader.setLocalMatrix(sheenMatrix);
                fillPaint.setShader(vinylSheenShader);
                fillPaint.setAlpha(Math.min(255, Math.round(170f + 85f * act)));
                canvas.drawCircle(cx, cy, r * 0.99f, fillPaint);
                fillPaint.setShader(null);
            }

            // 5. Crisp hairline frosted glass outer rim
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * dp));
            strokePaint.setColor(0x36ffffff);
            canvas.drawCircle(cx, cy, r - 0.6f * dp, strokePaint);

            // 6. Rotating circular album cover center label (zero bitmap copy)
            float labelR = r * 0.44f;
            if (artShader != null && cachedArt != null && !cachedArt.isRecycled() && cachedArtW > 0 && cachedArtH > 0) {
                float scale = (labelR * 2f) / Math.min(cachedArtW, cachedArtH);
                artMatrix.reset();
                artMatrix.postTranslate(-cachedArtW * 0.5f, -cachedArtH * 0.5f);
                artMatrix.postScale(scale, scale);
                artMatrix.postRotate(engine.vinylAngleDeg);
                artMatrix.postTranslate(cx, cy);
                artShader.setLocalMatrix(artMatrix);
                labelPaint.setShader(artShader);
                labelPaint.setAlpha(255);
                canvas.drawCircle(cx, cy, labelR, labelPaint);
                labelPaint.setShader(null);
            } else {
                fillPaint.setColor(0xd8000000 | accentRgb);
                canvas.drawCircle(cx, cy, labelR, fillPaint);
            }

            // Subtle glass rim around center label + brushed center spindle
            strokePaint.setStrokeWidth(Math.max(1f, 1.2f * dp));
            strokePaint.setColor(0x66ffffff);
            canvas.drawCircle(cx, cy, labelR, strokePaint);

            fillPaint.setColor(0xbb0e1118);
            canvas.drawCircle(cx, cy, r * 0.088f, fillPaint);
            fillPaint.setColor(0xe6ffffff);
            canvas.drawCircle(cx, cy, r * 0.042f, fillPaint);

            // 7. Minimalist glass-silver tonearm anchored cleanly at upper-right of disc
            float pivotX = cx + r * 0.96f;
            float pivotY = cy - r * 0.66f;
            float armLen = r * 0.98f;
            float armDeg = -18f + 26f * engine.tonearmEngage;
            double rad = Math.toRadians(90.0 + armDeg);
            float elbowX = pivotX + (float) Math.cos(rad) * (armLen * 0.76f);
            float elbowY = pivotY + (float) Math.sin(rad) * (armLen * 0.76f);
            double headRad = Math.toRadians(112.0 + armDeg);
            float tipX = elbowX + (float) Math.cos(headRad) * (armLen * 0.28f);
            float tipY = elbowY + (float) Math.sin(headRad) * (armLen * 0.28f);

            // Tonearm soft shadow
            armPaint.setStrokeWidth(Math.max(2f, 2.8f * dp));
            armPaint.setColor(0x44000000);
            canvas.drawLine(pivotX, pivotY + 2f * dp, elbowX, elbowY + 2f * dp, armPaint);
            canvas.drawLine(elbowX, elbowY + 2f * dp, tipX, tipY + 2f * dp, armPaint);

            // Tonearm metallic rod & frosted pivot jewel
            armPaint.setStrokeWidth(Math.max(1.8f, 2.3f * dp));
            armPaint.setColor(0xdcf4f8ff);
            canvas.drawLine(pivotX, pivotY, elbowX, elbowY, armPaint);
            armPaint.setStrokeWidth(Math.max(2.6f, 3.6f * dp));
            armPaint.setColor(0xf0ffffff);
            canvas.drawLine(elbowX, elbowY, tipX, tipY, armPaint);

            fillPaint.setColor(0x48ffffff);
            canvas.drawCircle(pivotX, pivotY, 8.5f * dp, fillPaint);
            fillPaint.setColor(0xdcffffff);
            canvas.drawCircle(pivotX, pivotY, 4.2f * dp, fillPaint);
        }

        private void drawStarfield(Canvas canvas, int w, int h, int accentRgb) {
            float act = engine.activity;
            int pearl = blendWithWhite(accentRgb, 0.72f);

            // 1. Three soft breathing halo rings centered gently in the left artwork field
            float ringCx = w * 0.27f;
            float ringCy = h * 0.42f;
            float maxR = Math.min(w * 0.24f, h * 0.40f);
            strokePaint.setStrokeWidth(Math.max(1f, 1.25f * dp));
            for (int rIdx = 0; rIdx < 3; rIdx++) {
                float cycle = (float) ((engine.phaseSec * 0.24 + rIdx / 3.0) % 1.0);
                float rad = maxR * (0.28f + 0.72f * cycle);
                float env = (float) Math.sin(Math.PI * cycle);
                int ringA = Math.min(255, Math.round(env * (18f + 46f * act)));
                if (ringA > 2) {
                    strokePaint.setColor((ringA << 24) | pearl);
                    canvas.drawCircle(ringCx, ringCy, rad, strokePaint);
                }
            }

            // 2. 36 pre-allocated luminous bokeh motes attenuated cleanly over right lyrics zone
            if (moteShader == null) return;
            float minDim = Math.min(w, h);
            motePaint.setShader(moteShader);
            for (int i = 0; i < engine.moteCount; i++) {
                float mx = engine.moteX[i];
                float my = engine.moteY[i];
                float corridor = MusicStageEngine.lyricsCorridorWeight(mx, my);
                float twinkle = 0.58f + 0.42f * (float) Math.sin(engine.phaseSec * 1.85 + engine.motePhase[i]);
                float alphaFrac = corridor * twinkle * (0.34f + 0.66f * act) * (0.45f + 0.55f * engine.moteDepth[i]);
                int alpha = Math.min(255, Math.round(215f * alphaFrac));
                if (alpha < 4) continue;

                float px = mx * w;
                float py = my * h;
                float rad = Math.max(2.5f * dp, engine.moteRadiusNorm[i] * minDim * (0.85f + 0.30f * act));
                moteMatrix.reset();
                moteMatrix.setScale(rad, rad);
                moteMatrix.postTranslate(px, py);
                moteShader.setLocalMatrix(moteMatrix);
                motePaint.setAlpha(alpha);
                canvas.drawCircle(px, py, rad, motePaint);
            }
            motePaint.setShader(null);
        }
    }

    final MusicStageEngine engine;
    final Renderer renderer;

    private boolean desiredPlaying;
    private boolean allowAnimation;
    private boolean frameScheduled;
    private long lastFrameMs;

    private final Runnable frameTick = new Runnable() {
        @Override
        public void run() {
            frameScheduled = false;
            if (!canAnimateNow()) {
                lastFrameMs = 0L;
                engine.snapState(desiredPlaying);
                invalidate();
                return;
            }
            long now = SystemClock.uptimeMillis();
            long dt = lastFrameMs > 0L ? (now - lastFrameMs) : 16L;
            lastFrameMs = now;
            boolean keepGoing = engine.step(dt, desiredPlaying);
            invalidate();
            if (keepGoing) {
                scheduleNextFrame();
            } else {
                lastFrameMs = 0L;
            }
        }
    };

    MusicStageEffectView(Context context, float dp) {
        super(context);
        this.engine = new MusicStageEngine();
        this.renderer = new Renderer(dp, engine);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setStyle(int style) {
        int clean = MusicStageEngine.normalizeStyle(style);
        if (engine.style == clean && getVisibility() == (MusicStageEngine.usesOverlay(clean) ? VISIBLE : GONE)) {
            return;
        }
        engine.setStyle(clean);
        boolean activeOverlay = MusicStageEngine.usesOverlay(clean);
        setVisibility(activeOverlay ? VISIBLE : GONE);
        if (!activeOverlay) {
            stopFrameLoop();
            return;
        }
        if (canAnimateNow() && (desiredPlaying || engine.isSettling())) {
            scheduleNextFrame();
        } else {
            engine.snapState(desiredPlaying);
            invalidate();
        }
    }

    void setArtwork(Bitmap art) {
        renderer.setArtwork(art);
        if (engine.style == MusicStageEngine.STYLE_VINYL) {
            invalidate();
        }
    }

    void setTone(WallpaperTheme.Tone tone) {
        int argb = tone != null ? tone.accent : MusicVisualizerView.DEFAULT_ACCENT;
        int clean = MusicVisualizerView.Engine.luminousAccent(argb) & 0x00ffffff;
        boolean immediate = !canAnimateNow();
        engine.setAccentRgb(clean, immediate);
        if (canAnimateNow() && engine.isColorMorphing()) {
            scheduleNextFrame();
        } else if (getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    void setTrackSeed(String seed) {
        engine.setTrackSeed(seed);
    }

    void setState(boolean playing, boolean allowMotion) {
        boolean prevPlaying = desiredPlaying;
        boolean prevMotion = allowAnimation;
        desiredPlaying = playing;
        allowAnimation = allowMotion;

        if (!canAnimateNow()) {
            stopFrameLoop();
            engine.snapState(playing);
            if (getVisibility() == VISIBLE) invalidate();
            return;
        }
        if (playing || engine.isSettling()) {
            scheduleNextFrame();
        } else if (prevPlaying != playing || prevMotion != allowMotion) {
            invalidate();
        }
    }

    void release() {
        stopFrameLoop();
        renderer.clearArtwork();
    }

    private boolean canAnimateNow() {
        return allowAnimation && MusicStageEngine.usesOverlay(engine.style)
            && isAttachedToWindow() && isShown();
    }

    private void scheduleNextFrame() {
        if (frameScheduled || !canAnimateNow()) return;
        frameScheduled = true;
        if (lastFrameMs == 0L) lastFrameMs = SystemClock.uptimeMillis();
        postOnAnimation(frameTick);
    }

    private void stopFrameLoop() {
        if (frameScheduled) {
            removeCallbacks(frameTick);
            frameScheduled = false;
        }
        lastFrameMs = 0L;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (canAnimateNow() && (desiredPlaying || engine.isSettling())) {
            scheduleNextFrame();
        } else {
            engine.snapState(desiredPlaying);
            if (getVisibility() == VISIBLE) invalidate();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopFrameLoop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (!canAnimateNow()) {
            stopFrameLoop();
            engine.snapState(desiredPlaying);
        } else if (desiredPlaying || engine.isSettling()) {
            scheduleNextFrame();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        renderer.draw(canvas, getWidth(), getHeight());
    }
}
