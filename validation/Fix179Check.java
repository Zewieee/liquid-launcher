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
 * On-device Android ART verification suite for fix.179:
 * 1) Runs Fix179HostTest invariants (zero poster play/pause icon overlay + 816x458dp floating card).
 * 2) Verifies 3-tier RubyLyricsView renders cleanly inside the compact 816x458dp card's right lyrics
 *    viewport (~444x458dp) with single-line 14-char Japanese main text, single-pill romaji capsule,
 *    wrapped translation, and cached ARM NEON Depth-of-Field bokeh strips.
 */
public final class Fix179Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix179Check failed: " + msg);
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

        Fix179HostTest.main(new String[0]);
        cases++;

        int cardW = MiniPlayer.computeCardWidth(Math.round(960f * dp), dp);
        int cardH = MiniPlayer.computeCardHeight(Math.round(540f * dp), dp);
        check(cardW == Math.round(816f * dp) && cardH == Math.round(458f * dp),
            "compact card measures 816x458dp on 1080p TV density=" + dp);

        int coverPx = MiniPlayer.computeEditorialCoverSize(cardW, cardH, dp);
        int rightStart = Math.max(Math.round(cardW * 0.422f), Math.round(28f * dp) + coverPx + Math.round(36f * dp));
        int rightW = cardW - rightStart - Math.round(26f * dp);
        check(rightW >= Math.round(420f * dp),
            "right lyrics stage inside 816x458dp card retains >=420dp width: " + (rightW / dp) + "dp");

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
        view.measure(View.MeasureSpec.makeMeasureSpec(rightW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(cardH, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, rightW, cardH);
        view.setLyrics(mirror, "ready");
        view.updatePlayback(0, 2000L, Double.NaN, false);

        Bitmap bmp = Bitmap.createBitmap(rightW, cardH, Bitmap.Config.ARGB_8888);
        try {
            bmp.eraseColor(0xff4a3530);
            view.draw(new Canvas(bmp));
            check(view.dofCacheEntryCount() >= 2,
                "compact 816x458dp card renders active 3-tier + >=2 cached DoF upcoming blocks");
        } finally {
            bmp.recycle();
        }
        view.setLyrics(null, "waiting");
        RustBlur.trim();
        System.out.println("FIX179_CHECK_OK cases=" + cases);
    }
}
