package local.launcherfix;

import android.content.Context;
import android.content.SharedPreferences;

/** One visual configuration; no low-memory mode or mode selector. */
public final class SingleMode {
    public static final String MIGRATION_KEY = "single_mode_migration";
    private SingleMode() {}

    public static void initialize(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences("launcher_settings", 0);
        int migration = prefs.getInt(MIGRATION_KEY, 0);
        boolean first = migration < 1;
        boolean migrateGlass = migration < 2
            || prefs.getInt("dock_style", 1) == 0
            || prefs.getInt("tile_style", 1) == 0
            || prefs.getInt("clock_style", 1) == 0;
        boolean legacy = prefs.contains("launcher_lite_mode");
        if (!first && !legacy && !migrateGlass) return;
        SharedPreferences.Editor editor = prefs.edit().remove("launcher_lite_mode");
        if (first) {
            // The user chose full effects. Preserve unrelated settings, including
            // an explicitly saved reduced-motion accessibility preference.
            editor.putBoolean("animations", true)
                .putBoolean("advanced_effects", true)
                .putBoolean("focus_overshoot", true);
        }
        if (migrateGlass) {
            if (prefs.getInt("dock_style", 0) == 0) editor.putInt("dock_style", 1);
            if (prefs.getInt("tile_style", 0) == 0) editor.putInt("tile_style", 1);
            if (prefs.getInt("clock_style", 0) == 0) editor.putInt("clock_style", 1);
        }
        if (first || migrateGlass) {
            editor.putInt(MIGRATION_KEY, 2)
                .putLong("settings_revision", prefs.getLong("settings_revision", 0) + 1);
        }
        editor.apply();
    }

    public static float factor(int width) {
        return Math.min(.55f, 864f / Math.max(1, width));
    }
}
