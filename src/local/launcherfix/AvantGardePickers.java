package local.launcherfix;

import android.content.Context;
import com.gathin.tvhome.WallPickers;

/**
 * Wallpaper picker registry backing WallPickers.smali.
 * Keeps only the two native pickers: Slices (WallpaperPopup$SliceStrip)
 * and Matrix ("geometric" -> WallPickers$Geo 3-row hex honeycomb grid).
 */
public final class AvantGardePickers {
    public static final String KEY_SLICES = "slices";
    public static final String KEY_GEOMETRIC = "geometric";

    public static final String[] ALL_KEYS = new String[]{
        KEY_SLICES,
        KEY_GEOMETRIC
    };

    private AvantGardePickers() {
    }

    public static String label(String key, boolean vi) {
        if (KEY_GEOMETRIC.equals(key)) {
            return vi ? "Ma tr\u1eadn" : "Matrix";
        }
        return vi ? "L\u00e1t c\u1eaft" : "Slices";
    }

    public static int modeForKey(String key) {
        return 0;
    }

    public static WallPickers.Picker make(
            String key,
            Context context,
            WallPickers.Host host,
            int count,
            int current,
            int screenW,
            int screenH) {
        return null;
    }
}
