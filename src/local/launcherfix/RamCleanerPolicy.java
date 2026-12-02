package local.launcherfix;

/**
 * Pure protection & messaging policy for Smart Background RAM Cleaner (zero Android deps).
 * Ensures launcher, active playing/paused music app, active IME, and core Android TV services
 * are never killed when freeing background RAM on low-RAM TVs.
 */
final class RamCleanerPolicy {
    private static final String[] PROTECTED_PREFIXES = {
        "com.android.",
        "com.google.android.tv",
        "com.google.android.leanback",
        "com.google.android.inputmethod",
        "com.xiaomi.",
        "com.mitv.",
        "com.miui."
    };

    private static final String[] PROTECTED_EXACT = {
        "android",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.katniss",
        "com.google.android.webview",
        "com.google.android.ext.services"
    };

    private RamCleanerPolicy() {}

    static boolean shouldPreservePackage(String pkg, String launcherPkg, String activeMusicPkg, String activeImePkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals(launcherPkg)) return true;
        if (activeMusicPkg != null && !activeMusicPkg.isEmpty() && pkg.equals(activeMusicPkg)) return true;
        if (activeImePkg != null && !activeImePkg.isEmpty() && pkg.equals(activeImePkg)) return true;
        for (String exact : PROTECTED_EXACT) {
            if (exact.equals(pkg)) return true;
        }
        for (String prefix : PROTECTED_PREFIXES) {
            if (pkg.startsWith(prefix)) return true;
        }
        return false;
    }

    static String formatResultToast(long freedMb, long freeAfterMb, int pctFree, int closedApps,
                                    String protectedMusicLabel, boolean vi) {
        if (freeAfterMb < 0L) {
            return vi ? "Đã giải phóng bộ nhớ" : "Memory optimized";
        }
        StringBuilder sb = new StringBuilder();
        if (freedMb > 0L) {
            sb.append(vi ? "Đã dọn +" : "Freed +").append(freedMb).append(" MB");
        } else {
            sb.append(vi ? "Đã tối ưu RAM" : "RAM optimized");
        }
        if (closedApps > 0) {
            sb.append(" (").append(closedApps).append(vi ? " app nền)" : " bg apps)");
        }
        sb.append(" · ").append(vi ? "Trống " : "Free ").append(freeAfterMb).append(" MB");
        if (pctFree > 0) {
            sb.append(" (").append(pctFree).append("%)");
        }
        if (protectedMusicLabel != null && !protectedMusicLabel.isEmpty()) {
            sb.append(" · ").append(vi ? "Giữ " : "Kept ").append(protectedMusicLabel);
        }
        return sb.toString();
    }
}
