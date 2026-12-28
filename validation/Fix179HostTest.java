package local.launcherfix;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM & ART host test suite for fix.179:
 * 1) Complete removal of the Play/Pause icon medallion overlay from the album poster
 *    (zero CoverMedallionGlyph class, zero coverPlayBadge/coverPlayBg/coverPlayGlyph fields,
 *    zero pulseCoverMedallion method, while retaining clean coverCard + coverArtView).
 * 2) Restoration of the compact floating rounded Music Player card dimensions
 *    (816dp x 458dp, 26dp rounded corners, bounded inside viewport with margins instead of full-bleed 1920x1080).
 * 3) Proportional square poster sizing inside 816x458dp so cover + title/artist + controlsHud fit cleanly.
 */
public final class Fix179HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix179HostTest failed: " + msg);
        passed++;
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, Fix179HostTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException expected) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Complete removal of poster Play/Pause icon overlay
        check(!classExists("local.launcherfix.MiniPlayer$CoverMedallionGlyph"),
            "CoverMedallionGlyph inner class must be completely removed");

        Class<?> sessionCls = Class.forName("local.launcherfix.MiniPlayer$Session",
            false, Fix179HostTest.class.getClassLoader());
        Set<String> fields = new HashSet<>();
        for (Field f : sessionCls.getDeclaredFields()) fields.add(f.getName());
        Set<String> methods = new HashSet<>();
        for (Method m : sessionCls.getDeclaredMethods()) methods.add(m.getName());

        check(!fields.contains("coverPlayBadge"), "coverPlayBadge field removed from MiniPlayer$Session");
        check(!fields.contains("coverPlayBg"), "coverPlayBg field removed from MiniPlayer$Session");
        check(!fields.contains("coverPlayGlyph"), "coverPlayGlyph field removed from MiniPlayer$Session");
        check(!methods.contains("pulseCoverMedallion"), "pulseCoverMedallion method removed from MiniPlayer$Session");
        check(fields.contains("coverCard") && fields.contains("coverArtView"),
            "clean rounded-square poster coverCard + coverArtView retained");

        // 2. Compact floating card sizing (816dp x 458dp, 26dp corner radius)
        check(MiniPlayer.CARD_WIDTH_DP == 816 && MiniPlayer.CARD_HEIGHT_DP == 458 && MiniPlayer.CARD_CORNER_DP == 26,
            "floating card constants restored to 816x458dp r=26dp");
        check(MiniPlayer.computeCardWidth(1920, 2.0f) == 1632,
            "1080p (dp=2.0) card width is 1632px (816dp), not full-screen 1920px");
        check(MiniPlayer.computeCardHeight(1080, 2.0f) == 916,
            "1080p (dp=2.0) card height is 916px (458dp), not full-screen 1080px");
        check(MiniPlayer.computeCardWidth(1280, 2.0f) == 1280 - 96,
            "smaller viewport clamps card width with 48dp margin");

        // 3. Proportional square poster fits 816x458dp card with title + subtitle + HUD
        int cover816 = MiniPlayer.computeEditorialCoverSize(816, 458, 1.0f);
        check(cover816 >= 240 && cover816 <= 268,
            "square poster fits 816x458dp floating card cleanly: " + cover816 + "dp");

        // 4. Source check: clipToOutline restored on floating card & backdropCovers checks Backdrop$Flat
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(miniSrc)) {
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(mp.contains("panel.setClipToOutline(true)"),
                "floating 816x458dp panel clips to 26dp rounded outline");
            check(!mp.contains("CoverMedallionGlyph") && !mp.contains("coverPlayBadge"),
                "zero poster play/pause overlay references in MiniPlayer.java");
        }

        System.out.println("FIX179_HOST_TEST_OK passed=" + passed);
    }
}
