package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated Android ART verification suite for fix.158:
 * - Runs Fix158HostTest (Sleep classes removed, 3 stage styles intact)
 * - Verifies reduced blur encroachment onto album art (COVER_FADE_START_FRAC >= 0.58,
 *   RIGHT_VEIL_START_FRAC >= 0.48, crisp un-blurred cover pixels up to x=34% on real Skia render,
 *   smooth dissolve with zero vertical seam, calm smoked right lyrics stage)
 * - Verifies complete removal of Sleep UI/hooks from MiniPlayer, DockMusicPill, and SpotifyMetadata
 * - Verifies topUtilityRow removed and stageStyleButton moved cleanly to bottom actionRow
 */
public final class Fix158Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix158Check failed: " + msg);
    }

    private static float lumaOf(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private static void assertNoSleepSymbols(Class<?> cls) {
        for (Field f : cls.getDeclaredFields()) {
            check(!f.getName().toLowerCase(Locale.ROOT).contains("sleep"),
                "no sleep field in " + cls.getSimpleName() + ": " + f.getName());
        }
        for (Method m : cls.getDeclaredMethods()) {
            check(!m.getName().toLowerCase(Locale.ROOT).contains("sleep"),
                "no sleep method in " + cls.getSimpleName() + ": " + m.getName());
        }
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Host tests
        Fix158HostTest.main(args);
        checks++;

        // 2. Backdrop dissolve & veil geometry: keep blur pushed away from album art
        check(MusicBackdropView.COVER_FADE_START_FRAC >= 0.58f && MusicBackdropView.COVER_FADE_START_FRAC <= 0.72f,
            "cover stays sharp deep into left art canvas before dissolve: " + MusicBackdropView.COVER_FADE_START_FRAC);
        check(MusicBackdropView.RIGHT_VEIL_START_FRAC >= 0.48f && MusicBackdropView.RIGHT_VEIL_START_FRAC <= 0.58f,
            "right smoked veil starts clear of main cover body: " + MusicBackdropView.RIGHT_VEIL_START_FRAC);

        // 3. Real Skia proof: sharp un-blurred cover at x=34% (280px on 816px card), smooth transition, calm lyrics stage
        Bitmap splitArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(splitArt);
        Paint p = new Paint();
        p.setColor(0xffe03030); // crisp red cover area on left 65% of artwork
        c.drawRect(0f, 0f, 166f, 256f, p);
        p.setColor(0xff143468); // deep blue right edge
        c.drawRect(166f, 0f, 256f, 256f, p);

        AtomicInteger seq = new AtomicInteger(31);
        Bitmap frame = MusicBackdropView.buildComposedOffThread(splitArt, 816, 458, 31, seq);
        check(frame != null && !frame.isRecycled(), "composed 816x458 frame succeeds");

        // At x=280 (34.3% of card width, y=150 well above bottom HUD scrim), cover must be 100% pure un-blurred red!
        int artPx = frame.getPixel(280, 150);
        int r = (artPx >> 16) & 255;
        int g = (artPx >> 8) & 255;
        int b = artPx & 255;
        check(r >= 215 && g <= 58 && b <= 58,
            "cover at x=34% stays crisp untouched artwork without blur bleed: rgb=" + r + "," + g + "," + b);

        // Right lyrics stage preserves cover brightness
        float rightLuma = lumaOf(frame.getPixel(660, 180));
        check(rightLuma >= 30f && rightLuma <= 230f,
            "right lyrics stage preserves cover brightness: luma=" + rightLuma);
        frame.recycle();
        splitArt.recycle();

        // Seamless continuity check on 1280x720 solid blue artwork
        Bitmap blueArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        blueArt.eraseColor(0xff2864b8);
        Bitmap full = MusicBackdropView.buildComposedOffThread(blueArt, 1280, 720, 31, seq);
        check(full != null && !full.isRecycled(), "1280x720 solid blue composition succeeds");
        float maxStep = 0f;
        float prevLuma = lumaOf(full.getPixel(187, 293));
        for (int x = 192; x <= 853; x += 5) {
            float cur = lumaOf(full.getPixel(x, 293));
            maxStep = Math.max(maxStep, Math.abs(cur - prevLuma));
            prevLuma = cur;
        }
        check(maxStep < 5.0f, "shifted dissolve stays strictly seamless: maxStep=" + maxStep);
        full.recycle();
        blueArt.recycle();

        // 4. Complete removal of Sleep symbols across MiniPlayer$Session, DockMusicPill, and SpotifyMetadata
        Class<?> sessionClass = Class.forName("local.launcherfix.MiniPlayer$Session");
        assertNoSleepSymbols(sessionClass);
        assertNoSleepSymbols(DockMusicPill.class);
        assertNoSleepSymbols(SpotifyMetadata.class);

        // 5. MiniPlayer$Session layout structure: topUtilityRow removed, stageStyleButton retained in bottom controls
        Set<String> fields = new HashSet<>();
        for (Field f : sessionClass.getDeclaredFields()) fields.add(f.getName());
        check(!fields.contains("topUtilityRow"), "topUtilityRow removed so upper cover stays clean");
        check(fields.contains("stageStyleButton"), "stageStyleButton retained (moved down to actionRow)");
        check(fields.contains("sourceButton"), "sourceButton retained");
        check(fields.contains("openAppButton"), "openAppButton retained");
        check(fields.contains("bridgeButton"), "conditional bridgeButton retained");
        check(fields.contains("rubyStage") && fields.contains("plainScroll"), "lyrics views retained");

        // 6. Active bridge lookup for RAM cleaner protection remains intact
        Method bridgeLookup = SpotifyMetadata.class.getDeclaredMethod("activeBridgePackageAndLabel");
        check(bridgeLookup != null, "RAM cleaner music-app protection hook preserved");

        System.out.println("FIX158_CHECK_OK cases=" + checks
            + " art34_rgb=" + r + "," + g + "," + b
            + " right_luma=" + Math.round(rightLuma)
            + " max_step=" + String.format(Locale.US, "%.2f", maxStep));
    }
}
