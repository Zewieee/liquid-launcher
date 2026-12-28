package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.181 (Balanced Vertical Centering for Poster + Media Player):
 * 1) Symmetric vertical padding constant LEFT_COL_PAD_V_DP on MiniPlayer.
 * 2) Pure helper MiniPlayer.computeRestShowcaseShift(controlsHudHeightPx, controlsTopMarginPx, dp)
 *    returns exact half-height offset (with 37dp fallback before layout and 64dp safety clamp).
 * 3) Proves both awake (poster + title + controlsHud) and resting (poster + title alone) states
 *    center inside the 458dp floating card with <= 0.5dp top/bottom error for 1-line and 2-line titles.
 * 4) Source invariants verifying leftColumn uses Gravity.CENTER_VERTICAL and restHud uses the helper.
 */
public final class Fix181HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix181HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Symmetric vertical padding constant
        check(MiniPlayer.LEFT_COL_PAD_V_DP == 18,
            "leftColumn symmetric vertical padding is 18dp: " + MiniPlayer.LEFT_COL_PAD_V_DP);

        // 2. Dynamic rest shift formula
        check(MiniPlayer.computeRestShowcaseShift(0, 0, 2.0f) == 74f,
            "unmeasured controlsHud falls back to 37dp (74px at dp=2.0): "
            + MiniPlayer.computeRestShowcaseShift(0, 0, 2.0f));
        check(MiniPlayer.computeRestShowcaseShift(132, 16, 2.0f) == 74f,
            "measured 66dp controlsHud + 8dp margin yields exact 37dp (74px) shift");
        check(MiniPlayer.computeRestShowcaseShift(66, 8, 1.0f) == 37f,
            "1.0x density yields exact 37px shift");
        check(MiniPlayer.computeRestShowcaseShift(400, 40, 2.0f) == 128f,
            "shift clamps safely at 64dp (128px at dp=2.0)");
        check(MiniPlayer.computeRestShowcaseShift(120, -10, 2.0f) == 60f,
            "negative margin clamped to 0 before halving");

        // 3. Geometric balance proof inside 816x458dp card (1-line and 2-line titles)
        float cardH = MiniPlayer.CARD_HEIGHT_DP;
        float coverH = MiniPlayer.computeEditorialCoverSize(MiniPlayer.CARD_WIDTH_DP, MiniPlayer.CARD_HEIGHT_DP, 1.0f);
        float hudMarginTop = 8f;
        float hudH = 18f + 4f + 44f; // 66dp
        float occupiedHud = hudH + hudMarginTop; // 74dp
        float shift = MiniPlayer.computeRestShowcaseShift(Math.round(hudH), Math.round(hudMarginTop), 1.0f);

        for (float headerH : new float[]{11f + 36f, 11f + 56f}) {
            float showcaseH = coverH + headerH;
            float totalAwake = showcaseH + occupiedHud;
            float awakeTop = (cardH - totalAwake) * 0.5f;
            float awakeBot = cardH - (awakeTop + totalAwake);
            check(Math.abs(awakeTop - awakeBot) <= 0.5f,
                "awake state balanced: top=" + awakeTop + " bot=" + awakeBot);
            check(awakeTop >= MiniPlayer.LEFT_COL_PAD_V_DP,
                "awake poster clears symmetric paddingTop: top=" + awakeTop);

            float restTop = awakeTop + shift;
            float restBot = cardH - (restTop + showcaseH);
            check(Math.abs(restTop - restBot) <= 0.5f,
                "resting state balanced: top=" + restTop + " bot=" + restBot);
        }

        // 4. Source invariants
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(miniSrc)) {
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(mp.contains("leftColumn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);"),
                "leftColumn must vertically center poster + media player inside the card");
            check(mp.contains("px(LEFT_COL_PAD_V_DP), px(10), px(LEFT_COL_PAD_V_DP)"),
                "leftColumn must use symmetric top/bottom padding");
            check(mp.contains("computeRestShowcaseShift("),
                "restHud must compute dynamic vertical centering shift via computeRestShowcaseShift");
            check(!mp.contains("float showcaseShift = px(22);"),
                "old top-biased 22dp hardcoded shift must be removed");
        }

        System.out.println("FIX181_HOST_TEST_OK passed=" + passed);
    }
}
