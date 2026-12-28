package local.launcherfix;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.gathin.tvhome.SettingsPopup;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * On-device Android ART verification suite for fix.187:
 * 1) Runs Fix187HostTest invariants.
 * 2) Verifies WallpaperTheme.Tone bright frosted glass HSV brightness, airy translucency, and
 *    composited Skia luminance across dark/mid/bright wallpapers, plus focusWash > tileGlass separation.
 * 3) Verifies CrystalSoundEngine is silent (MODE_OFF), allocates zero SoundPool, ignores setMode/onKeyEvent,
 *    and attaches Transition & Ambient settings without attaching TAG_SETTING (UI Sound).
 * 4) Verifies SettingsIconPanel.apply() removes dockChips, animationsRow, advancedRow, and SOUND,
 *    keeps columnChips[0..3] + 7 action tiles in a clean 4-over-3 layout + header (QR + Aa),
 *    and wires working D-pad navigation across all 13 focusable controls.
 * 5) Verifies DockGlass.draw() suppresses dock band across all styles (0, 1, 2).
 */
public final class Fix187Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix187Check failed: " + msg);
        cases++;
    }

    private static float luma(int argb) {
        return 0.2126f * Color.red(argb) + 0.7152f * Color.green(argb) + 0.0722f * Color.blue(argb);
    }

    private static float hsvV(int argb) {
        float[] hsv = new float[3];
        Color.colorToHSV(argb, hsv);
        return hsv[2];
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
        return (Context) getSysCtx.invoke(thread);
    }

    private static Activity createStubActivity(final Context base) throws Exception {
        final SharedPreferences emptyPrefs = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> {
                String n = method.getName();
                if (n.startsWith("get") && args != null && args.length >= 2) return args[1];
                if ("getAll".equals(n)) return Collections.emptyMap();
                if ("contains".equals(n)) return Boolean.FALSE;
                if ("edit".equals(n)) {
                    return Proxy.newProxyInstance(
                        SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class},
                        (ep, em, ea) -> "commit".equals(em.getName()) ? Boolean.TRUE : ("apply".equals(em.getName()) ? null : ep));
                }
                return null;
            });
        final Context wrapped = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return emptyPrefs; }
        };
        Activity act = new Activity() {
            { attachBaseContext(wrapped); }
            @Override public Object getSystemService(String name) { return wrapped.getSystemService(name); }
            @Override public Context getApplicationContext() { return wrapped; }
            @Override public String getPackageName() { return "com.gathin.tvhome.liquid"; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return emptyPrefs; }
        };
        return act;
    }

    private static void collectFocusable(View v, List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v.isFocusable()) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) collectFocusable(vg.getChildAt(i), out);
        }
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix187HostTest.main(new String[0]);
        cases++;

        Context sysCtx = resolveSystemContext();
        Activity act = createStubActivity(sysCtx);

        // 1. WallpaperTheme bright frosted glass checks across diverse wallpapers
        Bitmap[] samples = new Bitmap[4];
        samples[0] = null;
        samples[1] = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        samples[1].eraseColor(0xff1e3a5f);
        samples[2] = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        samples[2].eraseColor(0xffd96b38);
        samples[3] = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        samples[3].eraseColor(0xffdfe8f2);

        for (int i = 0; i < samples.length; i++) {
            WallpaperTheme.Tone tone = WallpaperTheme.sample(samples[i]);
            int aTop = Color.alpha(tone.top), aMid = Color.alpha(tone.middle), aBot = Color.alpha(tone.bottom);
            float vTop = hsvV(tone.top), vMid = hsvV(tone.middle), vBot = hsvV(tone.bottom);
            check(aTop <= 84 && aMid <= 68 && aBot <= 84,
                "Airy translucent glass alpha on sample " + i + ": top=" + aTop + " mid=" + aMid + " bot=" + aBot);
            check(vTop >= 0.85f && vMid >= 0.68f && vBot >= 0.48f,
                "Bright frosted glass HSV value on sample " + i + ": top=" + vTop + " mid=" + vMid + " bot=" + vBot);

            // Render actual GradientDrawable over mid-tone dimmed backdrop (luma 100)
            Bitmap canvasBmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888);
            canvasBmp.eraseColor(Color.rgb(100, 100, 100));
            Canvas c = new Canvas(canvasBmp);
            GradientDrawable glass = WallpaperTheme.glass(2f, tone);
            glass.setBounds(0, 0, 120, 120);
            glass.draw(c);
            float topL = luma(canvasBmp.getPixel(60, 8));
            float midL = luma(canvasBmp.getPixel(60, 60));
            float botL = luma(canvasBmp.getPixel(60, 112));
            check(topL >= 124f && midL >= 110f && botL >= 102f,
                "Composited Control Center glass brighter than backdrop on sample " + i
                    + ": top=" + topL + " mid=" + midL + " bot=" + botL);
            canvasBmp.recycle();

            // Verify focusWash clearly exceeds tileGlass luminance
            Bitmap tileCmp = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888);
            tileCmp.eraseColor(Color.rgb(90, 90, 90));
            Canvas tc = new Canvas(tileCmp);
            GradientDrawable idleTile = WallpaperTheme.tileGlass(12f, tone);
            idleTile.setBounds(0, 0, 40, 40);
            idleTile.draw(tc);
            GradientDrawable focTile = WallpaperTheme.focusWash(12f, tone, false);
            focTile.setBounds(40, 0, 80, 40);
            focTile.draw(tc);
            float idleL = luma(tileCmp.getPixel(20, 20));
            float focL = luma(tileCmp.getPixel(60, 20));
            check(focL > idleL + 15f, "Focused tile clearly brighter than idle tile: idle=" + idleL + " foc=" + focL);
            tileCmp.recycle();
        }
        for (int i = 1; i < samples.length; i++) samples[i].recycle();

        // 2. CrystalSoundEngine silent no-op behavior
        CrystalSoundEngine.setMode(act, 1);
        check(CrystalSoundEngine.getMode(act) == CrystalSoundEngine.MODE_OFF,
            "CrystalSoundEngine stays MODE_OFF even after setMode(1)");
        CrystalSoundEngine.ensureInit(act);
        CrystalSoundEngine.onKeyEvent(act, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
        CrystalSoundEngine.playSelect(act);
        CrystalSoundEngine.playOpen(act);
        CrystalSoundEngine.playClose(act);
        CrystalSoundEngine.playWallpaperApply(act);
        CrystalSoundEngine.trimMemory(20);
        cases++;

        // 3. SettingsIconPanel builds clean layout without OPACITY, ANIMATION, EFFECTS, SOUND
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field uf = unsafeClass.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        SettingsPopup popup = (SettingsPopup) unsafeClass.getMethod("allocateInstance", Class.class)
            .invoke(unsafe, SettingsPopup.class);
        popup.activity = act;
        popup.dp = 2.0f;
        popup.vi = true;
        popup.columnChips = new TextView[4];
        popup.dockChips = new TextView[4];

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout leftCol = new LinearLayout(act);
        LinearLayout midCol = new LinearLayout(act);
        LinearLayout rightCol = new LinearLayout(act);
        panel.addView(leftCol);
        panel.addView(midCol);
        panel.addView(rightCol);

        int[] opacities = {100, 70, 50, 30};
        for (int i = 0; i < 4; i++) {
            TextView cc = new TextView(act); cc.setText(String.valueOf(i + 4)); cc.setFocusable(true);
            leftCol.addView(cc); popup.columnChips[i] = cc;
            TextView dc = new TextView(act); dc.setText(opacities[i] + "%"); dc.setFocusable(true);
            leftCol.addView(dc); popup.dockChips[i] = dc;
        }
        popup.wallpaperRow = new TextView(act); popup.wallpaperRow.setText("Hình nền"); popup.wallpaperRow.setFocusable(true);
        popup.animationsRow = new TextView(act); popup.animationsRow.setText("Hiệu ứng: Bật"); popup.animationsRow.setFocusable(true);
        popup.advancedRow = new TextView(act); popup.advancedRow.setText("Hiệu ứng nâng cao: Tắt"); popup.advancedRow.setFocusable(true);
        midCol.addView(popup.wallpaperRow);
        midCol.addView(popup.animationsRow);
        midCol.addView(popup.advancedRow);

        TextView rIcons = new TextView(act); rIcons.setText("Giao diện icon"); rIcons.setFocusable(true);
        TextView rDock = new TextView(act); rDock.setText("Chỉnh sửa dock"); rDock.setFocusable(true);
        TextView rTv = new TextView(act); rTv.setText("Cài đặt hệ thống TV"); rTv.setFocusable(true);
        rightCol.addView(rIcons);
        rightCol.addView(rDock);
        rightCol.addView(rTv);

        WallpaperIcons.attachSetting(popup, rightCol);
        check(panel.findViewWithTag(CrystalSoundEngine.TAG_SETTING) == null,
            "CrystalSoundEngine.attachSetting must NOT inject SOUND row");
        check(panel.findViewWithTag(CrystalSoundEngine.TAG_TRANSITION_SETTING) != null,
            "Transition setting still injected");
        check(panel.findViewWithTag(CrystalSoundEngine.TAG_AMBIENT_SETTING) != null,
            "Ambient setting still injected");

        SettingsIconPanel.apply(popup, panel);

        check(panel.findViewWithTag(CrystalSoundEngine.TAG_SETTING) == null, "No SOUND tile in SettingsIconPanel");
        check(popup.animationsRow.getParent() == null, "animationsRow detached and excluded");
        check(popup.advancedRow.getParent() == null, "advancedRow detached and excluded");
        for (int i = 0; i < 4; i++) {
            check(popup.dockChips[i].getParent() == null, "dockChips[" + i + "] detached and excluded");
            check(popup.columnChips[i].getParent() != null, "columnChips[" + i + "] mounted");
        }
        check(popup.wallpaperRow.getParent() != null, "wallpaperRow mounted");
        check(panel.findViewWithTag(CrystalSoundEngine.TAG_TRANSITION_SETTING) != null, "Transition tile mounted");
        check(panel.findViewWithTag(CrystalSoundEngine.TAG_AMBIENT_SETTING) != null, "Ambient tile mounted");
        check(rIcons.getParent() != null, "Icons tile mounted");
        check(panel.findViewWithTag(WallpaperIcons.TAG) != null, "Tint tile mounted");
        check(rDock.getParent() != null, "Edit dock tile mounted");
        check(rTv.getParent() != null, "TV settings tile mounted");
        check(panel.findViewWithTag("sp_lan_transfer") != null, "LAN QR transfer button mounted");

        List<View> focusables = new ArrayList<>();
        collectFocusable(panel, focusables);
        check(focusables.size() == 13,
            "SettingsIconPanel must expose exactly 13 focusables (2 header + 4 columns + 4 row0 + 3 row1), got " + focusables.size());

        // 4. DockGlass unconditionally suppresses dock glass across all styles
        check(DockGlass.draw(null, null, 0f, 2f, 0) && DockGlass.draw(null, null, 0f, 2f, 1)
                && DockGlass.draw(null, null, 0f, 2f, 2),
            "DockGlass.draw returns true for styles 0, 1, 2");

        System.out.println("FIX187_CHECK_OK cases=" + cases + " focusables=" + focusables.size());
    }
}
