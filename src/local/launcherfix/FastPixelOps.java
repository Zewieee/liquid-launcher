package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import com.gathin.tvhome.LiquidLensKernel$Geometry;
import com.gathin.tvhome.Shamsi;
import java.util.Arrays;

/** Bit-exact CPU pixel, blur, lens, and icon material fast paths with reusable buffers. */
public final class FastPixelOps {
    private static final Object SHARPEN_LOCK = new Object();
    private static final Object BLUR_LOCK = new Object();
    private static int[] sharpenRow0 = new int[0];
    private static int[] sharpenRow1 = new int[0];
    private static int[] sharpenRow2 = new int[0];
    private static int[] sharpenOut = new int[0];
    private static int[] blurPixels = new int[0];
    private static int[] blurR = new int[0];
    private static int[] blurG = new int[0];
    private static int[] blurB = new int[0];
    private static int[] blurTR = new int[0];
    private static int[] blurTG = new int[0];
    private static int[] blurTB = new int[0];

    private FastPixelOps() {}

    /** Mild unsharp mask for covers that are enlarged for the popup; rotates 3 row buffers (1 getPixels/row). */
    public static Bitmap sharpen(Bitmap bitmap, float amount) {
        if (bitmap == null || bitmap.isRecycled() || !bitmap.isMutable() || amount <= 0f) return bitmap;
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        if (width < 3 || height < 3) return bitmap;
        synchronized (SHARPEN_LOCK) {
            if (sharpenRow0.length < width) {
                sharpenRow0 = new int[width];
                sharpenRow1 = new int[width];
                sharpenRow2 = new int[width];
                sharpenOut = new int[width];
            }
            int[] prev = sharpenRow0, curr = sharpenRow1, next = sharpenRow2, out = sharpenOut;
            bitmap.getPixels(curr, 0, width, 0, 0, width, 1);
            System.arraycopy(curr, 0, prev, 0, width);
            bitmap.getPixels(next, 0, width, 0, 1, width, 1);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int center = curr[x];
                    int xm1 = x > 0 ? x - 1 : 0;
                    int xp1 = x + 1 < width ? x + 1 : width - 1;
                    int p00 = prev[xm1], p01 = prev[x], p02 = prev[xp1];
                    int p10 = curr[xm1],                p12 = curr[xp1];
                    int p20 = next[xm1], p21 = next[x], p22 = next[xp1];
                    int sumR = ((p00 >> 16) & 255) + ((p01 >> 16) & 255) + ((p02 >> 16) & 255)
                        + ((p10 >> 16) & 255) + ((p12 >> 16) & 255)
                        + ((p20 >> 16) & 255) + ((p21 >> 16) & 255) + ((p22 >> 16) & 255);
                    int sumG = ((p00 >> 8) & 255) + ((p01 >> 8) & 255) + ((p02 >> 8) & 255)
                        + ((p10 >> 8) & 255) + ((p12 >> 8) & 255)
                        + ((p20 >> 8) & 255) + ((p21 >> 8) & 255) + ((p22 >> 8) & 255);
                    int sumB = (p00 & 255) + (p01 & 255) + (p02 & 255)
                        + (p10 & 255) + (p12 & 255)
                        + (p20 & 255) + (p21 & 255) + (p22 & 255);
                    int r = clampByte(((center >> 16) & 255) + amount * (((center >> 16) & 255) - sumR * 0.125f));
                    int g = clampByte(((center >> 8) & 255) + amount * (((center >> 8) & 255) - sumG * 0.125f));
                    int b = clampByte((center & 255) + amount * ((center & 255) - sumB * 0.125f));
                    out[x] = (center & 0xff000000) | (r << 16) | (g << 8) | b;
                }
                bitmap.setPixels(out, 0, width, 0, y, width, 1);
                if (y + 1 < height) {
                    int[] recycledRow = prev;
                    prev = curr;
                    curr = next;
                    next = recycledRow;
                    if (y + 2 < height) {
                        bitmap.getPixels(next, 0, width, 0, y + 2, width, 1);
                    } else {
                        System.arraycopy(curr, 0, next, 0, width);
                    }
                }
            }
        }
        return bitmap;
    }

    private static int clampByte(float f) {
        return Math.max(0, Math.min(255, Math.round(f)));
    }

    private static int mixByte(int a, int b, float t) {
        return clampByte(((b - a) * t) + a);
    }

    private static int contrastRgb(int pixel, int r, int g, int b) {
        return Math.max(Math.abs(((pixel >> 16) & 255) - r),
            Math.max(Math.abs(((pixel >> 8) & 255) - g), Math.abs((pixel & 255) - b)));
    }

    /** Simultaneous 3-channel box blur (3 passes, radius 4) with zero per-call heap allocations. */
    public static Bitmap blur(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || !bitmap.isMutable()) return bitmap;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        long total = (long) width * height;
        if (width <= 0 || height <= 0 || total > Integer.MAX_VALUE) return bitmap;
        int n = (int) total;
        synchronized (BLUR_LOCK) {
            if (RustBlur.tryBlur(bitmap)) return bitmap;
            if (blurPixels.length < n) {
                blurPixels = new int[n];
                blurR = new int[n];
                blurG = new int[n];
                blurB = new int[n];
                blurTR = new int[n];
                blurTG = new int[n];
                blurTB = new int[n];
            }
            int[] pixels = blurPixels;
            int[] r = blurR, g = blurG, b = blurB;
            int[] tr = blurTR, tg = blurTG, tb = blurTB;
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            for (int i = 0; i < n; i++) {
                int p = pixels[i];
                r[i] = (p >> 16) & 255;
                g[i] = (p >> 8) & 255;
                b[i] = p & 255;
            }
            for (int pass = 0; pass < 3; pass++) {
                box3(r, g, b, tr, tg, tb, width, height, 4);
            }
            for (int i = 0; i < n; i++) {
                pixels[i] = 0xFF000000 | (r[i] << 16) | (g[i] << 8) | b[i];
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        }
        return bitmap;
    }

    public static void box3(int[] r, int[] g, int[] b, int[] tr, int[] tg, int[] tb,
                            int width, int height, int radius) {
        int div = (radius * 2) + 1;
        int maxW = width - 1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int sumR = 0, sumG = 0, sumB = 0;
            for (int k = -radius; k <= radius; k++) {
                int idx = row + Math.max(0, Math.min(maxW, k));
                sumR += r[idx];
                sumG += g[idx];
                sumB += b[idx];
            }
            for (int x = 0; x < width; x++) {
                int out = row + x;
                tr[out] = sumR / div;
                tg[out] = sumG / div;
                tb[out] = sumB / div;
                int addIdx = row + Math.min(maxW, x + radius + 1);
                int subIdx = row + Math.max(0, x - radius);
                sumR += r[addIdx] - r[subIdx];
                sumG += g[addIdx] - g[subIdx];
                sumB += b[addIdx] - b[subIdx];
            }
        }
        int maxH = height - 1;
        for (int x = 0; x < width; x++) {
            int sumR = 0, sumG = 0, sumB = 0;
            for (int k = -radius; k <= radius; k++) {
                int idx = (Math.max(0, Math.min(maxH, k)) * width) + x;
                sumR += tr[idx];
                sumG += tg[idx];
                sumB += tb[idx];
            }
            for (int y = 0; y < height; y++) {
                int out = (y * width) + x;
                r[out] = sumR / div;
                g[out] = sumG / div;
                b[out] = sumB / div;
                int addIdx = (Math.min(maxH, y + radius + 1) * width) + x;
                int subIdx = (Math.max(0, y - radius) * width) + x;
                sumR += tr[addIdx] - tr[subIdx];
                sumG += tg[addIdx] - tg[subIdx];
                sumB += tb[addIdx] - tb[subIdx];
            }
        }
    }

    /** Liquid Glass lens retired in fix.150; zero-allocation no-op preserved for smali ABI. */
    public static void fillGeometry(LiquidLensKernel$Geometry g) {
    }

    /** Liquid Glass lens retired in fix.150; zero-allocation no-op preserved for smali ABI. */
    public static void renderLens(Bitmap bitmap, Bitmap bitmap2, float f, float f2,
                                  float f3, float f4, float f5, float f6, float f7, float f8) {
    }

    /** Bit-exact icon recolouring that hoists row-invariant Math.pow out of the inner pixel loop. */
    public static void recolour(int[] iArr, int i, int i2, int i3, boolean z, boolean z2,
                                IconMaterialRenderer$Plate plate) {
        if (RustPixels.recolour(iArr, i, i2, i3, z, z2, plate)) return;
        recolourJava(iArr, i, i2, i3, z, z2, plate);
    }

    static void recolourJava(int[] iArr, int i, int i2, int i3, boolean z, boolean z2,
                             IconMaterialRenderer$Plate plate) {
        boolean z3 = i3 != 0;
        boolean z4 = plate.found;
        int i4 = 0;
        if (z2 && !z4) {
            for (int p : iArr) {
                if ((p >>> 24) >= 220) {
                    i4++;
                }
            }
        }
        boolean z5 = z2 && !z4 && ((float) i4) > ((float) iArr.length) * 0.65f;
        int iRed = z3 ? Color.red(i3) : 225;
        int iGreen = z3 ? Color.green(i3) : 241;
        int iBlue = z3 ? Color.blue(i3) : 255;
        int i7 = plate.red;
        int i8 = plate.green;
        int i9 = plate.blue;
        float fMax = Math.max(1, Math.max(Math.max(i7, 255 - i7),
            Math.max(Math.max(i8, 255 - i8), Math.max(i9, 255 - i9))));
        int i11 = 0;
        for (int i10 = 0; i10 < i2; i10++) {
            float f = i2 <= 1 ? 0.0f : i10 / (float) (i2 - 1);
            float f5 = 1.0f - f;
            float fPow = z2
                ? (((float) Math.pow(Math.max(0.0f, 1.0f - (Math.abs(f - 0.24f) / 0.16f)), 2.0d)) * 0.15f) + (f5 * 0.24f) + 0.56f
                : 0.0f;
            for (int i13 = 0; i13 < i; i13++, i11++) {
                int i15 = iArr[i11];
                int iAlpha = i15 >>> 24;
                if (iAlpha == 0) continue;
                int iRed2 = (i15 >> 16) & 255;
                int iGreen2 = (i15 >> 8) & 255;
                int iBlue2 = i15 & 255;
                int iContrast = contrastRgb(i15, i7, i8, i9);
                float fMin = z4 ? (iContrast <= 24 ? 0.0f : Math.min(1.0f, iContrast / fMax)) : 1.0f;
                if (z || z2) {
                    int iClamp = iRed2;
                    if (z4) {
                        iAlpha = clampByte(iAlpha * fMin);
                        if (iAlpha == 0) {
                            iArr[i11] = 0;
                            continue;
                        } else if (!z3 && !z2 && fMin > 0.0f) {
                            float f4 = 1.0f - fMin;
                            iClamp = clampByte((iClamp - (i7 * f4)) / fMin);
                            iGreen2 = clampByte((iGreen2 - (i8 * f4)) / fMin);
                            iBlue2 = clampByte((iBlue2 - (i9 * f4)) / fMin);
                        }
                    } else if (z) {
                        iAlpha = clampByte(iAlpha * 0.78f);
                    }
                    if (z2) {
                        float f2 = i <= 1 ? 0.0f : i13 / (float) (i - 1);
                        float f6 = ((1.0f - f2) * 0.17f * f5) + 0.1f;
                        if (z5) {
                            float f7 = iClamp;
                            float f8 = iGreen2;
                            float f9 = iBlue2;
                            float f10 = (0.0722f * f9) + (0.7152f * f8) + (0.2126f * f7);
                            int iMix2, iMix3, iMix;
                            if (z3) {
                                float f11 = ((f10 / 255.0f) * 0.84f) + 0.16f;
                                float f12 = 0.45f * f6;
                                iMix2 = mixByte(clampByte(iRed * f11), 255, f12);
                                iMix3 = mixByte(clampByte(iGreen * f11), 255, f12);
                                iMix = mixByte(clampByte(iBlue * f11), 255, f12);
                            } else {
                                float f13 = f10 * 0.8f;
                                float f14 = f6 * 0.6f;
                                iMix2 = mixByte(clampByte((f7 * 0.2f) + f13), 255, f14);
                                iMix3 = mixByte(clampByte((f8 * 0.2f) + f13), 255, f14);
                                iMix = mixByte(clampByte((f9 * 0.2f) + f13), 255, f14);
                            }
                            iClamp = iMix2;
                            iGreen2 = iMix3;
                            iBlue2 = iMix;
                            iAlpha = clampByte(((f6 * 0.12f) + (f5 * 0.12f) + 0.58f) * iAlpha);
                        } else {
                            iClamp = mixByte(iRed, 255, f6);
                            iGreen2 = mixByte(iGreen, 255, f6);
                            iBlue2 = mixByte(iBlue, 255, f6);
                            iAlpha = clampByte(iAlpha * fPow);
                        }
                    } else if (z3) {
                        iClamp = iRed;
                        iGreen2 = iGreen;
                        iBlue2 = iBlue;
                    }
                    iArr[i11] = (iAlpha << 24) | (iClamp << 16) | (iGreen2 << 8) | iBlue2;
                } else if (z3 && fMin != 0.0f) {
                    if (z4) {
                        iArr[i11] = (iAlpha << 24)
                            | (mixByte(i7, iRed, fMin) << 16)
                            | (mixByte(i8, iGreen, fMin) << 8)
                            | mixByte(i9, iBlue, fMin);
                    } else {
                        float fMax2 = ((Math.max(iRed2, Math.max(iGreen2, iBlue2)) / 255.0f) * 0.82f) + 0.18f;
                        iArr[i11] = (iAlpha << 24)
                            | (clampByte(iRed * fMax2) << 16)
                            | (clampByte(iGreen * fMax2) << 8)
                            | clampByte(iBlue * fMax2);
                    }
                }
            }
        }
    }

    /** Bit-exact sliding-window 48x27 box blur (radius 2) replacing Sky.boxBlur([IZ)[I into caller buffer. */
    public static void skyBoxBlur(int[] src, int[] out, boolean horizontal) {
        if (src == null || out == null) return;
        int len = src.length;
        if (len < 1296 || out.length < 1296) return;
        if (horizontal) {
            for (int y = 0; y < 27; y++) {
                int row = y * 48;
                int p0 = src[row];
                int p1 = src[row + 1];
                int p2 = src[row + 2];
                int sumR = ((p0 >> 16) & 255) * 3 + ((p1 >> 16) & 255) + ((p2 >> 16) & 255);
                int sumG = ((p0 >> 8) & 255) * 3 + ((p1 >> 8) & 255) + ((p2 >> 8) & 255);
                int sumB = (p0 & 255) * 3 + (p1 & 255) + (p2 & 255);
                for (int x = 0; x < 48; x++) {
                    out[row + x] = 0xFF000000 | ((sumR / 5) << 16) | ((sumG / 5) << 8) | (sumB / 5);
                    int subIdx = row + (x - 2 < 0 ? 0 : x - 2);
                    int addIdx = row + (x + 3 > 47 ? 47 : x + 3);
                    int pSub = src[subIdx];
                    int pAdd = src[addIdx];
                    sumR += ((pAdd >> 16) & 255) - ((pSub >> 16) & 255);
                    sumG += ((pAdd >> 8) & 255) - ((pSub >> 8) & 255);
                    sumB += (pAdd & 255) - (pSub & 255);
                }
            }
        } else {
            for (int x = 0; x < 48; x++) {
                int p0 = src[x];
                int p1 = src[48 + x];
                int p2 = src[96 + x];
                int sumR = ((p0 >> 16) & 255) * 3 + ((p1 >> 16) & 255) + ((p2 >> 16) & 255);
                int sumG = ((p0 >> 8) & 255) * 3 + ((p1 >> 8) & 255) + ((p2 >> 8) & 255);
                int sumB = (p0 & 255) * 3 + (p1 & 255) + (p2 & 255);
                for (int y = 0; y < 27; y++) {
                    out[y * 48 + x] = 0xFF000000 | ((sumR / 5) << 16) | ((sumG / 5) << 8) | (sumB / 5);
                    int subY = y - 2 < 0 ? 0 : y - 2;
                    int addY = y + 3 > 26 ? 26 : y + 3;
                    int pSub = src[subY * 48 + x];
                    int pAdd = src[addY * 48 + x];
                    sumR += ((pAdd >> 16) & 255) - ((pSub >> 16) & 255);
                    sumG += ((pAdd >> 8) & 255) - ((pSub >> 8) & 255);
                    sumB += (pAdd & 255) - (pSub & 255);
                }
            }
        }
    }

    /** Bit-exact sliding-window 48x27 box blur (radius 2) replacing Sky.boxBlur([IZ)[I. */
    public static int[] skyBoxBlur(int[] src, boolean horizontal) {
        if (src == null) return null;
        int len = src.length;
        int[] out = new int[len];
        if (len < 1296) return out;
        skyBoxBlur(src, out, horizontal);
        return out;
    }

    /** Release reusable pixel buffers and cached lens geometries under memory pressure. */
    public static void trimMemory(int level) {
        if (level < 20 && level != 10 && level != 15) return;
        int[] empty = new int[0];
        synchronized (SHARPEN_LOCK) {
            sharpenRow0 = empty;
            sharpenRow1 = empty;
            sharpenRow2 = empty;
            sharpenOut = empty;
        }
        synchronized (BLUR_LOCK) {
            RustBlur.trim();
            blurPixels = empty;
            blurR = empty;
            blurG = empty;
            blurB = empty;
            blurTR = empty;
            blurTG = empty;
            blurTB = empty;
        }
        synchronized (Shamsi.class) {
            if (Shamsi.CACHE != null) Arrays.fill(Shamsi.CACHE, null);
            Shamsi.nextCache = 0;
            Shamsi.sourceBitmap = null;
            Shamsi.sourceGeneration = -1;
            Shamsi.sourceW = 0;
            Shamsi.sourceH = 0;
            Shamsi.sourcePixels = empty;
            Shamsi.resultPixels = empty;
        }
        WallpaperTheme.trimCache();
    }
}
