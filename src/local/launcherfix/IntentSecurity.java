package local.launcherfix;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.net.Uri;

/**
 * Confused-Deputy & Intent-Redirection guards for exported launcher entrypoints
 * (AppLaunchActivity market://launch and RemoteKeys config-driven shortcuts).
 */
public final class IntentSecurity {
    private IntentSecurity() {}

    public static boolean isValidMarketUri(String scheme, String host, String targetPkg, String ownPkg) {
        if (!"market".equals(scheme) || !"launch".equals(host)) return false;
        if (!MediaSources.validPackage(targetPkg)) return false;
        return !targetPkg.equals(ownPkg);
    }

    public static boolean isSafeExternalTarget(String targetPkg, boolean exported, String permission, String ownPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        if (targetPkg.equals(ownPkg)) return true;
        if (!exported) return false;
        return permission == null || permission.isEmpty();
    }

    public static void startMarketActivitySafely(Activity caller, Intent target) {
        if (caller == null || target == null) return;
        Intent incoming = caller.getIntent();
        Uri uri = incoming == null ? null : incoming.getData();
        if (uri == null) return;
        String id = uri.getQueryParameter("id");
        String ownPkg = caller.getPackageName();
        if (!isValidMarketUri(uri.getScheme(), uri.getHost(), id, ownPkg)) return;
        startExternalActivitySafely(caller, target);
    }

    public static void startExternalActivitySafely(Context context, Intent target) {
        if (context == null || target == null) return;
        String ownPkg = context.getPackageName();
        PackageManager pm = context.getPackageManager();
        ComponentName comp = target.getComponent();
        try {
            ActivityInfo info;
            if (comp != null) {
                info = pm.getActivityInfo(comp, 0);
            } else {
                android.content.pm.ResolveInfo ri = pm.resolveActivity(target, 0);
                info = ri == null ? null : ri.activityInfo;
            }
            if (info == null || !isSafeExternalTarget(info.packageName, info.exported, info.permission, ownPkg)) {
                android.util.Log.w("IntentSecurity", "Blocked unsafe external activity launch: " + comp);
                return;
            }
            GenericMediaBrowser.clearPackageCooldown(info.packageName);
            context.startActivity(target);
        } catch (Exception ignored) {}
    }
}
