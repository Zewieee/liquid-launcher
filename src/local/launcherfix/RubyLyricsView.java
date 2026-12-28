package local.launcherfix;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.LinearInterpolator;
import java.util.ArrayList;

/**
 * Editorial 3-tier 60fps lyric stage (fix.178):
 * - Tier 1: High-contrast bold main lyric with real word-level feathered karaoke sweep & gentle lift
 * - Tier 2: Frosted translucent stadium capsule pill for romanization / transliteration (with optional word sweep)
 * - Tier 3: Clean wrapped translation sub-line underneath the romaji pill
 * - Optical Depth-of-Field (DoF) bokeh defocus on surrounding inactive lines via cached 0.5x ARM NEON
 *   premultiplied-alpha strips (RustBlur.tryBlurAlpha) — zero SkBlurMaskFilter and zero per-frame FBO churn
 */
final class RubyLyricsView extends View {
    static final class Cell {
        final float x, cellW, jpW, roW;
        final int cpStart, cpEnd;
        final String surface, romaji;
        final boolean blank;
        private Paint cachedPaint;
        private float cachedTextSize;
        private Typeface cachedTypeface;
        private float[] cpMetrics; // [0..totalCp] = prefix widths, [totalCp+1..2*totalCp] = codepoint advances

        Cell(float x, float cellW, float jpW, float roW, int cpStart, int cpEnd, String surface, String romaji) {
            this.x = x; this.cellW = cellW; this.jpW = jpW; this.roW = roW;
            this.cpStart = cpStart; this.cpEnd = cpEnd;
            this.surface = surface; this.romaji = romaji;
            this.blank = surface == null || surface.trim().isEmpty();
        }

        float prefixWidth(double localCodePoints, Paint paint) {
            if (localCodePoints <= 0 || surface == null || surface.isEmpty()) return 0f;
            float sz = paint.getTextSize();
            Typeface tf = paint.getTypeface();
            float[] m = cpMetrics;
            if (m == null || cachedPaint != paint || cachedTextSize != sz || cachedTypeface != tf) {
                int totalCp = surface.codePointCount(0, surface.length());
                m = new float[totalCp * 2 + 1];
                int prevOff = 0;
                for (int i = 0; i < totalCp; i++) {
                    int nextOff = surface.offsetByCodePoints(prevOff, 1);
                    m[i + 1] = paint.measureText(surface, 0, nextOff);
                    m[totalCp + 1 + i] = paint.measureText(surface, prevOff, nextOff);
                    prevOff = nextOff;
                }
                cpMetrics = m;
                cachedPaint = paint;
                cachedTextSize = sz;
                cachedTypeface = tf;
            }
            int totalCp = (m.length - 1) / 2;
            if (totalCp <= 0) return 0f;
            double clamped = Math.min(localCodePoints, totalCp);
            int whole = (int) clamped;
            float width = m[whole];
            float fraction = (float) (clamped - whole);
            if (fraction > 0f && whole < totalCp) {
                width += m[totalCp + 1 + whole] * fraction;
            }
            return width;
        }

        boolean hasCachedPrefixWidths() {
            return cpMetrics != null;
        }
    }

    static final class VisualRow {
        final Cell[] cells;
        final String fullText;
        final float top, jpBaseline, roBaseline, bottom, width;
        final boolean hasRomaji;
        VisualRow(Cell[] cells, float top, float jpBaseline, float roBaseline, float bottom, float width, boolean hasRomaji) {
            this.cells = cells; this.top = top; this.jpBaseline = jpBaseline;
            this.roBaseline = roBaseline; this.bottom = bottom;
            this.width = width; this.hasRomaji = hasRomaji;
            if (!hasRomaji && cells != null && cells.length > 0) {
                if (cells.length == 1) {
                    this.fullText = cells[0].surface;
                } else {
                    StringBuilder sb = new StringBuilder(cells.length * 2);
                    for (Cell c : cells) if (c.surface != null) sb.append(c.surface);
                    this.fullText = sb.toString();
                }
            } else {
                this.fullText = null;
            }
        }
    }

    static final class LineBlock {
        final VisualRow[] rows;
        final float height, maxRowWidth;
        LineBlock(VisualRow[] rows, float height, float maxRowWidth) {
            this.rows = rows; this.height = height; this.maxRowWidth = maxRowWidth;
        }
    }

    private static final class PillLine {
        final String text;
        final float textW, pillW, top, baseline, bottom;
        final int cpStart, cpEnd;
        PillLine(String text, float textW, float pillW, float top, float baseline, float bottom, int cpStart, int cpEnd) {
            this.text = text; this.textW = textW; this.pillW = pillW;
            this.top = top; this.baseline = baseline; this.bottom = bottom;
            this.cpStart = cpStart; this.cpEnd = cpEnd;
        }
    }

    private static final class TransLine {
        final String text;
        final float width, top, baseline, bottom;
        TransLine(String text, float width, float top, float baseline, float bottom) {
            this.text = text; this.width = width;
            this.top = top; this.baseline = baseline; this.bottom = bottom;
        }
    }

    private static final class StageBlock {
        final LineBlock main;
        final PillLine[] pills;
        final TransLine[] translations;
        final float height, maxContentWidth;
        StageBlock(LineBlock main, PillLine[] pills, TransLine[] translations, float height, float maxContentWidth) {
            this.main = main;
            this.pills = pills;
            this.translations = translations;
            this.height = height;
            this.maxContentWidth = maxContentWidth;
        }
    }

    private static final class DofEntry {
        int lineIndex = Integer.MIN_VALUE;
        int tier;
        int stageWidth;
        boolean darkInk;
        float padPx;
        float drawnW, drawnH;
        long stamp;
        Bitmap bitmap;
        final Rect srcRect = new Rect();
    }

    private static final class Slice {
        final String surface, romaji;
        final int cpStart, cpEnd;
        final boolean newline;
        Slice(String surface, String romaji, int cpStart, int cpEnd, boolean newline) {
            this.surface = surface; this.romaji = romaji;
            this.cpStart = cpStart; this.cpEnd = cpEnd; this.newline = newline;
        }
    }

    static final int LIGHT_INK_RGB = 0x00ffffff;
    static final int DARK_INK_RGB = 0x000e1014;
    static final boolean UNIFIED_ORIGINAL_ONLY = true;
    static final boolean UNIFIED_WHOLE_LINE_STYLE = true;
    static final int MAX_LIVE_HISTORY_PAST = 5;
    private static final int MAX_DOF_CACHE = 10;

    static int dofTierForSlot(int slot) {
        int abs = Math.abs(slot);
        if (abs == 0) return 0;
        if (abs == 1) return 1;
        return 2;
    }

    static int dofBlurRadiusPx(int tier, float dp) {
        float safeDp = dp > 0f ? dp : 1f;
        return tier == 1
            ? Math.max(1, Math.min(8, Math.round(1.05f * safeDp)))
            : Math.max(2, Math.min(14, Math.round(2.1f * safeDp)));
    }

    static int dofBlurPasses(int tier) {
        return 1;
    }

    static float computeStageFocalY(int viewH, float dp, boolean liveHistory, int activeIdx) {
        float safeDp = dp > 0f ? dp : 1f;
        float base = Math.max(46f * safeDp, viewH * 0.275f);
        if (liveHistory && activeIdx >= 2) {
            return Math.max(base, viewH * 0.60f);
        }
        return base;
    }

    static int editorialSlotAlpha(int slot) {
        if (slot == 0) return 0xff;
        if (slot == 1) return 0xb8;
        if (slot == 2) return 0x78;
        if (slot == 3) return 0x46;
        if (slot >= 4) return 0x26;
        if (slot == -1) return 0x84;
        if (slot == -2) return 0x56;
        if (slot == -3) return 0x34;
        return 0x1e;
    }

    private final float dp, sp;
    private final boolean vi;
    private final Paint activeJpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeSweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeRoPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeRoSweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeTransPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    private final Paint inactiveJpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint inactiveRoPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint inactiveTransPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    // Direct Glyph-Atlas contrast shadow paints (zero SkBlurMaskFilter / zero Scratch RenderTarget FBOs)
    private final Paint activeJpShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeRoShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint activeTransShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint inactiveJpShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint inactiveRoShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spotlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    // Pure FILTER_BITMAP_FLAG without DITHER_FLAG keeps 32-bit ARGB_8888 blits on Skia's ARM NEON fastpath.
    private final Paint dofBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final LinearGradient jpSweepLight, jpSweepDark;
    private final LinearGradient roSweepLight, roSweepDark;
    private final RadialGradient spotlightLight, spotlightDark;
    private LinearGradient jpSweepShader;
    private LinearGradient roSweepShader;
    private RadialGradient spotlightShader;
    private boolean darkInk;
    private final Matrix sweepMatrix = new Matrix();
    private final Matrix spotlightMatrix = new Matrix();
    private final RectF ovalBounds = new RectF();
    private final RectF pillBounds = new RectF();
    private final RectF dofDstRect = new RectF();

    private Typeface appliedBold, appliedRegular;
    private long appliedFaceEpoch = -1L;
    private Lyrics lyrics;
    private String status = "waiting";
    private int currentIndex = Integer.MIN_VALUE;
    private double coverage = Double.NaN;
    private double romajiCoverage = Double.NaN;
    private boolean hudAwake = true;
    private boolean liveHistoryMode;
    private StageBlock[] activeBlocks;
    private StageBlock[] inactiveBlocks;
    private int cachedWidth;
    private String specialText;
    private int specialWidth = -1, specialMaxRows = -1;
    private StageBlock specialBlock;

    private final DofEntry[] dofCache = new DofEntry[MAX_DOF_CACHE];
    private long dofClock;

    private ValueAnimator cascadeAnimator;
    private boolean cascading;
    private int transitionFromIndex = Integer.MIN_VALUE;
    private float animT = 1f;

