package local.launcherfix;

import android.graphics.Bitmap;
import android.util.Log;

/** Optional native ARM NEON kernels; all unsupported formats keep the original Java implementation. */
final class RustBlur {
    private static final String TAG = "LiquidRustBlur";
    private static volatile int state; // 0 not loaded, 1 ready, 2 disabled

    private RustBlur() {}

    static synchronized boolean ready() {
        if (state == 0) {
            state = 2;
            try {
                System.loadLibrary("liquid_blur");
                if (probeNative() && bitmapProbe()) state = 1;
                if (state != 1) Log.w(TAG, "Rust parity guard failed; using Java");
            } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
                Log.w(TAG, "Rust blur unavailable; using Java", unavailable);
            }
        }
        return state == 1;
    }

    private static boolean isValidMutableSrgb(Bitmap bitmap) {
        if (bitmap == null) return false;
        try {
            return !bitmap.isRecycled()
                && bitmap.getConfig() == Bitmap.Config.ARGB_8888
                && bitmap.isMutable()
                && bitmap.getColorSpace() != null
                && bitmap.getColorSpace().isSrgb();
        } catch (RuntimeException stubOrRecycled) {
            return false;
        }
    }

    private static boolean isValidReadableSrgb(Bitmap bitmap) {
        if (bitmap == null) return false;
        try {
            return !bitmap.isRecycled()
                && bitmap.getConfig() == Bitmap.Config.ARGB_8888
                && (bitmap.getColorSpace() == null || bitmap.getColorSpace().isSrgb());
        } catch (RuntimeException stubOrRecycled) {
            return false;
        }
    }

    private static boolean bitmapProbe() {
        Bitmap bitmap = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888);
        try {
            int[] pixels = new int[35];
            for (int i = 0; i < pixels.length; i++) {
                int r = ((i * 3) * 73 + 19) & 255;
                int g = ((i * 3 + 1) * 73 + 19) & 255;
                int b = ((i * 3 + 2) * 73 + 19) & 255;
                pixels[i] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
            bitmap.setPixels(pixels, 0, 7, 0, 0, 7, 5);
            Bitmap backdropProbe = bitmap.copy(Bitmap.Config.ARGB_8888, true);
            Bitmap sharpProbe = bitmap.copy(Bitmap.Config.ARGB_8888, true);
            Bitmap fxDstProbe = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888);
            try {
                if (sharpProbe == null || !sharpenNative(sharpProbe, 0.22f)) return false;
                if (!photoFxNative(bitmap, fxDstProbe, new float[]{1f, 1.0f}, 1)) return false;
                int[] fxPx = new int[35];
                fxDstProbe.getPixels(fxPx, 0, 7, 0, 0, 7, 5);
                for (int i = 0; i < pixels.length; i++) {
                    if (fxPx[i] != pixels[i]) return false;
                }
                if (!blurNative(bitmap)) return false;
                if (backdropProbe == null || !blurBackdropNative(backdropProbe, 4, 3, 0, 0)) return false;
                int[] bdPixels = new int[35];
                backdropProbe.getPixels(bdPixels, 0, 7, 0, 0, 7, 5);
                bitmap.getPixels(pixels, 0, 7, 0, 0, 7, 5);
                for (int i = 0; i < pixels.length; i++) {
                    if (pixels[i] != bdPixels[i]) return false;
                }
                if (!blurAndDimNative(backdropProbe, 0x48000000)) return false;
                if (!blurAlphaNative(backdropProbe, 2, 2)) return false;
            } finally {
                if (backdropProbe != null) backdropProbe.recycle();
                if (sharpProbe != null) sharpProbe.recycle();
                fxDstProbe.recycle();
            }
            int hash = 0x811c9dc5;
            for (int pixel : pixels) {
                if ((pixel >>> 24) != 255) return false;
                hash = (hash ^ ((pixel >>> 16) & 255)) * 16777619;
                hash = (hash ^ ((pixel >>> 8) & 255)) * 16777619;
                hash = (hash ^ (pixel & 255)) * 16777619;
            }
            return hash == 0xd322b20f;
        } finally {
            bitmap.recycle();
        }
    }

    static boolean tryBlur(Bitmap bitmap) {
        if (!isValidMutableSrgb(bitmap) || !ready()) return false;
        try {
            return blurNative(bitmap);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust blur disabled; using Java", unavailable);
            return false;
        }
    }

    static boolean tryBlurAndDim(Bitmap bitmap, int dimArgb) {
        if (!isValidMutableSrgb(bitmap) || !ready()) return false;
        try {
            return blurAndDimNative(bitmap, dimArgb);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust blurAndDim disabled; using Java", unavailable);
            return false;
        }
    }

    static boolean tryBlurBackdrop(Bitmap bitmap, int r1, int p1, int r2, int p2) {
        if (bitmap == null || r1 < 1 || r1 > 64 || p1 < 1 || p1 > 6) return false;
        if ((r2 != 0 || p2 != 0) && (r2 < 1 || r2 > 64 || p2 < 1 || p2 > 6)) return false;
        if (!isValidMutableSrgb(bitmap) || !ready()) return false;
        try {
            return blurBackdropNative(bitmap, r1, p1, r2, p2);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust backdrop blur disabled; using Java", unavailable);
            return false;
        }
    }

    /** Premultiplied-alpha 4-channel ARM NEON box blur for Depth-of-Field translucent lyric strips. */
    static boolean tryBlurAlpha(Bitmap bitmap, int radius, int passes) {
        if (bitmap == null || radius < 1 || radius > 64 || passes < 1 || passes > 6) return false;
        if (!isValidMutableSrgb(bitmap)) return false;
        try {
            if (!bitmap.isPremultiplied() || bitmap.getWidth() < 3 || bitmap.getHeight() < 3 || !ready()) {
                return false;
            }
            return blurAlphaNative(bitmap, radius, passes);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust alpha blur disabled; using Java", unavailable);
            return false;
        }
    }

    static boolean trySharpen(Bitmap bitmap, float amount) {
        if (bitmap == null || !(amount > 0f) || Float.isInfinite(amount)) return false;
        if (!isValidMutableSrgb(bitmap) || !ready()) return false;
        try {
            if (bitmap.getWidth() < 3 || bitmap.getHeight() < 3) return false;
            return sharpenNative(bitmap, amount);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust sharpen disabled; using Java", unavailable);
            return false;
        }
    }

    static boolean tryPhotoFx(Bitmap src, Bitmap dst, float[] flatStack, int effectCount) {
        if (src == null || dst == null || src == dst || effectCount < 0 || effectCount > 128) return false;
        if (effectCount > 0 && (flatStack == null || flatStack.length < effectCount * 2)) return false;
        if (!isValidReadableSrgb(src) || !isValidMutableSrgb(dst) || !ready()) return false;
        try {
            if (src.getWidth() != dst.getWidth() || src.getHeight() != dst.getHeight()) return false;
            return photoFxNative(src, dst, flatStack, effectCount);
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
            Log.w(TAG, "Rust PhotoFx disabled; using Java", unavailable);
            return false;
        }
    }

    static void trim() {
        if (state != 1) return;
        try {
            trimNative();
        } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
            state = 2;
        }
    }

    private static native boolean probeNative();
    private static native boolean blurNative(Bitmap bitmap);
    private static native boolean blurAndDimNative(Bitmap bitmap, int dimArgb);
    private static native boolean blurBackdropNative(Bitmap bitmap, int r1, int p1, int r2, int p2);
    private static native boolean blurAlphaNative(Bitmap bitmap, int radius, int passes);
    private static native boolean sharpenNative(Bitmap bitmap, float amount);
    private static native boolean photoFxNative(Bitmap src, Bitmap dst, float[] flatStack, int effectCount);
    private static native void trimNative();
}
