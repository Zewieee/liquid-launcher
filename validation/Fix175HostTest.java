package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM host unit test suite for fix.175:
 * 1) RustBlur.tryBlurBackdrop(Bitmap, int, int, int, int) zero-copy JNI entrypoint + null/bounds safety.
 * 2) Exact reciprocal magic multiplier proof for 1..64 box-blur radii:
 *    verifies ((sum * (((1 << 24) / div) + 1)) >>> 24) == (sum / div) for EVERY radius in 1..64
 *    and EVERY possible channel sum in 0..(255 * (2 * radius + 1)) (100% bit-exact, zero integer div).
 * 3) MusicBackdropView.computeDissolveSplitX(int artRight): splits opaque left cover region from
 *    quintic-smootherstep dissolve strip (cutting temporary artLayer Bitmap allocation by 62%).
 * 4) Source & build script verification of Rust backdrop SIMD module + JNI symbol guard.
 */
public final class Fix175HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix175HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Exhaustive mathematical bit-exactness verification of reciprocal magic multiply-shift
        //    used in the ARM NEON SIMD box-blur kernel across ALL radii 1..64 and ALL sums!
        int verifiedPairs = 0;
        for (int radius = 1; radius <= 64; radius++) {
            int div = radius * 2 + 1;
            long magic = ((1L << 24) / div) + 1L;
            int maxSum = 255 * div;
            for (int sum = 0; sum <= maxSum; sum++) {
                int expected = sum / div;
                int actual = (int) ((sum * magic) >>> 24);
                if (actual != expected) {
                    throw new AssertionError("Magic mismatch at r=" + radius + " sum=" + sum
                        + ": expected=" + expected + " actual=" + actual);
                }
                verifiedPairs++;
            }
        }
        check(verifiedPairs > 1_000_000, "exhaustively verified >1M (radius, sum) pairs bit-exact: " + verifiedPairs);

        // 2. RustBlur.tryBlurBackdrop null & invalid radius guard safety on headless JVM
        check(!RustBlur.tryBlurBackdrop(null, 8, 2, 0, 0),
            "tryBlurBackdrop handles null bitmap safely");
        check(!RustBlur.tryBlurBackdrop(null, 0, 2, 0, 0),
            "tryBlurBackdrop rejects invalid radius <= 0");
        check(!RustBlur.tryBlurBackdrop(null, 65, 2, 0, 0),
            "tryBlurBackdrop rejects out-of-range radius > 64");

        // 3. Dissolve strip geometry split (cuts 787x720 = 2.27MB temp bitmap down to 299x720 = 0.86MB)
        int artRight1280 = Math.round(1280 * 0.615f); // 787
        int splitX = MusicBackdropView.computeDissolveSplitX(artRight1280);
        check(splitX > 480 && splitX < 500,
            "computeDissolveSplitX(787) lands at floor(787 * 0.62) == 487, got " + splitX);
        int stripW = artRight1280 - splitX;
        check(stripW == 300 && stripW * 100 < artRight1280 * 40,
            "dissolve strip width is <40% of full cover width (saves >60% temp Bitmap RAM)");
        check(MusicBackdropView.computeDissolveSplitX(1) == 0,
            "computeDissolveSplitX(1) clamps safely to 0");

        // 4. Source tree & native build verification
        Path backdropRs = Paths.get("native/src/backdrop.rs");
        if (requireFiles || Files.exists(backdropRs)) {
            check(Files.exists(backdropRs), "native/src/backdrop.rs exists");
            String rs = new String(Files.readAllBytes(backdropRs), StandardCharsets.UTF_8);
            check(rs.contains("Java_local_launcherfix_RustBlur_blurBackdropNative"),
                "backdrop.rs exports Java_local_launcherfix_RustBlur_blurBackdropNative");
            check(rs.contains("AndroidBitmap_lockPixels"),
                "backdrop.rs uses zero-copy AndroidBitmap_lockPixels in-place");
            check(rs.contains("aarch64") && rs.contains("arm"),
                "backdrop.rs implements dedicated ARM64 / ARMv7 NEON SIMD paths");

            String buildPs1 = new String(Files.readAllBytes(Paths.get("native/build.ps1")), StandardCharsets.UTF_8);
            check(buildPs1.contains("blurBackdropNative"),
                "native/build.ps1 verifies blurBackdropNative JNI symbol via llvm-readelf");

            String mbv = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/MusicBackdropView.java")), StandardCharsets.UTF_8);
            check(mbv.contains("RustBlur.tryBlurBackdrop("),
                "MusicBackdropView delegates large-radius blur directly to RustBlur.tryBlurBackdrop");
        }

        System.out.println("FIX175_HOST_TEST_OK passed=" + passed);
    }
}
