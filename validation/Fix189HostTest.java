package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM & ART host test suite for fix.189:
 * 1) Trimmed wallpaper transition list (WallpaperTransitionCrop.ALL_KEYS = 6 smooth transitions, <= 6 for 1-column menu).
 * 2) Smoother, slightly slower launcher animations across PopupOptimizer, ControlPanelHelper, MiniPlayer,
 *    RubyLyricsView, CrystalSoundEngine, and WallpaperMotion.
 * 3) Strict duplicate-image prevention in WallpaperCollectionHelper (scan dedup), WallpaperMedia (import dedup
 *    covering personal-* and all extensions, not only wp-*), and WallpaperGallery (picker dedup).
 */
public final class Fix189HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix189HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Trimmed wallpaper transitions: 6 clean, fluid transitions (1-column glass menu)
        String[] expectedKeys = new String[]{
            "random",
            "fade",
            "cinematic-drift",
            "glass-sweep",
            "soft-aperture",
            "aurora-silk"
        };
        check(WallpaperTransitionCrop.ALL_KEYS != null, "ALL_KEYS non-null");
        check(WallpaperTransitionCrop.ALL_KEYS.length == expectedKeys.length,
            "ALL_KEYS trimmed to " + expectedKeys.length + " smooth transitions, got " + WallpaperTransitionCrop.ALL_KEYS.length);
        for (int i = 0; i < expectedKeys.length; i++) {
            check(expectedKeys[i].equals(WallpaperTransitionCrop.ALL_KEYS[i]),
                "ALL_KEYS[" + i + "] expected " + expectedKeys[i] + ", got " + WallpaperTransitionCrop.ALL_KEYS[i]);
        }

        Set<String> allowedEffects = new HashSet<>(Arrays.asList(
            "fade", "cinematic-drift", "glass-sweep", "soft-aperture", "aurora-silk"));
        for (String effect : allowedEffects) {
            check(WallpaperTransitionCrop.resolveEffect(effect).equals(effect),
                "retained transition resolves to itself: " + effect);
            String shader = WallpaperTransitionCrop.customShader(effect);
            check(shader != null && shader.contains("gl_FragColor"),
                "retained transition provides valid GLSL shader: " + effect);
            check(WallpaperTransitionCrop.customPrep(effect) == null,
                "retained transition needs zero heavy prep FBO pass: " + effect);
            String en = WallpaperTransitionCrop.label(effect, false);
            String vi = WallpaperTransitionCrop.label(effect, true);
            check(en != null && !en.isEmpty() && vi != null && !vi.isEmpty(),
                "retained transition has EN/VI labels: " + effect);
        }

        String[] removedEffects = new String[]{
            "pocket-contagion",
            "pocket-outline",
            "ink-splash",
            "voronoi-shatter",
            "smoke",
            "heat-melt",
            "chromatic-bloom",
            "liquid-prism",
            "singularity",
            "hex-matrix"
        };
        for (String removed : removedEffects) {
            String resolved = WallpaperTransitionCrop.resolveEffect(removed);
            check(allowedEffects.contains(resolved),
                "removed transition " + removed + " must resolve to retained smooth set, got " + resolved);
            check(WallpaperTransitionCrop.customPrep(removed) == null,
                "removed transition prep shader deleted: " + removed);
            check(WallpaperTransitionCrop.customShader(removed) == null,
                "removed transition fragment shader deleted: " + removed);
        }

        String prevRandom = null;
        Set<String> seenRandom = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            String pick = WallpaperTransitionCrop.resolveEffect("random");
            check(allowedEffects.contains(pick), "random pick in retained set: " + pick);
            if (prevRandom != null) {
                check(!pick.equals(prevRandom), "random avoids consecutive duplicate: " + pick);
            }
            prevRandom = pick;
            seenRandom.add(pick);
        }
        check(seenRandom.size() >= 4, "random covers retained transitions, saw " + seenRandom.size());

        // 2. Slower, silkier wallpaper transition durations (WallpaperMotion)
        check(WallpaperMotion.durationNanos("fade") >= 1_200_000_000L
                && WallpaperMotion.durationNanos("fade") <= 1_450_000_000L,
            "fade duration slowed into 1.20-1.45s, got " + WallpaperMotion.durationNanos("fade"));
        check(WallpaperMotion.durationNanos("cinematic-drift") >= 1_200_000_000L,
            "cinematic-drift duration slowed >= 1.20s, got " + WallpaperMotion.durationNanos("cinematic-drift"));
        check(WallpaperMotion.durationNanos("soft-aperture") >= 1_200_000_000L,
            "soft-aperture duration slowed >= 1.20s, got " + WallpaperMotion.durationNanos("soft-aperture"));
        check(WallpaperMotion.durationNanos("glass-sweep") >= 1_300_000_000L,
            "glass-sweep duration slowed >= 1.30s, got " + WallpaperMotion.durationNanos("glass-sweep"));
        check(WallpaperMotion.durationNanos("aurora-silk") >= 1_550_000_000L,
            "aurora-silk duration slowed >= 1.55s, got " + WallpaperMotion.durationNanos("aurora-silk"));

        // 3. Source invariants for slowed smooth animations & strict duplicate prevention
        Path srcDir = Paths.get("src", "local", "launcherfix");
        if (requireFiles || Files.isDirectory(srcDir)) {
            String popupSrc = new String(Files.readAllBytes(srcDir.resolve("PopupOptimizer.java")), StandardCharsets.UTF_8);
            check(popupSrc.contains("0.16f, 0.88f, 0.24f, 1.0f"),
                "PopupOptimizer uses smoother long-tail ENTRANCE_EASE");
            check(popupSrc.contains("0.36f, 0.0f, 0.56f, 1.0f"),
                "PopupOptimizer uses unhurried EXIT_EASE");
            check(popupSrc.contains("PANEL_SHOW_MS = 360L") && popupSrc.contains("DISMISS_PANEL_MS = 265L"),
                "PopupOptimizer slows dialog reveal/dismiss to 360ms/265ms");
            check(popupSrc.contains("POPUP_WINDOW_IN_MS = 330L") && popupSrc.contains("POPUP_WINDOW_OUT_MS = 250L"),
                "PopupOptimizer slows PopupWindow reveal/dismiss to 330ms/250ms");

            String helperSrc = new String(Files.readAllBytes(srcDir.resolve("ControlPanelHelper.java")), StandardCharsets.UTF_8);
            check(helperSrc.contains("hasFocus ? 335L : 235L"),
                "ControlPanelHelper slows app tile focus/blur to 335ms/235ms");
            check(helperSrc.contains("hasFocus ? 235L : 175L"),
                "ControlPanelHelper slows dock focus/blur to 235ms/175ms");
            check(helperSrc.contains("setDuration(360L)") && helperSrc.contains("setDuration(265L)"),
                "ControlPanelHelper slows Control Center reveal/close to 360ms/265ms");
            check(helperSrc.contains("PathInterpolator(0.18f, 0.88f, 0.24f, 1.0f)"),
                "ControlPanelHelper upgrades tile/dock focus curve to silky PathInterpolator");

            String miniSrc = new String(Files.readAllBytes(srcDir.resolve("MiniPlayer.java")), StandardCharsets.UTF_8);
            check(miniSrc.contains("setDuration(420L)") && miniSrc.contains("setDuration(290L)"),
                "MiniPlayer slows entrance/exit to 420ms/290ms");
            check(miniSrc.contains("setDuration(310L)") && miniSrc.contains("setDuration(380L)"),
                "MiniPlayer slows HUD wake/rest glide");
            check(miniSrc.contains("FOCUS_EASE") && miniSrc.contains("setDuration(200L)"),
                "MiniPlayer reuses smooth FOCUS_EASE at 200ms");

            String rubySrc = new String(Files.readAllBytes(srcDir.resolve("RubyLyricsView.java")), StandardCharsets.UTF_8);
            check(rubySrc.contains("anim.setDuration(560L)") && rubySrc.contains("anim.setDuration(470L)"),
                "RubyLyricsView slows lyric cascade/scroll to 560ms/470ms");

            String soundSrc = new String(Files.readAllBytes(srcDir.resolve("CrystalSoundEngine.java")), StandardCharsets.UTF_8);
            check(!soundSrc.contains("OvershootInterpolator"),
                "CrystalSoundEngine replaces bouncy OvershootInterpolator on wallpaper menus");
            check(soundSrc.contains("setDuration(250L)") && soundSrc.contains("PopupOptimizer.ENTRANCE_EASE"),
                "CrystalSoundEngine uses PopupOptimizer.ENTRANCE_EASE at 250ms for menus");

            String colSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperCollectionHelper.java")), StandardCharsets.UTF_8);
            check(colSrc.contains("deduplicateFiles("),
                "WallpaperCollectionHelper deduplicates identical images in scanned collections");

            String mediaSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperMedia.java")), StandardCharsets.UTF_8);
            check(!mediaSrc.contains("!candidate.getName().startsWith(\"wp-\")"),
                "WallpaperMedia duplicate detection checks ALL wallpapers including personal-* files");
            check(mediaSrc.contains("findDuplicateInFolder("),
                "WallpaperMedia exposes findDuplicateInFolder for content-based import dedup");

            String gallerySrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperGallery.java")), StandardCharsets.UTF_8);
            check(gallerySrc.contains("deduplicateEntries("),
                "WallpaperGallery deduplicates identical image files in import gallery");

            String transSrc = new String(Files.readAllBytes(srcDir.resolve("WallpaperTransitionCrop.java")), StandardCharsets.UTF_8);
            check(!transSrc.contains("pocket-contagion") && !transSrc.contains("pocket-outline")
                    && !transSrc.contains("liquid-prism") && !transSrc.contains("singularity"),
                "WallpaperTransitionCrop deletes removed heavy GLSL shader bodies");
        }

        System.out.println("FIX189_HOST_TEST_OK passed=" + passed);
    }
}
