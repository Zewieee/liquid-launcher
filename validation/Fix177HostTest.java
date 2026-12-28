package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

/**
 * Pure-JVM host unit test suite for fix.177 (Single-Home-Stack MainActivity Guard):
 * 1) AOSP Android 10 ActivityRecord.isHomeIntent classification parity:
 *    only ACTION_MAIN + sole CATEGORY_HOME (categories.size() == 1) + null data/type is HOME stack.
 *    CATEGORY_LEANBACK_LAUNCHER, explicit MainActivity without categories, or multi-category intents
 *    are classified as non-canonical (STANDARD stack on Android 10).
 * 2) Decision matrix shouldRedirectToHome(...):
 *    - Normal Home launch -> false (stays in Stack #0 type=home).
 *    - Duplicate non-Home launch while primary is alive -> true (redirects to Home & finishes duplicate).
 *    - Cold non-Home launch when package IS default Home -> true (redirects once to Home stack),
 *      with 400ms anti-bounce fail-open guard if ROM rejected CATEGORY_HOME.
 *    - Cold non-Home launch when package is NOT default Home -> false (allows opening from app drawer!).
 * 3) Forwarded special action filtering (LAUNCHER_SETTINGS & VIEW_INPUTS preserved across redirect,
 *    arbitrary untrusted actions dropped).
 * 4) Smali & Manifest wiring verification (MainActivity keeps singleTask so startActivityForResult works,
 *    onCreate intercepts BEFORE setContentView, onDestroy short-circuits redirected duplicate before
 *    unregisterReceiver / wallpaperPlayer, onNewIntent unwraps forwarded actions, and QuickSettingsActivity
 *    / InputsRequestActivity / RemoteKeys build canonical Home intents).
 */