    RubyLyricsView(Context context, float dp, boolean vi) {
        super(context);
        this.dp = dp;
        this.sp = context.getResources().getDisplayMetrics().scaledDensity;
        this.vi = vi;

        float activeJpPx = 25.5f * sp;
        float activeRoPx = 12.2f * sp;
        float activeTransPx = 15.2f * sp;

        activeJpPaint.setTextSize(activeJpPx);
        activeGlowPaint.setTextSize(activeJpPx);
        activeSweepPaint.setTextSize(activeJpPx);
        activeJpShadowPaint.setTextSize(activeJpPx);

        activeRoPaint.setTextSize(activeRoPx);
        activeRoSweepPaint.setTextSize(activeRoPx);
        activeRoShadowPaint.setTextSize(activeRoPx);

        activeTransPaint.setTextSize(activeTransPx);
        activeTransShadowPaint.setTextSize(activeTransPx);

        inactiveJpPaint.setTextSize(23.5f * sp);
        inactiveJpShadowPaint.setTextSize(23.5f * sp);
        inactiveRoPaint.setTextSize(11.4f * sp);
        inactiveRoShadowPaint.setTextSize(11.4f * sp);
        inactiveTransPaint.setTextSize(14.0f * sp);

        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setStrokeWidth(Math.max(1f, 0.8f * dp));

        jpSweepLight = new LinearGradient(0f, 0f, 1f, 0f,
            new int[]{0xffffffff, 0xffffffff, 0xb6ffffff, 0x62ffffff, 0x62ffffff},
            new float[]{0f, 0.22f, 0.50f, 0.78f, 1f}, Shader.TileMode.CLAMP);
        jpSweepDark = new LinearGradient(0f, 0f, 1f, 0f,
            new int[]{0xff0e1014, 0xff0e1014, 0xb40e1014, 0x580e1014, 0x580e1014},
            new float[]{0f, 0.22f, 0.50f, 0.78f, 1f}, Shader.TileMode.CLAMP);

        roSweepLight = new LinearGradient(0f, 0f, 1f, 0f,
            new int[]{0xf4ffffff, 0xf4ffffff, 0xb0ffffff, 0x72ffffff, 0x72ffffff},
            new float[]{0f, 0.20f, 0.50f, 0.80f, 1f}, Shader.TileMode.CLAMP);
        roSweepDark = new LinearGradient(0f, 0f, 1f, 0f,
            new int[]{0xee0e1014, 0xee0e1014, 0xaa0e1014, 0x680e1014, 0x680e1014},
            new float[]{0f, 0.20f, 0.50f, 0.80f, 1f}, Shader.TileMode.CLAMP);

        spotlightLight = new RadialGradient(0f, 0f, 1f,
            new int[]{0x24ffffff, 0x12ffffff, 0x05ffffff, 0x00ffffff},
            new float[]{0f, 0.46f, 0.78f, 1f}, Shader.TileMode.CLAMP);
        spotlightDark = new RadialGradient(0f, 0f, 1f,
            new int[]{0x180e1014, 0x0c0e1014, 0x030e1014, 0x000e1014},
            new float[]{0f, 0.46f, 0.78f, 1f}, Shader.TileMode.CLAMP);

        applyInkTheme();
        refreshTypeface();
    }

    int activeLineIndex() {
        return currentIndex;
    }

    int dofCacheEntryCount() {
        int c = 0;
        for (DofEntry e : dofCache) {
            if (e != null && e.bitmap != null && !e.bitmap.isRecycled()) c++;
        }
        return c;
    }

    private void clearDofCache() {
        for (int i = 0; i < dofCache.length; i++) {
            DofEntry e = dofCache[i];
            if (e != null) {
                if (e.bitmap != null && !e.bitmap.isRecycled()) e.bitmap.recycle();
                e.bitmap = null;
                e.lineIndex = Integer.MIN_VALUE;
            }
        }
    }

    boolean isDarkInk() {
        return darkInk;
    }

    void setDarkInk(boolean dark) {
        if (this.darkInk == dark) return;
        this.darkInk = dark;
        clearDofCache();
        applyInkTheme();
        invalidate();
    }

