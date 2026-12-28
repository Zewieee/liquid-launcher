package local.launcherfix;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Pure-JVM TDD verification suite for fix.172 (multi-skill audit remediations):
 * 1) REG-1: LiveWallpaper.onHomeHidden lifecycle sync with MiniPlayer.setHomeHidden
 * 2) REG-2: SpotifyMetadata last-active music retention across DirectHub trim/grace for RamCleaner
 * 3) REG-3: RubyLyricsView CJK grapheme-cluster tokenization without Kuromoji
 * 4) JNI/Rust/C11: GetIntArrayRegion + pre-initialized output buffer + NDK stack-protector/visibility flags
 * 5) Security: IntentSecurity market:// + Confused-Deputy guard, LanCompanion DNS-rebinding & CSRF guards,
 *    WallpaperMedia content://-only external import, LauncherBackupManager sandbox path guard
 * 6) ANR: Lock-free Catalog.touch, cached FolderStore, off-main LiveLyrics.disconnectAll
 */
public final class Fix172HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix172HostTest failed: " + msg);
    }

    public static void main(String[] args) throws Exception {
        boolean requireFiles = false;
        for (String arg : args) {
            if ("--require-files".equals(arg)) requireFiles = true;
        }

        // 1. REG-3: Zero-dictionary CJK grapheme-cluster splitter for 60fps karaoke wave & wrapping
        List<String> jpClusters = RubyLyricsView.splitPlainTokens("誰もが目を奪われていく");
        check(jpClusters.size() == 11, "11-char Japanese sentence splits into 11 CJK cells, got " + jpClusters.size());
        check("誰".equals(jpClusters.get(0)) && "く".equals(jpClusters.get(10)), "exact CJK start/end cells");

        List<String> kinsoku = RubyLyricsView.splitPlainTokens("きゃっ！コーヒー「アイドル」");
        // Small kana ('ゃ','っ'), prolonged mark ('ー'), and closing punctuation ('！','」') attach cleanly
        for (String tok : kinsoku) {
            check(!tok.equals("ゃ") && !tok.equals("っ") && !tok.equals("！") && !tok.equals("ー") && !tok.equals("」"),
                "small kana / prolonged sound / closing Kinsoku must attach to base cluster, got standalone: " + tok);
        }
        StringBuilder joined = new StringBuilder();
        for (String tok : kinsoku) joined.append(tok);
        check("きゃっ！コーヒー「アイドル」".equals(joined.toString()), "exact codepoint conservation across CJK clusters");

        List<String> mixed = RubyLyricsView.splitPlainTokens("I love you 誰もが目を");
        // "I", " ", "love", " ", "you", " ", "誰", "も", "が", "目", "を" -> 11 tokens (Latin words stay intact, CJK splits)
        check(mixed.size() == 11 && "love".equals(mixed.get(2)) && "誰".equals(mixed.get(6)),
            "mixed Latin+CJK keeps Latin words whole while splitting CJK characters: got " + mixed);

        // 2. REG-2: SpotifyMetadata retains last active playing/paused package across DirectHub trimMemory(80)
        SpotifyMetadata.recordActiveMediaForTest("com.music.bitchord.tv", "BitChord TV");
        String[] activeBeforeTrim = SpotifyMetadata.activeDirectPackageAndLabel();
        check(activeBeforeTrim != null && "com.music.bitchord.tv".equals(activeBeforeTrim[0])
            && "BitChord TV".equals(activeBeforeTrim[1]),
            "activeDirectPackageAndLabel returns recorded active player");
        SpotifyMetadata.trimMemory(80);
        String[] activeAfterTrim = SpotifyMetadata.activeDirectPackageAndLabel();
        check(activeAfterTrim != null && "com.music.bitchord.tv".equals(activeAfterTrim[0]),
            "trimMemory(80) inside RamCleaner must NOT erase last-known active music package");
        SpotifyMetadata.clearActiveMediaForTest();
        check(SpotifyMetadata.activeDirectPackageAndLabel() == null, "settled idle state clears active music package");

        // 3. M-01: LanCompanionProtocol DNS Rebinding (Host header) & Cross-Origin Browser CSRF guards
        check(LanCompanionProtocol.isValidHostHeader("192.168.1.100:41234", 41234), "valid LAN Host:port accepted");
        check(LanCompanionProtocol.isValidHostHeader("127.0.0.1:41234", 41234), "loopback Host:port accepted for local test");
        check(!LanCompanionProtocol.isValidHostHeader("evil-rebind.attacker.com:41234", 41234), "DNS rebinding domain rejected");
        check(!LanCompanionProtocol.isValidHostHeader("8.8.8.8:41234", 41234), "public WAN IP Host rejected");
        check(!LanCompanionProtocol.isValidHostHeader("192.168.1.100:9999", 41234), "wrong port Host rejected");
        check(!LanCompanionProtocol.isValidHostHeader("", 41234), "missing Host rejected");

        check(!LanCompanionProtocol.isCrossOriginBrowserRequest(null, null, "192.168.1.100:41234"),
            "non-browser CLI/test client without Origin/Sec-Fetch-Site allowed");
        check(!LanCompanionProtocol.isCrossOriginBrowserRequest("http://192.168.1.100:41234", "same-origin", "192.168.1.100:41234"),
            "same-origin phone browser upload allowed");
        check(LanCompanionProtocol.isCrossOriginBrowserRequest("https://evil.example", "cross-site", "192.168.1.100:41234"),
            "cross-site browser CSRF blocked");
        check(LanCompanionProtocol.isCrossOriginBrowserRequest("http://other.local", null, "192.168.1.100:41234"),
            "mismatched Origin header blocked");
        check(LanCompanionProtocol.isCrossOriginBrowserRequest(null, "cross-site", "192.168.1.100:41234"),
            "Sec-Fetch-Site: cross-site blocked even with null Origin");

        String mobileHtml = LanCompanionProtocol.buildMobileHtml("0123456789abcdef", true, "MiTV");
        check(mobileHtml.contains("no-referrer") && mobileHtml.contains("X-Liquid-Companion"),
            "mobile HTML includes no-referrer meta and X-Liquid-Companion header");

        // 4. H-01 & M-02: IntentSecurity market:// validation & Confused-Deputy exported/permission checks
        check(IntentSecurity.isValidMarketUri("market", "launch", "org.smarttube.beta", "com.gathin.tvhome.liquid"),
            "valid market://launch?id=... accepted");
        check(!IntentSecurity.isValidMarketUri("http", "launch", "org.smarttube.beta", "com.gathin.tvhome.liquid"),
            "non-market scheme rejected");
        check(!IntentSecurity.isValidMarketUri("market", "details", "org.smarttube.beta", "com.gathin.tvhome.liquid"),
            "wrong market host rejected");
        check(!IntentSecurity.isValidMarketUri("market", "launch", "com.gathin.tvhome.liquid", "com.gathin.tvhome.liquid"),
            "self-launch loop rejected");
        check(IntentSecurity.isSafeExternalTarget("org.smarttube.beta", true, null, "com.gathin.tvhome.liquid"),
            "exported unprivileged external activity allowed");
        check(!IntentSecurity.isSafeExternalTarget("com.xiaomi.mitv.settings", false, null, "com.gathin.tvhome.liquid"),
            "non-exported external activity blocked");
        check(!IntentSecurity.isSafeExternalTarget("com.xiaomi.mitv.settings", true, "android.permission.WRITE_SECURE_SETTINGS", "com.gathin.tvhome.liquid"),
            "privileged permission-gated external activity blocked (Confused Deputy defense)");

        // 5. M-03: LauncherBackupManager rejects private app-sandbox paths in restored wallpaper prefs
        check(!LauncherBackupManager.isSafeExternalPathString("/data/data/com.gathin.tvhome.liquid/files/secret.png", "com.gathin.tvhome.liquid"),
            "/data/data/<pkg> path rejected in backup restore");
        check(!LauncherBackupManager.isSafeExternalPathString("/data/user/0/com.gathin.tvhome.liquid/shared_prefs/x.xml", "com.gathin.tvhome.liquid"),
            "/data/user/0/<pkg> path rejected in backup restore");
        check(!LauncherBackupManager.isSafeExternalPathString("/sdcard/Android/data/../../data/data/com.gathin.tvhome.liquid/a.png", "com.gathin.tvhome.liquid"),
            "traversal path rejected in backup restore");
        check(LauncherBackupManager.isSafeExternalPathString("/storage/emulated/0/Android/data/com.gathin.tvhome.liquid/files/wallpapers/wp-1.mp4", "com.gathin.tvhome.liquid"),
            "legitimate external wallpapers path allowed in backup restore");

        // 6. ANR-7 & REG-1 reflection checks: Catalog.touch lock-free, LiveWallpaper.onHomeHidden present
        Method touchMethod = Catalog.class.getDeclaredMethod("touch", String.class);
        check(!Modifier.isSynchronized(touchMethod.getModifiers()),
            "Catalog.touch must be lock-free (not synchronized) on Main Thread");
        Method homeHiddenHook = LiveWallpaper.class.getDeclaredMethod("onHomeHidden", android.app.Activity.class, boolean.class);
        check(homeHiddenHook != null, "LiveWallpaper.onHomeHidden lifecycle hook present for MiniPlayer");

        // 7. Source/native file hardening checks when run on host workspace
        Path pixelsRs = Paths.get("native", "src", "pixels.rs");
        Path pixelsC = Paths.get("native", "src", "pixels_jni.c");
        Path nativeBuild = Paths.get("native", "build.ps1");
        if (requireFiles || Files.isRegularFile(pixelsRs)) {
            String rs = new String(Files.readAllBytes(pixelsRs), StandardCharsets.UTF_8);
            int copyIdx = rs.indexOf("copy_nonoverlapping");
            int sliceMutIdx = rs.indexOf("from_raw_parts_mut");
            check(copyIdx > 0 && sliceMutIdx > copyIdx,
                "pixels.rs initializes output via copy_nonoverlapping BEFORE slice::from_raw_parts_mut (no uninit UB)");
            String cSrc = new String(Files.readAllBytes(pixelsC), StandardCharsets.UTF_8);
            check(cSrc.contains("GetIntArrayRegion") && !cSrc.contains("GetIntArrayElements"),
                "pixels_jni.c uses GetIntArrayRegion instead of heap-pinning GetIntArrayElements");
            String nb = new String(Files.readAllBytes(nativeBuild), StandardCharsets.UTF_8);
            check(nb.contains("-fstack-protector-strong") && nb.contains("-fvisibility=hidden")
                && nb.contains("--exclude-libs,ALL"),
                "native/build.ps1 enables stack protector, hidden visibility, and exclude-libs");
        }

        System.out.println("FIX172_HOST_TEST_OK cases=" + checks);
    }
}
