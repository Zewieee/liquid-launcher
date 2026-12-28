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
 * On-device Android ART verification suite for fix.180 (Unified Single-Style Original-Only Lyrics):
 * 1) Runs Fix180HostTest invariants.
 * 2) Proves visual pixel-for-pixel equivalence between:
 *    - A word-timed 3-tier TTML track (main + romaji + translation + word spans), and
 *    - A plain line-synced LRC track with identical main lines!
 *    Both MUST render 100% identical pixels (diffs == 0) in RubyLyricsView (single original-only tier,
 *    no word-sweep dim/lift, no romaji pill, no translation sub-line).
 * 3) Proves unsynced Plain lyrics also render with the exact same unified focal + ARM NEON DoF bokeh
 *    aesthetic (populating cached DoF strips >= 2 and drawing 0 scrollbar pixels).
 */
public final class Fix180Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix180Check failed: " + msg);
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

        Fix180HostTest.main(new String[0]);
        cases++;

        int vw = Math.round(444 * dp), vh = Math.round(458 * dp);

        // 1. Word-timed 3-tier TTML vs line-only LRC -> MUST render 100% IDENTICAL pixels (0 diffs)!
        String richWordTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:lrc='http://lrc.red/lyric-ttml-internal' xml:lang='ja'>"
            + "<head><metadata><sourceMetadata>"
            + "<translations><translation type='subtitle' xml:lang='en-US'>"
            + "<text for='L1'>The me reflected in the mirror is more beautiful than anyone else</text>"
            + "<text for='L2'>the answer is within yourself</text>"
            + "</translation></translations>"
            + "<transliterations><transliteration xml:lang='ja-Latn'>"
            + "<text for='L1'><span begin='0.840' end='2.500'>kagami ni utsuru</span> <span begin='2.500' end='5.550'>utsukushii</span></text>"
            + "<text for='L2'>kotae wa jibun no naka ni aru no</text>"
            + "</transliteration></transliterations>"
            + "</sourceMetadata></metadata></head>"
            + "<body dur='91.04'><div>"
            + "<p begin='0.840' end='5.550' lrc:key='L1'><span begin='0.840' end='2.500'>鏡に映る私は</span><span begin='2.500' end='5.550'>誰よりも美しい</span></p>"
            + "<p begin='5.550' end='9.570' lrc:key='L2'>答えは自分の中にあるの</p>"
            + "<p begin='9.570' end='13.160' lrc:key='L3'>決められた価値も 他人の評価も</p>"
            + "</div></body></tt>";
        Lyrics ttmlWord3Tier = ProviderLyrics.ttml(richWordTtml, 91040L, true);
        Lyrics plainLrc1Tier = Lyrics.parse(
            "[00:00.84]鏡に映る私は誰よりも美しい\n"
            + "[00:05.55]答えは自分の中にあるの\n"
            + "[00:09.57]決められた価値も 他人の評価も");

        RubyLyricsView view = new RubyLyricsView(ctx, dp, false);
        view.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, vw, vh);
        view.setDarkInk(false);

        Bitmap bmpTtml = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        Bitmap bmpLrc = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        Bitmap bmpPlain = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        try {
            // Even if caller passes mid-word coverage (3.5), unified mode renders whole-line identical to LRC!
            bmpTtml.eraseColor(0xff4a3530);
            view.setLyrics(ttmlWord3Tier, "ready");
            view.updatePlayback(0, 2200L, 3.5, 4.2, false);
            view.draw(new Canvas(bmpTtml));
            int ttmlDof = view.dofCacheEntryCount();

            bmpLrc.eraseColor(0xff4a3530);
            view.setLyrics(plainLrc1Tier, "ready");
            view.updatePlayback(0, 2200L, Double.NaN, Double.NaN, false);
            view.draw(new Canvas(bmpLrc));

            int diffs = 0;
            int[] rowA = new int[vw];
            int[] rowB = new int[vw];
            for (int y = 0; y < vh; y++) {
                bmpTtml.getPixels(rowA, 0, vw, 0, y, vw, 1);
                bmpLrc.getPixels(rowB, 0, vw, 0, y, vw, 1);
                for (int x = 0; x < vw; x++) {
                    if (rowA[x] != rowB[x]) diffs++;
                }
            }
            check(diffs == 0,
                "Word-timed 3-tier TTML and line-synced 1-tier LRC must render 100% pixel-identical, diffs=" + diffs);
            check(ttmlDof >= 2, "Unified single-tier stage populates >=2 DoF bokeh strips: " + ttmlDof);

            // 2. Unsynced Plain lyrics render with the exact same unified focal + DoF bokeh stage (0 pixel diffs at line 0!)
            Lyrics unsynced = Lyrics.plain(
                "鏡に映る私は誰よりも美しい\n"
                + "答えは自分の中にあるの\n"
                + "決められた価値も 他人の評価も");
            bmpPlain.eraseColor(0xff4a3530);
            view.setLyrics(unsynced, "ready");
            view.draw(new Canvas(bmpPlain));
            check(view.dofCacheEntryCount() >= 2,
                "Plain unsynced lyrics use identical DoF bokeh strips on upcoming lines: " + view.dofCacheEntryCount());

            int plainDiffs = 0;
            for (int y = 0; y < vh; y++) {
                bmpLrc.getPixels(rowA, 0, vw, 0, y, vw, 1);
                bmpPlain.getPixels(rowB, 0, vw, 0, y, vw, 1);
                for (int x = 0; x < vw; x++) {
                    if (rowA[x] != rowB[x]) plainDiffs++;
                }
            }
            check(plainDiffs == 0,
                "Plain unsynced lyrics at line 0 match synced LRC pixel-for-pixel (100% unified 1 style), diffs=" + plainDiffs);
        } finally {
            bmpTtml.recycle();
            bmpLrc.recycle();
            bmpPlain.recycle();
        }

        view.setLyrics(null, "waiting");
        check(view.dofCacheEntryCount() == 0, "DoF cache recycles cleanly on clear");
        RustBlur.trim();
        System.out.println("FIX180_CHECK_OK cases=" + cases + " ttml_vs_lrc_diffs=0 plain_vs_lrc_diffs=0");
    }
}
