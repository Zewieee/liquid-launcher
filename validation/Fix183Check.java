package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;

/**
 * On-device Android ART verification suite for fix.183 (Drift removal + balanced Vinyl geometry):
 * 1) Runs Fix183HostTest invariants.
 * 2) Verifies Vinyl Skia Canvas rendering on 816x458dp draws richly centered in the left poster
 *    corridor (x=36..290, y=50..290) with 0 alpha spilling into right lyrics (x>=344) and 0 shader
 *    rebuilds over 60 frames.
 */
public final class Fix183Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix183Check failed: " + msg);
        cases++;
    }

    private static long sumAlpha(Bitmap bmp, int x0, int y0, int x1, int y1) {
        long sum = 0L;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                sum += (bmp.getPixel(x, y) >>> 24) & 255;
            }
        }
        return sum;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix183HostTest.main(new String[0]);
        cases++;

        Bitmap art = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas ac = new Canvas(art);
        ac.drawColor(0xff76dbeb);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xffffffff);
        ac.drawCircle(128f, 128f, 84f, p);

        MusicStageEngine eng = new MusicStageEngine();
        MusicStageEffectView.Renderer renderer = new MusicStageEffectView.Renderer(1.0f, eng);
        Bitmap frame = Bitmap.createBitmap(816, 458, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(frame);
        try {
            eng.setStyle(MusicStageEngine.STYLE_VINYL);
            eng.setAccentRgb(0x76dbeb, true);
            renderer.setArtwork(art);
            for (int f = 0; f < 30; f++) eng.step(16L, true);
            frame.eraseColor(0);
            renderer.draw(c, 816, 458);

            long leftPosterZone = sumAlpha(frame, 30, 48, 295, 292);
            long rightLyricsZone = sumAlpha(frame, 344, 20, 790, 438);
            check(leftPosterZone > 8_000_000L,
                "balanced 228dp vinyl disc draws richly inside left poster slot: alpha=" + leftPosterZone);
            check(rightLyricsZone == 0L,
                "balanced vinyl + tonearm leaves right lyrics corridor (>=344dp) 100% untouched: alpha=" + rightLyricsZone);

            int builds = renderer.shaderRebuilds;
            for (int f = 0; f < 60; f++) {
                eng.step(16L, true);
                frame.eraseColor(0);
                renderer.draw(c, 816, 458);
            }
            check(renderer.shaderRebuilds == builds,
                "vinyl renders 60 steady frames with ZERO shader rebuilds");
        } finally {
            frame.recycle();
            art.recycle();
        }
        System.out.println("FIX183_CHECK_OK cases=" + cases);
    }
}
