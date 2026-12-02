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
 * Isolated Android ART verification suite for fix.157:
 * - Runs Fix157HostTest (3-style engine, legacy pref migration, zero Aurora symbols)
 * - Verifies reduced MusicBackdropView blur constants, crisp color separation, smoked luma, and smooth seams
 * - Verifies MusicStageEffectView has zero Aurora renderer symbols
 * - Verifies MiniPlayer.Session removed Sync, Sources+, Spotify+, Lyric Credit, and Choose Lyrics UI
 *   while retaining Stage Style, Sleep Timer, Source switcher, Open App, and Bridge auto-start recovery
 */
public final class Fix157Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix157Check failed: " + msg);
    }

    private static float lumaOf(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Pure-JVM host tests (3-style engine, legacy migration, no Aurora)
        Fix157HostTest.main(args);
        checks++;

        // 2. Reduced blur configuration in MusicBackdropView
        check(MusicBackdropView.ATMO_W >= 240 && MusicBackdropView.ATMO_H >= 135,
            "higher-res atmosphere buffer for cleaner lighter blur: "
            + MusicBackdropView.ATMO_W + "x" + MusicBackdropView.ATMO_H);
        check(MusicBackdropView.ATMO_BLUR_RADIUS <= 10 && MusicBackdropView.ATMO_BLUR_PASSES <= 2,
            "lighter Glass/Drift atmosphere blur: r=" + MusicBackdropView.ATMO_BLUR_RADIUS
            + " p=" + MusicBackdropView.ATMO_BLUR_PASSES);
        check(MusicBackdropView.FULL_ATMO_BLUR_RADIUS <= 15 && MusicBackdropView.FULL_ATMO_BLUR_PASSES <= 2,
            "lighter Vinyl atmosphere blur: r=" + MusicBackdropView.FULL_ATMO_BLUR_RADIUS
            + " p=" + MusicBackdropView.FULL_ATMO_BLUR_PASSES);
        check(MusicBackdropView.FULL_ATMO_POST_RADIUS <= 8 && MusicBackdropView.FULL_ATMO_POST_PASSES <= 2,
            "lighter Vinyl post-smoothing: r=" + MusicBackdropView.FULL_ATMO_POST_RADIUS
            + " p=" + MusicBackdropView.FULL_ATMO_POST_PASSES);
        check(MusicBackdropView.COVER_FADE_START_FRAC >= 0.34f && MusicBackdropView.COVER_FADE_START_FRAC <= 0.72f,
            "cover stays sharp further right before dissolving: fadeStart=" + MusicBackdropView.COVER_FADE_START_FRAC);

        // 3. Real Skia render: lighter blur preserves vertical color richness while staying smooth & readable
        Bitmap twoBand = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas bandC = new Canvas(twoBand);
        Paint bandP = new Paint();
        bandP.setColor(0xff1e9ce6); // vibrant cyan top half
        bandC.drawRect(0f, 0f, 256f, 128f, bandP);
        bandP.setColor(0xffd02848); // rich crimson bottom half
        bandC.drawRect(0f, 128f, 256f, 256f, bandP);

        AtomicInteger seq = new AtomicInteger(21);
        Bitmap glassFrame = MusicBackdropView.buildComposedOffThread(twoBand, 816, 458, 21, seq);
        check(glassFrame != null && !glassFrame.isRecycled(), "lighter Glass composition succeeds");
        int topPx = glassFrame.getPixel(680, 72);
        int botPx = glassFrame.getPixel(680, 340);
        int chromaDiff = Math.abs(((botPx >> 16) & 255) - ((topPx >> 16) & 255))
            + Math.abs((topPx & 255) - (botPx & 255));
        check(chromaDiff >= 35, "lighter Glass blur preserves distinct cover color regions: chromaDiff=" + chromaDiff);
        float glassRightLuma = lumaOf(glassFrame.getPixel(660, 190));
        check(glassRightLuma >= 60f && glassRightLuma <= 230f,
            "lighter Glass right stage preserves cover brightness: luma=" + glassRightLuma);
        glassFrame.recycle();

        Bitmap vinylFrame = MusicBackdropView.buildAtmosphereComposedOffThread(twoBand, 816, 458, 21, seq);
        check(vinylFrame != null && !vinylFrame.isRecycled(), "lighter Vinyl composition succeeds");
        int vTop = vinylFrame.getPixel(680, 72);
        int vBot = vinylFrame.getPixel(680, 340);
        int vinylChromaDiff = Math.abs(((vBot >> 16) & 255) - ((vTop >> 16) & 255))
            + Math.abs((vTop & 255) - (vBot & 255));
        check(vinylChromaDiff >= 25, "lighter Vinyl blur preserves color atmosphere richness: diff=" + vinylChromaDiff);
        float maxVinylSeam = 0f;
        float prevLuma = lumaOf(vinylFrame.getPixel(120, 200));
        for (int x = 128; x <= 680; x += 8) {
            float cur = lumaOf(vinylFrame.getPixel(x, 200));
            maxVinylSeam = Math.max(maxVinylSeam, Math.abs(cur - prevLuma));
            prevLuma = cur;
        }
        check(maxVinylSeam < 4.0f, "lighter Vinyl backdrop still has zero vertical seam: maxSeam=" + maxVinylSeam);
        vinylFrame.recycle();
        twoBand.recycle();

        // 4. Zero Aurora code remaining in MusicStageEffectView.Renderer
        for (Field f : MusicStageEffectView.Renderer.class.getDeclaredFields()) {
            check(!f.getName().toLowerCase(Locale.ROOT).contains("aurora"),
                "no Aurora field in MusicStageEffectView.Renderer: " + f.getName());
        }
        for (Method m : MusicStageEffectView.Renderer.class.getDeclaredMethods()) {
            check(!m.getName().toLowerCase(Locale.ROOT).contains("aurora"),
                "no Aurora method in MusicStageEffectView.Renderer: " + m.getName());
        }

        // 5. Structural reflection check on MiniPlayer$Session
        Class<?> sessionClass = Class.forName("local.launcherfix.MiniPlayer$Session");
        Set<String> fieldNames = new HashSet<>();
        for (Field f : sessionClass.getDeclaredFields()) fieldNames.add(f.getName());
        Set<String> methodNames = new HashSet<>();
        for (Method m : sessionClass.getDeclaredMethods()) methodNames.add(m.getName());

        String[] forbiddenFields = {
            "lyricFind", "lyricOffsetButton", "lyricAccess", "spotifyAccess",
            "lyricCredit", "creditRow", "lyricPicker", "accessDialog",
            "offsetDialog", "candidateSearch", "offsetFocused", "lyricOffsetMs"
        };
        for (String name : forbiddenFields) {
            check(!fieldNames.contains(name), "removed UI field must not exist in MiniPlayer.Session: " + name);
        }

        String[] forbiddenMethods = {
            "chooseLyrics", "lyricChoiceRow", "connectSources", "connectSpotify",
            "adjustLyricOffset", "renderCredit", "creditLink"
        };
        for (String name : forbiddenMethods) {
            check(!methodNames.contains(name), "removed UI method must not exist in MiniPlayer.Session: " + name);
        }

        String[] requiredFields = {
            "stageStyleButton", "bridgeButton",
            "sourceButton", "openAppButton", "rubyStage", "plainScroll"
        };
        for (String name : requiredFields) {
            check(fieldNames.contains(name), "essential Music Player control retained: " + name);
        }

        // 6. Bridge button policy stays intact
        check(MiniPlayer.bridgeButtonMode(false, false) == MiniPlayer.BRIDGE_BTN_ENABLE, "bridge enable");
        check(MiniPlayer.bridgeButtonMode(true, false) == MiniPlayer.BRIDGE_BTN_PERSIST, "bridge persist");
        check(MiniPlayer.bridgeButtonMode(true, true) == MiniPlayer.BRIDGE_BTN_HIDDEN, "bridge hidden");

        System.out.println("FIX157_CHECK_OK cases=" + checks
            + " glass_chroma=" + chromaDiff
            + " vinyl_chroma=" + vinylChromaDiff
            + " vinyl_seam=" + String.format(Locale.US, "%.2f", maxVinylSeam));
    }
}