public final class Fix177HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix177HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Canonical AOSP Android 10 Home-stack intent classification
        check(HomeInstanceGuard.isCanonicalHomeIntentData(
                "android.intent.action.MAIN",
                Collections.singleton("android.intent.category.HOME"),
                false),
            "ACTION_MAIN + sole CATEGORY_HOME + no data/type is canonical Home stack intent");

        check(!HomeInstanceGuard.isCanonicalHomeIntentData(
                "android.intent.action.MAIN",
                Collections.singleton("android.intent.category.LEANBACK_LAUNCHER"),
                false),
            "CATEGORY_LEANBACK_LAUNCHER is NOT canonical Home stack intent");

        check(!HomeInstanceGuard.isCanonicalHomeIntentData(
                "android.intent.action.MAIN",
                null,
                false),
            "Bare explicit MainActivity (no categories) is NOT canonical Home stack intent");

        check(!HomeInstanceGuard.isCanonicalHomeIntentData(
                "android.intent.action.MAIN",
                new HashSet<String>(Arrays.asList(
                    "android.intent.category.HOME",
                    "android.intent.category.LEANBACK_LAUNCHER")),
                false),
            "2-category intent fails AOSP ActivityRecord.isHomeIntent (categories.size() == 1)");

        check(!HomeInstanceGuard.isCanonicalHomeIntentData(
                "android.intent.action.MAIN",
                Collections.singleton("android.intent.category.HOME"),
                true),
            "Intent with data/type fails AOSP ActivityRecord.isHomeIntent");

        check(!HomeInstanceGuard.isCanonicalHomeIntentData(
                "com.gathin.tvhome.action.LAUNCHER_SETTINGS",
                Collections.singleton("android.intent.category.HOME"),
                false),
            "Custom action is NOT canonical Home stack intent");

        // 2. Redirect decision matrix + 400ms anti-bounce fail-open guard
        HomeInstanceGuard.resetRedirectCooldownForTest();

        // Case A: Canonical Home launch -> never redirect
        check(!HomeInstanceGuard.decideRedirectForTest(true, false, true, 10_000L),
            "Canonical Home launch does not redirect");
        check(!HomeInstanceGuard.decideRedirectForTest(true, true, true, 10_000L),
            "Canonical Home launch takes over primary instead of redirecting away from Home stack");

        // Case B: Non-Home launch when another live primary MainActivity already exists -> ALWAYS redirect
        check(HomeInstanceGuard.decideRedirectForTest(false, true, true, 10_000L),
            "Non-Home launch with live primary on default-Home TV redirects");
        check(HomeInstanceGuard.decideRedirectForTest(false, true, false, 10_050L),
            "Non-Home launch with live primary even on non-default-Home TV redirects immediately");

        // Case C: Cold non-Home launch on non-default-Home TV (no primary yet) -> allow opening from app drawer!
        HomeInstanceGuard.resetRedirectCooldownForTest();
        check(!HomeInstanceGuard.decideRedirectForTest(false, false, false, 20_000L),
            "Cold Leanback launch when another launcher is default Home opens directly without redirecting");

        // Case D: Cold non-Home launch when Liquid Glass TV IS default Home -> redirect once, anti-bounce <400ms
        HomeInstanceGuard.resetRedirectCooldownForTest();
        check(HomeInstanceGuard.decideRedirectForTest(false, false, true, 30_000L),
            "Cold non-Home launch when default Home redirects into Stack #0 type=home");
        check(!HomeInstanceGuard.decideRedirectForTest(false, false, true, 30_150L),
            "Anti-bounce guard prevents redirect loop within 400ms if ROM rejected CATEGORY_HOME");
        check(HomeInstanceGuard.decideRedirectForTest(false, false, true, 30_500L),
            "Redirect re-arms cleanly after 400ms cooldown");
        HomeInstanceGuard.resetRedirectCooldownForTest();

        // 3. Forwarded special action allowlist
        check("com.gathin.tvhome.action.LAUNCHER_SETTINGS".equals(
                HomeInstanceGuard.sanitizeForwardedAction("com.gathin.tvhome.action.LAUNCHER_SETTINGS")),
            "LAUNCHER_SETTINGS action preserved across Home redirect");
        check("com.android.tv.action.VIEW_INPUTS".equals(
                HomeInstanceGuard.sanitizeForwardedAction("com.android.tv.action.VIEW_INPUTS")),
            "VIEW_INPUTS action preserved across Home redirect");
        check(HomeInstanceGuard.sanitizeForwardedAction("android.intent.action.MAIN") == null,
            "ACTION_MAIN is not wrapped as a forwarded special action");
        check(HomeInstanceGuard.sanitizeForwardedAction("evil.injected.ACTION") == null,
            "Unknown action is rejected by sanitizeForwardedAction");

        // 4. Null safety on headless JVM
        check(!HomeInstanceGuard.consumeRedirectedOnDestroy(null),
            "consumeRedirectedOnDestroy(null) returns false safely");
        check(HomeInstanceGuard.prepareNewIntent(null, null) == null,
            "prepareNewIntent(null, null) returns null safely");

        // 5. Source, Smali & Manifest verification
        Path mainSmali = Paths.get("work/smali/com/gathin/tvhome/MainActivity.smali");
        if (requireFiles || Files.exists(mainSmali)) {
            String smali = new String(Files.readAllBytes(mainSmali), StandardCharsets.UTF_8);
            int idxIntercept = smali.indexOf("HomeInstanceGuard;->interceptOnCreate(");
            int idxSetContent = smali.indexOf("invoke-virtual {v1, v0}, Landroid/app/Activity;->setContentView(I)V");
            check(idxIntercept > 0 && idxSetContent > idxIntercept,
                "MainActivity.onCreate calls HomeInstanceGuard.interceptOnCreate BEFORE setContentView");

            int idxConsumeDestroy = smali.indexOf("HomeInstanceGuard;->consumeRedirectedOnDestroy(");
            int idxUnregister = smali.indexOf("unregisterReceiver(Landroid/content/BroadcastReceiver;)V");
            check(idxConsumeDestroy > 0 && idxUnregister > idxConsumeDestroy,
                "MainActivity.onDestroy short-circuits redirected duplicate BEFORE unregisterReceiver / wallpaperPlayer");

            check(smali.contains("HomeInstanceGuard;->isRedirectedDuplicate(")
                    && smali.contains("HomeInstanceGuard;->prepareNewIntent("),
                "MainActivity.onNewIntent drops finishing/redirected duplicates and unwraps forwarded actions");

            String guardSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/HomeInstanceGuard.java")), StandardCharsets.UTF_8);
            int idxFinishDup = guardSrc.indexOf("finishDuplicateQuietly(self);");
            int idxStartRedir = guardSrc.indexOf(".startActivity(redirect);");
            check(idxFinishDup > 0 && idxStartRedir > idxFinishDup,
                "HomeInstanceGuard finishes duplicate Activity BEFORE startActivity(redirect) so ATMS skips r.finishing");

            String manifest = new String(Files.readAllBytes(Paths.get("work/AndroidManifest.xml")), StandardCharsets.UTF_8);
            check(manifest.contains("android:launchMode=\"singleTask\"")
                    && !manifest.contains("android:launchMode=\"singleInstance\""),
                "MainActivity preserves launchMode=singleTask so startActivityForResult (fonts/wallpapers/avatar) stays intact");

            String quickSmali = new String(Files.readAllBytes(Paths.get("work/smali/com/gathin/tvhome/QuickSettingsActivity.smali")), StandardCharsets.UTF_8);
            check(quickSmali.contains("HomeInstanceGuard;->createHomeActionIntent("),
                "QuickSettingsActivity builds canonical Home-stack intent via HomeInstanceGuard");

            String inputsSmali = new String(Files.readAllBytes(Paths.get("work/smali/com/gathin/tvhome/InputsRequestActivity.smali")), StandardCharsets.UTF_8);
            check(inputsSmali.contains("HomeInstanceGuard;->createHomeActionIntent("),
                "InputsRequestActivity builds canonical Home-stack intent via HomeInstanceGuard");

            String remoteSmali = new String(Files.readAllBytes(Paths.get("work/smali/com/gathin/tvhome/RemoteKeys.smali")), StandardCharsets.UTF_8);
            check(remoteSmali.contains("HomeInstanceGuard;->createHomeActionIntent("),
                "RemoteKeys builds canonical Home-stack intent via HomeInstanceGuard");
        }

        System.out.println("FIX177_HOST_TEST_OK passed=" + passed);
    }
}
