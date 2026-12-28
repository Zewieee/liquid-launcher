package local.launcherfix;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import com.gathin.tvhome.MainActivity;
import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Prevents dual MainActivity instances across Android 10+ HOME vs STANDARD ActivityStacks
 * while keeping launchMode="singleTask" intact for startActivityForResult pickers.
 *
 * On Android 10 (AOSP ActivityRecord.isHomeIntent), an Intent only enters Stack #0 (type=home)
 * when action == ACTION_MAIN, categories.size() == 1 && hasCategory(CATEGORY_HOME), and
 * data == null && type == null. Launches via CATEGORY_LEANBACK_LAUNCHER, explicit ComponentName
 * without CATEGORY_HOME, or custom actions (LAUNCHER_SETTINGS / VIEW_INPUTS) otherwise spawn a
 * second MainActivity on type=standard, doubling views and adding ~35 MB PSS.
 */
public final class HomeInstanceGuard {
    public static final String EXTRA_FORWARDED_ACTION = "local.launcherfix.FORWARDED_ACTION";
    private static final String ACTION_LAUNCHER_SETTINGS = "com.gathin.tvhome.action.LAUNCHER_SETTINGS";
    private static final String ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS";
    private static final String MAIN_ACTIVITY_CLASS = "com.gathin.tvhome.MainActivity";
    private static final long REDIRECT_COOLDOWN_MS = 400L;

    private static final Object LOCK = new Object();
    private static final WeakHashMap<MainActivity, Boolean> REDIRECTED = new WeakHashMap<>();
    private static WeakReference<MainActivity> sPrimary;
    private static long sLastRedirectUptimeMs = -10_000L;

    private HomeInstanceGuard() {}

    static boolean isCanonicalHomeIntentData(String action, Set<String> categories, boolean hasDataOrType) {
        return Intent.ACTION_MAIN.equals(action)
            && categories != null
            && categories.size() == 1
            && categories.contains(Intent.CATEGORY_HOME)
            && !hasDataOrType;
    }

    static boolean isCanonicalHomeIntent(Intent intent) {
        if (intent == null) return false;
        boolean hasDataOrType = intent.getData() != null || intent.getType() != null;
        return isCanonicalHomeIntentData(intent.getAction(), intent.getCategories(), hasDataOrType);
    }

    static String sanitizeForwardedAction(String action) {
        if (ACTION_LAUNCHER_SETTINGS.equals(action) || ACTION_VIEW_INPUTS.equals(action)) {
            return action;
        }
        return null;
    }

    static void resetRedirectCooldownForTest() {
        synchronized (LOCK) {
            sLastRedirectUptimeMs = -10_000L;
        }
    }

    static boolean decideRedirectForTest(boolean canonicalHome, boolean hasOtherLivePrimary,
                                         boolean defaultHomeApp, long nowUptimeMs) {
        synchronized (LOCK) {
            return decideRedirectLocked(canonicalHome, hasOtherLivePrimary, defaultHomeApp, nowUptimeMs);
        }
    }

    private static boolean decideRedirectLocked(boolean canonicalHome, boolean hasOtherLivePrimary,
                                                boolean defaultHomeApp, long nowUptimeMs) {
        if (canonicalHome) {
            return false;
        }
        if (hasOtherLivePrimary) {
            sLastRedirectUptimeMs = nowUptimeMs;
            return true;
        }
        if (defaultHomeApp) {
            if (nowUptimeMs - sLastRedirectUptimeMs < REDIRECT_COOLDOWN_MS) {
                // Fail-open safety if a modified ROM refused CATEGORY_HOME on cold start.
                return false;
            }
            sLastRedirectUptimeMs = nowUptimeMs;
            return true;
        }
        return false;
    }

