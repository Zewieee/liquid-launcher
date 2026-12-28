package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.187:
 * 1) Brighter luminous frosted glass for Control Center (WallpaperTheme + ReferenceControlPanel text shadow).
 * 2) Complete removal of UI sound engine (CrystalSoundEngine audio, sfx_steam WAVs, SOUND tile,
 *    crystal_ui_sound backup store) and dock Audio Output button (AudioOutput / TAG_DOCK_AUDIO).
 * 3) Removal of Dock Glass UI (SettingsIconPanel OPACITY dockChips, Control Center Thanh Dock / DockPopup tile,
 *    DockGlass unconditional no-band return, and fallback layout hiding).
 * 4) Removal of Reduce Motion (animationsRow) and Reduce Effects (advancedRow) buttons from SettingsIconPanel
 *    and fallback activity_launcher_settings layout, rebalancing the 7 remaining tiles cleanly.
 */
public final class Fix187HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix187HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Backup policy drops dead crystal_ui_sound store
        check(LauncherBackupPolicy.ALLOWED_STORES.length == 8,
            "8 whitelisted backup pref stores after removing crystal_ui_sound, got " + LauncherBackupPolicy.ALLOWED_STORES.length);
        check(!LauncherBackupPolicy.isAllowedPrefStore("crystal_ui_sound"),
            "crystal_ui_sound must no longer be in backup allowlist");

        // 2. CrystalSoundEngine audio is permanently off (silent no-op)
        check(CrystalSoundEngine.getMode(null) == CrystalSoundEngine.MODE_OFF,
            "CrystalSoundEngine.getMode(null) must return MODE_OFF, got " + CrystalSoundEngine.getMode(null));

        // 3. DockGlass always suppresses the legacy dock glass band for every style (0, 1, 2)
        check(DockGlass.draw(null, null, 0f, 1f, 0), "DockGlass.draw must suppress style=0");
        check(DockGlass.draw(null, null, 0f, 1f, 1), "DockGlass.draw must suppress style=1");
        check(DockGlass.draw(null, null, 0f, 1f, 2), "DockGlass.draw must suppress style=2");

        // 4. Source & asset invariants
        Path srcDir = Paths.get("src", "local", "launcherfix");
        if (requireFiles || Files.isDirectory(srcDir)) {
            check(!Files.exists(Paths.get("work", "assets", "sfx_steam")),
                "work/assets/sfx_steam WAV pack must be completely removed");
            check(!Files.exists(srcDir.resolve("AudioOutput.java")),
                "AudioOutput.java must be completely removed");

            String soundSrc = new String(Files.readAllBytes(srcDir.resolve("CrystalSoundEngine.java")), StandardCharsets.UTF_8);
            check(!soundSrc.contains("SoundPool"), "CrystalSoundEngine must not import or use SoundPool");
            check(!soundSrc.contains("SFX_WORKER"), "CrystalSoundEngine must not spawn SFX_WORKER thread");
            check(!soundSrc.contains("synthCrystalTick"), "CrystalSoundEngine must not contain procedural WAV synths");
            check(!soundSrc.contains("copySteamAssets"), "CrystalSoundEngine must not copy sfx_steam assets");
            check(!soundSrc.contains("showSoundPackDialog"), "CrystalSoundEngine must not host sound pack picker");
            check(soundSrc.contains("attachTransitionSetting"), "CrystalSoundEngine keeps wallpaper transition setting");
            check(soundSrc.contains("attachAmbientSetting"), "CrystalSoundEngine keeps ambient screensaver setting");

            String helperSrc = new String(Files.readAllBytes(srcDir.resolve("ControlPanelHelper.java")), StandardCharsets.UTF_8);
            check(!helperSrc.contains("AudioOutput.show"), "ControlPanelHelper must not wire AudioOutput dock button");
            check(!helperSrc.contains("btnAudio"), "ControlPanelHelper dock must not create btnAudio");

            String refSrc = new String(Files.readAllBytes(srcDir.resolve("ReferenceControlPanel.java")), StandardCharsets.UTF_8);
            check(!refSrc.contains("TAG_DOCK_CARD"), "ReferenceControlPanel must not include Thanh Dock glass popup button");
            check(!refSrc.contains("callOpenDock"), "ReferenceControlPanel must not open DockPopup");
            check(refSrc.contains("ClearGlass.shadow("), "ReferenceControlPanel adds legibility shadow on brighter glass");

            String settingsSrc = new String(Files.readAllBytes(srcDir.resolve("SettingsIconPanel.java")), StandardCharsets.UTF_8);
            check(!settingsSrc.contains("dockChips"), "SettingsIconPanel must not mount dockChips opacity bar");
            check(!settingsSrc.contains("animationsRow"), "SettingsIconPanel must not mount animationsRow toggle");
            check(!settingsSrc.contains("advancedRow"), "SettingsIconPanel must not mount advancedRow toggle");
            check(!settingsSrc.contains("TAG_SETTING"), "SettingsIconPanel must not mount sound setting tile");
            check(!settingsSrc.contains("OPACITY"), "SettingsIconPanel removes OPACITY mode");
            check(!settingsSrc.contains("ANIMATION"), "SettingsIconPanel removes ANIMATION mode");
            check(!settingsSrc.contains("EFFECTS"), "SettingsIconPanel removes EFFECTS mode");
            check(!settingsSrc.contains("SOUND"), "SettingsIconPanel removes SOUND mode");

            String themeSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperTheme.java")), StandardCharsets.UTF_8);
            check(!themeSrc.contains("color(152,"), "WallpaperTheme must no longer use heavy alpha=152 dark bottom");
            check(!themeSrc.contains(",.09f)"), "WallpaperTheme must no longer use near-black v=0.09 bottom");
            check(!themeSrc.contains(",.19f)"), "WallpaperTheme must no longer use dark v=0.19 middle");

            Path layoutPath = Paths.get("work", "res", "layout", "activity_launcher_settings.xml");
            if (requireFiles || Files.isRegularFile(layoutPath)) {
                String xml = new String(Files.readAllBytes(layoutPath), StandardCharsets.UTF_8);
                check(xml.contains("android:id=\"@id/animationsChoice\" android:visibility=\"gone\""),
                    "activity_launcher_settings hides animationsChoice");
                check(xml.contains("android:id=\"@id/advancedChoice\" android:visibility=\"gone\""),
                    "activity_launcher_settings hides advancedChoice");
                check(xml.contains("android:visibility=\"gone\"") && xml.contains("@string/dock_opacity_label")
                    && xml.indexOf("android:visibility=\"gone\"") < xml.indexOf("@string/dock_opacity_label"),
                    "activity_launcher_settings hides dock_opacity_label");
            }
        }

        System.out.println("FIX187_HOST_TEST_OK passed=" + passed);
    }
}
