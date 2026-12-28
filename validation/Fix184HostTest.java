package local.launcherfix;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM & ART host test suite for fix.184 (Apple Music Minimal Player HUD):
 * 1) HUD policy constants: HUD_APPLE_MINIMAL == true, sleek pill timeline radii (2.1dp idle / 2.6dp focus),
 *    and SUBTITLE_MAX_WIDTH_FRAC (0.44f) for the inline baseline-aligned title + artist header.
 * 2) Structural fields retained for full remote & regression compatibility (title, subtitle, timeline,
 *    elapsed, total, previousBtn, play, nextBtn, sourceButton, stageStyleButton, openAppButton, utilityRow).
 * 3) Source invariants confirming:
 *    - Inline horizontal trackHeader (bold title left + muted subtitle right)
 *    - Full-width sleek pill timeline with elapsed/total timestamps directly underneath
 *    - Centered pure floating transport icons (zero idle circle fill, rounded SF-style twin chevrons without skip bar)
 *    - Centered borderless utilityRow (transparent at idle, focus wash only on D-pad focus)
 */
public final class Fix184HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix184HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Minimal HUD constants
        check(MiniPlayer.HUD_APPLE_MINIMAL, "MiniPlayer.HUD_APPLE_MINIMAL must be enabled");
        check(MiniPlayer.TIMELINE_IDLE_RADIUS_DP >= 2.0f && MiniPlayer.TIMELINE_IDLE_RADIUS_DP <= 2.4f,
            "sleek pill timeline idle radius ~2.1dp: " + MiniPlayer.TIMELINE_IDLE_RADIUS_DP);
        check(MiniPlayer.TIMELINE_FOCUS_RADIUS_DP > MiniPlayer.TIMELINE_IDLE_RADIUS_DP
                && MiniPlayer.TIMELINE_FOCUS_RADIUS_DP <= 3.0f,
            "focused timeline gently thickens to ~2.6dp: " + MiniPlayer.TIMELINE_FOCUS_RADIUS_DP);
        check(MiniPlayer.SUBTITLE_MAX_WIDTH_FRAC >= 0.40f && MiniPlayer.SUBTITLE_MAX_WIDTH_FRAC <= 0.48f,
            "inline subtitle max width fraction ~44%: " + MiniPlayer.SUBTITLE_MAX_WIDTH_FRAC);

        // 2. Reflection check on MiniPlayer$Session fields
        Class<?> sessionCls = Class.forName("local.launcherfix.MiniPlayer$Session",
            false, Fix184HostTest.class.getClassLoader());
        Set<String> fields = new HashSet<>();
        for (Field f : sessionCls.getDeclaredFields()) fields.add(f.getName());
        for (String req : new String[]{
            "trackHeader", "title", "subtitle", "controlsHud", "timeline", "elapsed", "total",
            "timeRow", "actionRow", "utilityRow",
            "previousBtn", "play", "nextBtn", "sourceButton", "stageStyleButton", "openAppButton"
        }) {
            check(fields.contains(req), "MiniPlayer$Session retains/defines field " + req);
        }

        // 3. Geometric balance proof for 816x458dp card with 1-line inline header + 108dp minimal HUD
        float cardH = MiniPlayer.CARD_HEIGHT_DP;
        float coverH = MiniPlayer.computeEditorialCoverSize(MiniPlayer.CARD_WIDTH_DP, MiniPlayer.CARD_HEIGHT_DP, 1.0f);
        float showcaseH = coverH + 14f + 21f; // 289dp
        float hudH = 16f + 12f + 52f + 28f;   // 108dp
        float hudTopMargin = 10f;
        float awakeTotal = showcaseH + hudTopMargin + hudH; // 407dp
        float awakeTop = (cardH - awakeTotal) * 0.5f;
        check(awakeTop >= MiniPlayer.LEFT_COL_PAD_V_DP,
            "awake minimal HUD fits inside 458dp card clearing 18dp pad: top=" + awakeTop);
        float restShift = MiniPlayer.computeRestShowcaseShift(Math.round(hudH), Math.round(hudTopMargin), 1.0f);
        float restTop = awakeTop + restShift;
        float restBot = cardH - (restTop + showcaseH);
        check(Math.abs(restTop - restBot) <= 0.5f,
            "resting inline showcase stays dead-center: top=" + restTop + " bot=" + restBot);

        // 4. Source invariants
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(miniSrc)) {
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(mp.contains("trackHeader.setOrientation(LinearLayout.HORIZONTAL);"),
                "trackHeader uses horizontal single-line inline layout");
            check(mp.contains("CornerPathEffect"),
                "Glyph uses rounded CornerPathEffect for smooth Apple-style Play / Prev / Next icons");
            check(mp.contains("idle.setColor(Color.TRANSPARENT);"),
                "transport buttons are pure floating icons with zero idle circle background");
            check(mp.contains("stylePill(sourceButton, px(13), tone, Color.TRANSPARENT, leftDarkInk);"),
                "utility buttons are borderless transparent at idle (frosted highlight only on focus)");
            check(!mp.contains("canvas.drawRoundRect(20f, 5.5f, 22.8f, 18.5f"),
                "vertical skip bar removed from twin-chevron prev/next icons");
        }

        System.out.println("FIX184_HOST_TEST_OK passed=" + passed);
    }
}
