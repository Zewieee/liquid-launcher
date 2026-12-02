package local.launcherfix;

import java.util.Locale;

/**
 * Pure security & schema policy for Liquid Launcher JSON Backup / Restore (zero Android deps).
 * Enforces an explicit allowlist of non-secret preference stores and a defense-in-depth
 * key denylist so tokens, cookies, and ADB RSA private keys are never exported or imported.
 */
final class LauncherBackupPolicy {
    static final String SCHEMA = "liquid-launcher-backup";
    static final int VERSION = 1;
    static final int MAX_BACKUP_BYTES = 1024 * 1024;
    static final int MAX_ORDER_BYTES = 262_144;
    static final String BACKUP_FILENAME = "LiquidLauncher-backup.json";

    static final String[] ALLOWED_STORES = {
        "launcher_settings",
        "launcher_font",
        "crystal_ui_sound",
        "wallpaper_icon_theme",
        "wallpaper_collections",
        "wallpaper_rotation",
        "live_wallpaper",
        "liquid_music_stage",
        "liquid_lyric_choices",
        "liquid_lyric_offsets"
    };

    private static final String[] FORBIDDEN_KEY_FRAGMENTS = {
        "token", "cookie", "secret", "private", "sp_dc", "password", "auth", "rsa_"
    };

    private LauncherBackupPolicy() {}

    static boolean isAllowedPrefStore(String storeName) {
        if (storeName == null || storeName.isEmpty()) return false;
        for (String allowed : ALLOWED_STORES) {
            if (allowed.equals(storeName)) return true;
        }
        return false;
    }

    static boolean isAllowedPrefKey(String key) {
        if (key == null || key.isEmpty() || key.length() > 256) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (Character.isISOControl(c)) return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String bad : FORBIDDEN_KEY_FRAGMENTS) {
            if (lower.contains(bad)) return false;
        }
        return true;
    }

    static boolean isValidOrderText(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_ORDER_BYTES) return false;
        if (!text.startsWith("tvhome-order 1")) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\n' && c != '\r' && c != '\t' && Character.isISOControl(c)) return false;
        }
        return true;
    }
}
