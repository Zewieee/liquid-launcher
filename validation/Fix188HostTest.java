package local.launcherfix;

import android.content.Context;
import com.gathin.tvhome.WallPickers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.188:
 * Trim wallpaper picker styles in WallpaperPopup (WallPickers / AvantGardePickers)
 * to ONLY the two native pickers: Slices ("slices") and Matrix ("geometric" / WallPickers$Geo),
 * removing the 4 extra AvantGardePickers modes and unused StageView renderer.
 */
public final class Fix188HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix188HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. ALL_KEYS strictly trimmed to ["slices", "geometric"]
        check(AvantGardePickers.ALL_KEYS != null, "ALL_KEYS must not be null");
        check(AvantGardePickers.ALL_KEYS.length == 2,
            "ALL_KEYS must have exactly 2 pickers (slices + geometric), got " + AvantGardePickers.ALL_KEYS.length);
        check("slices".equals(AvantGardePickers.KEY_SLICES), "KEY_SLICES must be slices");
        check("geometric".equals(AvantGardePickers.KEY_GEOMETRIC), "KEY_GEOMETRIC must be geometric");
        check("slices".equals(AvantGardePickers.ALL_KEYS[0]),
            "ALL_KEYS[0] must be slices, got " + AvantGardePickers.ALL_KEYS[0]);
        check("geometric".equals(AvantGardePickers.ALL_KEYS[1]),
            "ALL_KEYS[1] must be geometric, got " + AvantGardePickers.ALL_KEYS[1]);

        // 2. Bilingual labels for the 2 retained pickers and fallback for removed/unknown keys
        check("Slices".equals(AvantGardePickers.label("slices", false)),
            "EN label for slices, got " + AvantGardePickers.label("slices", false));
        check("L\u00e1t c\u1eaft".equals(AvantGardePickers.label("slices", true)),
            "VI label for slices, got " + AvantGardePickers.label("slices", true));
        check("Matrix".equals(AvantGardePickers.label("geometric", false)),
            "EN label for geometric must be Matrix, got " + AvantGardePickers.label("geometric", false));
        check("Ma tr\u1eadn".equals(AvantGardePickers.label("geometric", true)),
            "VI label for geometric must be Ma tr\u1eadn, got " + AvantGardePickers.label("geometric", true));

        String[] removedKeys = new String[]{
            "shattered-prism",
            "vinyl-hologram",
            "liquid-metaball",
            "quantum-helix",
            "",
            null
        };
        for (String key : removedKeys) {
            check("Slices".equals(AvantGardePickers.label(key, false)),
                "removed/unknown key " + key + " EN label must fall back to Slices, got " + AvantGardePickers.label(key, false));
            check("L\u00e1t c\u1eaft".equals(AvantGardePickers.label(key, true)),
                "removed/unknown key " + key + " VI label must fall back to L\u00e1t c\u1eaft, got " + AvantGardePickers.label(key, true));
            check(AvantGardePickers.modeForKey(key) == 0,
                "modeForKey(" + key + ") must be 0, got " + AvantGardePickers.modeForKey(key));
            check(AvantGardePickers.make(key, null, null, 8, 0, 1920, 1080) == null,
                "make(" + key + ") must return null");
        }
        check(AvantGardePickers.modeForKey("slices") == 0, "modeForKey(slices) must be 0");
        check(AvantGardePickers.modeForKey("geometric") == 0, "modeForKey(geometric) must be 0");
        check(AvantGardePickers.make("slices", null, null, 8, 0, 1920, 1080) == null,
            "make(slices) must return null");
        check(AvantGardePickers.make("geometric", null, null, 8, 0, 1920, 1080) == null,
            "make(geometric) must return null");

        // 3. Smali ABI contract intact for WallPickers.smali
        Field allKeysField = AvantGardePickers.class.getField("ALL_KEYS");
        check(allKeysField.getType() == String[].class, "ALL_KEYS ABI type must remain String[]");
        Method labelMethod = AvantGardePickers.class.getMethod("label", String.class, boolean.class);
        check(labelMethod.getReturnType() == String.class, "label ABI return type must remain String");
        Method makeMethod = AvantGardePickers.class.getMethod(
            "make", String.class, Context.class, WallPickers.Host.class,
            int.class, int.class, int.class, int.class);
        check(makeMethod.getReturnType() == WallPickers.Picker.class,
            "make ABI return type must remain WallPickers.Picker");

        // 4. Source & smali invariants
        Path srcFile = Paths.get("src", "local", "launcherfix", "AvantGardePickers.java");
        if (requireFiles || Files.isRegularFile(srcFile)) {
            String src = new String(Files.readAllBytes(srcFile), StandardCharsets.UTF_8);
            check(!src.contains("StageView"), "AvantGardePickers must remove dead StageView renderer");
            check(!src.contains("shattered-prism"), "AvantGardePickers must remove shattered-prism");
            check(!src.contains("vinyl-hologram"), "AvantGardePickers must remove vinyl-hologram");
            check(!src.contains("liquid-metaball"), "AvantGardePickers must remove liquid-metaball");
            check(!src.contains("quantum-helix"), "AvantGardePickers must remove quantum-helix");
            check(!src.contains("MODE_SHATTERED_PRISM"), "AvantGardePickers must remove MODE_SHATTERED_PRISM");
            check(!src.contains("MODE_VINYL_HOLOGRAM"), "AvantGardePickers must remove MODE_VINYL_HOLOGRAM");
            check(!src.contains("MODE_LIQUID_METABALL"), "AvantGardePickers must remove MODE_LIQUID_METABALL");
            check(!src.contains("MODE_QUANTUM_HELIX"), "AvantGardePickers must remove MODE_QUANTUM_HELIX");
            check(src.contains("\"slices\""), "AvantGardePickers must retain slices key");
            check(src.contains("\"geometric\""), "AvantGardePickers must retain geometric key for WallPickers$Geo");

            Path wallPickersSmali = Paths.get("work", "smali", "com", "gathin", "tvhome", "WallPickers.smali");
            if (requireFiles || Files.isRegularFile(wallPickersSmali)) {
                String smali = new String(Files.readAllBytes(wallPickersSmali), StandardCharsets.UTF_8);
                check(smali.contains("Llocal/launcherfix/AvantGardePickers;->ALL_KEYS:[Ljava/lang/String;"),
                    "WallPickers.smali must load ALL_KEYS from AvantGardePickers");
                check(smali.contains("const-string v0, \"geometric\""),
                    "WallPickers.smali must dispatch geometric to WallPickers$Geo");
                check(smali.contains("Lcom/gathin/tvhome/WallPickers$Geo;"),
                    "WallPickers.smali must instantiate WallPickers$Geo");
            }
        }

        System.out.println("FIX188_HOST_TEST_OK passed=" + passed);
    }
}