    boolean usesGpuBlurShadow() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            return activeJpPaint.getShadowLayerRadius() > 0f
                || activeGlowPaint.getShadowLayerRadius() > 0f
                || activeSweepPaint.getShadowLayerRadius() > 0f
                || activeRoPaint.getShadowLayerRadius() > 0f
                || activeRoSweepPaint.getShadowLayerRadius() > 0f
                || activeTransPaint.getShadowLayerRadius() > 0f
                || inactiveJpPaint.getShadowLayerRadius() > 0f
                || inactiveRoPaint.getShadowLayerRadius() > 0f
                || inactiveTransPaint.getShadowLayerRadius() > 0f
                || activeJpShadowPaint.getShadowLayerRadius() > 0f
                || activeTransShadowPaint.getShadowLayerRadius() > 0f
                || inactiveJpShadowPaint.getShadowLayerRadius() > 0f;
        }
        return false;
    }

    private void applyInkTheme() {
        activeJpPaint.clearShadowLayer();
        activeGlowPaint.clearShadowLayer();
        activeSweepPaint.clearShadowLayer();
        activeRoPaint.clearShadowLayer();
        activeRoSweepPaint.clearShadowLayer();
        activeTransPaint.clearShadowLayer();
        inactiveJpPaint.clearShadowLayer();
        inactiveRoPaint.clearShadowLayer();
        inactiveTransPaint.clearShadowLayer();
        activeJpShadowPaint.clearShadowLayer();
        activeRoShadowPaint.clearShadowLayer();
        activeTransShadowPaint.clearShadowLayer();
        inactiveJpShadowPaint.clearShadowLayer();
        inactiveRoShadowPaint.clearShadowLayer();
        if (darkInk) {
            jpSweepShader = jpSweepDark;
            roSweepShader = roSweepDark;
            spotlightShader = spotlightDark;
        } else {
            jpSweepShader = jpSweepLight;
            roSweepShader = roSweepLight;
            spotlightShader = spotlightLight;
        }
        activeSweepPaint.setShader(jpSweepShader);
        activeRoSweepPaint.setShader(roSweepShader);
        spotlightPaint.setShader(spotlightShader);
    }

    private void drawGlyphShadow(Canvas canvas, String text, float x, float y,
                                 Paint shadowPaint, int fgAlpha, boolean activeLine, boolean subTier) {
        if (text == null || text.isEmpty() || fgAlpha <= 8) return;
        final int shadowRgb = darkInk ? 0x00ffffff : 0x00000000;
        // Subtle analytical contrast depth (keeps white editorial glyphs clean while passing mid-gray luma contrast)
        final int baseWeight = darkInk ? (subTier ? 42 : 60) : (subTier ? 52 : 90);
        final int baseA = clampAlpha((fgAlpha * baseWeight) / 255);
        if (baseA <= 3) return;
        shadowPaint.setColor((baseA << 24) | shadowRgb);
        float dy = (darkInk ? (subTier ? 0.40f : 0.60f) : (subTier ? 0.65f : 0.95f)) * dp;
        canvas.drawText(text, x, y + dy, shadowPaint);
    }

    void refreshTypeface() {
        long epoch = FontChoice.faceEpoch();
        if (appliedFaceEpoch == epoch && appliedBold != null && appliedRegular != null) return;
        Typeface bold = FontChoice.style(getContext(), true);
        Typeface regular = FontChoice.style(getContext(), false);
        appliedFaceEpoch = FontChoice.faceEpoch();
        if (bold == appliedBold && regular == appliedRegular) return;
        appliedBold = bold;
        appliedRegular = regular;
        activeJpPaint.setTypeface(bold);
        activeGlowPaint.setTypeface(bold);
        activeSweepPaint.setTypeface(bold);
        activeJpShadowPaint.setTypeface(bold);
        inactiveJpPaint.setTypeface(bold);
        inactiveJpShadowPaint.setTypeface(bold);

        activeRoPaint.setTypeface(bold);
        activeRoSweepPaint.setTypeface(bold);
        activeRoShadowPaint.setTypeface(bold);
        inactiveRoPaint.setTypeface(bold);
        inactiveRoShadowPaint.setTypeface(bold);

        activeTransPaint.setTypeface(bold);
        activeTransShadowPaint.setTypeface(bold);
        inactiveTransPaint.setTypeface(bold);

        activeBlocks = null;
        inactiveBlocks = null;
        specialBlock = null;
        clearDofCache();
        invalidate();
    }

    private StageBlock getSpecialStageBlock(String text, int w, int maxRows) {
        if (specialBlock != null && specialWidth == w && specialMaxRows == maxRows && text.equals(specialText)) {
            return specialBlock;
        }
        specialText = text;
        specialWidth = w;
        specialMaxRows = maxRows;
        LineBlock main = measureBlock(text, null, activeJpPaint, null, 0f, 0f, 6.5f * dp, w, maxRows, text);
        specialBlock = new StageBlock(main, new PillLine[0], new TransLine[0], main.height, main.maxRowWidth);
        return specialBlock;
    }

    void setHudAwake(boolean awake) {
        if (hudAwake == awake) return;
        hudAwake = awake;
        invalidate();
    }

    void setLyrics(Lyrics data, String nextStatus) {
        liveHistoryMode = false;
        boolean changed = lyrics != data || !String.valueOf(status).equals(String.valueOf(nextStatus));
        if (lyrics != data) {
            boolean sameText = lyrics != null && data != null && !data.isSynced() && !lyrics.isSynced()
                && lyrics.size() == data.size();
            lyrics = data;
            if (!sameText) {
                stopPlainAnimation();
                plainTarget = 0;
                plainPos = 0f;
            } else {
                plainTarget = Math.min(plainTarget, data.size() - 1);
            }
            activeBlocks = null;
            inactiveBlocks = null;
            clearDofCache();
            resetMotion();
            currentIndex = Integer.MIN_VALUE;
            coverage = Double.NaN;
            romajiCoverage = Double.NaN;
        }
        status = nextStatus == null ? "waiting" : nextStatus;
        if (changed) invalidate();
    }

    /**
     * Smooth mid-playback progressive source upgrade (e.g. LRCLIB line-sync -> LrcRed 3-tier TTML):
     * rebuilds blocks & DoF cache while preserving the active line index at {@code positionMs}
     * without resetting or snapping the stage back to Integer.MIN_VALUE.
     */
    void upgradeLyrics(Lyrics data, String nextStatus, long positionMs) {
        if (data == null || !data.isSynced() || lyrics == null || !lyrics.isSynced()) {
            setLyrics(data, nextStatus);
            return;
        }
        if (lyrics == data) {
            status = nextStatus == null ? "ready" : nextStatus;
            return;
        }
        lyrics = data;
        liveHistoryMode = false;
        status = nextStatus == null ? "ready" : nextStatus;
        activeBlocks = null;
        inactiveBlocks = null;
        clearDofCache();
        if (positionMs >= 0) {
            currentIndex = data.indexAt(positionMs);
            coverage = UNIFIED_WHOLE_LINE_STYLE ? Double.NaN : data.coverageAt(currentIndex, positionMs, false);
            romajiCoverage = UNIFIED_WHOLE_LINE_STYLE ? Double.NaN : data.coverageAt(currentIndex, positionMs, true);
        } else {
            currentIndex = Integer.MIN_VALUE;
            coverage = Double.NaN;
            romajiCoverage = Double.NaN;
        }
        resetMotion();
        invalidate();
    }

    void updateLiveLyrics(Lyrics data, int activeIndex, boolean animate) {
        if (data == null || data.size() == 0 || activeIndex < 0 || activeIndex >= data.size()) {
            setLyrics(null, status);
            return;
        }
        lyrics = data;
        liveHistoryMode = true;
        status = "ready";
        activeBlocks = null;
        inactiveBlocks = null;
        clearDofCache();
        coverage = Double.NaN;
        romajiCoverage = Double.NaN;
        if (animate && activeIndex > 0 && getWidth() > 0) {
            currentIndex = activeIndex;
            startCascade(activeIndex - 1);
        } else {
            if (!cascading) currentIndex = activeIndex;
            else if (activeIndex != currentIndex) {
                currentIndex = activeIndex;
                resetMotion();
            }
        }
        invalidate();
    }

    boolean updatePlayback(int nextIndex, long position, double nextCoverage, boolean animate) {
        double nextRoCov = (lyrics != null && nextIndex >= 0) ? lyrics.coverageAt(nextIndex, position, true) : Double.NaN;
        return updatePlayback(nextIndex, position, nextCoverage, nextRoCov, animate);
    }

    boolean updatePlayback(int nextIndex, long position, double nextCoverage, double nextRomajiCoverage, boolean animate) {
        if (UNIFIED_WHOLE_LINE_STYLE) {
            nextCoverage = Double.NaN;
            nextRomajiCoverage = Double.NaN;
        }
        boolean stepped = false;
        if (nextIndex != currentIndex) {
            int prev = currentIndex;
            currentIndex = nextIndex;
            if (animate && lyrics != null && prev >= -1 && nextIndex == prev + 1 && getWidth() > 0) {
                startCascade(prev);
                stepped = true;
            } else {
                resetMotion();
            }
            coverage = nextCoverage;
            romajiCoverage = nextRomajiCoverage;
            invalidate();
            return stepped;
        }
        boolean wasTimed = !Double.isNaN(coverage) && !Double.isInfinite(coverage);
        boolean nowTimed = !Double.isNaN(nextCoverage) && !Double.isInfinite(nextCoverage);
        boolean wasRoTimed = !Double.isNaN(romajiCoverage) && !Double.isInfinite(romajiCoverage);
        boolean nowRoTimed = !Double.isNaN(nextRomajiCoverage) && !Double.isInfinite(nextRomajiCoverage);
        if (wasTimed != nowTimed || (nowTimed && Math.abs(nextCoverage - coverage) >= 0.001)
                || wasRoTimed != nowRoTimed || (nowRoTimed && Math.abs(nextRomajiCoverage - romajiCoverage) >= 0.001)) {
            coverage = nextCoverage;
            romajiCoverage = nextRomajiCoverage;
            invalidate();
        }
        return false;
    }

    void resetMotion() {
        if (cascadeAnimator != null) {
            cascadeAnimator.cancel();
            cascadeAnimator = null;
        }
        if (cascading || animT != 1f) {
            cascading = false;
            transitionFromIndex = Integer.MIN_VALUE;
            animT = 1f;
            invalidate();
        }
    }

    private void startCascade(int fromIndex) {
        if (cascadeAnimator != null) cascadeAnimator.cancel();
        cascading = true;
        transitionFromIndex = fromIndex;
        animT = 0f;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(560L);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            animT = (Float) a.getAnimatedValue();
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (cascadeAnimator == animation) {
                    cascading = false;
                    animT = 1f;
                    cascadeAnimator = null;
                    invalidate();
                }
            }
        });
        cascadeAnimator = anim;
        anim.start();
    }

    // ---- Unsynced plain lyrics: editorial sheet with smooth D-pad scroll + subtle reading track ----
    private float plainPos;
    private int plainTarget;
    private ValueAnimator plainAnimator;

    boolean canScrollPlain(int delta) {
        if (lyrics == null || lyrics.isSynced() || lyrics.size() == 0) return false;
        int next = plainTarget + delta;
        return next >= 0 && next < lyrics.size();
    }

    boolean scrollPlain(int delta, boolean animate) {
        if (!canScrollPlain(delta)) return false;
        plainTarget += delta;
        stopPlainAnimation();
        if (!animate || getWidth() <= 0) {
            plainPos = plainTarget;
            invalidate();
            return true;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(plainPos, plainTarget);
        anim.setDuration(470L);
        anim.setInterpolator(new android.view.animation.PathInterpolator(0.18f, 0.88f, 0.24f, 1.0f));
        anim.addUpdateListener(a -> { plainPos = (Float) a.getAnimatedValue(); invalidate(); });
        plainAnimator = anim;
        anim.start();
        return true;
    }

    private void stopPlainAnimation() {
        if (plainAnimator != null) { plainAnimator.cancel(); plainAnimator = null; }
    }

    private void drawPlainStage(Canvas canvas, int w, int h, float focalY,
                                float gapActive, float gapInactive,
                                float topFade, float bottomClear, float bottomFade) {
        ensureCache(w);
        int n = lyrics.size();
        int k = Math.max(0, Math.min(n - 1, (int) Math.floor(plainPos)));
        float f = Math.max(0f, Math.min(1f, plainPos - k));
        if (f <= 0.002f || k >= n - 1) {
            drawUnifiedAtIndex(canvas, w, h, k, focalY, gapActive, gapInactive, topFade, bottomClear, bottomFade);
            return;
        }
        if (f >= 0.998f) {
            drawUnifiedAtIndex(canvas, w, h, k + 1, focalY, gapActive, gapInactive, topFade, bottomClear, bottomFade);
            return;
        }
        // Smooth optical rack-focus glide between plain line k and k+1 (same look as synced transitions)
        StageBlock currBlock = getStageBlock(k, true, w);
        StageBlock currInactive = getStageBlock(k, false, w);
        StageBlock nextActive = getStageBlock(k + 1, true, w);
        StageBlock nextInactive = getStageBlock(k + 1, false, w);

        float yOut = focalY - f * (gapInactive + currInactive.height);
        int outA = Math.round(0xff + (editorialSlotAlpha(-1) - 0xff) * f);
        if (yOut + currInactive.height > 2f * dp) {
            int sharpOut = clampAlpha(Math.round(outA * (1f - f)));
            if (sharpOut > 4) {
                drawStageVector(canvas, currBlock, yOut, 1f - 0.08f * f, Double.NaN, Double.NaN,
                    true, sharpOut, true, h, topFade, bottomClear, bottomFade);
            }
            int blurOut = clampAlpha(Math.round(outA * f));
            if (blurOut > 4) {
                drawDofStageBlock(canvas, k, 1, currInactive, yOut, 1f, blurOut, w, h, topFade, bottomClear, bottomFade);
            }
        }
        if (k - 1 >= 0) {
            StageBlock older = getStageBlock(k - 1, false, w);
            float yOlder = (focalY - gapInactive - older.height) - f * (gapInactive + currInactive.height);
            if (yOlder + older.height > 2f * dp) {
                drawDofStageBlock(canvas, k - 1, 1, older, yOlder, 1f,
                    clampAlpha(Math.round(editorialSlotAlpha(-1) * (1f - f))), w, h, topFade, bottomClear, bottomFade);
            }
        }

        float prevYNext = focalY + currBlock.height + gapActive;
        float yNext = prevYNext + (focalY - prevYNext) * f;
        int inA = Math.round(editorialSlotAlpha(1) + (0xff - editorialSlotAlpha(1)) * f);
        int blurIn = clampAlpha(Math.round(inA * (1f - f)));
        if (blurIn > 4) {
            drawDofStageBlock(canvas, k + 1, 1, nextInactive, yNext, 1f, blurIn, w, h, topFade, bottomClear, bottomFade);
        }
        int sharpIn = clampAlpha(Math.round(inA * f));
        if (sharpIn > 4) {
            drawStageVector(canvas, nextActive, yNext, 0.92f + 0.08f * f, Double.NaN, Double.NaN,
                true, sharpIn, true, h, topFade, bottomClear, bottomFade);
        }

        float prevDownY = prevYNext + nextInactive.height + gapInactive;
        float currDownY = focalY + nextActive.height + gapActive;
        for (int step = 1; step <= 5; step++) {
            int idx = (k + 1) + step;
            if (idx < 0 || idx >= n) break;
            StageBlock b = getStageBlock(idx, false, w);
            float y = prevDownY + (currDownY - prevDownY) * f;
            if (y <= h - bottomClear + 10f * dp) {
                int fromA = editorialSlotAlpha(step + 1);
                int toA = editorialSlotAlpha(step);
                int curA = Math.round(fromA + (toA - fromA) * f);
                drawDofStageBlock(canvas, idx, dofTierForSlot(step), b, y, 1f, curA, w, h, topFade, bottomClear, bottomFade);
            }
            prevDownY += b.height + gapInactive;
            currDownY += b.height + gapInactive;
            if (currDownY > h - bottomClear + 16f * dp && prevDownY > h - bottomClear + 16f * dp) break;
        }
    }

    /** Staggered per-slot cubic-out progress in [0..1] without bounce or overshoot. */
    static float cascadeProgress(float rawT, int slot) {
        if (rawT <= 0f) return 0f;
        if (rawT >= 1f) return 1f;
        float start, end;
        if (slot <= -1) { start = 0.00f; end = 0.68f; }
        else if (slot == 0) { start = 0.05f; end = 0.76f; }
        else if (slot == 1) { start = 0.12f; end = 0.82f; }
        else if (slot == 2) { start = 0.19f; end = 0.88f; }
        else if (slot == 3) { start = 0.26f; end = 0.94f; }
        else { start = 0.32f; end = 1.00f; }
        float u = Math.max(0f, Math.min(1f, (rawT - start) / (end - start)));
        float inv = 1f - u;
        return 1f - inv * inv * inv;
    }

    /** Continuous C1 word float fraction: 0 unsung -> 1.0 peak pronunciation -> 0.78 settled sung. */
    static float wordLiftFraction(double covered, int cpStart, int cpEnd) {
        if (Double.isNaN(covered) || Double.isInfinite(covered) || covered <= cpStart) return 0f;
        if (covered >= cpEnd) return 0.78f;
        float u = (float) ((covered - cpStart) / Math.max(1, cpEnd - cpStart));
        float base = smoothstep(0f, 0.55f, u) * 0.78f;
        float crest = 0.22f * (float) Math.sin(Math.PI * u);
        return Math.max(0f, Math.min(1.05f, base + crest));
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopPlainAnimation();
        plainPos = plainTarget;
        if (cascadeAnimator != null) {
            cascadeAnimator.cancel();
            cascadeAnimator = null;
        }
        cascading = false;
        transitionFromIndex = Integer.MIN_VALUE;
        animT = 1f;
        clearDofCache();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != cachedWidth) {
            activeBlocks = null;
            inactiveBlocks = null;
            clearDofCache();
            cachedWidth = w;
        }
    }

    private void ensureCache(int width) {
        if (lyrics == null || width <= 0) return;
        if (cachedWidth != width || activeBlocks == null || activeBlocks.length != lyrics.size()) {
            cachedWidth = width;
            activeBlocks = new StageBlock[lyrics.size()];
            inactiveBlocks = new StageBlock[lyrics.size()];
            clearDofCache();
        }
    }

    private StageBlock getStageBlock(int index, boolean active, int width) {
        ensureCache(width);
        StageBlock[] pool = active ? activeBlocks : inactiveBlocks;
        if (pool == null || index < 0 || index >= pool.length) return null;
        StageBlock cached = pool[index];
        if (cached != null) return cached;

        String text = lyrics.at(index);
        String romaji = UNIFIED_ORIGINAL_ONLY ? "" : lyrics.romajiAt(index);
        String translation = UNIFIED_ORIGINAL_ONLY ? "" : lyrics.translationAt(index);

        Paint mainP = active ? activeJpPaint : inactiveJpPaint;
        Paint roP = active ? activeRoPaint : inactiveRoPaint;
        Paint trP = active ? activeTransPaint : inactiveTransPaint;

        LineBlock main = measureBlock(
            text,
            null,
            mainP,
            null,
            0f,
            0f,
            (active ? 6.5f : 5.5f) * dp,
            width,
            4,
            text.isEmpty() ? "♪" : null
        );

        float cursorY = main.height;
        float maxW = main.maxRowWidth;

        PillLine[] pills;
        if (romaji != null && !romaji.isEmpty() && !text.isEmpty()) {
            cursorY += (active ? 6.5f : 5.5f) * dp;
            float padX = (active ? 10.5f : 9.5f) * dp;
            float padY = (active ? 3.8f : 3.3f) * dp;
            float pillGap = 4.5f * dp;
            pills = layoutPillLines(romaji, roP, width, cursorY, padX, padY, pillGap);
            if (pills.length > 0) {
                cursorY = pills[pills.length - 1].bottom;
                for (PillLine pl : pills) maxW = Math.max(maxW, pl.pillW);
            }
        } else {
            pills = new PillLine[0];
        }

        TransLine[] trans;
        if (translation != null && !translation.isEmpty() && !text.isEmpty()) {
            cursorY += (active ? 7.0f : 6.0f) * dp;
            trans = layoutTranslationLines(translation, trP, width, cursorY, (active ? 4.0f : 3.5f) * dp, 3);
            if (trans.length > 0) {
                cursorY = trans[trans.length - 1].bottom;
                for (TransLine tl : trans) maxW = Math.max(maxW, tl.width);
            }
        } else {
            trans = new TransLine[0];
        }

        StageBlock built = new StageBlock(main, pills, trans, cursorY, Math.min(width, maxW));
        pool[index] = built;
        return built;
    }

    private static PillLine[] layoutPillLines(String romaji, Paint roPaint, int maxWidth,
                                              float startY, float padX, float padY, float rowGap) {
        float availTextW = Math.max(48f, maxWidth - padX * 2f);
        Paint.FontMetrics fm = roPaint.getFontMetrics();
        float ascent = -fm.ascent;
        float textH = ascent + fm.descent;
        float pillH = textH + padY * 2f;

        String[] words = romaji.trim().split("\\s+");
        ArrayList<PillLine> out = new ArrayList<>(2);
        StringBuilder cur = new StringBuilder();
        int cpCursor = 0;
        int lineCpStart = 0;
        float y = startY;

        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) continue;
            if (cur.length() == 0) {
                cur.append(w);
            } else {
                String candidate = cur.toString() + " " + w;
                if (roPaint.measureText(candidate) <= availTextW || out.size() >= 1) {
                    cur.append(' ').append(w);
                } else {
                    String built = cur.toString();
                    int cpCount = built.codePointCount(0, built.length());
                    float tw = Math.min(availTextW, roPaint.measureText(built));
                    out.add(new PillLine(built, tw, Math.min(maxWidth, tw + padX * 2f),
                        y, y + padY + ascent, y + pillH, lineCpStart, lineCpStart + cpCount));
                    y += pillH + rowGap;
                    cpCursor = lineCpStart + cpCount + 1;
                    lineCpStart = cpCursor;
                    cur.setLength(0);
                    cur.append(w);
                }
            }
        }
        if (cur.length() > 0) {
            String built = cur.toString();
            int cpCount = built.codePointCount(0, built.length());
            float tw = Math.min(availTextW, roPaint.measureText(built));
            out.add(new PillLine(built, tw, Math.min(maxWidth, tw + padX * 2f),
                y, y + padY + ascent, y + pillH, lineCpStart, lineCpStart + cpCount));
        }
        return out.toArray(new PillLine[0]);
    }

    private static TransLine[] layoutTranslationLines(String text, Paint trPaint, int maxWidth,
                                                      float startY, float lineGap, int maxLines) {
        Paint.FontMetrics fm = trPaint.getFontMetrics();
        float ascent = -fm.ascent;
        float lineH = ascent + fm.descent;
        java.util.List<String> tokens = splitPlainTokens(text.trim());
        ArrayList<TransLine> out = new ArrayList<>(2);
        StringBuilder cur = new StringBuilder();
        float y = startY;

        for (int i = 0; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            if ("\n".equals(tok)) {
                if (cur.length() > 0) {
                    String s = cur.toString().trim();
                    if (!s.isEmpty()) {
                        out.add(new TransLine(s, trPaint.measureText(s), y, y + ascent, y + lineH));
                        y += lineH + lineGap;
                    }
                    cur.setLength(0);
                    if (out.size() >= maxLines) break;
                }
                continue;
            }
            if (cur.length() == 0 && tok.trim().isEmpty()) continue;
            String candidate = cur.toString() + tok;
            if (cur.length() == 0 || trPaint.measureText(candidate) <= maxWidth) {
                cur.append(tok);
            } else {
                String s = cur.toString().trim();
                if (!s.isEmpty()) {
                    out.add(new TransLine(s, trPaint.measureText(s), y, y + ascent, y + lineH));
                    y += lineH + lineGap;
                }
                cur.setLength(0);
                if (out.size() >= maxLines) break;
                if (!tok.trim().isEmpty()) cur.append(tok);
            }
        }
        if (cur.length() > 0 && out.size() < maxLines) {
            String s = cur.toString().trim();
            if (!s.isEmpty()) {
                out.add(new TransLine(s, trPaint.measureText(s), y, y + ascent, y + lineH));
            }
        }
        return out.toArray(new TransLine[0]);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 8 || h <= 8) return;
        refreshTypeface();

        float focalY = computeStageFocalY(h, dp, liveHistoryMode, currentIndex);
        float topFade = liveHistoryMode ? Math.max(36f * dp, h * 0.14f) : Math.max(40f * dp, focalY * 0.72f);
        float bottomClear = 10f * dp;
        float bottomFade = 58f * dp;

        if (lyrics == null || lyrics.size() == 0) {
            return;
        }

        ensureCache(w);
        float gapActive = 22f * dp, gapInactive = 19f * dp;

        if (!lyrics.isSynced()) {
            drawPlainStage(canvas, w, h, focalY, gapActive, gapInactive, topFade, bottomClear, bottomFade);
            return;
        }

        boolean inCascade = cascading && animT < 1f && currentIndex >= 0
            && transitionFromIndex == currentIndex - 1 && currentIndex < lyrics.size();

        if (!inCascade) {
            drawUnifiedAtIndex(canvas, w, h, currentIndex, focalY, gapActive, gapInactive, topFade, bottomClear, bottomFade);
        } else {
            drawCascadingStage(canvas, w, h, focalY, gapActive, gapInactive, topFade, bottomClear, bottomFade);
        }
    }

    private void drawUnifiedAtIndex(Canvas canvas, int w, int h, int activeIdx, float focalY,
                                    float gapActive, float gapInactive,
                                    float topFade, float bottomClear, float bottomFade) {
        boolean centerHasCue = activeIdx >= 0 && activeIdx < lyrics.size();
        StageBlock centerBlock = centerHasCue
            ? getStageBlock(activeIdx, true, w)
            : getSpecialStageBlock("♪", w, 2);

        // 1. Focal line (slot 0): razor-sharp unified whole-line original text
        double mainCov = (centerHasCue && !UNIFIED_WHOLE_LINE_STYLE) ? coverage : Double.NaN;
        double roCov = (centerHasCue && !UNIFIED_WHOLE_LINE_STYLE) ? romajiCoverage : Double.NaN;
        drawStageVector(canvas, centerBlock, focalY, 1f, mainCov, roCov,
            centerHasCue, centerHasCue ? 0xff : 0x98, true,
            h, topFade, bottomClear, bottomFade);

        // 2. Soft receding past line(s) above focal: 1 line normally, up to MAX_LIVE_HISTORY_PAST in liveHistoryMode
        int maxPast = liveHistoryMode ? MAX_LIVE_HISTORY_PAST : 1;
        float upCursor = focalY;
        for (int step = 1; step <= maxPast; step++) {
            int prevIdx = activeIdx - step;
            if (!centerHasCue || prevIdx < 0 || prevIdx >= lyrics.size()) break;
            StageBlock prevBlock = getStageBlock(prevIdx, false, w);
            float upY = upCursor - gapInactive - prevBlock.height;
            if (upY + prevBlock.height <= 4f * dp) break;
            int tier = dofTierForSlot(-step);
            drawDofStageBlock(canvas, prevIdx, tier, prevBlock, upY, 1f,
                editorialSlotAlpha(-step), w, h, topFade, bottomClear, bottomFade);
            upCursor = upY;
        }

        // 3. Upcoming lines below focal (slots +1 .. +5) with progressive optical Depth-of-Field bokeh
        float downY = focalY + centerBlock.height + gapActive;
        int firstUpcoming = activeIdx < 0 ? 0 : activeIdx + 1;
        for (int step = 1; step <= 5; step++) {
            int idx = firstUpcoming + (step - 1);
            if (idx < 0 || idx >= lyrics.size()) break;
            if (downY > h - bottomClear + 6f * dp) break;
            StageBlock block = getStageBlock(idx, false, w);
            int tier = dofTierForSlot(step);
            drawDofStageBlock(canvas, idx, tier, block, downY, 1f,
                editorialSlotAlpha(step), w, h, topFade, bottomClear, bottomFade);
            downY += block.height + gapInactive;
        }
    }

    private void drawCascadingStage(Canvas canvas, int w, int h, float focalY,
                                    float gapActive, float gapInactive,
                                    float topFade, float bottomClear, float bottomFade) {
        int prevIdx = transitionFromIndex; // == currentIndex - 1
        float prevActiveH = prevIdx >= 0
            ? getStageBlock(prevIdx, true, w).height
            : getSpecialStageBlock("♪", w, 2).height;
        StageBlock currActive = getStageBlock(currentIndex, true, w);

        // 1. Outgoing line (slot 0 -> slot -1): glides upward while pulling smoothly from sharp into Tier-1 bokeh
        if (prevIdx >= 0) {
            StageBlock outInactive = getStageBlock(prevIdx, false, w);
            float prevY1 = focalY;
            float currY1 = focalY - gapInactive - outInactive.height;
            float e1 = cascadeProgress(animT, -1);
            float y1 = prevY1 + (currY1 - prevY1) * e1;
            int targetA1 = editorialSlotAlpha(-1);
            int curA1 = Math.round(0xff + (targetA1 - 0xff) * e1);
            if (y1 + outInactive.height > 2f * dp) {
                if (e1 < 0.85f) {
                    int sharpA = clampAlpha(Math.round(curA1 * (1f - e1)));
                    if (sharpA > 4) {
                        drawStageVector(canvas, outInactive, y1, 1f, Double.NaN, Double.NaN,
                            false, sharpA, false, h, topFade, bottomClear, bottomFade);
                    }
                    int blurA = clampAlpha(Math.round(curA1 * e1));
                    if (blurA > 4) {
                        drawDofStageBlock(canvas, prevIdx, 1, outInactive, y1, 1f,
                            blurA, w, h, topFade, bottomClear, bottomFade);
                    }
                } else {
                    drawDofStageBlock(canvas, prevIdx, 1, outInactive, y1, 1f,
                        curA1, w, h, topFade, bottomClear, bottomFade);
                }
            }
            if (liveHistoryMode) {
                float prevUpY = prevY1;
                float currUpY = currY1;
                for (int step = 1; step < MAX_LIVE_HISTORY_PAST; step++) {
                    int oldIdx = prevIdx - step;
                    if (oldIdx < 0) break;
                    StageBlock oldBlock = getStageBlock(oldIdx, false, w);
                    prevUpY -= gapInactive + oldBlock.height;
                    currUpY -= gapInactive + oldBlock.height;
                    float eo = cascadeProgress(animT, -step);
                    float yo = prevUpY + (currUpY - prevUpY) * eo;
                    if (yo + oldBlock.height > 2f * dp) {
                        int fromAO = editorialSlotAlpha(-step);
                        int toAO = editorialSlotAlpha(-(step + 1));
                        int curAO = Math.round(fromAO + (toAO - fromAO) * eo);
                        drawDofStageBlock(canvas, oldIdx, dofTierForSlot(-(step + 1)), oldBlock, yo, 1f,
                            curAO, w, h, topFade, bottomClear, bottomFade);
                    }
                    if (currUpY <= 2f * dp && prevUpY <= 2f * dp) break;
                }
            }
        }

        // 2. Incoming focal line (slot +1 -> slot 0): cinema rack-focus pull from Tier-1 bokeh into razor sharp
        StageBlock currAsInactive = getStageBlock(currentIndex, false, w);
        float prevY0 = focalY + prevActiveH + gapActive;
        float e0 = cascadeProgress(animT, 0);
        float y0 = prevY0 + (focalY - prevY0) * e0;
        int fromA0 = editorialSlotAlpha(1);
        int baseA0 = Math.round(fromA0 + (0xff - fromA0) * e0);
        if (e0 < 0.78f && currAsInactive != null) {
            float blurWeight = 1f - (e0 / 0.78f);
            int blurA0 = clampAlpha(Math.round(baseA0 * blurWeight * 0.75f));
            if (blurA0 > 4) {
                drawDofStageBlock(canvas, currentIndex, 1, currAsInactive, y0, 1f,
                    blurA0, w, h, topFade, bottomClear, bottomFade);
            }
        }
        int sharpA0 = e0 < 0.15f ? clampAlpha(Math.round(baseA0 * (e0 / 0.15f))) : baseA0;
        float scale0 = 0.92f + 0.08f * e0;
        drawStageVector(canvas, currActive, y0, scale0, coverage, romajiCoverage,
            true, sharpA0, true, h, topFade, bottomClear, bottomFade);

        // 3. Staggered ripple cascade across upcoming defocused lines (slots +1 .. +5)
        float prevDownY = prevY0 + (currAsInactive != null ? currAsInactive.height : currActive.height) + gapInactive;
        float currDownY = focalY + currActive.height + gapActive;
        for (int slot = 1; slot <= 5; slot++) {
            int idx = currentIndex + slot;
            if (idx < 0 || idx >= lyrics.size()) break;
            StageBlock block = getStageBlock(idx, false, w);
            float es = cascadeProgress(animT, slot);
            float ys = prevDownY + (currDownY - prevDownY) * es;
            if (ys <= h - bottomClear + 10f * dp) {
                int fromA = editorialSlotAlpha(slot + 1);
                int toA = editorialSlotAlpha(slot);
                int curA = Math.round(fromA + (toA - fromA) * es);
                int tier = dofTierForSlot(slot);
                drawDofStageBlock(canvas, idx, tier, block, ys, 1f,
                    curA, w, h, topFade, bottomClear, bottomFade);
            }
            prevDownY += block.height + gapInactive;
            currDownY += block.height + gapInactive;
            if (currDownY > h - bottomClear + 16f * dp && prevDownY > h - bottomClear + 16f * dp) break;
        }
    }

    private void drawDofStageBlock(Canvas canvas, int lineIndex, int tier, StageBlock block,
                                   float blockY, float scale, int baseAlpha, int stageW,
                                   int viewH, float topFade, float bottomClear, float bottomFade) {
        if (block == null || baseAlpha <= 3) return;
        if (blockY + block.height < -8f * dp || blockY > viewH - bottomClear + 10f * dp) return;

        float midY = blockY + Math.min(block.height * 0.42f, 36f * dp);
        float edge = edgeWeight(midY, viewH, topFade, bottomClear, bottomFade);
        int finalAlpha = clampAlpha(Math.round(baseAlpha * edge));
        if (finalAlpha <= 3) return;

        DofEntry entry = getOrBuildDofStrip(lineIndex, tier, block, stageW);
        if (entry == null || entry.bitmap == null || entry.bitmap.isRecycled()) {
            drawStageVector(canvas, block, blockY, scale, Double.NaN, Double.NaN,
                false, finalAlpha, false, viewH, topFade, bottomClear, bottomFade);
            return;
        }

        float dstLeft = -entry.padPx * scale;
        float dstTop = blockY - entry.padPx * scale;
        dofBitmapPaint.setAlpha(finalAlpha);
        if (Math.abs(scale - 1f) <= 0.002f && entry.bitmap.getWidth() == Math.round(entry.drawnW)
                && entry.bitmap.getHeight() == Math.round(entry.drawnH)) {
            // 1:1 integer-aligned scanline blit hits Skia's S32A_BlendRow32_neon fastpath (zero bilinear resampling).
            canvas.drawBitmap(entry.bitmap, Math.round(dstLeft), Math.round(dstTop), dofBitmapPaint);
        } else {
            dofDstRect.set(dstLeft, dstTop, dstLeft + entry.drawnW * scale, dstTop + entry.drawnH * scale);
            canvas.drawBitmap(entry.bitmap, entry.srcRect, dofDstRect, dofBitmapPaint);
        }
    }

    private DofEntry getOrBuildDofStrip(int lineIndex, int tier, StageBlock block, int stageW) {
        if (lineIndex < 0 || block == null || block.height <= 1f || stageW <= 8) return null;
        int victimIdx = 0;
        long oldestStamp = Long.MAX_VALUE;
        for (int i = 0; i < dofCache.length; i++) {
            DofEntry e = dofCache[i];
            if (e != null && e.lineIndex == lineIndex && e.tier == tier
                    && e.darkInk == darkInk && e.stageWidth == stageW
                    && e.bitmap != null && !e.bitmap.isRecycled()) {
                e.stamp = ++dofClock;
                return e;
            }
            if (e == null || e.bitmap == null || e.bitmap.isRecycled()) {
                victimIdx = i;
                oldestStamp = Long.MIN_VALUE;
            } else if (e.stamp < oldestStamp) {
                oldestStamp = e.stamp;
                victimIdx = i;
            }
        }

        final float padPx = Math.round((tier == 1 ? 8f : 14f) * dp);
        final int contentW = Math.max(24, Math.min(stageW, Math.round(block.maxContentWidth + 6f * dp)));
        final int bmpW = Math.max(4, Math.min(1280, contentW + Math.round(padPx * 2f)));
        final int bmpH = Math.max(4, Math.min(640, Math.round(block.height) + Math.round(padPx * 2f)));
        final float fullW = bmpW;
        final float fullH = bmpH;

        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0x00000000);
            Canvas bc = new Canvas(bmp);
            bc.translate(padPx, padPx);
            drawStageVector(bc, block, 0f, 1f, Double.NaN, Double.NaN,
                false, 0xff, false, Integer.MAX_VALUE / 4, 0f, 0f, 0f);

            int blurRadius = dofBlurRadiusPx(tier, dp);
            int blurPasses = dofBlurPasses(tier);
            if (!RustBlur.tryBlurAlpha(bmp, blurRadius, blurPasses)) {
                blurPremultipliedJava(bmp, blurRadius, blurPasses);
            }

            DofEntry slot = dofCache[victimIdx];
            if (slot == null) {
                slot = new DofEntry();
                dofCache[victimIdx] = slot;
            } else if (slot.bitmap != null && !slot.bitmap.isRecycled()) {
                slot.bitmap.recycle();
            }
            slot.lineIndex = lineIndex;
            slot.tier = tier;
            slot.stageWidth = stageW;
            slot.darkInk = darkInk;
            slot.padPx = padPx;
            slot.drawnW = fullW;
            slot.drawnH = fullH;
            slot.stamp = ++dofClock;
            slot.bitmap = bmp;
            slot.srcRect.set(0, 0, bmpW, bmpH);
            return slot;
        } catch (RuntimeException | OutOfMemoryError oom) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            return null;
        }
    }

    /** Pure-Java premultiplied 4-channel box-blur fallback when JNI is not loaded in headless tests. */
    private static void blurPremultipliedJava(Bitmap bmp, int radius, int passes) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int len = w * h;
        if (w < 3 || h < 3 || radius < 1 || len <= 0) return;
        int[] px = new int[len];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] pr = new int[len], pg = new int[len], pb = new int[len], pa = new int[len];
        int[] tr = new int[len], tg = new int[len], tb = new int[len], ta = new int[len];
        for (int i = 0; i < len; i++) {
            int c = px[i];
            int a = (c >>> 24) & 255;
            pa[i] = a;
            if (a > 0) {
                pr[i] = (((c >> 16) & 255) * a + 127) / 255;
                pg[i] = (((c >> 8) & 255) * a + 127) / 255;
                pb[i] = ((c & 255) * a + 127) / 255;
            }
        }
        int div = radius * 2 + 1;
        for (int p = 0; p < passes; p++) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int sr = 0, sg = 0, sb = 0, sa = 0;
                for (int k = -radius; k <= radius; k++) {
                    int idx = row + Math.max(0, Math.min(w - 1, k));
                    sr += pr[idx]; sg += pg[idx]; sb += pb[idx]; sa += pa[idx];
                }
                for (int x = 0; x < w; x++) {
                    int o = row + x;
                    tr[o] = sr / div; tg[o] = sg / div; tb[o] = sb / div; ta[o] = sa / div;
                    int outIdx = row + Math.max(0, x - radius);
                    int inIdx = row + Math.min(w - 1, x + radius + 1);
                    sr += pr[inIdx] - pr[outIdx];
                    sg += pg[inIdx] - pg[outIdx];
                    sb += pb[inIdx] - pb[outIdx];
                    sa += pa[inIdx] - pa[outIdx];
                }
            }
            for (int x = 0; x < w; x++) {
                int sr = 0, sg = 0, sb = 0, sa = 0;
                for (int k = -radius; k <= radius; k++) {
                    int idx = Math.max(0, Math.min(h - 1, k)) * w + x;
                    sr += tr[idx]; sg += tg[idx]; sb += tb[idx]; sa += ta[idx];
                }
                for (int y = 0; y < h; y++) {
                    int o = y * w + x;
                    pr[o] = sr / div; pg[o] = sg / div; pb[o] = sb / div; pa[o] = sa / div;
                    int outIdx = Math.max(0, y - radius) * w + x;
                    int inIdx = Math.min(h - 1, y + radius + 1) * w + x;
                    sr += tr[inIdx] - tr[outIdx];
                    sg += tg[inIdx] - tg[outIdx];
                    sb += tb[inIdx] - tb[outIdx];
                    sa += ta[inIdx] - ta[outIdx];
                }
            }
        }
        for (int i = 0; i < len; i++) {
            int a = pa[i];
            if (a <= 0) {
                px[i] = 0;
            } else {
                int r = Math.min(255, (pr[i] * 255 + (a >> 1)) / a);
                int g = Math.min(255, (pg[i] * 255 + (a >> 1)) / a);
                int b = Math.min(255, (pb[i] * 255 + (a >> 1)) / a);
                px[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private void drawStageVector(Canvas canvas, StageBlock stage, float blockY, float scale,
                                 double mainCovered, double roCovered,
                                 boolean activeStyle, int baseAlpha, boolean withShadow,
                                 int viewH, float topFade, float bottomClear, float bottomFade) {
        if (stage == null || stage.main == null || baseAlpha <= 2) return;
        final int inkRgb = darkInk ? DARK_INK_RGB : LIGHT_INK_RGB;
        final int fullInk = 0xff000000 | inkRgb;
        Paint jpP = activeStyle ? activeJpPaint : inactiveJpPaint;
        Paint roP = activeStyle ? activeRoPaint : inactiveRoPaint;
        Paint trP = activeStyle ? activeTransPaint : inactiveTransPaint;
        Paint jpShadowP = activeStyle ? activeJpShadowPaint : inactiveJpShadowPaint;
        Paint roShadowP = activeStyle ? activeRoShadowPaint : inactiveRoShadowPaint;

        boolean timed = activeStyle && !Double.isNaN(mainCovered) && !Double.isInfinite(mainCovered);
        boolean roTimed = activeStyle && !Double.isNaN(roCovered) && !Double.isInfinite(roCovered);
        boolean scaled = Math.abs(scale - 1f) > 0.002f;

        if (scaled) {
            canvas.save();
            canvas.translate(0f, blockY);
            canvas.scale(scale, scale);
        }
        float originY = scaled ? 0f : blockY;
        float featherSpan = 22f * dp, rampHalf = 6.5f * dp;
        float roFeatherSpan = 16f * dp, roRampHalf = 5.0f * dp;
        float maxLiftPx = 2.0f * dp;

        // 1. Tier 1 — Main Lyric Rows
        for (VisualRow row : stage.main.rows) {
            float screenTop = blockY + row.top * scale;
            float screenBottom = blockY + row.bottom * scale;
            if (screenBottom < -4f * dp || screenTop > viewH - bottomClear + 10f * dp) continue;

            float cy = (screenTop + screenBottom) * 0.5f;
            float edge = edgeWeight(cy, viewH, topFade, bottomClear, bottomFade);
            if (edge <= 0.01f) continue;

            float rowTop = originY + row.top;
            float rowBottom = originY + row.bottom;
            float jpBase = originY + row.jpBaseline;

            if (!timed && row.fullText != null && row.cells.length > 0) {
                float jpX = row.cells[0].x;
                int jpA = clampAlpha(Math.round(baseAlpha * edge));
                if (withShadow) drawGlyphShadow(canvas, row.fullText, jpX, jpBase, jpShadowP, jpA, activeStyle, false);
                if (activeStyle && jpA > 205) {
                    activeGlowPaint.setColor((jpA << 24) | inkRgb);
                    canvas.drawText(row.fullText, jpX, jpBase, activeGlowPaint);
                } else {
                    jpP.setColor((jpA << 24) | inkRgb);
                    canvas.drawText(row.fullText, jpX, jpBase, jpP);
                }
                continue;
            }

            for (Cell cell : row.cells) {
                float jpX = cell.x;
                if (!timed) {
                    int jpA = clampAlpha(Math.round(baseAlpha * edge));
                    if (withShadow) drawGlyphShadow(canvas, cell.surface, jpX, jpBase, jpShadowP, jpA, activeStyle, false);
                    if (activeStyle && jpA > 205) {
                        activeGlowPaint.setColor((jpA << 24) | inkRgb);
                        canvas.drawText(cell.surface, jpX, jpBase, activeGlowPaint);
                    } else {
                        jpP.setColor((jpA << 24) | inkRgb);
                        canvas.drawText(cell.surface, jpX, jpBase, jpP);
                    }
                    continue;
                }

                float liftFrac = wordLiftFraction(mainCovered, cell.cpStart, cell.cpEnd);
                float liftY = -maxLiftPx * liftFrac;
                float cellJpBase = jpBase + liftY;
                int dimJpA = clampAlpha(Math.round(0x62 * edge * (baseAlpha / 255f)));
                int litJpA = clampAlpha(Math.round(baseAlpha * edge));

                if (mainCovered <= cell.cpStart) {
                    if (withShadow) drawGlyphShadow(canvas, cell.surface, jpX, cellJpBase, jpShadowP, dimJpA, true, false);
                    jpP.setColor((dimJpA << 24) | inkRgb);
                    canvas.drawText(cell.surface, jpX, cellJpBase, jpP);
                } else if (mainCovered >= cell.cpEnd) {
                    if (withShadow) drawGlyphShadow(canvas, cell.surface, jpX, cellJpBase, jpShadowP, litJpA, true, false);
                    activeGlowPaint.setColor((litJpA << 24) | inkRgb);
                    canvas.drawText(cell.surface, jpX, cellJpBase, activeGlowPaint);
                } else {
                    float u = (float) ((mainCovered - cell.cpStart) / Math.max(1, cell.cpEnd - cell.cpStart));
                    u = Math.max(0f, Math.min(1f, u));
                    if (!cell.blank) {
                        float bell = (float) Math.sqrt(Math.max(0.0, Math.sin(Math.PI * u)));
                        int spotAlpha = clampAlpha(Math.round(235f * bell * edge * (baseAlpha / 255f)));
                        if (spotAlpha > 4) {
                            float spotCx = cell.x + cell.cellW * (0.36f + 0.28f * u);
                            float spotCy = (rowTop + rowBottom) * 0.50f + liftY;
                            float rx = Math.max(20f * dp, cell.cellW * 0.62f);
                            float ry = Math.max(22f * dp, (rowBottom - rowTop) * 0.70f);
                            spotlightMatrix.setScale(rx, ry);
                            spotlightMatrix.postTranslate(spotCx, spotCy);
                            spotlightShader.setLocalMatrix(spotlightMatrix);
                            spotlightPaint.setAlpha(spotAlpha);
                            ovalBounds.set(spotCx - rx, spotCy - ry, spotCx + rx, spotCy + ry);
                            canvas.drawOval(ovalBounds, spotlightPaint);
                        }
                    }
                    int sweepShadowA = Math.round(dimJpA + (litJpA - dimJpA) * u);
                    if (withShadow) drawGlyphShadow(canvas, cell.surface, jpX, cellJpBase, jpShadowP, sweepShadowA, true, false);
                    float rawSplit = cell.prefixWidth(mainCovered - cell.cpStart, activeJpPaint);
                    float normSplit = cell.jpW > 0.5f ? (rawSplit / cell.jpW) : u;
                    float frontierX = (jpX - rampHalf) + normSplit * (cell.jpW + 2f * rampHalf);
                    sweepMatrix.setScale(featherSpan, 1f);
                    sweepMatrix.postTranslate(frontierX - featherSpan * 0.5f, 0f);
                    jpSweepShader.setLocalMatrix(sweepMatrix);
                    activeSweepPaint.setColor(fullInk);
                    activeSweepPaint.setAlpha(litJpA);
                    canvas.drawText(cell.surface, jpX, cellJpBase, activeSweepPaint);
                }
            }
        }

        // 2. Tier 2 — Frosted Translucent Capsule Pill for Romanization / Transliteration
        float padX = (activeStyle ? 10.5f : 9.5f) * dp;
        for (PillLine pill : stage.pills) {
            float screenTop = blockY + pill.top * scale;
            float screenBottom = blockY + pill.bottom * scale;
            if (screenBottom < -4f * dp || screenTop > viewH - bottomClear + 10f * dp) continue;

            float cy = (screenTop + screenBottom) * 0.5f;
            float edge = edgeWeight(cy, viewH, topFade, bottomClear, bottomFade);
            if (edge <= 0.01f) continue;

            // Pure borderless frosted glass capsule (zero hard outline, matching Liquid Glass design language)
            float weight = (baseAlpha / 255f) * edge;
            int fillBase = darkInk ? 0x16 : (activeStyle ? 0x24 : 0x2e);
            int fillA = clampAlpha(Math.round(fillBase * weight));

            float pTop = originY + pill.top;
            float pBot = originY + pill.bottom;
            float rad = (pBot - pTop) * 0.5f;
            pillBounds.set(0f, pTop, pill.pillW, pBot);
            if (fillA > 1) {
                pillFillPaint.setColor((fillA << 24) | inkRgb);
                canvas.drawRoundRect(pillBounds, rad, rad, pillFillPaint);
            }

            float textX = padX;
            float textBase = originY + pill.baseline;
            int litRoA = clampAlpha(Math.round((activeStyle ? 0xd6 : 0xe4) * weight));

            if (roTimed && roCovered > pill.cpStart && roCovered < pill.cpEnd) {
                double localCp = roCovered - pill.cpStart;
                float splitPx = prefixWidth(pill.text, localCp, activeRoPaint);
                float norm = pill.textW > 0.5f ? Math.max(0f, Math.min(1f, splitPx / pill.textW)) : 0.5f;
                if (withShadow) drawGlyphShadow(canvas, pill.text, textX, textBase, roShadowP, litRoA, activeStyle, true);
                float frontierX = (textX - roRampHalf) + norm * (pill.textW + 2f * roRampHalf);
                sweepMatrix.setScale(roFeatherSpan, 1f);
                sweepMatrix.postTranslate(frontierX - roFeatherSpan * 0.5f, 0f);
                roSweepShader.setLocalMatrix(sweepMatrix);
                activeRoSweepPaint.setColor(fullInk);
                activeRoSweepPaint.setAlpha(litRoA);
                canvas.drawText(pill.text, textX, textBase, activeRoSweepPaint);
            } else {
                int roA = (roTimed && roCovered <= pill.cpStart)
                    ? clampAlpha(Math.round(0x74 * weight))
                    : litRoA;
                if (withShadow) drawGlyphShadow(canvas, pill.text, textX, textBase, roShadowP, roA, activeStyle, true);
                roP.setColor((roA << 24) | inkRgb);
                canvas.drawText(pill.text, textX, textBase, roP);
            }
        }

        // 3. Tier 3 — Translation Sub-line Underneath the Pill
        for (TransLine tl : stage.translations) {
            float screenTop = blockY + tl.top * scale;
            float screenBottom = blockY + tl.bottom * scale;
            if (screenBottom < -4f * dp || screenTop > viewH - bottomClear + 10f * dp) continue;

            float cy = (screenTop + screenBottom) * 0.5f;
            float edge = edgeWeight(cy, viewH, topFade, bottomClear, bottomFade);
            if (edge <= 0.01f) continue;

            int trA = clampAlpha(Math.round((activeStyle ? 0xc8 : 0xc2) * (baseAlpha / 255f) * edge));
            float trBase = originY + tl.baseline;
            if (withShadow) drawGlyphShadow(canvas, tl.text, 0f, trBase, activeTransShadowPaint, trA, activeStyle, true);
            trP.setColor((trA << 24) | inkRgb);
            canvas.drawText(tl.text, 0f, trBase, trP);
        }

        if (scaled) {
            canvas.restore();
        }
    }

    static float prefixWidth(String surface, double localCodePoints, Paint paint) {
        if (localCodePoints <= 0 || surface.isEmpty()) return 0f;
        int totalCp = surface.codePointCount(0, surface.length());
        double clamped = Math.min(localCodePoints, totalCp);
        int whole = (int) clamped;
        int endOffset = surface.offsetByCodePoints(0, whole);
        float width = endOffset > 0 ? paint.measureText(surface, 0, endOffset) : 0f;
        float fraction = (float) (clamped - whole);
        if (fraction > 0f && endOffset < surface.length()) {
            int nextOffset = surface.offsetByCodePoints(endOffset, 1);
            width += paint.measureText(surface, endOffset, nextOffset) * fraction;
        }
        return width;
    }

    private static float edgeWeight(float cy, int viewH, float topFade, float bottomClear, float bottomFade) {
        float wTop = topFade <= 0f || cy >= topFade ? 1f : smootherstep(0f, topFade, cy);
        float bottomLimit = viewH - bottomClear;
        float bottomStart = bottomLimit - bottomFade;
        float wBot = bottomFade <= 0f || cy <= bottomStart ? 1f : (1f - smootherstep(bottomStart, bottomLimit, cy));
        return Math.max(0f, Math.min(1f, wTop * wBot));
    }

    private static float smootherstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1f : 0f;
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * t * (t * (t * 6f - 15f) + 10f);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1f : 0f;
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    private static int clampAlpha(int alpha) {
        return Math.max(0, Math.min(255, alpha));
    }

    static LineBlock measureBlock(String text, Lyrics.Ruby[] rubies, Paint jpPaint, Paint roPaint,
                                  float minRoGap, float rubyGap, float rowGap,
                                  int maxWidth, int maxRows, String emptyFallback) {
        String source = (text == null || text.isEmpty()) ? (emptyFallback == null ? "" : emptyFallback) : text;
        if (source.isEmpty() || maxWidth <= 0) return new LineBlock(new VisualRow[0], Math.max(8f, rubyGap * 5f), 0f);

        boolean useRubies = text != null && !text.isEmpty() && rubies != null && rubies.length > 0 && roPaint != null;
        ArrayList<Slice> slices = new ArrayList<>();
        if (useRubies) {
            int cp = 0;
            for (Lyrics.Ruby r : rubies) {
                if ("\n".equals(r.surface)) {
                    slices.add(new Slice("\n", "", cp, cp + 1, true));
                    cp += 1;
                } else {
                    int count = r.surface.codePointCount(0, r.surface.length());
                    appendBoundedSlices(slices, r.surface, r.romaji == null ? "" : r.romaji, cp, jpPaint, roPaint, minRoGap, maxWidth);
                    cp += count;
                }
            }
        } else {
            tokenizePlainSlices(slices, source, jpPaint, maxWidth);
        }

        Paint.FontMetrics jpFm = jpPaint.getFontMetrics();
        float jpAscent = -jpFm.ascent, jpH = jpAscent + jpFm.descent;
        float roAscent = 0f, roH = 0f;
        if (roPaint != null) {
            Paint.FontMetrics roFm = roPaint.getFontMetrics();
            roAscent = -roFm.ascent;
            roH = roAscent + roFm.descent;
        }

        ArrayList<VisualRow> rows = new ArrayList<>(2);
        ArrayList<Cell> rowCells = new ArrayList<>(8);
        float x = 0f, y = 0f, maxRowW = 0f;
        boolean rowHasRomaji = false;

        for (int i = 0; i < slices.size(); i++) {
            Slice s = slices.get(i);
            if (s.newline) {
                maxRowW = Math.max(maxRowW, x);
                y = flushRow(rows, rowCells, y, x, jpAscent, jpH, roAscent, roH, rubyGap, rowGap, rowHasRomaji, true);
                x = 0f;
                rowHasRomaji = false;
                if (rows.size() >= maxRows) break;
                continue;
            }
            if (rowCells.isEmpty() && !rows.isEmpty() && s.romaji.isEmpty() && s.surface.trim().isEmpty()) {
                continue;
            }
            float jpW = jpPaint.measureText(s.surface);
            float roW = (s.romaji.isEmpty() || roPaint == null) ? 0f : roPaint.measureText(s.romaji);
            float cellW = s.romaji.isEmpty() ? jpW : Math.max(jpW, roW + minRoGap);

            if (!rowCells.isEmpty() && x + cellW > maxWidth) {
                maxRowW = Math.max(maxRowW, x);
                y = flushRow(rows, rowCells, y, x, jpAscent, jpH, roAscent, roH, rubyGap, rowGap, rowHasRomaji, false);
                x = 0f;
                rowHasRomaji = false;
                if (rows.size() >= maxRows) break;
                if (s.romaji.isEmpty() && s.surface.trim().isEmpty()) continue;
            }

            rowCells.add(new Cell(x, cellW, jpW, roW, s.cpStart, s.cpEnd, s.surface, s.romaji));
            if (!s.romaji.isEmpty()) rowHasRomaji = true;
            x += cellW;
        }
        if (!rowCells.isEmpty() && rows.size() < maxRows) {
            maxRowW = Math.max(maxRowW, x);
            y = flushRow(rows, rowCells, y, x, jpAscent, jpH, roAscent, roH, rubyGap, rowGap, rowHasRomaji, false);
        }
        float totalHeight = rows.isEmpty() ? jpH : rows.get(rows.size() - 1).bottom;
        return new LineBlock(rows.toArray(new VisualRow[0]), totalHeight, maxRowW);
    }

    private static float flushRow(ArrayList<VisualRow> rows, ArrayList<Cell> rowCells, float y, float rowWidth,
                                  float jpAscent, float jpH, float roAscent, float roH,
                                  float rubyGap, float rowGap, boolean hasRomaji, boolean allowEmpty) {
        if (rowCells.isEmpty()) {
            if (!allowEmpty) return y;
            float bottom = y + jpH * 0.65f;
            rows.add(new VisualRow(new Cell[0], y, y + jpAscent * 0.65f, 0f, bottom, 0f, false));
            return bottom + rowGap;
        }
        float jpBase = y + jpAscent;
        float roBase = hasRomaji ? (y + jpH + rubyGap + roAscent) : 0f;
        float bottom = hasRomaji ? (y + jpH + rubyGap + roH) : (y + jpH);
        rows.add(new VisualRow(rowCells.toArray(new Cell[0]), y, jpBase, roBase, bottom, rowWidth, hasRomaji));
        rowCells.clear();
        return bottom + rowGap;
    }

    private static boolean isCjkOpeningKinsoku(int cp) {
        return "（「『【〈《〔［｛‘“".indexOf(cp) >= 0;
    }

    private static boolean isCjkTrailingAttach(int cp) {
        int type = Character.getType(cp);
        if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK) {
            return true;
        }
        return "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶーｰﾞﾟ。、．，！？!?：；）」』】〉》〕］｝’”".indexOf(cp) >= 0;
    }

    private static boolean isCjkScript(int cp) {
        Character.UnicodeScript sc = Character.UnicodeScript.of(cp);
        return sc == Character.UnicodeScript.HAN
            || sc == Character.UnicodeScript.HIRAGANA
            || sc == Character.UnicodeScript.KATAKANA
            || sc == Character.UnicodeScript.HANGUL
            || (cp >= 0x3000 && cp <= 0x303F)
            || (cp >= 0xFF01 && cp <= 0xFF9F);
    }

    static java.util.List<String> splitPlainTokens(String source) {
        ArrayList<String> tokens = new ArrayList<>();
        if (source == null || source.isEmpty()) return tokens;
        int i = 0, n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '\n') {
                tokens.add("\n");
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                int start = i;
                while (i < n && source.charAt(i) != '\n' && Character.isWhitespace(source.charAt(i))) i++;
                tokens.add(source.substring(start, i));
                continue;
            }
            int cp = source.codePointAt(i);
            if (isCjkOpeningKinsoku(cp) || isCjkScript(cp)) {
                int start = i;
                while (i < n && isCjkOpeningKinsoku(source.codePointAt(i))) {
                    i += Character.charCount(source.codePointAt(i));
                }
                if (i < n && source.charAt(i) != '\n' && !Character.isWhitespace(source.charAt(i))) {
                    i += Character.charCount(source.codePointAt(i));
                    while (i < n && isCjkTrailingAttach(source.codePointAt(i))) {
                        i += Character.charCount(source.codePointAt(i));
                    }
                }
                tokens.add(source.substring(start, i));
                continue;
            }
            int start = i;
            while (i < n) {
                char ch = source.charAt(i);
                if (ch == '\n' || Character.isWhitespace(ch)) break;
                int nextCp = source.codePointAt(i);
                if (isCjkOpeningKinsoku(nextCp) || isCjkScript(nextCp)) break;
                i += Character.charCount(nextCp);
            }
            tokens.add(source.substring(start, i));
        }
        return tokens;
    }

    private static void tokenizePlainSlices(ArrayList<Slice> out, String source, Paint jpPaint, int maxWidth) {
        int cp = 0;
        java.util.List<String> tokens = splitPlainTokens(source);
        for (int idx = 0; idx < tokens.size(); idx++) {
            String token = tokens.get(idx);
            if ("\n".equals(token)) {
                out.add(new Slice("\n", "", cp, cp + 1, true));
                cp++;
                continue;
            }
            int count = token.codePointCount(0, token.length());
            appendBoundedSlices(out, token, "", cp, jpPaint, null, 0f, maxWidth);
            cp += count;
        }
    }

    private static void appendBoundedSlices(ArrayList<Slice> out, String surface, String romaji,
                                            int cpBase, Paint jpPaint, Paint roPaint, float minRoGap, int maxWidth) {
        if (surface.isEmpty()) return;
        int totalCp = surface.codePointCount(0, surface.length());
        float jpW = jpPaint.measureText(surface);
        float roTotalW = (romaji.isEmpty() || roPaint == null) ? 0f : roPaint.measureText(romaji) + minRoGap;
        if (maxWidth <= 0 || (jpW <= maxWidth && roTotalW <= maxWidth) || totalCp <= 1) {
            out.add(new Slice(surface, romaji, cpBase, cpBase + totalCp, false));
            return;
        }
        ArrayList<String> subs = new ArrayList<>(4);
        ArrayList<Integer> cpCounts = new ArrayList<>(4);
        if (jpW > maxWidth) {
            int offset = 0;
            while (offset < surface.length()) {
                int chunkEnd = offset, chunkCp = 0;
                while (chunkEnd < surface.length()) {
                    int next = surface.offsetByCodePoints(chunkEnd, 1);
                    if (chunkEnd > offset && jpPaint.measureText(surface, offset, next) > maxWidth) break;
                    chunkEnd = next;
                    chunkCp++;
                }
                subs.add(surface.substring(offset, chunkEnd));
                cpCounts.add(chunkCp);
                offset = chunkEnd;
            }
        } else {
            int pieces = Math.min(totalCp, Math.max(2, (int) Math.ceil(roTotalW / Math.max(1f, maxWidth))));
            int offset = 0, usedCp = 0;
            for (int p = 0; p < pieces && offset < surface.length(); p++) {
                int targetCp = (p == pieces - 1) ? (totalCp - usedCp) : Math.max(1, (totalCp - usedCp) / (pieces - p));
                int chunkEnd = surface.offsetByCodePoints(offset, targetCp);
                subs.add(surface.substring(offset, chunkEnd));
                cpCounts.add(targetCp);
                offset = chunkEnd;
                usedCp += targetCp;
            }
        }
        int cpOffset = 0, roStart = 0, roLen = romaji.length();
        for (int i = 0; i < subs.size(); i++) {
            int chunkCp = cpCounts.get(i);
            String roPart = "";
            if (roLen > 0 && roStart < roLen) {
                if (i == subs.size() - 1) {
                    roPart = romaji.substring(roStart);
                    roStart = roLen;
                } else {
                    int targetEnd = Math.min(roLen, Math.round((float) roLen * (cpOffset + chunkCp) / totalCp));
                    if (roPaint != null && maxWidth > 0) {
                        while (targetEnd > roStart + 1 && roPaint.measureText(romaji, roStart, targetEnd) + minRoGap > maxWidth) {
                            targetEnd--;
                        }
                    }
                    if (targetEnd > roStart) {
                        roPart = romaji.substring(roStart, targetEnd);
                        roStart = targetEnd;
                    }
                }
            }
            out.add(new Slice(subs.get(i), roPart, cpBase + cpOffset, cpBase + cpOffset + chunkCp, false));
            cpOffset += chunkCp;
        }
    }

    /** Scrollable unsynced lyrics view preserving compatibility & zero-FBO direct shadow rendering. */
    static final class Plain extends View {
        private final float dp, sp;
        private final Paint jpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint roPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint jpShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint roShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Rect clipRect = new Rect();
        private Typeface appliedBold, appliedRegular;
        private long appliedFaceEpoch = -1L;
        private Lyrics lyrics;
        private LineBlock[] blocks;
        private float[] offsets;
        private int cachedWidth;
        private int contentHeight;
        private boolean darkInk;

        Plain(Context context, float dp) {
            super(context);
            this.dp = dp;
            this.sp = context.getResources().getDisplayMetrics().scaledDensity;
            jpPaint.setTextSize(19.0f * sp);
            jpShadowPaint.setTextSize(19.0f * sp);
            roPaint.setTextSize(8.8f * sp);
            roShadowPaint.setTextSize(8.8f * sp);
            applyInkTheme();
            refreshTypeface();
        }

        boolean isDarkInk() { return darkInk; }

        void setDarkInk(boolean dark) {
            if (this.darkInk == dark) return;
            this.darkInk = dark;
            applyInkTheme();
            invalidate();
        }

        boolean usesGpuBlurShadow() {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                return jpPaint.getShadowLayerRadius() > 0f
                    || roPaint.getShadowLayerRadius() > 0f
                    || jpShadowPaint.getShadowLayerRadius() > 0f
                    || roShadowPaint.getShadowLayerRadius() > 0f;
            }
            return false;
        }

        private void applyInkTheme() {
            jpPaint.clearShadowLayer();
            roPaint.clearShadowLayer();
            jpShadowPaint.clearShadowLayer();
            roShadowPaint.clearShadowLayer();
        }

        void refreshTypeface() {
            long epoch = FontChoice.faceEpoch();
            if (appliedFaceEpoch == epoch && appliedBold != null && appliedRegular != null) return;
            Typeface bold = FontChoice.style(getContext(), true);
            Typeface regular = FontChoice.style(getContext(), false);
            appliedFaceEpoch = FontChoice.faceEpoch();
            if (bold == appliedBold && regular == appliedRegular) return;
            appliedBold = bold;
            appliedRegular = regular;
            jpPaint.setTypeface(bold);
            jpShadowPaint.setTypeface(bold);
            roPaint.setTypeface(regular);
            roShadowPaint.setTypeface(regular);
            blocks = null;
            requestLayout();
            invalidate();
        }

        void setLyrics(Lyrics data) {
            lyrics = data != null && !data.isSynced() ? data : null;
            blocks = null;
            offsets = null;
            cachedWidth = 0;
            contentHeight = 0;
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            if (w <= 0) w = Math.round(320 * dp);
            refreshTypeface();
            if (lyrics == null || lyrics.size() == 0) {
                setMeasuredDimension(w, 0);
                return;
            }
            int innerW = Math.max(40, w - Math.round(8 * dp));
            if (blocks == null || cachedWidth != innerW) {
                cachedWidth = innerW;
                blocks = new LineBlock[lyrics.size()];
                offsets = new float[lyrics.size()];
                float y = 0f;
                float lineGap = 19f * dp;
                for (int i = 0; i < lyrics.size(); i++) {
                    String line = lyrics.at(i);
                    LineBlock b = line.isEmpty()
                        ? new LineBlock(new VisualRow[0], 14f * dp, 0f)
                        : measureBlock(line, lyrics.rubiesAt(i), jpPaint, roPaint, 5f * dp, 2.0f * dp, 6.5f * dp, innerW, 8, null);
                    blocks[i] = b;
                    offsets[i] = y;
                    y += b.height + lineGap;
                }
                contentHeight = Math.round(y);
            }
            setMeasuredDimension(w, contentHeight);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            refreshTypeface();
            if (lyrics == null || blocks == null) return;
            boolean hasClip = canvas.getClipBounds(clipRect);
            jpPaint.setColor(darkInk ? (0xd0000000 | DARK_INK_RGB) : 0xd8ffffff);
            roPaint.setColor(darkInk ? (0x96000000 | DARK_INK_RGB) : 0x9cffffff);
            jpShadowPaint.setColor(darkInk ? 0x40ffffff : 0x66000000);
            roShadowPaint.setColor(darkInk ? 0x30ffffff : 0x52000000);
            float jpShadowDy = (darkInk ? 0.65f : 1.1f) * dp;
            float roShadowDy = (darkInk ? 0.45f : 0.85f) * dp;
            for (int i = 0; i < blocks.length; i++) {
                LineBlock block = blocks[i];
                if (block == null) continue;
                float blockY = offsets[i];
                if (hasClip) {
                    if (blockY > clipRect.bottom) break;
                    if (blockY + block.height < clipRect.top) continue;
                }
                for (VisualRow row : block.rows) {
                    if (hasClip) {
                        if (blockY + row.top > clipRect.bottom) break;
                        if (blockY + row.bottom < clipRect.top) continue;
                    }
                    float jpBase = blockY + row.jpBaseline;
                    float roBase = blockY + row.roBaseline;
                    for (Cell cell : row.cells) {
                        float jpX = cell.x + (cell.romaji.isEmpty() ? 0f : (cell.cellW - cell.jpW) * 0.5f);
                        canvas.drawText(cell.surface, jpX, jpBase + jpShadowDy, jpShadowPaint);
                        canvas.drawText(cell.surface, jpX, jpBase, jpPaint);
                        if (!cell.romaji.isEmpty()) {
                            float roX = cell.x + (cell.cellW - cell.roW) * 0.5f;
                            canvas.drawText(cell.romaji, roX, roBase + roShadowDy, roShadowPaint);
                            canvas.drawText(cell.romaji, roX, roBase, roPaint);
                        }
                    }
                }
            }
        }
    }
}
