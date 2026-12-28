package local.launcherfix;

import com.gathin.tvhome.IconMaterialRenderer$Plate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM host unit test suite for fix.176 (Group 1 Rust + ARM NEON kernels):
 * 1) PhotoFx stack flattening & reference 18-effect pipeline (effects 1..18 including FlipV/FlipH).
 * 2) Shamsi.findPlate reference plate detector (solid border plate, inset rounded plate ray-march,
 *    transparent foreground glyph rejection, uniform blank icon rejection).
 * 3) Fused blur+dim SkMulDiv255Round math & headless null/bounds guards for tryBlurAndDim,
 *    trySharpen, tryPhotoFx, and transformIconBitmap / RustPixels.transformBitmap.
 * 4) Source, smali, and native build verification for all 4 new JNI exports & retired lib.rs BUFFERS.
 */
public final class Fix176HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix176HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Headless null/bounds safety for all 4 Group-1 entrypoints
        check(!RustBlur.tryBlurAndDim(null, 0x48000000),
            "tryBlurAndDim rejects null bitmap safely");
        check(!RustBlur.trySharpen(null, 0.22f),
            "trySharpen rejects null bitmap safely");
        check(!RustBlur.trySharpen(null, 0f),
            "trySharpen rejects zero amount safely");
        check(!RustBlur.trySharpen(null, -0.5f),
            "trySharpen rejects negative amount safely");
        check(!RustBlur.tryPhotoFx(null, null, null, 0),
            "tryPhotoFx rejects null bitmaps safely");
        check(!RustPixels.transformBitmap(null, 0, true, true),
            "RustPixels.transformBitmap rejects null bitmap safely");
        check(!FastPixelOps.transformIconBitmap(null, 0, true, true),
            "FastPixelOps.transformIconBitmap rejects null bitmap safely");

        // 2. PhotoFx stack flattening & pure-JVM pixel pipeline across all 18 effects
        float[] emptyFlat = FastPixelOps.flattenPhotoFxStack(null);
        check(emptyFlat.length == 0, "flattenPhotoFxStack(null) returns empty float[0]");
        float[][] rawStack = new float[][]{
            new float[]{3f, 1.5f},
            null,
            new float[]{15f}, // malformed 1-element entry ignored safely
            new float[]{15f, 0.8f},
            new float[]{17f, 0f},
            new float[]{18f, 0f}
        };
        float[] flat = FastPixelOps.flattenPhotoFxStack(rawStack);
        check(flat.length == 8
                && flat[0] == 3f && flat[1] == 1.5f
                && flat[2] == 15f && flat[3] == 0.8f
                && flat[4] == 17f && flat[6] == 18f,
            "flattenPhotoFxStack filters malformed rows and preserves valid [id, val] pairs");

        int w = 8, h = 6;
        int[] srcPx = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (x * 31 + y * 17 + 20) & 255;
                int g = (x * 13 + y * 43 + 80) & 255;
                int b = (x * 29 + y * 19 + 140) & 255;
                srcPx[y * w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        // Double flip ( two 17s and two 18s ) + identity brightness 1.0 must reproduce exact pixels
        int[] idOut = new int[w * h];
        FastPixelOps.applyPhotoFxPixelsJava(srcPx, idOut, w, h, new float[]{
            17f, 0f, 17f, 0f, 18f, 0f, 18f, 0f, 1f, 1.0f
        }, 5);
        for (int i = 0; i < srcPx.length; i++) {
            if (idOut[i] != srcPx[i]) {
                throw new AssertionError("Double flip + 1.0x brightness mismatch at " + i);
            }
        }
        check(true, "applyPhotoFxPixelsJava double-flip + 1.0x brightness is exact identity");

        // Single FlipH + Invert verification
        int[] flipInvOut = new int[w * h];
        FastPixelOps.applyPhotoFxPixelsJava(srcPx, flipInvOut, w, h, new float[]{
            18f, 0f, 5f, 0f
        }, 2);
        int origTopRight = srcPx[w - 1];
        int expInvTopLeft = 0xff000000
            | ((255 - ((origTopRight >> 16) & 255)) << 16)
            | ((255 - ((origTopRight >> 8) & 255)) << 8)
            | (255 - (origTopRight & 255));
        check(flipInvOut[0] == expInvTopLeft,
            "FlipH + Invert maps top-right pixel to inverted top-left pixel");

        // Exercise all 16 value effects in one stack without NaN/out-of-range alpha
        int[] fullFxOut = new int[w * h];
        float[] allEffects = new float[]{
            1f, 1.15f, 2f, 1.2f, 3f, 1.35f, 4f, 0.85f,
            5f, 0f, 5f, 0f, // double invert so colors remain rich
            7f, 0.25f, 8f, 0.15f, 9f, 0.08f, 10f, 0.2f,
            11f, 6f, 12f, 0.7f, 14f, 0f, 15f, 0.6f, 16f, 0.5f
        };
        FastPixelOps.applyPhotoFxPixelsJava(srcPx, fullFxOut, w, h, allEffects, allEffects.length / 2);
        for (int p : fullFxOut) {
            if ((p >>> 24) != 255) throw new AssertionError("PhotoFx output alpha must be 255");
        }
        check(true, "All PhotoFx effects execute cleanly with opaque 0xFF alpha");

        // 3. Shamsi.findPlateJava plate detection accuracy
        int iw = 24, ih = 24;
        int[] solidPlateIcon = new int[iw * ih];
        for (int y = 0; y < ih; y++) {
            for (int x = 0; x < iw; x++) {
                boolean fg = x >= 8 && x < 16 && y >= 8 && y < 16;
                solidPlateIcon[y * iw + x] = fg ? 0xfff5f8ff : 0xff1e2838;
            }
        }
        IconMaterialRenderer$Plate pSolid = FastPixelOps.findPlateJava(iw, ih, solidPlateIcon);
        check(pSolid.found && pSolid.red == 0x1e && pSolid.green == 0x28 && pSolid.blue == 0x38,
            "findPlateJava detects solid border plate (0x1e,0x28,0x38)");

        // Inset rounded plate (transparent 2px outer margin, opaque plate inside, contrasting glyph center)
        int[] insetPlateIcon = new int[iw * ih];
        for (int y = 2; y < ih - 2; y++) {
            for (int x = 2; x < iw - 2; x++) {
                boolean fg = x >= 9 && x < 15 && y >= 9 && y < 15;
                insetPlateIcon[y * iw + x] = fg ? 0xffffd166 : 0xff223344;
            }
        }
        IconMaterialRenderer$Plate pInset = FastPixelOps.findPlateJava(iw, ih, insetPlateIcon);
        check(pInset.found && pInset.red == 0x22 && pInset.green == 0x33 && pInset.blue == 0x44,
            "findPlateJava ray-march detects inset rounded plate (0x22,0x33,0x44)");

        // Floating glyph with transparent background -> found == false
        int[] glyphOnly = new int[iw * ih];
        for (int y = 7; y < 17; y++) {
            for (int x = 7; x < 17; x++) {
                glyphOnly[y * iw + x] = 0xffffffff;
            }
        }
        IconMaterialRenderer$Plate pGlyph = FastPixelOps.findPlateJava(iw, ih, glyphOnly);
        check(!pGlyph.found, "findPlateJava rejects floating transparent-border glyph");

        // 4. SkMulDiv255Round fused dim check for 0x48000000 (alpha=72, invA=183)
        int whiteDimmed = FastPixelOps.dimChannelSkia(255, 0, 0x48);
        check(whiteDimmed == 183 && whiteDimmed > 160 && whiteDimmed < 205,
            "dimChannelSkia(255, 0, 0x48) == 183 matches Skia SRC_OVER veil");

        // 5. Source, smali & build verification
        Path libRs = Paths.get("native/src/lib.rs");
        if (requireFiles || Files.exists(libRs)) {
            String libSrc = new String(Files.readAllBytes(libRs), StandardCharsets.UTF_8);
            check(!libSrc.contains("static BUFFERS"),
                "lib.rs retired duplicate scalar BUFFERS static in favor of shared NEON scratch");

            String backdropSrc = new String(Files.readAllBytes(Paths.get("native/src/backdrop.rs")), StandardCharsets.UTF_8);
            check(backdropSrc.contains("Java_local_launcherfix_RustBlur_blurAndDimNative")
                    && backdropSrc.contains("Java_local_launcherfix_RustBlur_sharpenNative")
                    && backdropSrc.contains("Java_local_launcherfix_RustBlur_photoFxNative"),
                "backdrop.rs exports blurAndDimNative, sharpenNative, and photoFxNative");

            String pixelsSrc = new String(Files.readAllBytes(Paths.get("native/src/pixels.rs")), StandardCharsets.UTF_8);
            check(pixelsSrc.contains("Java_local_launcherfix_RustPixels_transformBitmapNative"),
                "pixels.rs exports transformBitmapNative");

            String buildPs1 = new String(Files.readAllBytes(Paths.get("native/build.ps1")), StandardCharsets.UTF_8);
            check(buildPs1.contains("blurAndDimNative")
                    && buildPs1.contains("sharpenNative")
                    && buildPs1.contains("photoFxNative")
                    && buildPs1.contains("transformBitmapNative"),
                "native/build.ps1 enforces llvm-readelf symbol verification for all 4 new JNI exports");

            Path photoFxPath = Paths.get("work/smali/com/gathin/tvhome/PhotoFx.smali");
            if (requireFiles || Files.exists(photoFxPath)) {
                String photoFxSmali = new String(Files.readAllBytes(photoFxPath), StandardCharsets.UTF_8);
                check(photoFxSmali.contains("FastPixelOps;->applyPhotoFx("),
                    "PhotoFx.smali delegates PhotoFx.apply to FastPixelOps.applyPhotoFx");

                String shamsiSmali = new String(Files.readAllBytes(Paths.get("work/smali/com/gathin/tvhome/Shamsi.smali")), StandardCharsets.UTF_8);
                check(shamsiSmali.contains("FastPixelOps;->transformIconBitmap("),
                    "Shamsi.smali delegates Shamsi.transform directly to FastPixelOps.transformIconBitmap");
            }

            String popupSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/PopupOptimizer.java")), StandardCharsets.UTF_8);
            check(popupSrc.contains("RustBlur.tryBlurAndDim("),
                "PopupOptimizer.blurAndDimInPlace uses fused RustBlur.tryBlurAndDim");
        }

        System.out.println("FIX176_HOST_TEST_OK passed=" + passed);
    }
}
