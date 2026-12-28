package local.launcherfix;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Looper;
import com.gathin.tvhome.WallPickers;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * On-device Android ART verification suite for fix.188:
 * 1) Runs Fix188HostTest invariants.
 * 2) Exercises AvantGardePickers.make() with a live Android Context and non-null WallPickers.Host
 *    across all retained and removed keys to confirm zero StageView instantiation or crash.
 * 3) Verifies ALL_KEYS uniqueness, non-empty values, and single-column menu sizing (<= 6).
 */
public final class Fix188Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix188Check failed: " + msg);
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
        return (Context) getSysCtx.invoke(thread);
    }

    public static void main(String[] args) throws Exception {
        cases = 0;
        Fix188HostTest.main(new String[0]);
        cases++;

        Context ctx = resolveSystemContext();
        WallPickers.Host host = new WallPickers.Host() {
            @Override public void backdrop(Bitmap bitmap) {}
            @Override public void choose(int index) {}
            @Override public void hold(int index) {}
            @Override public boolean inUse(int index) { return index == 0; }
        };

        // Live Context + non-null Host must never instantiate StageView for any key
        String[] allProbes = new String[]{
            "slices",
            "geometric",
            "shattered-prism",
            "vinyl-hologram",
            "liquid-metaball",
            "quantum-helix",
            "unknown-key",
            null
        };
        for (String key : allProbes) {
            WallPickers.Picker created = AvantGardePickers.make(key, ctx, host, 12, 0, 1920, 1080);
            check(created == null, "make(" + key + ") with live Context/Host must return null");
        }

        // Uniqueness & single-column menu bound
        String[] keys = AvantGardePickers.ALL_KEYS;
        check(keys.length == 2 && keys.length <= 6, "ALL_KEYS size must fit 1-column menu, got " + keys.length);
        Set<String> unique = new HashSet<>();
        for (String k : keys) {
            check(k != null && !k.isEmpty(), "ALL_KEYS entry must be non-empty");
            check(unique.add(k), "Duplicate picker key: " + k);
            String en = AvantGardePickers.label(k, false);
            String vi = AvantGardePickers.label(k, true);
            check(en != null && !en.isEmpty(), "EN label non-empty for " + k);
            check(vi != null && !vi.isEmpty(), "VI label non-empty for " + k);
        }

        System.out.println("FIX188_CHECK_OK cases=" + cases
            + " keys=" + keys[0] + "," + keys[1]
            + " en=" + AvantGardePickers.label(keys[0], false) + "|" + AvantGardePickers.label(keys[1], false)
            + " vi=" + AvantGardePickers.label(keys[0], true) + "|" + AvantGardePickers.label(keys[1], true));
    }
}
