package local.launcherfix;

/**
 * Pure deterministic simulation & policy engine for the 3 Liquid Glass stage visual styles
 * (zero Android dependencies — testable directly on JDK 17 and Android ART).
 *
 * Styles:
 * - STYLE_GLASS (0): Original full-bleed cover dissolve (zero overlay cost)
 * - STYLE_VINYL (1): Full smoked atmosphere + rotating vinyl turntable & pivoting tonearm
 * - STYLE_STARFIELD (2): Artwork dissolve + breathing halo rings & 36 floating bokeh light motes
 */
final class MusicStageEngine {
    static final int STYLE_GLASS = 0;
    static final int STYLE_VINYL = 1;
    static final int STYLE_STARFIELD = 2;
    static final int STYLE_COUNT = 3;

    static final int MOTE_COUNT = 36;
    static final int DEFAULT_ACCENT_RGB = 0xcde4ff;

    private static final float TARGET_SPIN_DEG_PER_SEC = 36f;

    int style = STYLE_GLASS;
    float activity;
    double phaseSec;
    float seedOffset;
    float vinylAngleDeg;
    float spinDegPerSec;
    float tonearmEngage;

    float curR, curG, curB;
    float targetR, targetG, targetB;
    boolean colorInitialized;
    boolean playing;

    final int moteCount = MOTE_COUNT;
    final float[] moteX = new float[MOTE_COUNT];
    final float[] moteY = new float[MOTE_COUNT];
    final float[] moteBaseX = new float[MOTE_COUNT];
    final float[] moteSpeedY = new float[MOTE_COUNT];
    final float[] moteRadiusNorm = new float[MOTE_COUNT];
    final float[] motePhase = new float[MOTE_COUNT];
    final float[] moteDepth = new float[MOTE_COUNT];

    MusicStageEngine() {
        initMotes();
        setAccentRgb(DEFAULT_ACCENT_RGB, true);
    }

    private void initMotes() {
        // Golden-ratio quasi-random sequence prevents visual clumping and stays 100% deterministic.
        for (int i = 0; i < MOTE_COUNT; i++) {
            float hx = (float) ((i * 0.61803398875 + 0.13) % 1.0);
            float hy = (float) ((i * 0.38196601125 + 0.07) % 1.0);
            float depth = 0.35f + 0.65f * ((i * 7 + 3) % 11) / 10f;
            moteBaseX[i] = hx;
            moteX[i] = hx;
            moteY[i] = hy;
            moteDepth[i] = depth;
            moteSpeedY[i] = 0.018f + 0.036f * depth;
            moteRadiusNorm[i] = 0.0055f + 0.0145f * depth;
            motePhase[i] = i * 1.17f;
        }
    }

    static int normalizeStyle(int raw) {
        return (raw >= 0 && raw < STYLE_COUNT) ? raw : STYLE_GLASS;
    }

    /**
     * Migrates legacy 4-style indices saved by fix.155/fix.156:
     * old 0 (GLASS) -> STYLE_GLASS, old 1 (VINYL) -> STYLE_VINYL,
     * old 2 (removed) -> STYLE_GLASS, old 3 (STARFIELD) -> STYLE_STARFIELD.
     */
    static int migrateLegacyStyle(int legacyRaw) {
        switch (legacyRaw) {
            case 1: return STYLE_VINYL;
            case 3: return STYLE_STARFIELD;
            default: return STYLE_GLASS;
        }
    }

    static int nextStyle(int current) {
        return (normalizeStyle(current) + 1) % STYLE_COUNT;
    }

    static boolean usesAtmosphereOnly(int style) {
        return normalizeStyle(style) == STYLE_VINYL;
    }

    static boolean usesOverlay(int style) {
        return normalizeStyle(style) != STYLE_GLASS;
    }

    static String label(int style, boolean vi) {
        switch (normalizeStyle(style)) {
            case STYLE_VINYL: return vi ? "Đĩa than" : "Vinyl";
            case STYLE_STARFIELD: return vi ? "Hạt sáng" : "Drift";
            default: return vi ? "Kính mờ" : "Glass";
        }
    }

    static String pillLabel(int style, boolean vi) {
        return "✦ " + label(style, vi);
    }

    /**
     * Computes proportional vinyl center (cx, cy) and outer radius (r) strictly inside
     * the upper-left visual window above leftBottom HUD and clear of the right lyrics stage.
     */
    static float[] vinylGeometry(float w, float h) {
        float cx = w * 0.285f;
        float cy = h * 0.335f;
        float radius = Math.min(w * 0.118f, h * 0.205f);
        return new float[]{cx, cy, radius};
    }

    /**
     * Returns [0.10 .. 1.0] visual attenuation factor so Starfield effects stay lush
     * on the left stage and outer perimeter while gently clearing the right karaoke lyrics corridor.
     */
    static float lyricsCorridorWeight(float xFrac, float yFrac) {
        if (xFrac <= 0.48f) return 1.0f;
        float xIn = smoothstep(0.48f, 0.64f, xFrac);
        float yTop = smoothstep(0.06f, 0.18f, yFrac);
        float yBot = 1.0f - smoothstep(0.80f, 0.92f, yFrac);
        float insideCorridor = xIn * yTop * yBot;
        return 1.0f - 0.90f * insideCorridor;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (x <= edge0) return 0f;
        if (x >= edge1) return 1f;
        float t = (x - edge0) / (edge1 - edge0);
        return t * t * (3f - 2f * t);
    }

