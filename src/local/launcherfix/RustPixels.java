package local.launcherfix;

import android.util.Log;
import com.gathin.tvhome.IconMaterialRenderer$Plate;
import java.util.Arrays;

/** Independent parity guard keeps unsupported icon recolouring on its Java implementation. */
final class RustPixels {
    private static int iconState;
    private static boolean iconLogged;
    private static final int MAX_PIXELS = 4194304;
    private RustPixels() {}

    static synchronized boolean recolour(int[] pixels, int w, int h, int color,
            boolean transparent, boolean glass, IconMaterialRenderer$Plate plate) {
        if (pixels == null || plate == null || !size(w,h,pixels.length)
                || plate.red < 0 || plate.red > 255 || plate.green < 0 || plate.green > 255
                || plate.blue < 0 || plate.blue > 255) return false;
        try {
            if (iconState == 0) {
                iconState = 2;
                if (RustBlur.ready() && probeIcon()) iconState = 1;
                if (iconState != 1) Log.w("LiquidRustPixels", "Icon parity unavailable; using Java");
            }
            boolean success = iconState == 1 && recolourNative(pixels,w,h,color,transparent,glass,
                plate.found,plate.red,plate.green,plate.blue);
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

    private static boolean size(int w, int h, int length) {
        return w > 0 && h > 0 && (long)w*h <= MAX_PIXELS && (long)w*h <= length;
    }
    private static int[] pattern(int count) {
        int[] data = new int[count];
        for (int i=0;i<count;i++) data[i] = (i * 1103515245 + 12345);
        return data;
    }
    private static boolean probeIcon() {
        for (int mode=0;mode<32;mode++) {
            int w=13,h=9;
            int[] java=pattern(w*h);
            if ((mode&16)!=0) for (int i=0;i<java.length;i++) java[i] |= 0xff000000;
            java[0]=0;
            int[] rust=java.clone();
            IconMaterialRenderer$Plate p=new IconMaterialRenderer$Plate((mode&4)!=0,70,120,180);
            int color=(mode&8)!=0 ? 0xff589be1 : 0;
            FastPixelOps.recolourJava(java,w,h,color,(mode&1)!=0,(mode&2)!=0,p);
            if (!recolourNative(rust,w,h,color,(mode&1)!=0,(mode&2)!=0,p.found,p.red,p.green,p.blue)
                    || !Arrays.equals(java,rust)) return false;
        }
        return true;
    }
    private static native boolean recolourNative(int[] pixels,int w,int h,int color,
        boolean transparent,boolean glass,boolean found,int red,int green,int blue);
}
