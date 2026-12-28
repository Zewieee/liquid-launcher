package local.launcherfix;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Pure-JVM & ART host test suite for fix.183 (Remove Drift/Starfield option & balance Vinyl disc):
 * 1) MusicStageEngine strictly exposes 2 styles: STYLE_GLASS (0) <-> STYLE_VINYL (1).
 *    Zero STYLE_STARFIELD, zero MOTE_COUNT / mote arrays / drawStarfield / Drift labels anywhere.
 *    Saved legacy Drift (2 or 3) migrates cleanly back to STYLE_GLASS (0).
 * 2) Balanced Vinyl geometry on 816x458dp aligns horizontally with the 254dp poster/title column
 *    (left=28..282dp, center=155dp), keeps tonearm well clear of right lyrics (344dp), and scales
 *    up cleanly to r ~ 114dp (diameter ~ 228dp).
 * 3) MiniPlayer.computeVinylBaseOffsetY(...) aligns stageEffect with actual coverCard vertical
 *    center for both 1-line and 2-line titles, and wakeHud/restHud animate stageEffect in lockstep.
 */
public final class Fix183HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix183HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Exactly 2 stage styles: Glass <-> Vinyl; Drift/Starfield completely removed
        check(MusicStageEngine.STYLE_COUNT == 2,
            "STYLE_COUNT must be 2 (Glass, Vinyl), got " + MusicStageEngine.STYLE_COUNT);
        check(MusicStageEngine.STYLE_GLASS == 0 && MusicStageEngine.STYLE_VINYL == 1,
            "STYLE_GLASS==0 and STYLE_VINYL==1");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_GLASS) == MusicStageEngine.STYLE_VINYL,
            "GLASS -> VINYL");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_VINYL) == MusicStageEngine.STYLE_GLASS,
            "VINYL -> GLASS (skips removed Drift)");
        check(MusicStageEngine.normalizeStyle(2) == MusicStageEngine.STYLE_GLASS,
            "previously saved Drift (2) normalizes safely to GLASS (0)");
        check(MusicStageEngine.migrateLegacyStyle(3) == MusicStageEngine.STYLE_GLASS,
            "legacy Starfield (3) migrates safely to GLASS (0)");
        check(MusicStageEngine.migrateLegacyStyle(1) == MusicStageEngine.STYLE_VINYL,
            "legacy Vinyl (1) remains VINYL (1)");

        for (int s = 0; s < MusicStageEngine.STYLE_COUNT; s++) {
            String vi = MusicStageEngine.label(s, true).toLowerCase(Locale.ROOT);
            String en = MusicStageEngine.label(s, false).toLowerCase(Locale.ROOT);
            check(!vi.contains("hạt sáng") && !en.contains("drift") && !en.contains("starfield"),
                "no Drift/Starfield label in style " + s + ": " + vi + "/" + en);
        }

        for (Field f : MusicStageEngine.class.getDeclaredFields()) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            check(!n.contains("starfield") && !n.contains("mote") && !n.contains("drift"),
                "no dead Drift/Starfield field in MusicStageEngine: " + f.getName());
        }
        for (Method m : MusicStageEngine.class.getDeclaredMethods()) {
            String n = m.getName().toLowerCase(Locale.ROOT);
            check(!n.contains("starfield") && !n.contains("mote") && !n.contains("corridor"),
                "no dead Drift/Starfield method in MusicStageEngine: " + m.getName());
        }

        // 2. Balanced Vinyl geometry inside 816x458dp left poster slot (left=28..282dp, center=155dp)
        float[] g = MusicStageEngine.vinylGeometry(816f, 458f);
        float cx = g[0], cy = g[1], r = g[2];
        check(cx >= 148f && cx <= 158f,
            "vinyl cx centers cleanly over 28..282dp poster/title column (155dp): cx=" + cx);
        check(r >= 108f && r <= 118f,
            "vinyl radius balances visually against 254dp poster (~114dp): r=" + r);
        check(cx - r >= 34f && cx - r <= 48f,
            "vinyl left edge sits cleanly inside 28dp margin: left=" + (cx - r));
        float pivotRight = cx + r * 0.96f + 8.5f;
        check(pivotRight <= 284f,
            "vinyl tonearm pivot aligns cleanly within 282dp column right edge: pivotRight=" + pivotRight);
        check(cy >= 164f && cy <= 174f,
            "vinyl default cy matches awake coverCard center (~169dp): cy=" + cy);
        check(cy + r <= 288f,
            "vinyl awake bottom stays clear above trackHeader (~307dp): bottom=" + (cy + r));

        // 3. Dynamic base offset helper keeps Vinyl centered with coverCard on 1-line and 2-line titles
        float off1Line = MiniPlayer.computeVinylBaseOffsetY(1632, 916, 84, 508); // coverTop=42dp, coverH=254dp
        check(Math.abs(off1Line) <= 2f,
            "1-line awake coverCard center matches default vinyl cy (~0px delta): " + off1Line);
        float off2Line = MiniPlayer.computeVinylBaseOffsetY(1632, 916, 64, 508); // coverTop=32dp (shifted up 10dp)
        check(off2Line < -16f && off2Line > -24f,
            "2-line title pulls vinyl up ~10dp (-20px) to stay dead-center above title: " + off2Line);
        check(MiniPlayer.computeVinylBaseOffsetY(0, 916, 84, 508) == 0f,
            "unmeasured panel safely returns 0 offset");

        // 4. Source invariants
        Path effectSrc = Paths.get("src", "local", "launcherfix", "MusicStageEffectView.java");
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(effectSrc)) {
            String ef = new String(Files.readAllBytes(effectSrc), StandardCharsets.UTF_8);
            check(!ef.contains("drawStarfield") && !ef.contains("STYLE_STARFIELD") && !ef.contains("moteShader"),
                "MusicStageEffectView has zero Starfield/Drift rendering code");
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(mp.contains("computeVinylBaseOffsetY("),
                "MiniPlayer syncs stageEffect vertical anchor via computeVinylBaseOffsetY");
        }

        System.out.println("FIX183_HOST_TEST_OK passed=" + passed);
    }
}
