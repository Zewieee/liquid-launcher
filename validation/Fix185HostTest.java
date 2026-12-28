package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.185 (Always-White Music Player Ink):
 * 1) MiniPlayer.FORCE_WHITE_INK == true locks foreground text/icons/lyrics to white across all covers
 *    (no automatic black/white flipping on light/pastel artwork).
 * 2) MiniPlayer.resolveAdaptiveDarkInk(luma) returns false across the full [0..255] luma spectrum,
 *    while preserving MusicBackdropView.isLightBackdropLuma and legacy dark-ink view helpers intact.
 * 3) Source invariants verify MiniPlayer routes all luma callbacks through resolveAdaptiveDarkInk
 *    and clamps applyAdaptiveInk when FORCE_WHITE_INK is true.
 */
public final class Fix185HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix185HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        check(MiniPlayer.FORCE_WHITE_INK, "MiniPlayer.FORCE_WHITE_INK must be enabled");
        for (float luma : new float[]{0f, 36f, 93f, 167.5f, 168f, 210f, 244f, 255f}) {
            check(!MiniPlayer.resolveAdaptiveDarkInk(luma),
                "resolveAdaptiveDarkInk(" + luma + ") must stay false (always white ink)");
        }

        // Underlying backdrop luma threshold helper remains untouched for regression tests
        check(MusicBackdropView.isLightBackdropLuma(244f),
            "MusicBackdropView.isLightBackdropLuma remains intact");

        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(miniSrc)) {
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(mp.contains("resolveAdaptiveDarkInk(leftLuma)"),
                "backdrop luma listener delegates to resolveAdaptiveDarkInk");
            check(mp.contains("resolveAdaptiveDarkInk(lumaScratch[0])"),
                "artwork region luma estimate delegates to resolveAdaptiveDarkInk");
            check(mp.contains("if (FORCE_WHITE_INK)"),
                "applyAdaptiveInk enforces FORCE_WHITE_INK guard");
        }

        System.out.println("FIX185_HOST_TEST_OK passed=" + passed);
    }
}
