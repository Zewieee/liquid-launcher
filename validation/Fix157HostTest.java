package local.launcherfix;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Pure-JVM host test suite for fix.157 (Music Player blur reduction, clean lyrics UI, Aurora removal).
 * Runs directly on JDK 17 without Android runtime dependencies and inside the Android ART bundle.
 */
public final class Fix157HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix157HostTest failed: " + msg);
    }

    public static void main(String[] args) {
        // 1. Exactly 3 stage styles (Glass, Vinyl, Starfield/Drift); Aurora completely removed
        check(MusicStageEngine.STYLE_COUNT == 3, "exactly 3 stage visual styles, got " + MusicStageEngine.STYLE_COUNT);
        check(MusicStageEngine.STYLE_GLASS == 0, "STYLE_GLASS == 0");
        check(MusicStageEngine.STYLE_VINYL == 1, "STYLE_VINYL == 1");
        check(MusicStageEngine.STYLE_STARFIELD == 2, "STYLE_STARFIELD == 2");

        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_GLASS) == MusicStageEngine.STYLE_VINYL, "GLASS -> VINYL");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_VINYL) == MusicStageEngine.STYLE_STARFIELD, "VINYL -> STARFIELD");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_STARFIELD) == MusicStageEngine.STYLE_GLASS, "STARFIELD -> GLASS");

        check(!MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_GLASS), "GLASS keeps artwork dissolve");
        check(MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_VINYL), "VINYL uses full smoked atmosphere");
        check(!MusicStageEngine.usesAtmosphereOnly(MusicStageEngine.STYLE_STARFIELD), "STARFIELD keeps artwork dissolve");

        check(!MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_GLASS), "GLASS has zero overlay cost");
        check(MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_VINYL), "VINYL uses overlay");
        check(MusicStageEngine.usesOverlay(MusicStageEngine.STYLE_STARFIELD), "STARFIELD uses overlay");

        // 2. Zero Aurora labels anywhere
        for (int s = 0; s < MusicStageEngine.STYLE_COUNT; s++) {
            String vi = MusicStageEngine.label(s, true);
            String en = MusicStageEngine.label(s, false);
            check(!vi.isEmpty() && !en.isEmpty(), "style " + s + " has VI & EN labels");
            check(!vi.toLowerCase(java.util.Locale.ROOT).contains("cực quang")
                && !en.toLowerCase(java.util.Locale.ROOT).contains("aurora"),
                "no Aurora label left in style " + s + ": " + vi + "/" + en);
        }

        // 3. Legacy preference migration (old 4-style indices -> new 3-style indices)
        check(MusicStageEngine.migrateLegacyStyle(0) == MusicStageEngine.STYLE_GLASS, "legacy 0 (GLASS) -> GLASS");
        check(MusicStageEngine.migrateLegacyStyle(1) == MusicStageEngine.STYLE_VINYL, "legacy 1 (VINYL) -> VINYL");
        check(MusicStageEngine.migrateLegacyStyle(2) == MusicStageEngine.STYLE_GLASS, "legacy 2 (removed AURORA) -> GLASS");
        check(MusicStageEngine.migrateLegacyStyle(3) == MusicStageEngine.STYLE_STARFIELD, "legacy 3 (old STARFIELD) -> STARFIELD");
        check(MusicStageEngine.migrateLegacyStyle(-1) == MusicStageEngine.STYLE_GLASS, "negative legacy -> GLASS");
        check(MusicStageEngine.migrateLegacyStyle(99) == MusicStageEngine.STYLE_GLASS, "out-of-range legacy -> GLASS");

        // 4. Reflection check: no dead Aurora constants or wave math in MusicStageEngine
        for (Field f : MusicStageEngine.class.getDeclaredFields()) {
            check(!f.getName().contains("AURORA") && !f.getName().toLowerCase(java.util.Locale.ROOT).contains("aurora"),
                "no Aurora field in MusicStageEngine: " + f.getName());
        }
        for (Method m : MusicStageEngine.class.getDeclaredMethods()) {
            check(!m.getName().toLowerCase(java.util.Locale.ROOT).contains("aurora"),
                "no Aurora method in MusicStageEngine: " + m.getName());
        }

        System.out.println("FIX157_HOST_TEST_OK cases=" + checks);
    }
}
