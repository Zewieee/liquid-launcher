package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated ART verification suite for fix.161:
 * 1. Zero placeholder status text ("Finding lyrics...", "Lyrics unavailable", etc.) in RubyLyricsView
 * 2. Adaptive dark-on-light foreground ink detection (left HUD + right lyrics) on bright/white covers
 * 3. Real Skia Canvas verification of black lyrics, karaoke sweep shader, Plain lyrics & Visualizer on white
 */
public final class Fix161Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix161Check failed: " + msg);
    }

    private static Bitmap solidBitmap(int w, int h, int argb) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(argb);
        return b;
    }

    private static Bitmap splitBitmap(int w, int h, int leftArgb, int rightArgb) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(leftArgb);
        c.drawRect(0, 0, w / 2f, h, p);
        p.setColor(rightArgb);
        c.drawRect(w / 2f, 0, w, h, p);
        return b;
    }

    private static int countPixelsWithLumaBelow(Bitmap b, float threshold) {
        int count = 0;
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if (MusicBackdropView.pixelLuma(row[x]) < threshold) count++;
            }
        }
        return count;
    }

    private static int countPixelsWithLumaAbove(Bitmap b, float threshold) {
        int count = 0;
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if (MusicBackdropView.pixelLuma(row[x]) > threshold) count++;
            }
        }
        return count;
    }

    private static int countNonTransparentPixels(Bitmap b) {
        int count = 0;
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if (((row[x] >>> 24) & 255) > 0) count++;
            }
        }
        return count;
    }

    private static Context resolveSystemContext() throws Exception {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }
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
                if ("getString".equals(n)) return args[1];
                if ("getInt".equals(n)) return args[1];
                if ("getLong".equals(n)) return args[1];
                if ("getFloat".equals(n)) return args[1];
                if ("getBoolean".equals(n)) return args[1];
                if ("getStringSet".equals(n)) return args[1];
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

        // 1. RubyLyricsView must have NO statusMessage method and render 0 pixels when no lyrics exist
        boolean hasStatusMethod = false;
        for (Method m : RubyLyricsView.class.getDeclaredMethods()) {
            if ("statusMessage".equals(m.getName())) hasStatusMethod = true;
        }
        check(!hasStatusMethod, "statusMessage() must be removed from RubyLyricsView");

        RubyLyricsView view = new RubyLyricsView(ctx, dp, false);
        int vw = 340, vh = 420;
        view.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, vw, vh);

        String[] statuses = {"loading", "instrumental", "unavailable", "missing", "waiting", ""};
        for (String st : statuses) {
            view.setLyrics(null, st);
            Bitmap bmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
            try {
                bmp.eraseColor(0x00000000);
                view.draw(new Canvas(bmp));
                int drawn = countNonTransparentPixels(bmp);
                check(drawn == 0, "status '" + st + "' must draw 0 placeholder pixels, got " + drawn);
            } finally {
                bmp.recycle();
            }
        }

        // 2. Adaptive luma threshold & region measurements across white, pastel, blue, dark, split & idle
        check(MusicBackdropView.LIGHT_BG_LUMA_THRESHOLD == 168f, "LIGHT_BG_LUMA_THRESHOLD == 168f");
        check(MusicBackdropView.isLightBackdropLuma(244f), "white 244 -> dark ink");
        check(MusicBackdropView.isLightBackdropLuma(210f), "pastel 210 -> dark ink");
        check(MusicBackdropView.isLightBackdropLuma(168f), "threshold 168 -> dark ink");
        check(!MusicBackdropView.isLightBackdropLuma(167.5f), "below threshold 167.5 -> light ink");
        check(!MusicBackdropView.isLightBackdropLuma(93f), "blue 93 -> light ink");
        check(!MusicBackdropView.isLightBackdropLuma(36f), "dark 36 -> light ink");
        check(!MusicBackdropView.isLightBackdropLuma(0f), "idle 0 -> light ink");

        float[] est = new float[2];
        float[] meas = new float[2];
        AtomicInteger seq = new AtomicInteger(1);

        // Null artwork -> idle dark glass (0, 0)
        MusicBackdropView.estimateRegionLumas(null, false, est);
        check(est[0] == 0f && est[1] == 0f, "null art -> (0,0) light ink");

        // Pure white artwork (Glass & Vinyl)
        Bitmap whiteArt = solidBitmap(256, 256, 0xfff4f4f4);
        Bitmap whiteGlass = null, whiteVinyl = null;
        try {
            MusicBackdropView.estimateRegionLumas(whiteArt, false, est);
            check(MusicBackdropView.isLightBackdropLuma(est[0]) && MusicBackdropView.isLightBackdropLuma(est[1]),
                "white art estimate triggers dark ink on both sides: " + est[0] + "," + est[1]);
            whiteGlass = MusicBackdropView.buildComposedOffThread(whiteArt, 640, 360, 1, seq);
            MusicBackdropView.measureComposedLumas(whiteGlass, meas);
            check(MusicBackdropView.isLightBackdropLuma(meas[0]) && MusicBackdropView.isLightBackdropLuma(meas[1]),
                "white Glass composed triggers dark ink: " + meas[0] + "," + meas[1]);

            whiteVinyl = MusicBackdropView.buildAtmosphereComposedOffThread(whiteArt, 640, 360, 1, seq);
            MusicBackdropView.measureComposedLumas(whiteVinyl, meas);
            check(MusicBackdropView.isLightBackdropLuma(meas[0]) && MusicBackdropView.isLightBackdropLuma(meas[1]),
                "white Vinyl composed triggers dark ink: " + meas[0] + "," + meas[1]);
        } finally {
            whiteArt.recycle();
            if (whiteGlass != null) whiteGlass.recycle();
            if (whiteVinyl != null) whiteVinyl.recycle();
        }

        // Vivid blue & dark artwork -> stay light (white) ink
        Bitmap blueArt = solidBitmap(256, 256, 0xff2864b8);
        Bitmap blueGlass = null;
        try {
            MusicBackdropView.estimateRegionLumas(blueArt, false, est);
            check(!MusicBackdropView.isLightBackdropLuma(est[0]) && !MusicBackdropView.isLightBackdropLuma(est[1]),
                "blue art stays white ink: " + est[0] + "," + est[1]);
            blueGlass = MusicBackdropView.buildComposedOffThread(blueArt, 640, 360, 1, seq);
            MusicBackdropView.measureComposedLumas(blueGlass, meas);
            check(!MusicBackdropView.isLightBackdropLuma(meas[0]) && !MusicBackdropView.isLightBackdropLuma(meas[1]),
                "blue Glass stays white ink: " + meas[0] + "," + meas[1]);
        } finally {
            blueArt.recycle();
            if (blueGlass != null) blueGlass.recycle();
        }

        // Split cover: dark left photo + white right side -> white HUD on left, black lyrics on right!
        Bitmap splitArt = splitBitmap(256, 256, 0xff182030, 0xfff4f4f4);
        Bitmap splitGlass = null;
        try {
            splitGlass = MusicBackdropView.buildComposedOffThread(splitArt, 640, 360, 1, seq);
            MusicBackdropView.measureComposedLumas(splitGlass, meas);
            check(!MusicBackdropView.isLightBackdropLuma(meas[0]),
                "split cover dark left keeps white HUD ink: left=" + meas[0]);
            check(MusicBackdropView.isLightBackdropLuma(meas[1]),
                "split cover white right switches lyrics to black ink: right=" + meas[1]);
        } finally {
            splitArt.recycle();
            if (splitGlass != null) splitGlass.recycle();
        }

        // 3. Real Skia Canvas check: RubyLyricsView synced + word-sweep renders dark pixels on white bg
        Lyrics synced = Lyrics.parse("[00:01.00]Hello world\n[00:05.00]Second line");
        view.setLyrics(synced, "ready");
        view.updatePlayback(0, 1500L, 4.5, false);

        view.setDarkInk(true);
        check(view.isDarkInk(), "RubyLyricsView.isDarkInk() == true");
        Bitmap onWhite = solidBitmap(vw, vh, 0xfff4f4f4);
        try {
            view.draw(new Canvas(onWhite));
            int darkPx = countPixelsWithLumaBelow(onWhite, 70f);
            check(darkPx > 200, "darkInk RubyLyricsView must draw crisp dark lyrics on white bg, got darkPx=" + darkPx);
        } finally {
            onWhite.recycle();
        }

        view.setDarkInk(false);
        check(!view.isDarkInk(), "RubyLyricsView.isDarkInk() == false");
        Bitmap onBlack = solidBitmap(vw, vh, 0xff080808);
        try {
            view.draw(new Canvas(onBlack));
            int lightPx = countPixelsWithLumaAbove(onBlack, 190f);
            check(lightPx > 200, "lightInk RubyLyricsView must draw crisp white lyrics on dark bg, got lightPx=" + lightPx);
        } finally {
            onBlack.recycle();
        }

        // 4. RubyLyricsView.Plain dark ink on white background
        Lyrics plain = Lyrics.plain("First plain line\nSecond plain line");
        RubyLyricsView.Plain plainView = new RubyLyricsView.Plain(ctx, dp);
        plainView.setLyrics(plain);
        plainView.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int ph = Math.max(120, plainView.getMeasuredHeight());
        plainView.layout(0, 0, vw, ph);
        plainView.setDarkInk(true);
        check(plainView.isDarkInk(), "Plain.isDarkInk() == true");
        Bitmap plainWhite = solidBitmap(vw, ph, 0xfff4f4f4);
        try {
            plainView.draw(new Canvas(plainWhite));
            int darkPx = countPixelsWithLumaBelow(plainWhite, 80f);
            check(darkPx > 150, "darkInk Plain lyrics must draw dark text on white bg, got darkPx=" + darkPx);
        } finally {
            plainWhite.recycle();
        }

        // 5. MusicVisualizerView MODE_STAGE dark ink on white background + zero steady shader rebuilds
        MusicVisualizerView vis = new MusicVisualizerView(ctx, dp, MusicVisualizerView.MODE_STAGE);
        vis.setDarkInk(true);
        check(vis.isDarkInk(), "MusicVisualizerView.isDarkInk() == true");
        vis.engine.snapState(true);
        vis.engine.step(32L, true);
        Bitmap visWhite = solidBitmap(320, 48, 0xfff4f4f4);
        try {
            Canvas vc = new Canvas(visWhite);
            vis.renderer.draw(vc, 320, 48);
            int rebuilds1 = vis.renderer.shaderRebuilds;
            vis.renderer.draw(vc, 320, 48);
            check(vis.renderer.shaderRebuilds == rebuilds1, "zero per-frame shader rebuilds in darkInk visualizer");
            int darkPx = countPixelsWithLumaBelow(visWhite, 90f);
            check(darkPx > 100, "darkInk visualizer must draw visible dark capsules on white bg, got darkPx=" + darkPx);
        } finally {
            visWhite.recycle();
        }

        // 6. Structural reflection check on MiniPlayer adaptive ink wiring
        check(MiniPlayer.DARK_INK_COLOR == 0xff0e1014, "MiniPlayer.DARK_INK_COLOR == 0xff0e1014");
        Class<?> sessionClass = Class.forName("local.launcherfix.MiniPlayer$Session");
        boolean hasLeftDark = false, hasRightDark = false, hasApplyInk = false;
        for (Field f : sessionClass.getDeclaredFields()) {
            if ("leftDarkInk".equals(f.getName())) hasLeftDark = true;
            if ("rightDarkInk".equals(f.getName())) hasRightDark = true;
        }
        for (Method m : sessionClass.getDeclaredMethods()) {
            if ("applyAdaptiveInk".equals(m.getName())) hasApplyInk = true;
        }
        check(hasLeftDark && hasRightDark && hasApplyInk,
            "MiniPlayer.Session exposes leftDarkInk/rightDarkInk/applyAdaptiveInk");

        System.out.println("FIX161_CHECK_OK cases=" + checks + " split=" + Math.round(meas[0]) + "/" + Math.round(meas[1]));
    }
}
