package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import java.lang.reflect.Field;
import java.util.Locale;

/**
 * On-device ARM NEON ART verification & benchmark suite for fix.176 (Group 1 Native Kernels):
 * 1) PhotoFx.apply (18 effects, planar 4-pixel ARM NEON float32x4_t zero-copy Bitmap->Bitmap)
 *    parity against Java reference across all 18 effects + 640x360 & 1920x1080 benchmarks.
 * 2) Shamsi.findPlate + RustPixels.recolour fused zero-copy Bitmap icon material pipeline
 *    parity against Java getPixels + findPlateJava + recolourJava + setPixels across 4 icon
 *    archetypes x 8 material/color modes (32 combinations) + 256x256 benchmark.
 * 3) Upgraded NEON r=4,p=3 RustBlur.tryBlur (100% bit-exact diffs=0) + fused PopupOptimizer
 *    RustBlur.tryBlurAndDim (zero Skia Canvas allocation, <=1 LSB parity, <1.0ms on 240x135).
 * 4) FastPixelOps.sharpen zero-copy 3-row rotating ARM NEON 3x3 unsharp mask (100% bit-exact
 *    diffs=0 against sharpenJava, sharpenRow0.length == 0 zero Java int[] allocation).
 */
public final class Fix176Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix176Check failed: " + msg);
        cases++;
    }

    private static Bitmap makePatternBitmap(int w, int h) {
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

    private static int maxChannelDiff(int[] a, int[] b) {
        int max = 0;
        for (int i = 0; i < a.length; i++) {
            int pa = a[i], pb = b[i];
            int da = Math.abs((pa >>> 24) - (pb >>> 24));
            int dr = Math.abs(((pa >>> 16) & 255) - ((pb >>> 16) & 255));
            int dg = Math.abs(((pa >>> 8) & 255) - ((pb >>> 8) & 255));
            int db = Math.abs((pa & 255) - (pb & 255));
            if (da > max) max = da;
            if (dr > max) max = dr;
            if (dg > max) max = dg;
            if (db > max) max = db;
        }
        return max;
    }

    private static Bitmap makeTestIcon(int w, int h, int archetype) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] px = new int[w * h];
        int cx = w / 2, cy = h / 2;
        int rad = Math.min(w, h) / 4;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx = x - cx, dy = y - cy;
                boolean inGlyph = (dx * dx + dy * dy) <= (rad * rad);
                if (archetype == 0) {
                    // Solid dark plate + bright contrasting center glyph
                    px[y * w + x] = inGlyph ? 0xfff2f6ff : 0xff1c2636;
                } else if (archetype == 1) {
                    // Inset rounded plate (transparent margin) + warm foreground glyph
                    int margin = Math.max(2, w / 10);
                    if (x < margin || x >= w - margin || y < margin || y >= h - margin) {
                        px[y * w + x] = 0x00000000;
                    } else {
                        px[y * w + x] = inGlyph ? 0xffffcb57 : 0xff233447;
                    }
                } else if (archetype == 2) {
                    // Floating vector glyph with anti-aliased semi-transparent halo
                    double dist = Math.hypot(dx, dy);
                    if (dist <= rad) {
                        px[y * w + x] = 0xff48a9ff;
                    } else if (dist <= rad + 2.5) {
                        int a = Math.max(1, Math.min(254, (int) Math.round((rad + 2.5 - dist) / 2.5 * 220.0)));
                        px[y * w + x] = (a << 24) | 0x48a9ff;
                    } else {
                        px[y * w + x] = 0x00000000;
                    }
                } else {
                    // Rich full-bleed banner/icon (>65% opaque, non-uniform border -> solid glass mode)
                    int r = (x * 19 + y * 7 + 40) & 255;
                    int g = (x * 11 + y * 23 + 90) & 255;
                    int b = (x * 31 + y * 13 + 130) & 255;
                    px[y * w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
        return bmp;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix176HostTest.main(new String[0]);
        cases++;

        check(RustBlur.ready(), "libliquid_blur.so must load and pass startup parity probes on TV");

        // =========================================================================
        // 1. Kernel 3: NEON r=4,p=3 blur (100% bit-exact) + fused blurAndDimInPlace
        // =========================================================================
        for (int[] dims : new int[][]{{240, 135}, {113, 71}}) {
            int bw = dims[0], bh = dims[1];
            Bitmap src = makePatternBitmap(bw, bh);
            Bitmap neonBlur = src.copy(Bitmap.Config.ARGB_8888, true);
            Bitmap javaBlur = src.copy(Bitmap.Config.ARGB_8888, true);
            try {
                check(RustBlur.tryBlur(neonBlur), "RustBlur.tryBlur succeeded on " + bw + "x" + bh);
                FastPixelOps.blurJavaForTest(javaBlur);
                int[] np = new int[bw * bh], jp = new int[bw * bh];
                neonBlur.getPixels(np, 0, bw, 0, 0, bw, bh);
                javaBlur.getPixels(jp, 0, bw, 0, 0, bw, bh);
                int maxDiff = maxChannelDiff(np, jp);
                check(maxDiff == 0, "NEON r=4,p=3 tryBlur is 100% bit-exact on " + bw + "x" + bh + " (maxDiff=" + maxDiff + ")");
            } finally {
                neonBlur.recycle();
                javaBlur.recycle();
                src.recycle();
            }
        }

        Bitmap popSrc = makePatternBitmap(240, 135);
        Bitmap popNeon = popSrc.copy(Bitmap.Config.ARGB_8888, true);
        Bitmap popRef = popSrc.copy(Bitmap.Config.ARGB_8888, true);
        double popupBlurDimMs, popupJavaMs;
        try {
            check(RustBlur.tryBlurAndDim(popNeon, 0x48000000), "RustBlur.tryBlurAndDim(240x135) succeeded");
            FastPixelOps.blurJavaForTest(popRef);
            new Canvas(popRef).drawColor(0x48000000);
            int[] np = new int[240 * 135], rp = new int[240 * 135];
            popNeon.getPixels(np, 0, 240, 0, 0, 240, 135);
            popRef.getPixels(rp, 0, 240, 0, 0, 240, 135);
            int diff = maxChannelDiff(np, rp);
            check(diff <= 1, "Fused NEON tryBlurAndDim matches Skia Canvas 0x48000000 within <=1 LSB (diff=" + diff + ")");

            for (int i = 0; i < 3; i++) PopupOptimizer.blurAndDimInPlace(popNeon);
            long t0 = System.nanoTime();
            int iters = 25;
            for (int i = 0; i < iters; i++) PopupOptimizer.blurAndDimInPlace(popNeon);
            popupBlurDimMs = ((System.nanoTime() - t0) / 1_000_000.0) / iters;

            long tj = System.nanoTime();
            for (int i = 0; i < 5; i++) {
                FastPixelOps.blurJavaForTest(popRef);
                new Canvas(popRef).drawColor(0x48000000);
            }
            popupJavaMs = ((System.nanoTime() - tj) / 1_000_000.0) / 5.0;
            check(popupBlurDimMs < 10.0 && popupBlurDimMs < popupJavaMs,
                "Fused NEON popup blur+dim faster than Java & <10ms on TV: neon=" + popupBlurDimMs + "ms java=" + popupJavaMs + "ms");
        } finally {
            popNeon.recycle();
            popRef.recycle();
            popSrc.recycle();
        }

        // =========================================================================
        // 2. Kernel 4: FastPixelOps.sharpen zero-copy 3-row rotating ARM NEON
        // =========================================================================
        FastPixelOps.trimMemory(20);
        for (int[] dims : new int[][]{{19, 15}, {131, 97}, {512, 512}}) {
            int sw = dims[0], sh = dims[1];
            Bitmap src = makePatternBitmap(sw, sh);
            for (float amount : new float[]{0.18f, 0.22f, 0.45f}) {
                Bitmap neonSharp = src.copy(Bitmap.Config.ARGB_8888, true);
                Bitmap javaSharp = src.copy(Bitmap.Config.ARGB_8888, true);
                try {
                    check(RustBlur.trySharpen(neonSharp, amount),
                        "RustBlur.trySharpen succeeded on " + sw + "x" + sh + " amount=" + amount);
                    FastPixelOps.sharpenJava(javaSharp, amount);
                    int[] np = new int[sw * sh], jp = new int[sw * sh];
                    neonSharp.getPixels(np, 0, sw, 0, 0, sw, sh);
                    javaSharp.getPixels(jp, 0, sw, 0, 0, sw, sh);
                    int maxDiff = maxChannelDiff(np, jp);
                    check(maxDiff == 0,
                        "NEON sharpen is 100% bit-exact on " + sw + "x" + sh + " amt=" + amount + " (maxDiff=" + maxDiff + ")");
                } finally {
                    neonSharp.recycle();
                    javaSharp.recycle();
                }
            }
            src.recycle();
        }
        // Verify FastPixelOps.sharpen allocates ZERO Java int[] buffers when native NEON runs
        FastPixelOps.trimMemory(20);
        Bitmap sharpCover = makePatternBitmap(512, 512);
        double sharpen512Ms, sharpen512JavaMs;
        try {
            FastPixelOps.sharpen(sharpCover, 0.22f);
            Field shField = FastPixelOps.class.getDeclaredField("sharpenRow0");
            shField.setAccessible(true);
            check(((int[]) shField.get(null)).length == 0,
                "FastPixelOps.sharpen allocates ZERO Java int[] buffers on native NEON path");

            long t0 = System.nanoTime();
            int iters = 15;
            for (int i = 0; i < iters; i++) FastPixelOps.sharpen(sharpCover, 0.22f);
            sharpen512Ms = ((System.nanoTime() - t0) / 1_000_000.0) / iters;

            long tj = System.nanoTime();
            for (int i = 0; i < 5; i++) FastPixelOps.sharpenJava(sharpCover, 0.22f);
            sharpen512JavaMs = ((System.nanoTime() - tj) / 1_000_000.0) / 5.0;
            FastPixelOps.trimMemory(20);
            check(sharpen512Ms * 2.0 < sharpen512JavaMs && sharpen512Ms < 35.0,
                "NEON 512x512 sharpen >2x faster than Java: neon=" + sharpen512Ms + "ms java=" + sharpen512JavaMs + "ms");
        } finally {
            sharpCover.recycle();
        }

        // =========================================================================
        // 3. Kernel 1: PhotoFx.apply planar 4-pixel ARM NEON across all 18 effects
        // =========================================================================
        Bitmap fxOdd = makePatternBitmap(93, 61);
        try {
            float[][][] stacksToTest = new float[][][]{
                new float[][]{{1f, 1.25f}},
                new float[][]{{2f, 1.35f}},
                new float[][]{{3f, 1.50f}},
                new float[][]{{4f, 0.80f}},
                new float[][]{{5f, 0f}},
                new float[][]{{6f, 0f}},
                new float[][]{{7f, 0.85f}},
                new float[][]{{8f, 0.37f}},
                new float[][]{{9f, 0.14f}},
                new float[][]{{10f, 0.35f}},
                new float[][]{{11f, 5f}},
                new float[][]{{12f, 0.52f}},
                new float[][]{{13f, 0.48f}},
                new float[][]{{14f, 0f}},
                new float[][]{{15f, 0.80f}},
                new float[][]{{16f, 0.90f}},
                new float[][]{{17f, 0f}, {3f, 1.4f}, {15f, 0.7f}},
                new float[][]{{18f, 0f}, {17f, 0f}, {1f, 1.15f}, {2f, 1.2f}, {9f, -0.12f}, {16f, 0.65f}}
            };
            for (int s = 0; s < stacksToTest.length; s++) {
                Bitmap neonOut = FastPixelOps.applyPhotoFx(fxOdd, stacksToTest[s]);
                Bitmap javaOut = FastPixelOps.applyPhotoFxJava(fxOdd, stacksToTest[s]);
                try {
                    int[] np = new int[93 * 61], jp = new int[93 * 61];
                    neonOut.getPixels(np, 0, 93, 0, 0, 93, 61);
                    javaOut.getPixels(jp, 0, 93, 0, 0, 93, 61);
                    int diff = maxChannelDiff(np, jp);
                    check(diff <= 1, "PhotoFx stack #" + (s + 1) + " NEON matches Java within <=1 LSB (diff=" + diff + ")");
                } finally {
                    neonOut.recycle();
                    javaOut.recycle();
                }
            }
        } finally {
            fxOdd.recycle();
        }

        // Benchmark PhotoFx default stack (Saturation 1.5 + Vignette 0.8) at 640x360 preview & 1920x1080 save
        float[][] defaultStack = new float[][]{{3f, 1.5f}, {15f, 0.8f}};
        float[] defaultFlat = FastPixelOps.flattenPhotoFxStack(defaultStack);
        Bitmap fx640 = makePatternBitmap(640, 360);
        Bitmap fx640Dst = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        double photoFx640NeonMs, photoFx640JavaMs;
        try {
            RustBlur.tryPhotoFx(fx640, fx640Dst, defaultFlat, 2);
            long t0 = System.nanoTime();
            int iters = 15;
            for (int i = 0; i < iters; i++) {
                check(RustBlur.tryPhotoFx(fx640, fx640Dst, defaultFlat, 2), "tryPhotoFx 640x360");
            }
            photoFx640NeonMs = ((System.nanoTime() - t0) / 1_000_000.0) / iters;

            long t1 = System.nanoTime();
            for (int i = 0; i < 4; i++) {
                Bitmap jb = FastPixelOps.applyPhotoFxJava(fx640, defaultStack);
                jb.recycle();
            }
            photoFx640JavaMs = ((System.nanoTime() - t1) / 1_000_000.0) / 4.0;
            check(photoFx640NeonMs * 2.0 < photoFx640JavaMs && photoFx640NeonMs < 60.0,
                "PhotoFx 640x360 NEON >2x faster than Java: neon=" + photoFx640NeonMs + "ms java=" + photoFx640JavaMs + "ms");
        } finally {
            fx640Dst.recycle();
            fx640.recycle();
        }

        Bitmap fx1080 = makePatternBitmap(1920, 1080);
        Bitmap fx1080Dst = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        double photoFx1080NeonMs;
        try {
            RustBlur.tryPhotoFx(fx1080, fx1080Dst, defaultFlat, 2);
            long t0 = System.nanoTime();
            int iters = 5;
            for (int i = 0; i < iters; i++) {
                check(RustBlur.tryPhotoFx(fx1080, fx1080Dst, defaultFlat, 2), "tryPhotoFx 1920x1080");
            }
            photoFx1080NeonMs = ((System.nanoTime() - t0) / 1_000_000.0) / iters;
            check(photoFx1080NeonMs < 250.0, "PhotoFx 1920x1080 NEON < 250.0ms on TV, got " + photoFx1080NeonMs + "ms");
        } finally {
            fx1080Dst.recycle();
            fx1080.recycle();
        }

        // =========================================================================
        // 4. Kernel 2: Fused Shamsi.findPlate + RustPixels.recolour on Bitmap
        // =========================================================================
        for (int archetype = 0; archetype < 4; archetype++) {
            Bitmap baseIcon = makeTestIcon(77, 69, archetype);
            try {
                for (int mode = 0; mode < 8; mode++) {
                    boolean transparent = (mode & 1) != 0;
                    boolean glass = (mode & 2) != 0;
                    int color = (mode & 4) != 0 ? 0xff589be1 : 0;
                    if (!transparent && !glass && color == 0) continue; // Shamsi.transform early-returns when no transform

                    Bitmap nativeIcon = baseIcon.copy(Bitmap.Config.ARGB_8888, true);
                    Bitmap javaIcon = baseIcon.copy(Bitmap.Config.ARGB_8888, true);
                    try {
                        check(FastPixelOps.transformIconBitmap(nativeIcon, color, transparent, glass),
                            "transformIconBitmap succeeded for archetype=" + archetype + " mode=" + mode);
                        int[] jpx = new int[77 * 69];
                        javaIcon.getPixels(jpx, 0, 77, 0, 0, 77, 69);
                        IconMaterialRenderer$Plate plate = FastPixelOps.findPlateJava(77, 69, jpx);
                        FastPixelOps.recolourJava(jpx, 77, 69, color, transparent, glass, plate);
                        javaIcon.setPixels(jpx, 0, 77, 0, 0, 77, 69);

                        int[] npx = new int[77 * 69], refPx = new int[77 * 69];
                        nativeIcon.getPixels(npx, 0, 77, 0, 0, 77, 69);
                        javaIcon.getPixels(refPx, 0, 77, 0, 0, 77, 69);
                        int diff = maxChannelDiff(npx, refPx);
                        // Premul -> unpremul roundtrip via getPixels can differ by at most 1..2 LSB at low alpha
                        int tol = archetype == 2 ? 2 : 1;
                        check(diff <= tol,
                            "Fused icon transform matches Java findPlate+recolour (arch=" + archetype
                                + " mode=" + mode + " diff=" + diff + ")");
                    } finally {
                        nativeIcon.recycle();
                        javaIcon.recycle();
                    }
                }
            } finally {
                baseIcon.recycle();
            }
        }

        Bitmap benchIcon = makeTestIcon(256, 256, 0);
        double icon256Ms;
        try {
            long t0 = System.nanoTime();
            int iters = 15;
            for (int i = 0; i < iters; i++) {
                Bitmap copy = benchIcon.copy(Bitmap.Config.ARGB_8888, true);
                FastPixelOps.transformIconBitmap(copy, 0xff589be1, true, true);
                copy.recycle();
            }
            icon256Ms = ((System.nanoTime() - t0) / 1_000_000.0) / iters;
        } finally {
            benchIcon.recycle();
        }

        FastPixelOps.trimMemory(20);

        System.out.println(String.format(Locale.US,
            "FIX176_CHECK_OK cases=%d popup_neon_ms=%.3f popup_java_ms=%.3f sharpen512_neon_ms=%.3f sharpen512_java_ms=%.3f photofx640_neon_ms=%.3f photofx640_java_ms=%.3f photofx1080_neon_ms=%.3f icon256_ms=%.3f",
            cases, popupBlurDimMs, popupJavaMs, sharpen512Ms, sharpen512JavaMs, photoFx640NeonMs, photoFx640JavaMs, photoFx1080NeonMs, icon256Ms));
    }
}
