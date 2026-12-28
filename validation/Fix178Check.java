package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Looper;
import android.view.View;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Locale;

/**
 * On-device Android ART verification suite for fix.178 (Editorial Music Player Redesign):
 * 1) Runs all Fix178HostTest pure-logic assertions on ART.
 * 2) Verifies RustBlur.tryBlurAlpha hardware ARM NEON premultiplied-alpha bokeh blur on a
 *    translucent ARGB_8888 bitmap (confirming smooth halo spread without dark fringes, while
 *    RustBlur.tryBlurBackdrop continues rejecting non-opaque bitmaps).
 * 3) Verifies RubyLyricsView 3-tier editorial rendering (Main Lyric + Frosted Romaji Pill +
 *    Translation line + cached NEON Depth-of-Field blurred inactive strips) across light-ink
 *    and dark-ink themes with ZERO SkBlurMaskFilter (usesGpuBlurShadow() == false).
 * 4) Verifies smooth progressive mid-song lyrics upgrade preserves active line index without snap,
 *    and deterministic DoF bitmap recycling on detach / lyrics clear.
 */
public final class Fix178Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix178Check failed: " + msg);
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

        // 1. Run all pure-logic & TTML/LRC/QRC parser checks
        Fix178HostTest.main(new String[0]);
        cases++;

        // 2. Verify hardware ARM NEON premultiplied-alpha bokeh blur (RustBlur.tryBlurAlpha)
        check(RustBlur.ready(), "libliquid_blur.so loaded and passed startup probes on TV");
        Bitmap alphaBmp = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
        try {
            alphaBmp.eraseColor(Color.TRANSPARENT);
            Canvas ac = new Canvas(alphaBmp);
            Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG);
            ap.setColor(0xffffffff);
            ac.drawRect(24f, 10f, 40f, 22f, ap);

            // tryBlurBackdrop MUST still reject translucent bitmaps (Fix175 security/contract invariant)
            check(!RustBlur.tryBlurBackdrop(alphaBmp, 3, 2, 0, 0),
                "tryBlurBackdrop preserves opaque-only guard on translucent bitmap");

            // tryBlurAlpha MUST succeed in-place and spread pure-white alpha smoothly without dark RGB tint!
            check(RustBlur.tryBlurAlpha(alphaBmp, 3, 2),
                "RustBlur.tryBlurAlpha succeeded on translucent premultiplied ARGB_8888 bitmap");
            int haloPx = alphaBmp.getPixel(22, 16); // 2px outside original [24..40] rect
            int haloA = Color.alpha(haloPx);
            int haloR = Color.red(haloPx);
            check(haloA > 20 && haloA < 235,
                "NEON alpha blur spreads smooth translucent bokeh halo outside source rect: alpha=" + haloA);
            check(haloR >= 240,
                "premultiplied NEON blur preserves pure white RGB without dark fringe: r=" + haloR);
        } finally {
            alphaBmp.recycle();
        }

        // 3. Real Skia Canvas verification of 3-tier Editorial RubyLyricsView + DoF bokeh strips
        String mirrorTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:lrc='http://lrc.red/lyric-ttml-internal' xml:lang='ja'>"
            + "<head><metadata><sourceMetadata>"
            + "<translations><translation type='subtitle' xml:lang='en-US'>"
            + "<text for='L1'>The me reflected in the mirror is more beautiful than anyone else</text>"
            + "<text for='L2'>the answer is within yourself</text>"
            + "<text for='L3'>Neither decided value nor others' evaluations</text>"
            + "</translation></translations>"
            + "<transliterations><transliteration xml:lang='ja-Latn'>"
            + "<text for='L1'>kagami ni utsuru watashi wa dare yori mo utsukushii</text>"
            + "<text for='L2'>kotae wa jibun no naka ni aru no</text>"
            + "<text for='L3'>kimerareta kachi mo tanin no hyouka mo</text>"
            + "</transliteration></transliterations>"
            + "</sourceMetadata></metadata></head>"
            + "<body dur='91.04'><div>"
            + "<p begin='0.840' end='5.550' lrc:key='L1'>鏡に映る私は誰よりも美しい</p>"
            + "<p begin='5.550' end='9.570' lrc:key='L2'>答えは自分の中にあるの</p>"
            + "<p begin='9.570' end='13.160' lrc:key='L3'>決められた価値も 他人の評価も</p>"
            + "</div></body></tt>";
        Lyrics mirror = ProviderLyrics.ttml(mirrorTtml, 91040L, true);

        RubyLyricsView view = new RubyLyricsView(ctx, dp, false);
        check(!view.usesGpuBlurShadow(), "RubyLyricsView keeps ZERO SkBlurMaskFilter");
        int vw = Math.round(500 * dp), vh = Math.round(480 * dp);
        view.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, vw, vh);

        view.setLyrics(mirror, "ready");
        view.setDarkInk(false);
        view.updatePlayback(0, 2000L, Double.NaN, false);

        Bitmap stageBmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        try {
            stageBmp.eraseColor(0xff4a3530); // warm amber-brown backdrop matching reference image
            Canvas sc = new Canvas(stageBmp);
            view.draw(sc);

            check(view.dofCacheEntryCount() >= 2,
                "inactive lines +1 and +2 populate cached NEON Depth-of-Field bokeh strips: count="
                + view.dofCacheEntryCount());

            // Benchmark 60 steady frames with 3-tier layout + DoF strips (after 5-frame ART JIT warmup)
            for (int w = 0; w < 5; w++) view.draw(sc);
            long t0 = System.nanoTime();
            for (int f = 0; f < 60; f++) {
                view.draw(sc);
            }
            double avgMs = ((System.nanoTime() - t0) / 1_000_000.0) / 60.0;
            check(avgMs < 12.0,
                "3-tier + cached DoF stage stays well within 16.6ms 60fps budget on 1000x960 CPU Canvas, got "
                + String.format(Locale.US, "%.2fms", avgMs));

            // Verify darkInk rendering on bright white cover
            view.setDarkInk(true);
            stageBmp.eraseColor(0xfff4f4f4);
            view.draw(sc);
            int darkPx = 0;
            int[] row = new int[vw];
            for (int y = 0; y < vh; y += 2) {
                stageBmp.getPixels(row, 0, vw, 0, y, vw, 1);
                for (int x = 0; x < vw; x += 2) {
                    if (MusicBackdropView.pixelLuma(row[x]) < 110f) darkPx++;
                }
            }
            check(darkPx > 250, "3-tier darkInk renders crisp dark main/pill/translation + DoF on white: " + darkPx);
        } finally {
            stageBmp.recycle();
        }

        // 4. Smooth progressive mid-song upgrade (LRC -> word-sync TTML) preserves active currentIndex
        Lyrics fastLrc = Lyrics.parse("[00:00.84]鏡に映る私は誰よりも美しい\n[00:05.55]答えは自分の中にあるの\n[00:09.57]決められた価値も 他人の評価も");
        view.setLyrics(fastLrc, "ready");
        view.updatePlayback(1, 6500L, Double.NaN, false);
        view.upgradeLyrics(mirror, "ready", 6500L);
        check(view.activeLineIndex() == 1,
            "mid-song progressive upgrade preserves active line index 1 without snapping, got " + view.activeLineIndex());

        // 5. Deterministic DoF bitmap recycling on lyrics clear
        view.setLyrics(null, "waiting");
        check(view.dofCacheEntryCount() == 0,
            "clearing lyrics recycles all cached DoF bitmaps immediately");

        RustBlur.trim();
        System.out.println("FIX178_CHECK_OK cases=" + cases);
    }
}
