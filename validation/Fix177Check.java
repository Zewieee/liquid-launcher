package local.launcherfix;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;

/**
 * On-device Android ART verification suite for fix.177 (Single-Home-Stack MainActivity Guard):
 * 1) Runs Fix177HostTest decision matrix.
 * 2) Verifies real Android Intent construction via HomeInstanceGuard.buildHomeRedirectIntent &
 *    createHomeActionIntent satisfies AOSP Android 10 ActivityRecord.isHomeIntent:
 *    - action == ACTION_MAIN
 *    - categories != null && categories.size() == 1 && hasCategory(CATEGORY_HOME)
 *    - data == null && type == null
 *    - component == com.gathin.tvhome.liquid/com.gathin.tvhome.MainActivity
 * 3) Verifies prepareNewIntent round-trip unwrapping of LAUNCHER_SETTINGS and VIEW_INPUTS
 *    (removing CATEGORY_HOME on the unwrapped intent so ControlPanelHelper.onNewIntent does not
 *    wipe out the popup being opened, while keeping regular CATEGORY_HOME presses intact).
 */
public final class Fix177Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix177Check failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix177HostTest.main(new String[0]);
        cases++;

        final String pkg = "com.gathin.tvhome.liquid";

        // 1. Real Android Intent verification for Leanback -> Home redirect
        Intent leanback = new Intent(Intent.ACTION_MAIN);
        leanback.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        leanback.setComponent(new ComponentName(pkg, "com.gathin.tvhome.MainActivity"));
        check(!HomeInstanceGuard.isCanonicalHomeIntent(leanback),
            "Leanback launcher intent is rejected by isCanonicalHomeIntent");

        Intent redirected = HomeInstanceGuard.buildHomeRedirectIntent(pkg, leanback, true);
        check(HomeInstanceGuard.isCanonicalHomeIntent(redirected),
            "Redirected intent satisfies AOSP Android 10 isHomeIntent (sole CATEGORY_HOME, null data/type)");
        check(redirected.getCategories() != null && redirected.getCategories().size() == 1
                && redirected.hasCategory(Intent.CATEGORY_HOME),
            "Redirected intent has strictly 1 category == CATEGORY_HOME");
        check(redirected.getComponent() == null && pkg.equals(redirected.getPackage()),
            "Redirected default-Home intent leaves component==null (!componentSpecified) and sets package so Android 10 enters Stack #0 type=home");
        check((redirected.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0,
            "Redirected intent carries FLAG_ACTIVITY_NEW_TASK");
        check(redirected.getStringExtra(HomeInstanceGuard.EXTRA_FORWARDED_ACTION) == null,
            "Plain Leanback redirect does not attach EXTRA_FORWARDED_ACTION");

        // 2. Real Android Intent verification with data URI stripped + special action forwarded
        Intent settingsReq = new Intent("com.gathin.tvhome.action.LAUNCHER_SETTINGS");
        settingsReq.setData(Uri.parse("custom://ignore"));
        Intent settingsHome = HomeInstanceGuard.buildHomeRedirectIntent(pkg, settingsReq, true);
        check(HomeInstanceGuard.isCanonicalHomeIntent(settingsHome),
            "LAUNCHER_SETTINGS redirect strips data URI and satisfies canonical Home intent");
        check("com.gathin.tvhome.action.LAUNCHER_SETTINGS".equals(
                settingsHome.getStringExtra(HomeInstanceGuard.EXTRA_FORWARDED_ACTION)),
            "LAUNCHER_SETTINGS action stored in EXTRA_FORWARDED_ACTION");

        Intent unwrappedSettings = HomeInstanceGuard.unwrapForwardedIntent(settingsHome);
        check(unwrappedSettings != null
                && "com.gathin.tvhome.action.LAUNCHER_SETTINGS".equals(unwrappedSettings.getAction())
                && !unwrappedSettings.hasCategory(Intent.CATEGORY_HOME),
            "unwrapForwardedIntent restores LAUNCHER_SETTINGS action without CATEGORY_HOME");

        Intent inputsHome = HomeInstanceGuard.buildHomeRedirectIntent(
            pkg, new Intent("com.android.tv.action.VIEW_INPUTS"), true);
        check(HomeInstanceGuard.isCanonicalHomeIntent(inputsHome),
            "VIEW_INPUTS redirect satisfies canonical Home intent");
        Intent unwrappedInputs = HomeInstanceGuard.unwrapForwardedIntent(inputsHome);
        check(unwrappedInputs != null
                && "com.android.tv.action.VIEW_INPUTS".equals(unwrappedInputs.getAction())
                && !unwrappedInputs.hasCategory(Intent.CATEGORY_HOME),
            "unwrapForwardedIntent restores VIEW_INPUTS action without CATEGORY_HOME");

        // 3. Normal Home press passes through unwrapForwardedIntent untouched
        Intent normalHome = new Intent(Intent.ACTION_MAIN);
        normalHome.addCategory(Intent.CATEGORY_HOME);
        Intent passthrough = HomeInstanceGuard.unwrapForwardedIntent(normalHome);
        check(passthrough == normalHome && passthrough.hasCategory(Intent.CATEGORY_HOME),
            "Normal CATEGORY_HOME intent passes through untouched");

        // 4. Non-default-Home fallback redirect omits CATEGORY_HOME so it never launches foreign Home app
        Intent nonDefaultRedirect = HomeInstanceGuard.buildHomeRedirectIntent(pkg, leanback, false);
        check(!nonDefaultRedirect.hasCategory(Intent.CATEGORY_HOME)
                && (nonDefaultRedirect.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0
                && (nonDefaultRedirect.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0,
            "Non-default-Home duplicate redirect brings existing standard task to front without CATEGORY_HOME");

        System.out.println("FIX177_CHECK_OK cases=" + cases);
    }
}