    void setStyle(int nextStyle) {
        this.style = normalizeStyle(nextStyle);
    }

    void setTrackSeed(String seed) {
        if (seed == null || seed.isEmpty()) {
            seedOffset = 0f;
            return;
        }
        int hash = seed.hashCode() & 0x7fffffff;
        seedOffset = (hash % 1000) * 0.06283185f;
    }

    void setAccentRgb(int rgb, boolean immediate) {
        targetR = (rgb >> 16) & 255;
        targetG = (rgb >> 8) & 255;
        targetB = rgb & 255;
        if (immediate || !colorInitialized) {
            curR = targetR;
            curG = targetG;
            curB = targetB;
            colorInitialized = true;
        }
    }

    int currentAccentRgb() {
        int r = Math.max(0, Math.min(255, Math.round(curR)));
        int g = Math.max(0, Math.min(255, Math.round(curG)));
        int b = Math.max(0, Math.min(255, Math.round(curB)));
        return (r << 16) | (g << 8) | b;
    }

    boolean isColorMorphing() {
        return Math.abs(targetR - curR) >= 0.6f
            || Math.abs(targetG - curG) >= 0.6f
            || Math.abs(targetB - curB) >= 0.6f;
    }

    boolean isSettling() {
        return activity > 0.004f
            || spinDegPerSec > 0.15f
            || tonearmEngage > 0.004f
            || isColorMorphing();
    }

    void snapState(boolean nextPlaying) {
        playing = nextPlaying;
        activity = nextPlaying ? 1f : 0f;
        tonearmEngage = nextPlaying ? 1f : 0f;
        spinDegPerSec = 0f;
        curR = targetR;
        curG = targetG;
        curB = targetB;
    }

    /**
     * Advances simulation by dtMs (clamped to [1ms, 50ms]).
     * Returns false when settled on pause so the VSync loop stops at 0% idle CPU.
     */
    boolean step(long dtMs, boolean nextPlaying) {
        long clamped = dtMs < 1L ? 1L : (dtMs > 50L ? 50L : dtMs);
        float dt = clamped * 0.001f;
        playing = nextPlaying;

        float actTarget = nextPlaying ? 1f : 0f;
        float actTau = nextPlaying ? 0.18f : 0.24f;
        activity += (actTarget - activity) * (1f - (float) Math.exp(-dt / actTau));
        if (activity < 0f) activity = 0f;
        else if (activity > 1f) activity = 1f;

        float colAlpha = 1f - (float) Math.exp(-dt / 0.16f);
        curR += (targetR - curR) * colAlpha;
        curG += (targetG - curG) * colAlpha;
        curB += (targetB - curB) * colAlpha;
        if (!isColorMorphing()) {
            curR = targetR;
            curG = targetG;
            curB = targetB;
        }

        if (style == STYLE_VINYL) {
            float speedTarget = nextPlaying ? TARGET_SPIN_DEG_PER_SEC : 0f;
            float speedTau = nextPlaying ? 0.28f : 0.34f;
            spinDegPerSec += (speedTarget - spinDegPerSec) * (1f - (float) Math.exp(-dt / speedTau));
            if (!nextPlaying && spinDegPerSec < 0.15f) spinDegPerSec = 0f;
            vinylAngleDeg = (vinylAngleDeg + spinDegPerSec * dt) % 360f;
            if (vinylAngleDeg < 0f) vinylAngleDeg += 360f;

            float armTarget = nextPlaying ? 1f : 0f;
            tonearmEngage += (armTarget - tonearmEngage) * (1f - (float) Math.exp(-dt / 0.22f));
            if (tonearmEngage < 0.004f && !nextPlaying) tonearmEngage = 0f;
            else if (tonearmEngage > 0.996f && nextPlaying) tonearmEngage = 1f;
        } else {
            spinDegPerSec = 0f;
            tonearmEngage = 0f;
        }

        phaseSec += dt * (0.20 + 0.80 * activity);

        if (style == STYLE_STARFIELD) {
            float motionScale = 0.18f + 0.82f * activity;
            for (int i = 0; i < MOTE_COUNT; i++) {
                float y = moteY[i] - moteSpeedY[i] * dt * motionScale;
                if (y < -0.04f) y += 1.08f;
                moteY[i] = y;
                float sway = (float) Math.sin(phaseSec * (0.55 + 0.45 * moteDepth[i]) + motePhase[i] + seedOffset) * 0.022f;
                float x = moteBaseX[i] + sway;
                if (x < 0f) x = 0f;
                else if (x > 1f) x = 1f;
                moteX[i] = x;
            }
        }

        if (!nextPlaying && activity < 0.004f && spinDegPerSec < 0.15f
                && tonearmEngage < 0.004f && !isColorMorphing()) {
            activity = 0f;
            spinDegPerSec = 0f;
            tonearmEngage = 0f;
            curR = targetR;
            curG = targetG;
            curB = targetB;
            return false;
        }
        return true;
    }
}
