package local.launcherfix;

/**
 * Pure deterministic simulation & policy engine for the 2 Liquid Glass stage visual styles
 * (zero Android dependencies — testable directly on JDK 17 and Android ART).
 *
 * Styles:
 * - STYLE_GLASS (0): Clean rounded-square album poster + full-card color-matched atmosphere (zero overlay cost)
 * - STYLE_VINYL (1): Full-card atmosphere + rotating vinyl turntable & pivoting tonearm balanced in the left poster slot
 */
final class MusicStageEngine {
    static final int STYLE_GLASS = 0;
    static final int STYLE_VINYL = 1;
    static final int STYLE_COUNT = 2;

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

    MusicStageEngine() {
        setAccentRgb(DEFAULT_ACCENT_RGB, true);
    }

    static int normalizeStyle(int raw) {
        return (raw >= 0 && raw < STYLE_COUNT) ? raw : STYLE_GLASS;
    }

    /**
     * Migrates legacy saved style indices (fix.155..fix.182):
     * 1 (VINYL) -> STYLE_VINYL; all other indices (GLASS, removed AURORA/STARFIELD/DRIFT) -> STYLE_GLASS.
     */
    static int migrateLegacyStyle(int legacyRaw) {
        return legacyRaw == 1 ? STYLE_VINYL : STYLE_GLASS;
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
        if (normalizeStyle(style) == STYLE_VINYL) {
            return vi ? "Đĩa than" : "Vinyl";
        }
        return vi ? "Kính mờ" : "Glass";
    }

    static String pillLabel(int style, boolean vi) {
        return "✦ " + label(style, vi);
    }

    /**
     * Computes proportional vinyl center (cx, cy) and outer radius (r) balanced directly inside
     * the left square poster corridor (28..282dp on 816x458dp, center x~153.4dp, awake y~169dp, r~114dp)
     * with tonearm cleanly clear of the right lyrics stage (344dp).
     */
    static float[] vinylGeometry(float w, float h) {
        float cx = w * 0.188f;
        float cy = h * 0.369f;
        float radius = Math.min(w * 0.140f, h * 0.249f);
        return new float[]{cx, cy, radius};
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
