package local.launcherfix;

import android.graphics.Bitmap;
import android.os.Looper;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * On-device ARM NEON ART verification & benchmark suite for fix.175:
 * 1) Verifies libliquid_blur.so loads on live TV (RustBlur.ready() == true) with blurBackdropNative.
 * 2) Verifies 100% bit-for-bit parity (0 mismatched channels out of 129,600 channels = 32,400 px)
 *    between Rust ARM NEON SIMD kernel and Java reference runSeparableBoxBlur for:
 *    - Single-stage Glass/Drift atmosphere blur (240x135, radius=8, passes=2)
 *    - Dual-stage fused Vinyl atmosphere blur (240x135, radius=14, passes=2 + radius=7, passes=2)
 * 3) Verifies ZERO Java int[] allocation (sWorkerPx == null && sWorkerTmp == null) after running
 *    both buildComposedOffThread(1280x720) and buildAtmosphereComposedOffThread(816x458)!
 * 4) Benchmarks real ARM NEON kernel speed (< 5.0 ms target) vs legacy Java boxBlurAndToneMapWorker.
 */
public final class Fix175Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix175Check failed: " + msg);
        cases++;
    }

    private static Bitmap makeRichTestCover(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = ((x * 53 + y * 97) ^ (x * y)) & 255;
                int g = ((x * 131 + y * 29 + 77) ^ (x + y * 3)) & 255;
                int b = ((x * 17 + y * 193 + 155) ^ (y * 7)) & 255;
                px[y * w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
        return bmp;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix175HostTest.main(new String[0]);
        cases++;

        check(RustBlur.ready(), "RustBlur native library (libliquid_blur.so) must load and pass probe on TV");

        // 1. 100% Bit-exact parity check: Glass/Drift single-stage (240x135, r=8, p=2)
        final int w = MusicBackdropView.ATMO_W;
        final int h = MusicBackdropView.ATMO_H;
        Bitmap srcPattern = makeRichTestCover(w, h);
        Bitmap rustSingle = srcPattern.copy(Bitmap.Config.ARGB_8888, true);
        Bitmap javaSingle = srcPattern.copy(Bitmap.Config.ARGB_8888, true);
        try {
            check(RustBlur.tryBlurBackdrop(rustSingle, 8, 2, 0, 0),
                "RustBlur.tryBlurBackdrop(240x135, 8, 2, 0, 0) succeeded");
            MusicBackdropView.javaReferenceBlurForTest(javaSingle, 8, 2, 0, 0);

            int[] rustPx = new int[w * h];
            int[] javaPx = new int[w * h];
            rustSingle.getPixels(rustPx, 0, w, 0, 0, w, h);
            javaSingle.getPixels(javaPx, 0, w, 0, 0, w, h);
            int diffs = 0;
            for (int i = 0; i < rustPx.length; i++) {
                if (rustPx[i] != javaPx[i]) diffs++;
            }
            check(diffs == 0, "Rust NEON single-stage r=8,p=2 is 100% bit-exact with Java reference (diffs=" + diffs + ")");
        } finally {
            rustSingle.recycle();
            javaSingle.recycle();
        }

        // 2. 100% Bit-exact parity check: Vinyl fused dual-stage (240x135, r1=14,p1=2 + r2=7,p2=2)
        Bitmap rustDual = srcPattern.copy(Bitmap.Config.ARGB_8888, true);
        Bitmap javaDual = srcPattern.copy(Bitmap.Config.ARGB_8888, true);
        try {
            check(RustBlur.tryBlurBackdrop(rustDual, 14, 2, 7, 2),
                "RustBlur.tryBlurBackdrop(240x135, 14, 2, 7, 2) succeeded");
            MusicBackdropView.javaReferenceBlurForTest(javaDual, 14, 2, 7, 2);

            int[] rustPx = new int[w * h];
            int[] javaPx = new int[w * h];
            rustDual.getPixels(rustPx, 0, w, 0, 0, w, h);
            javaDual.getPixels(javaPx, 0, w, 0, 0, w, h);
            int diffs = 0;
            for (int i = 0; i < rustPx.length; i++) {
                if (rustPx[i] != javaPx[i]) diffs++;
            }
            check(diffs == 0, "Rust NEON fused dual-stage r1=14,p1=2+r2=7,p2=2 is 100% bit-exact (diffs=" + diffs + ")");
        } finally {
            rustDual.recycle();
            javaDual.recycle();
        }

        // 3. Odd width/height edge-case bit-exactness (239x133 — tests odd-row & odd-column tail lanes!)
        Bitmap oddSrc = makeRichTestCover(239, 133);
        Bitmap oddRust = oddSrc.copy(Bitmap.Config.ARGB_8888, true);
        Bitmap oddJava = oddSrc.copy(Bitmap.Config.ARGB_8888, true);
        try {
            check(RustBlur.tryBlurBackdrop(oddRust, 11, 2, 5, 1),
                "RustBlur.tryBlurBackdrop handles odd 239x133 dimensions cleanly");
            MusicBackdropView.javaReferenceBlurForTest(oddJava, 11, 2, 5, 1);
            int[] rp = new int[239 * 133], jp = new int[239 * 133];
            oddRust.getPixels(rp, 0, 239, 0, 0, 239, 133);
            oddJava.getPixels(jp, 0, 239, 0, 0, 239, 133);
            int diffs = 0;
            for (int i = 0; i < rp.length; i++) if (rp[i] != jp[i]) diffs++;
            check(diffs == 0, "odd-dimension 239x133 NEON tail handling is 100% bit-exact (diffs=" + diffs + ")");
        } finally {
            oddSrc.recycle();
            oddRust.recycle();
            oddJava.recycle();
        }

        // 4. Verify ZERO Java int[] buffer allocation (sWorkerPx == null && sWorkerTmp == null)
        //    even when running on the named "music-backdrop" worker thread!
        MusicBackdropView.trimMemory(20);
        Field pxField = MusicBackdropView.class.getDeclaredField("sWorkerPx");
        Field tmpField = MusicBackdropView.class.getDeclaredField("sWorkerTmp");
        pxField.setAccessible(true);
        tmpField.setAccessible(true);

        final Throwable[] workerErr = new Throwable[1];
        Thread workerSim = new Thread(() -> {
            try {
                AtomicInteger seq = new AtomicInteger(1);
                Bitmap g = MusicBackdropView.buildComposedOffThread(srcPattern, 1280, 720, 1, seq);
                if (g == null) throw new AssertionError("buildComposedOffThread returned null");
                g.recycle();
                Bitmap v = MusicBackdropView.buildAtmosphereComposedOffThread(srcPattern, 816, 458, 1, seq);
                if (v == null) throw new AssertionError("buildAtmosphereComposedOffThread returned null");
                v.recycle();
            } catch (Throwable t) {
                workerErr[0] = t;
            }
        }, "music-backdrop");
        workerSim.start();
        workerSim.join();
        if (workerErr[0] != null) throw new AssertionError("worker simulation failed", workerErr[0]);

        check(pxField.get(null) == null && tmpField.get(null) == null,
            "ZERO Java int[] scratch arrays allocated during Rust NEON backdrop composition!");

        // 5. Real Hardware Benchmark: Rust ARM NEON kernel vs Legacy Java boxBlur + toneMap loop
        Bitmap benchBmp = srcPattern.copy(Bitmap.Config.ARGB_8888, true);
        double rustGlassMs, rustVinylMs, legacyJavaVinylMs;
        try {
            // Warmup
            for (int i = 0; i < 3; i++) {
                RustBlur.tryBlurBackdrop(benchBmp, 8, 2, 0, 0);
                RustBlur.tryBlurBackdrop(benchBmp, 14, 2, 7, 2);
            }
            int iters = 20;
            long t0 = System.nanoTime();
            for (int i = 0; i < iters; i++) {
                RustBlur.tryBlurBackdrop(benchBmp, 8, 2, 0, 0);
            }
            rustGlassMs = ((System.nanoTime() - t0) / 1_000_000.0) / iters;

            long t1 = System.nanoTime();
            for (int i = 0; i < iters; i++) {
                RustBlur.tryBlurBackdrop(benchBmp, 14, 2, 7, 2);
            }
            rustVinylMs = ((System.nanoTime() - t1) / 1_000_000.0) / iters;

            float[] dummyHsv = new float[3];
            long t2 = System.nanoTime();
            for (int i = 0; i < 5; i++) {
                MusicBackdropView.boxBlurAndToneMapWorkerJavaForBench(benchBmp, 14, 2, 7, 2, dummyHsv);
            }
            legacyJavaVinylMs = ((System.nanoTime() - t2) / 1_000_000.0) / 5.0;

            check(rustGlassMs < 5.0, "Rust NEON Glass blur must be <5.0ms on TV, got " + rustGlassMs + "ms");
            check(rustVinylMs < 5.0, "Rust NEON fused Vinyl blur must be <5.0ms on TV, got " + rustVinylMs + "ms");
            RustBlur.trim();
        } finally {
            benchBmp.recycle();
            srcPattern.recycle();
        }

        System.out.println(String.format(Locale.US,
            "FIX175_CHECK_OK cases=%d rust_glass_ms=%.3f rust_vinyl_ms=%.3f legacy_java_vinyl_ms=%.3f speedup=%.1fx",
            cases, rustGlassMs, rustVinylMs, legacyJavaVinylMs, legacyJavaVinylMs / Math.max(0.01, rustVinylMs)));
    }
}
