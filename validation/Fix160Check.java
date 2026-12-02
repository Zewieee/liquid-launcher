package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated Android ART verification suite for fix.160 (ZERO blur darkening):
 * - Verifies MusicBackdropView.ATMO_ZERO_DARKENING == true
 * - Verifies 1:1 brightness preservation (zero dimming, zero right dark veil, zero bottom dark scrim)
 *   across bright white, pastel pink, mid blue, and Vinyl full-card backdrops
 * - Verifies zero horizontal seam between sharp cover art and blurred backdrop
 */
public final class Fix160Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix160Check failed: " + msg);
    }

    private static float lumaOf(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Explicit zero-darkening flag
        check(MusicBackdropView.ATMO_ZERO_DARKENING, "zero-darkening blur mode enabled");

        AtomicInteger seq = new AtomicInteger(51);

        // 2. Bright white cover (0xfff4f4f4, luma=244): ZERO darkening on right stage AND bottom!
        Bitmap whiteArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        whiteArt.eraseColor(0xfff4f4f4);
        Bitmap whiteOut = MusicBackdropView.buildComposedOffThread(whiteArt, 1280, 720, 51, seq);
        check(whiteOut != null && !whiteOut.isRecycled(), "white cover composition succeeds");
        float whiteSrc = lumaOf(0xfff4f4f4);
        float whiteRight = lumaOf(whiteOut.getPixel(1013, 293));
        float whiteBottom = lumaOf(whiteOut.getPixel(1013, 660));
        check(Math.abs(whiteRight - whiteSrc) <= 3.0f,
            "white cover right blur has ZERO darkening: src=" + whiteSrc + " blur=" + whiteRight);
        check(Math.abs(whiteBottom - whiteSrc) <= 3.0f,
            "white cover bottom blur has ZERO dark scrim: src=" + whiteSrc + " bot=" + whiteBottom);
        whiteOut.recycle();
        whiteArt.recycle();

        // 3. Pastel cover (0xffdcd0d4, luma=210.8): 1:1 brightness match with source artwork!
        Bitmap pastelArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        pastelArt.eraseColor(0xffdcd0d4);
        Bitmap pastelOut = MusicBackdropView.buildComposedOffThread(pastelArt, 1280, 720, 51, seq);
        check(pastelOut != null && !pastelOut.isRecycled(), "pastel cover composition succeeds");
        float pastelSrc = lumaOf(0xffdcd0d4);
        float pastelRight = lumaOf(pastelOut.getPixel(1013, 293));
        float pastelBottom = lumaOf(pastelOut.getPixel(1013, 660));
        check(Math.abs(pastelRight - pastelSrc) <= 3.0f,
            "pastel cover right blur matches exact brightness: src=" + pastelSrc + " blur=" + pastelRight);
        check(Math.abs(pastelBottom - pastelSrc) <= 3.0f,
            "pastel cover bottom blur matches exact brightness: src=" + pastelSrc + " bot=" + pastelBottom);
        pastelOut.recycle();
        pastelArt.recycle();

        // 4. Mid blue cover (0xff2864b8, luma=93.3): 1:1 brightness match & seamless dissolve!
        Bitmap blueArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        blueArt.eraseColor(0xff2864b8);
        Bitmap blueOut = MusicBackdropView.buildComposedOffThread(blueArt, 1280, 720, 51, seq);
        check(blueOut != null && !blueOut.isRecycled(), "blue cover composition succeeds");
        float blueSrc = lumaOf(0xff2864b8);
        float blueRight = lumaOf(blueOut.getPixel(1013, 293));
        check(Math.abs(blueRight - blueSrc) <= 3.0f,
            "blue cover right blur matches exact brightness: src=" + blueSrc + " blur=" + blueRight);
        float maxStep = 0f;
        float prev = lumaOf(blueOut.getPixel(187, 293));
        for (int x = 192; x <= 853; x += 5) {
            float cur = lumaOf(blueOut.getPixel(x, 293));
            maxStep = Math.max(maxStep, Math.abs(cur - prev));
            prev = cur;
        }
        check(maxStep < 2.0f, "1:1 brightness dissolve is dead-flat seamless: maxStep=" + maxStep);
        blueOut.recycle();
        blueArt.recycle();

        // 5. Vinyl full-card blur: zero darkening on bright warm cover & smooth on complementary cover
        Bitmap warmArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        warmArt.eraseColor(0xffe8c8b0);
        Bitmap warmVinyl = MusicBackdropView.buildAtmosphereComposedOffThread(warmArt, 816, 458, 51, seq);
        check(warmVinyl != null && !warmVinyl.isRecycled(), "vinyl warm composition succeeds");
        float warmSrc = lumaOf(0xffe8c8b0);
        float warmBlur = lumaOf(warmVinyl.getPixel(640, 200));
        float warmBot = lumaOf(warmVinyl.getPixel(640, 420));
        check(Math.abs(warmBlur - warmSrc) <= 3.0f && Math.abs(warmBot - warmSrc) <= 3.0f,
            "vinyl blur preserves 100% source brightness: src=" + warmSrc + " mid=" + warmBlur + " bot=" + warmBot);
        warmVinyl.recycle();
        warmArt.recycle();

        Bitmap compArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(compArt);
        cc.drawColor(0xff2c6eb8);
        Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
        cp.setColor(0xfff0a040);
        cc.drawCircle(128f, 128f, 84f, cp);
        Bitmap compVinyl = MusicBackdropView.buildAtmosphereComposedOffThread(compArt, 816, 458, 51, seq);
        check(compVinyl != null && !compVinyl.isRecycled(), "vinyl complementary composition succeeds");
        float maxVinylSeam = 0f;
        float vPrev = lumaOf(compVinyl.getPixel(120, 200));
        for (int x = 128; x <= 680; x += 8) {
            float cur = lumaOf(compVinyl.getPixel(x, 200));
            maxVinylSeam = Math.max(maxVinylSeam, Math.abs(cur - vPrev));
            vPrev = cur;
        }
        check(maxVinylSeam < 4.5f, "un-darkened vinyl backdrop stays smooth: maxSeam=" + maxVinylSeam);
        compVinyl.recycle();
        compArt.recycle();

        System.out.println("FIX160_CHECK_OK cases=" + checks
            + " white=" + Math.round(whiteRight) + "/" + Math.round(whiteBottom)
            + " pastel=" + Math.round(pastelRight)
            + " blue=" + Math.round(blueRight)
            + " step=" + String.format(Locale.US, "%.2f", maxStep)
            + " vinyl_seam=" + String.format(Locale.US, "%.2f", maxVinylSeam));
    }
}
