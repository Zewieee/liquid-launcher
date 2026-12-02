package local.launcherfix;

/**
 * Pure-JVM host test suite for fix.155 (Sleep Timer + Liquid Glass Stage Visual Modes).
 * Runs directly on JDK 17 without Android runtime dependencies, and also compiles cleanly
 * inside the Android ART validation bundle.
 */
public final class Fix155HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix155HostTest failed: " + msg);
    }

    public static void main(String[] args) {
        // 1. Strict non-toggling KEYCODE_MEDIA_PAUSE (127) policy in MediaSources
        check(MediaSources.supports(2L, 127, true), "ACTION_PAUSE supports explicit pause while playing");
        check(MediaSources.supports(512L, 127, true), "ACTION_PLAY_PAUSE supports explicit pause while playing");
        check(MediaSources.supports(566L, 127, true), "default effectiveActions supports explicit pause while playing");
        check(!MediaSources.supports(566L, 127, false), "explicit pause MUST NOT fire when already paused");
        check(!MediaSources.supports(4L, 127, true), "PLAY-only actions must not claim pause support");
        check(!MediaSources.supports(0L, 127, true), "zero actions rejects pause");

        // 2. MusicStageEngine: 3 Liquid Glass stage styles policy (Sleep & Aurora removed in fix.157/158)
        check(MusicStageEngine.STYLE_COUNT == 3, "3 stage visual styles");
        check(MusicStageEngine.normalizeStyle(-5) == MusicStageEngine.STYLE_GLASS, "negative style clamps to GLASS");
        check(MusicStageEngine.normalizeStyle(99) == MusicStageEngine.STYLE_GLASS, "out-of-range style clamps to GLASS");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_GLASS) == MusicStageEngine.STYLE_VINYL, "GLASS -> VINYL");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_VINYL) == MusicStageEngine.STYLE_STARFIELD, "VINYL -> STARFIELD");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_STARFIELD) == MusicStageEngine.STYLE_GLASS, "STARFIELD -> GLASS");
        check(!MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_GLASS), "GLASS uses artwork dissolve");
        check(MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_VINYL), "VINYL uses full smoked atmosphere");
        check(!MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_STARFIELD), "STARFIELD keeps artwork dissolve");
        check(!MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_GLASS), "GLASS has zero overlay cost");
        check(MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_VINYL)
            && MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_STARFIELD),
            "VINYL/STARFIELD activate stage overlay");
        for (int s = 0; s < MusicStageEngine.STYLE_COUNT; s++) {
            check(!MusicStageEngine.label(s, true).isEmpty() && !MusicStageEngine.label(s, false).isEmpty(),
                "style " + s + " has VI & EN labels");
        }

        // 5. MusicStageEngine: Vinyl spin inertia, tonearm pivot, pause settle to 0% idle CPU
        MusicStageEngine eng = new MusicStageEngine();
        eng.setStyle(MusicStageEngine.STYLE_VINYL);
        eng.setTrackSeed("YOASOBI|Idol");
        for (int f = 0; f < 120; f++) {
            check(eng.step(16L, true), "playing vinyl schedules next frame");
        }
        check(eng.activity > 0.95f, "vinyl activity reaches full playing level");
        check(eng.spinDegPerSec > 32f && eng.spinDegPerSec <= 38f,
            "vinyl spins at calm cinematic ~36 deg/s, got " + eng.spinDegPerSec);
        check(eng.tonearmEngage > 0.90f, "tonearm smoothly engages onto groove while playing");
        float angleBeforeStall = eng.vinylAngleDeg;
        eng.step(10_000L, true); // 10s frame stall must clamp dt <= 50ms
        float angleJump = Math.abs(eng.vinylAngleDeg - angleBeforeStall);
        if (angleJump > 180f) angleJump = 360f - angleJump;
        check(angleJump < 4.0f, "dt clamp prevents vinyl angle teleport after stall: jump=" + angleJump);

        int settleFrames = 0;
        boolean running = true;
        float prevSpeed = eng.spinDegPerSec;
        while (running && settleFrames < 260) {
            running = eng.step(16L, false);
            settleFrames++;
            check(eng.spinDegPerSec <= prevSpeed + 0.05f, "vinyl decelerates monotonically on pause");
            prevSpeed = eng.spinDegPerSec;
        }
        check(!running, "vinyl stops scheduling frames once settled on pause (0% idle CPU)");
        check(settleFrames >= 25 && settleFrames <= 240, "smooth vinyl coast-down frames=" + settleFrames);
        check(eng.spinDegPerSec == 0f && eng.tonearmEngage == 0f && eng.activity == 0f,
            "settled vinyl rests with zero spin & parked tonearm");

        // 6. MusicStageEngine: Aurora & Starfield particle bounds + lyrics corridor clearance
        eng.setStyle(MusicStageEngine.STYLE_STARFIELD);
        for (int f = 0; f < 90; f++) {
            eng.step(16L, true);
        }
        check(eng.moteCount == MusicStageEngine.MOTE_COUNT && eng.moteCount >= 32, "pre-allocated bokeh motes");
        for (int i = 0; i < eng.moteCount; i++) {
            check(eng.moteX[i] >= -0.05f && eng.moteX[i] <= 1.05f
                && eng.moteY[i] >= -0.05f && eng.moteY[i] <= 1.05f,
                "mote " + i + " stays within normalized viewport");
        }
        check(MusicStageEngine.lyricsCorridorWeight(0.25f, 0.50f) == 1.0f, "left stage keeps full visual intensity");
        check(MusicStageEngine.lyricsCorridorWeight(0.78f, 0.45f) <= 0.16f,
            "right karaoke lyrics zone attenuated for razor-sharp readability");
        check(MusicStageEngine.lyricsCorridorWeight(0.90f, 0.94f) >= 0.40f,
            "bottom perimeter keeps subtle ambient glow");

        // 7. Vinyl disc geometry fits strictly inside upper-left stage without overlapping HUD or lyrics
        float[] geom = MusicStageEngine.vinylGeometry(816f, 458f);
        float cx = geom[0], cy = geom[1], r = geom[2];
        check(cy - r >= 48f, "vinyl top clears 44dp top utility pills: top=" + (cy - r));
        check(cy + r <= 252f, "vinyl bottom clears leftBottom title HUD: bottom=" + (cy + r));
        check(cx + r <= 440f, "vinyl right clears 494dp right lyrics stage: right=" + (cx + r));
        check(cx - r >= 24f, "vinyl left has breathing margin: left=" + (cx - r));

        // 8. Reduced motion / snapState lands immediately
        eng.setStyle(MusicStageEngine.STYLE_VINYL);
        eng.snapState(true);
        check(eng.activity == 1f && eng.tonearmEngage == 1f && eng.spinDegPerSec == 0f,
            "snapState(true) shows engaged static pose without spinning");
        eng.snapState(false);
        check(eng.activity == 0f && eng.tonearmEngage == 0f && eng.spinDegPerSec == 0f,
            "snapState(false) parks cleanly");

        System.out.println("FIX155_HOST_TEST_OK cases=" + checks + " vinyl_settle_frames=" + settleFrames);
    }
}
