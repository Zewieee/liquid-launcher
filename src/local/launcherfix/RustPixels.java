package local.launcherfix;

import android.graphics.Bitmap;
import android.util.Log;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import java.util.Arrays;

/** Independent parity guard keeps unsupported icon recolouring on its Java implementation. */
final class RustPixels {
    private static int iconState;
    private static int bitmapIconState;
    private static boolean iconLogged;
    private static final int MAX_PIXELS = 4194304;

    private RustPixels() {}

    static synchronized boolean recolour(int[] pixels, int w, int h, int color,
            boolean transparent, boolean glass, IconMaterialRenderer$Plate plate) {
        if (pixels == null || plate == null || !size(w, h, pixels.length)
                || plate.red < 0 || plate.red > 255 || plate.green < 0 || plate.green > 255
                || plate.blue < 0 || plate.blue > 255) return false;
        try {
            if (iconState == 0) {
                iconState = 2;
                if (RustBlur.ready() && probeIcon()) iconState = 1;
                if (iconState != 1) Log.w("LiquidRustPixels", "Icon parity unavailable; using Java");
            }
            boolean success = iconState == 1 && recolourNative(pixels, w, h, color, transparent, glass,
                plate.found, plate.red, plate.green, plate.blue);
            if (success && !iconLogged) {
                iconLogged = true;
                Log.i("LiquidRustPixels", "Icon backend=Rust; first image processed");
            }
            return success;
        } catch (LinkageError | RuntimeException | OutOfMemoryError error) {
            iconState = 2;
            Log.w("LiquidRustPixels", "Icon using Java", error);
            return false;
        }
    }

    static synchronized boolean transformBitmap(Bitmap bitmap, int color, boolean transparent, boolean glass) {
        if (bitmap == null) return false;
        boolean premultiplied;
        try {
            if (bitmap.isRecycled() || !bitmap.isMutable() || bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
                return false;
            }
            if (bitmap.getColorSpace() != null && !bitmap.getColorSpace().isSrgb()) {
                return false;
            }
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            if (w <= 0 || h <= 0 || (long) w * h > MAX_PIXELS) return false;
            premultiplied = bitmap.isPremultiplied();
        } catch (RuntimeException stubOrRecycled) {
            return false;
        }
        try {
            if (bitmapIconState == 0) {
                bitmapIconState = 2;
                if (RustBlur.ready() && probeIcon() && probeBitmap()) bitmapIconState = 1;
                if (bitmapIconState != 1) {
                    Log.w("LiquidRustPixels", "Fused Bitmap icon parity unavailable; using Java");
                }
            }
            if (bitmapIconState != 1) return false;
            boolean success = transformBitmapNative(bitmap, color, transparent, glass, premultiplied);
            if (success && !iconLogged) {
                iconLogged = true;
                Log.i("LiquidRustPixels", "Icon backend=Rust fused Bitmap; first image processed");
            }
            return success;
        } catch (LinkageError | RuntimeException | OutOfMemoryError error) {
            bitmapIconState = 2;
            Log.w("LiquidRustPixels", "Fused Bitmap icon using Java", error);
            return false;
        }
    }

    private static boolean size(int w, int h, int length) {
        return w > 0 && h > 0 && (long) w * h <= MAX_PIXELS && (long) w * h <= length;
    }

    private static int[] pattern(int count) {
        int[] data = new int[count];
        for (int i = 0; i < count; i++) data[i] = (i * 1103515245 + 12345);
        return data;
    }

    private static boolean probeIcon() {
        for (int mode = 0; mode < 32; mode++) {
            int w = 13, h = 9;
            int[] java = pattern(w * h);
            if ((mode & 16) != 0) for (int i = 0; i < java.length; i++) java[i] |= 0xff000000;
            java[0] = 0;
            int[] rust = java.clone();
            IconMaterialRenderer$Plate p = new IconMaterialRenderer$Plate((mode & 4) != 0, 70, 120, 180);
            int color = (mode & 8) != 0 ? 0xff589be1 : 0;
            FastPixelOps.recolourJava(java, w, h, color, (mode & 1) != 0, (mode & 2) != 0, p);
            if (!recolourNative(rust, w, h, color, (mode & 1) != 0, (mode & 2) != 0, p.found, p.red, p.green, p.blue)
                    || !Arrays.equals(java, rust)) return false;
        }
        return true;
    }

    private static boolean probeBitmap() {
        final int w = 16, h = 16;
        Bitmap refBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Bitmap natBmp = null;
        try {
            int[] init = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    boolean fg = x >= 5 && x < 11 && y >= 5 && y < 11;
                    init[y * w + x] = fg ? 0xfff0f5ff : 0xff203040;
                }
            }
            refBmp.setPixels(init, 0, w, 0, 0, w, h);
            natBmp = refBmp.copy(Bitmap.Config.ARGB_8888, true);
            if (natBmp == null) return false;
            if (!transformBitmapNative(natBmp, 0xff589be1, true, true, natBmp.isPremultiplied())) {
                return false;
            }
            int[] jpx = new int[w * h];
            refBmp.getPixels(jpx, 0, w, 0, 0, w, h);
            IconMaterialRenderer$Plate plate = FastPixelOps.findPlateJava(w, h, jpx);
            if (!plate.found) return false;
            FastPixelOps.recolourJava(jpx, w, h, 0xff589be1, true, true, plate);
            refBmp.setPixels(jpx, 0, w, 0, 0, w, h);

            int[] npx = new int[w * h];
            natBmp.getPixels(npx, 0, w, 0, 0, w, h);
            refBmp.getPixels(jpx, 0, w, 0, 0, w, h);
            for (int i = 0; i < npx.length; i++) {
                int a = npx[i], b = jpx[i];
                if (Math.abs((a >>> 24) - (b >>> 24)) > 1
                        || Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255)) > 1
                        || Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255)) > 1
                        || Math.abs((a & 255) - (b & 255)) > 1) {
                    return false;
                }
            }
            return true;
        } finally {
            refBmp.recycle();
            if (natBmp != null) natBmp.recycle();
        }
    }

    private static native boolean recolourNative(int[] pixels, int w, int h, int color,
        boolean transparent, boolean glass, boolean found, int red, int green, int blue);

    private static native boolean transformBitmapNative(Bitmap bitmap, int color,
        boolean transparent, boolean glass, boolean premultiplied);
}
