package local.launcherfix;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

/**
 * On-device Android ART verification suite for fix.181:
 * 1) Runs Fix181HostTest invariants.
 * 2) Measures & lays out an exact 816x458dp leftColumn with Gravity.CENTER_VERTICAL, 254dp coverCard,
 *    1-line title/subtitle trackHeader, and 66dp controlsHud, proving pixel-balanced top/bottom margins
 *    in BOTH awake state and resting state (after computeRestShowcaseShift translation).
 */
public final class Fix181Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix181Check failed: " + msg);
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

        Fix181HostTest.main(new String[0]);
        cases++;

        int cardW = MiniPlayer.computeCardWidth(Math.round(960f * dp), dp);
        int cardH = MiniPlayer.computeCardHeight(Math.round(540f * dp), dp);
        int cover = MiniPlayer.computeEditorialCoverSize(cardW, cardH, dp);
        int padV = Math.round(MiniPlayer.LEFT_COL_PAD_V_DP * dp);

        LinearLayout leftCol = new LinearLayout(ctx);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        leftCol.setPadding(Math.round(28f * dp), padV, Math.round(10f * dp), padV);

        LinearLayout showcase = new LinearLayout(ctx);
        showcase.setOrientation(LinearLayout.VERTICAL);
        View coverView = new View(ctx);
        showcase.addView(coverView, new LinearLayout.LayoutParams(cover, cover));
        View headerView = new View(ctx);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(cover, Math.round(36f * dp));
        hLp.topMargin = Math.round(11f * dp);
        showcase.addView(headerView, hLp);
        leftCol.addView(showcase, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout hud = new LinearLayout(ctx);
        hud.setOrientation(LinearLayout.VERTICAL);
        hud.addView(new View(ctx), new LinearLayout.LayoutParams(cover, Math.round(18f * dp)));
        View act = new View(ctx);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, Math.round(44f * dp));
        actLp.topMargin = Math.round(4f * dp);
        hud.addView(act, actLp);
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(-1, -2);
        hudLp.topMargin = Math.round(8f * dp);
        leftCol.addView(hud, hudLp);

        int colW = Math.max(Math.round(380f * dp), cover + Math.round(92f * dp));
        leftCol.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(cardH, View.MeasureSpec.EXACTLY));
        leftCol.layout(0, 0, colW, cardH);

        int awakeTop = showcase.getTop();
        int awakeBot = cardH - hud.getBottom();
        check(Math.abs(awakeTop - awakeBot) <= 2,
            "ART awake balance top=" + awakeTop + " bot=" + awakeBot);

        float shift = MiniPlayer.computeRestShowcaseShift(hud.getHeight(), hudLp.topMargin, dp);
        float restTop = showcase.getTop() + shift;
        float restBot = cardH - (showcase.getBottom() + shift);
        check(Math.abs(restTop - restBot) <= 2f,
            "ART resting balance top=" + restTop + " bot=" + restBot + " shift=" + shift);

        check(restTop / dp >= 74f && restTop / dp <= 84f,
            "ART resting poster top in balanced 74..84dp window: " + (restTop / dp) + "dp");

        System.out.println("FIX181_CHECK_OK cases=" + cases
            + " awake=" + Math.round(awakeTop / dp) + "/" + Math.round(awakeBot / dp) + "dp"
            + " rest=" + Math.round(restTop / dp) + "/" + Math.round(restBot / dp) + "dp"
            + " shift=" + Math.round(shift / dp) + "dp");
    }
}
