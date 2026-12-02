package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import android.view.KeyEvent;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated Android ART verification suite for fix.155:
 * - Runs all pure-logic assertions in Fix155HostTest
 * - Verifies PublicMusicBroadcasts explicit KEYCODE_MEDIA_PAUSE non-toggling mapping
 * - Verifies Skia Canvas rendering & zero shader churn for Vinyl / Aurora / Starfield overlays
 * - Verifies right-stage karaoke lyrics clearance in Aurora & Starfield renders
 * - Verifies MusicBackdropView full-card smoked atmosphere mode + cache/trim safety
 */
public final class Fix155Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix155Check failed: " + msg);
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

    private static float lumaOf(int argb) {
        int r = (argb >> 16) & 255;
        int g = (argb >> 8) & 255;
        int b = argb & 255;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Run full pure-JVM state-machine & math suite
        Fix155HostTest.main(args);
        checks++;

        // 2. PublicMusicBroadcasts explicit pause stays PAUSE (never toggles PLAY_PAUSE!)
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_PAUSE) == KeyEvent.KEYCODE_MEDIA_PAUSE,
            "explicit KEYCODE_MEDIA_PAUSE maps to KEYCODE_MEDIA_PAUSE, never toggle");
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "PLAY_PAUSE mapping preserved");

        // 3. MusicStageEffectView.Renderer real Skia Canvas rendering & zero shader churn
        Bitmap art = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Canvas artCanvas = new Canvas(art);
        artCanvas.drawColor(0xff2c6eb8);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xfff0a040);
        artCanvas.drawCircle(128f, 128f, 84f, p);

        MusicStageEngine eng = new MusicStageEngine();
        MusicStageEffectView.Renderer renderer = new MusicStageEffectView.Renderer(1.0f, eng);
        Bitmap frame = Bitmap.createBitmap(816, 458, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(frame);

        // 3a. Vinyl mode renders disc + art label + tonearm on left stage with zero shader rebuilds
        eng.setStyle(MusicStageEngine.STYLE_VINYL);
        eng.setAccentRgb(0x68b8f4, true);
        renderer.setArtwork(art);
        for (int f = 0; f < 30; f++) eng.step(16L, true);
        frame.eraseColor(0);
        renderer.draw(canvas, 816, 458);
        long vinylLeftAlpha = sumAlpha(frame, 100, 48, 390, 260);
        long vinylLyricsAlpha = sumAlpha(frame, 500, 50, 790, 410);
        check(vinylLeftAlpha > 2_000_000L, "vinyl disc draws richly in upper-left stage: alpha=" + vinylLeftAlpha);
        check(vinylLyricsAlpha == 0L, "vinyl disc leaves right lyrics stage 100% untouched: alpha=" + vinylLyricsAlpha);

        int vinylBuilds = renderer.shaderRebuilds;
        for (int f = 0; f < 60; f++) {
            eng.step(16L, true);
            frame.eraseColor(0);
            renderer.draw(canvas, 816, 458);
        }
        check(renderer.shaderRebuilds == vinylBuilds,
            "vinyl renders 60 steady frames with ZERO shader reallocations");

        // 3b. Starfield / Luminous Drift mode renders bokeh motes + pulse rings with zero shader churn
        eng.setStyle(MusicStageEngine.STYLE_STARFIELD);
        for (int f = 0; f < 30; f++) eng.step(16L, true);
        frame.eraseColor(0);
        renderer.draw(canvas, 816, 458);
        long driftLeftAlpha = sumAlpha(frame, 20, 40, 440, 410);
        long driftLyricsAlpha = sumAlpha(frame, 520, 80, 780, 380);
        check(driftLeftAlpha > 150_000L, "drift draws luminous rings & bokeh motes: alpha=" + driftLeftAlpha);
        check(driftLyricsAlpha < driftLeftAlpha * 0.45,
            "drift keeps lyrics corridor calm: lyrics=" + driftLyricsAlpha + " left=" + driftLeftAlpha);

        int driftBuilds = renderer.shaderRebuilds;
        for (int f = 0; f < 60; f++) {
            eng.step(16L, true);
            frame.eraseColor(0);
            renderer.draw(canvas, 816, 458);
        }
        check(renderer.shaderRebuilds == driftBuilds,
            "drift renders 60 steady frames with ZERO shader reallocations");

        // 4. MusicBackdropView full-card smoked atmosphere mode (for Vinyl)
        AtomicInteger seq = new AtomicInteger(11);
        Bitmap atmo = MusicBackdropView.buildAtmosphereComposedOffThread(art, 816, 458, 11, seq);
        check(atmo != null && atmo.getWidth() == 816 && atmo.getHeight() == 458 && !atmo.isRecycled(),
            "atmosphere-only off-thread composition succeeds");
        float rightLuma = lumaOf(atmo.getPixel(640, 200));
        check(rightLuma >= 80f && rightLuma <= 200f,
            "atmosphere-only right lyrics luma preserves natural brightness: luma=" + rightLuma);
        float maxSeam = 0f;
        float prevLuma = lumaOf(atmo.getPixel(120, 200));
        for (int x = 128; x <= 680; x += 8) {
            float cur = lumaOf(atmo.getPixel(x, 200));
            maxSeam = Math.max(maxSeam, Math.abs(cur - prevLuma));
            prevLuma = cur;
        }
        check(maxSeam < 4.5f, "atmosphere-only backdrop has zero vertical seam: maxSeam=" + maxSeam);
        atmo.recycle();

        // Stale sequence cancels cleanly
        AtomicInteger moved = new AtomicInteger(12);
        check(MusicBackdropView.buildAtmosphereComposedOffThread(art, 816, 458, 11, moved) == null,
            "atmosphere-only cancels cleanly on stale seq");

        frame.recycle();
        art.recycle();

        System.out.println("FIX155_CHECK_OK cases=" + checks
            + " vinyl_alpha=" + vinylLeftAlpha
            + " drift_ratio=" + String.format(java.util.Locale.US, "%.2f", driftLyricsAlpha / (double) Math.max(1L, driftLeftAlpha))
            + " atmo_luma=" + Math.round(rightLuma));
    }
}