    static boolean isDefaultHomeApp(Context context) {
        if (context == null) return false;
        try {
            String pkg = context.getPackageName();
            if (pkg == null || pkg.isEmpty()) return false;
            PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            Intent probe = new Intent(Intent.ACTION_MAIN);
            probe.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null && pkg.equals(ri.activityInfo.packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Intent buildHomeRedirectIntent(String pkg, Intent incoming, boolean defaultHome) {
        String forwarded = null;
        if (incoming != null) {
            forwarded = sanitizeForwardedAction(incoming.getAction());
            if (forwarded == null) {
                try {
                    forwarded = sanitizeForwardedAction(incoming.getStringExtra(EXTRA_FORWARDED_ACTION));
                } catch (Throwable ignored) {}
            }
        }
        if (defaultHome) {
            // CRITICAL (AOSP Android 10 ActivityStarter): component MUST be null (!componentSpecified)
            // so resolveActivityType classifies the intent as ACTIVITY_TYPE_HOME (Stack #0 type=home).
            // Using setComponent() sets componentSpecified=true which forces ACTIVITY_TYPE_STANDARD!
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setPackage(pkg);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (forwarded != null) {
                home.putExtra(EXTRA_FORWARDED_ACTION, forwarded);
            }
            return home;
        }
        Intent std = new Intent(forwarded != null ? forwarded : Intent.ACTION_MAIN);
        std.setComponent(new ComponentName(pkg, MAIN_ACTIVITY_CLASS));
        std.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return std;
    }

    /** Builds a Home-stack-safe Intent for QuickSettingsActivity, InputsRequestActivity, and RemoteKeys. */
    public static Intent createHomeActionIntent(Context context, String action) {
        String pkg = context != null ? context.getPackageName() : "com.gathin.tvhome.liquid";
        Intent raw = action != null ? new Intent(action) : new Intent(Intent.ACTION_MAIN);
        return buildHomeRedirectIntent(pkg, raw, isDefaultHomeApp(context));
    }

    static Intent unwrapForwardedIntent(Intent intent) {
        if (intent == null) return null;
        String forwarded = null;
        try {
            forwarded = sanitizeForwardedAction(intent.getStringExtra(EXTRA_FORWARDED_ACTION));
        } catch (Throwable ignored) {}
        if (forwarded == null) return intent;
        return new Intent(forwarded);
    }

    private static boolean isAlive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void finishDuplicateQuietly(Activity activity) {
        if (activity == null) return;
        try {
            activity.overridePendingTransition(0, 0);
        } catch (Throwable ignored) {}
        try {
            if (activity.isTaskRoot()) {
                activity.finishAndRemoveTask();
            } else {
                activity.finish();
            }
        } catch (Throwable t) {
            try {
                activity.finish();
            } catch (Throwable ignored) {}
        }
        try {
            activity.overridePendingTransition(0, 0);
        } catch (Throwable ignored) {}
    }

    /**
     * Called right after super.onCreate(savedInstanceState) and BEFORE setContentView.
     * Returns true when this instance is a non-Home duplicate that has been redirected and finished.
     */
    public static boolean interceptOnCreate(MainActivity self) {
        if (self == null) return false;
        Intent incoming = self.getIntent();
        boolean canonicalHome = isCanonicalHomeIntent(incoming);
        boolean defaultHome = isDefaultHomeApp(self);
        long now = SystemClock.uptimeMillis();

        MainActivity existing = null;
        boolean shouldRedirect;
        synchronized (LOCK) {
            MainActivity cur = sPrimary != null ? sPrimary.get() : null;
            if (cur != null && cur != self && isAlive(cur)) {
                existing = cur;
            }
            shouldRedirect = decideRedirectLocked(canonicalHome, existing != null, defaultHome, now);
            if (shouldRedirect) {
                REDIRECTED.put(self, Boolean.TRUE);
            } else {
                sPrimary = new WeakReference<>(self);
            }
        }

        if (shouldRedirect) {
            Context appCtx = self.getApplicationContext();
            Intent redirect = buildHomeRedirectIntent(self.getPackageName(), incoming, defaultHome);
            // CRITICAL: finish self FIRST via synchronous Binder IPC so ActivityTaskManager marks
            // r.finishing = true BEFORE startActivity(redirect) resolves the target singleTask record.
            // Otherwise system_server delivers NewIntentItem back onto this uninitialized duplicate!
            finishDuplicateQuietly(self);
            try {
                (appCtx != null ? appCtx : self).startActivity(redirect);
            } catch (Throwable ignored) {}
            return true;
        }

        // If a canonical Home stack instance is taking over from an old non-Home instance, close the old one.
        if (existing != null && existing != self) {
            finishDuplicateQuietly(existing);
        }
        Intent unwrapped = unwrapForwardedIntent(incoming);
        if (unwrapped != incoming && unwrapped != null) {
            self.setIntent(unwrapped);
        }
        return false;
    }

    /**
     * Called at the top of MainActivity.onDestroy().
     * Returns true if this instance short-circuited in onCreate before receivers/players were initialized.
     */
    public static boolean consumeRedirectedOnDestroy(MainActivity self) {
        if (self == null) return false;
        synchronized (LOCK) {
            MainActivity cur = sPrimary != null ? sPrimary.get() : null;
            if (cur == self) {
                sPrimary = null;
            }
            return Boolean.TRUE.equals(REDIRECTED.remove(self));
        }
    }

    /** Returns true if this MainActivity is a short-circuited duplicate or already finishing. */
    public static boolean isRedirectedDuplicate(MainActivity self) {
        if (self == null) return true;
        if (self.isFinishing() || self.isDestroyed()) return true;
        synchronized (LOCK) {
            return Boolean.TRUE.equals(REDIRECTED.get(self));
        }
    }

    /** Unwraps EXTRA_FORWARDED_ACTION inside MainActivity.onNewIntent before ControlPanelHelper runs. */
    public static Intent prepareNewIntent(MainActivity self, Intent intent) {
        if (self != null) {
            synchronized (LOCK) {
                if (isAlive(self)) {
                    sPrimary = new WeakReference<>(self);
                }
            }
        }
        Intent unwrapped = unwrapForwardedIntent(intent);
        if (self != null && unwrapped != intent && unwrapped != null) {
            self.setIntent(unwrapped);
        }
        return unwrapped;
    }
}
