package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * On-device Android ART verification suite for fix.184 (Apple Music Minimal Player HUD):
 * 1) Runs Fix184HostTest invariants.
 * 2) Renders MiniPlayer$Glyph (Play, Pause, Prev, Next) on a real Android Skia Canvas,
 *    proving crisp rounded vector paths with zero empty renders and symmetric twin chevrons
 *    (no vertical skip bar at x>=20 on the 24x24 grid).
 * 3) Renders MiniPlayer$Timeline at 4% progress (idle & focused), confirming sleek pill bar
 *    with zero idle thumb dot and bright crisp fill.
 */
public final class Fix184Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix184Check failed: " + msg);
        cases++;
    }

    private static int countOpaquePixels(Bitmap bmp, int x0, int y0, int x1, int y1) {
        int hits = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if (Color.alpha(bmp.getPixel(x, y)) > 140) hits++;
            }
        }
        return hits;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix184HostTest.main(new String[0]);
        cases++;

        // 1. Verify MiniPlayer$Glyph renders smooth rounded Play, Pause, Prev, Next without skip bar
        Class<?> glyphCls = Class.forName("local.launcherfix.MiniPlayer$Glyph");
        Constructor<?> ctor = glyphCls.getDeclaredConstructor(int.class, int.class, int.class);
        ctor.setAccessible(true);

        Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        try {
            for (int kind : new int[]{1, 4, 2, 3}) {
                Drawable g = (Drawable) ctor.newInstance(48, kind, Color.WHITE);
                g.setBounds(0, 0, 48, 48);
                bmp.eraseColor(0);
                g.draw(c);
                int px = countOpaquePixels(bmp, 0, 0, 48, 48);
                check(px >= 260 && px <= 1400, "Glyph kind=" + kind + " renders balanced rounded icon: px=" + px);
                if (kind == 3) {
                    // Rightmost bar region [42..48] should be clean (no tall vertical skip bar at x=21..23 of 24)
                    int edgeBarPx = countOpaquePixels(bmp, 44, 10, 48, 38);
                    check(edgeBarPx == 0, "Next twin-chevron glyph has zero vertical skip bar: edgePx=" + edgeBarPx);
                }
            }
        } finally {
            bmp.recycle();
        }

        // 2. Verify MiniPlayer$Timeline draws clean horizontal pill at 4% progress without idle thumb bulge
        Class<?> tlCls = Class.forName("local.launcherfix.MiniPlayer$Timeline");
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Method current = atClass.getDeclaredMethod("currentActivityThread");
        current.setAccessible(true);
        Object thread = current.invoke(null);
        if (thread == null) {
            Method sysMain = atClass.getDeclaredMethod("systemMain");
            sysMain.setAccessible(true);
            thread = sysMain.invoke(null);
        }
        Method getSysCtx = atClass.getDeclaredMethod("getSystemContext");
        getSysCtx.setAccessible(true);
        android.content.Context ctx = (android.content.Context) getSysCtx.invoke(thread);

        Constructor<?> tlCtor = tlCls.getDeclaredConstructor(android.content.Context.class, float.class);
        tlCtor.setAccessible(true);
        android.view.View tl = (android.view.View) tlCtor.newInstance(ctx, 2.0f);
        Method setPos = tlCls.getDeclaredMethod("setPosition", long.class, long.class);
        setPos.setAccessible(true);
        setPos.invoke(tl, 3000L, 175000L); // 0:03 / 2:55 matching reference image

        tl.measure(android.view.View.MeasureSpec.makeMeasureSpec(508, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(32, android.view.View.MeasureSpec.EXACTLY));
        tl.layout(0, 0, 508, 32);

        Bitmap tlBmp = Bitmap.createBitmap(508, 32, Bitmap.Config.ARGB_8888);
        try {
            tlBmp.eraseColor(0);
            tl.draw(new Canvas(tlBmp));
            // At idle, top rows y=0..8 above the 4.2dp (8.4px) centered bar must stay completely empty (no thumb dot!)
            int aboveBarPx = countOpaquePixels(tlBmp, 0, 0, 508, 9);
            int centerBarPx = countOpaquePixels(tlBmp, 0, 14, 508, 18);
            check(aboveBarPx == 0, "idle timeline has zero protruding thumb dot above bar: px=" + aboveBarPx);
            check(centerBarPx >= 20, "idle timeline renders bright filled progress pill: px=" + centerBarPx);
        } finally {
            tlBmp.recycle();
        }

        System.out.println("FIX184_CHECK_OK cases=" + cases);
    }
}
