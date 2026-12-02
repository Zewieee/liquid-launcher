package local.launcherfix;

import android.graphics.Bitmap;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Compatibility brightness suite (superseded by fix.160 zero-darkening policy):
 * verifies blue & pastel covers are never crushed down to fix.158's dark 64/93 levels.
 */
public final class Fix159Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix159Check failed: " + msg);
    }

    private static float lumaOf(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        AtomicInteger seq = new AtomicInteger(41);

        Bitmap blueArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        blueArt.eraseColor(0xff2864b8);
        Bitmap blueOut = MusicBackdropView.buildComposedOffThread(blueArt, 1280, 720, 41, seq);
        check(blueOut != null && !blueOut.isRecycled(), "blue cover composition succeeds");
        float blueLuma = lumaOf(blueOut.getPixel(1013, 293));
        check(blueLuma >= 88f, "blue cover blur never darkened below original brightness: luma=" + blueLuma);
        blueOut.recycle();
        blueArt.recycle();

        Bitmap pastelArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        pastelArt.eraseColor(0xffdcd0d4);
        Bitmap pastelOut = MusicBackdropView.buildComposedOffThread(pastelArt, 1280, 720, 41, seq);
        check(pastelOut != null && !pastelOut.isRecycled(), "pastel cover composition succeeds");
        float pastelLuma = lumaOf(pastelOut.getPixel(1013, 293));
        check(pastelLuma >= 200f, "pastel cover blur never darkened: luma=" + pastelLuma);
        pastelOut.recycle();
        pastelArt.recycle();

        System.out.println("FIX159_CHECK_OK cases=" + checks
            + " blue=" + Math.round(blueLuma)
            + " pastel=" + Math.round(pastelLuma));
    }
}
