package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

/**
 * On-device Android ART verification suite for fix.185 (Always-White Music Player Ink):
 * 1) Runs Fix185HostTest invariants.
 * 2) Verifies that for bright pastel/white covers (luma 244), MiniPlayer.resolveAdaptiveDarkInk
 *    keeps RubyLyricsView in white-ink mode (isDarkInk() == false) and renders bright white lyrics
 *    with soft contrast shadow on top of a pastel cyan cover.
 */
public final class Fix185Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix185Check failed: " + msg);
        cases++;
    }

    private static Context resolveSystemContext() throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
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
        Context base = (Context) getSysCtx.invoke(thread);
        final SharedPreferences emptyPrefs = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> {
                String n = method.getName();
                if (n.startsWith("get") && args != null && args.length >= 2) return args[1];
                if ("getAll".equals(n)) return Collections.emptyMap();
                if ("contains".equals(n)) return Boolean.FALSE;
                return null;
            });
        return new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return emptyPrefs; }
        };
    }

    public static void main(String[] args) throws Exception {
        Context ctx = resolveSystemContext();
        float dp = ctx.getResources().getDisplayMetrics().density;
        cases = 0;

        Fix185HostTest.main(new String[0]);
        cases++;

        Bitmap whiteArt = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        whiteArt.eraseColor(0xfff4f4f4);
        float[] est = new float[2];
        try {
            MusicBackdropView.estimateRegionLumas(whiteArt, true, est);
            check(!MiniPlayer.resolveAdaptiveDarkInk(est[0]) && !MiniPlayer.resolveAdaptiveDarkInk(est[1]),
                "white cover resolves to white ink on both left HUD and right lyrics");
        } finally {
            whiteArt.recycle();
        }

        int vw = Math.round(444 * dp), vh = Math.round(458 * dp);
        RubyLyricsView view = new RubyLyricsView(ctx, dp, false);
        view.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, vw, vh);
        view.setDarkInk(MiniPlayer.resolveAdaptiveDarkInk(est[1]));
        check(!view.isDarkInk(), "RubyLyricsView stays white-ink on bright cover");

        Lyrics lrc = Lyrics.parse("[00:01.00]抱えた秘密を\n[00:05.00]ねえ、拭い捨てて\n[00:09.00]正解なんて拙いんだ");
        view.setLyrics(lrc, "ready");
        view.updatePlayback(1, 6000L, Double.NaN, Double.NaN, false);

        Bitmap bmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        try {
            bmp.eraseColor(0xff7ad8e8); // bright pastel cyan backdrop
            view.draw(new Canvas(bmp));
            int pureWhitePx = 0;
            int[] row = new int[vw];
            for (int y = 0; y < vh; y += 2) {
                bmp.getPixels(row, 0, vw, 0, y, vw, 1);
                for (int x = 0; x < vw; x += 2) {
                    if (MusicBackdropView.pixelLuma(row[x]) > 242f) pureWhitePx++;
                }
            }
            check(pureWhitePx > 250,
                "white ink draws crisp pure-white lyrics on bright pastel cover: px=" + pureWhitePx);
        } finally {
            bmp.recycle();
        }
        view.setLyrics(null, "waiting");
        RustBlur.trim();
        System.out.println("FIX185_CHECK_OK cases=" + cases);
    }
}
