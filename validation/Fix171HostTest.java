package local.launcherfix;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-JVM host test suite for fix.171:
 * Verifies complete removal of both the ADB MediaSession Bridge and the Kuromoji Japanese dictionary,
 * while confirming pure Kana Romaji, LyricMatch, MediaSources SSRF guards, and slim APK packaging.
 */
public final class Fix171HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix171HostTest failed: " + msg);
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, Fix171HostTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException expected) {
            return false;
        }
    }

    private static Set<String> fieldNames(Class<?> cls) {
        Set<String> out = new HashSet<>();
        for (Field f : cls.getDeclaredFields()) out.add(f.getName());
        return out;
    }

    private static Set<String> methodNames(Class<?> cls) {
        Set<String> out = new HashSet<>();
        for (Method m : cls.getDeclaredMethods()) out.add(m.getName());
        return out;
    }

    public static void main(String[] args) throws Exception {
        boolean requireApk = false;
        for (String arg : args) {
            if ("--require-apk".equals(arg)) requireApk = true;
        }

        // 1. Complete absence of Kuromoji & ADB Bridge classes
        String[] removedClasses = {
            "com.atilika.kuromoji.ipadic.Tokenizer",
            "com.atilika.kuromoji.ipadic.Token",
            "com.atilika.kuromoji.TokenizerBase",
            "local.launcherfix.LocalBridgeAutoStart",
            "local.launcherfix.SpotifyBridgeProvider",
            "local.launcherbridge.SpotifyMediaBridge"
        };
        for (String clsName : removedClasses) {
            check(!classExists(clsName), "class must be completely absent: " + clsName);
        }

        // 2. Reflection audit of trimmed classes
        Set<String> romajiFields = fieldNames(JapaneseRomaji.class);
        Set<String> romajiMethods = methodNames(JapaneseRomaji.class);
        check(!romajiFields.contains("sCachedTokenizer"), "no cached Kuromoji tokenizer field");
        check(!romajiMethods.contains("obtainTokenizer"), "no obtainTokenizer method");
        check(!romajiMethods.contains("trimMemory"), "no JapaneseRomaji.trimMemory method");
        check(!romajiMethods.contains("convert"), "no JapaneseRomaji.convert method");
        check(!romajiMethods.contains("alias"), "no JapaneseRomaji.alias method");
        check(romajiMethods.contains("kana"), "pure Kana table converter retained");

        Set<String> appLiveFields = fieldNames(AppLiveLyrics.class);
        check(!appLiveFields.contains("worker"), "AppLiveLyrics background worker thread removed");
        check(!appLiveFields.contains("rubyCache") && !appLiveFields.contains("readingCache"),
            "AppLiveLyrics romaji caches removed");

        Set<String> miniFields = fieldNames(MiniPlayer.class);
        Set<String> miniMethods = methodNames(MiniPlayer.class);
        check(!miniFields.contains("BRIDGE_BTN_ENABLE") && !miniFields.contains("BRIDGE_BTN_PERSIST"),
            "MiniPlayer bridge constants removed");
        check(!miniMethods.contains("bridgeButtonMode"), "MiniPlayer.bridgeButtonMode removed");

        Class<?> sessionClass = Class.forName("local.launcherfix.MiniPlayer$Session", false, Fix171HostTest.class.getClassLoader());
        Set<String> sessionFields = fieldNames(sessionClass);
        Set<String> sessionMethods = methodNames(sessionClass);
        check(!sessionFields.contains("bridgeButton"), "MiniPlayer$Session.bridgeButton removed");
        check(!sessionMethods.contains("syncBridgeButton") && !sessionMethods.contains("enableAutoBridge"),
            "MiniPlayer$Session bridge UI methods removed");
        check(sessionFields.contains("sourceButton") && sessionFields.contains("stageStyleButton")
            && sessionFields.contains("openAppButton"), "core Music Player buttons intact");

        Set<String> metaFields = fieldNames(SpotifyMetadata.class);
        Set<String> metaMethods = methodNames(SpotifyMetadata.class);
        check(!metaFields.contains("onBridgeConnected"), "SpotifyMetadata.onBridgeConnected removed");
        check(!metaMethods.contains("activeBridgePackageAndLabel")
            && !metaMethods.contains("readBridgeSnapshotOnly")
            && !metaMethods.contains("needsDirectFallback")
            && !metaMethods.contains("parse"),
            "SpotifyMetadata bridge IPC and binary packet parser removed");
        check(metaMethods.contains("activeDirectPackageAndLabel"),
            "SpotifyMetadata.activeDirectPackageAndLabel retained for RAM cleaner protection");

        // 3. Pure Kana Romaji & LyricMatch zero-dictionary verification
        check("kyaku".equals(JapaneseRomaji.kana("きゃく")), "digraph kana");
        check("gakkou".equals(JapaneseRomaji.kana("がっこう")), "sokuon kana");
        check("matcha".equals(JapaneseRomaji.kana("マッチャ")), "katakana ch gemination");
        check("koohii".equals(JapaneseRomaji.kana("コーヒー")), "katakana long vowel");
        check("shin'you".equals(JapaneseRomaji.kana("しんよう")), "syllabic n apostrophe");
        check("gakkou".equals(JapaneseRomaji.kana("ｶﾞｯｺｳ")), "half-width katakana");
        check("a!".equals(JapaneseRomaji.kana("あっ！")), "sokuon before punctuation safe");

        LyricMatch match = new LyricMatch();
        check("アイドル".equals(match.dedupeBilingualTitle("アイドル - Aidoru")), "Kana bilingual dedup");
        check("イナイセカイ".equals(match.dedupeBilingualTitle("イナイセカイ – Inai Sekai")), "en-dash Kana bilingual dedup");
        check("アイドル - TV Size".equals(match.dedupeBilingualTitle("アイドル - TV Size")), "version words never deduplicated");
        check("怪物".equals(match.reading("怪物")), "Kanji title safely returns identity without dictionary");
        check(match.title("YOASOBI「アイドル」Official Music Video", "YOASOBI - Topic", "Aidoru"),
            "Kana MV title matches Latin Romaji catalog title via zero-dictionary kana table");

        // 4. MediaSources cover art URI SSRF & zero-actions fallback guards
        check(MediaSources.isSafeArtUri("https://lh3.googleusercontent.com/cover.jpg"), "HTTPS public art URI allowed");
        check(MediaSources.isSafeArtUri("content://com.music.bitchord.tv.provider/art/123"), "content:// art URI allowed");
        check(!MediaSources.isSafeArtUri("http://example.com/art.jpg"), "cleartext http:// rejected");
        check(!MediaSources.isSafeArtUri("file:///data/data/secret"), "file:// rejected");
        check(!MediaSources.isSafeArtUri("https://127.0.0.1/art.jpg"), "loopback rejected");
        check(!MediaSources.isSafeArtUri("https://192.168.1.5/art.jpg"), "RFC1918 rejected");
        check(!MediaSources.isSafeArtUri("https://localhost/art.jpg"), "localhost rejected");
        check(MediaSources.effectiveActions(0L, 3) == 566L, "active PLAYING with actions=0 gets basic controls");
        check(MediaSources.effectiveActions(0L, 0) == 0L, "idle STATE_NONE with actions=0 stays 0");
        check(MediaSources.effectiveActions(2L, 3) == 2L, "explicit actions bitmask preserved");

        // 5. Built APK & Manifest audit on host
        Path manifestPath = Paths.get("work", "AndroidManifest.xml");
        Path apkPath = Paths.get("dist", "Launcher-fix.171-fixed.apk");
        if (requireApk || Files.isRegularFile(manifestPath)) {
            check(Files.isRegularFile(manifestPath), "work/AndroidManifest.xml exists");
            String manifest = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
            check(!manifest.contains("SpotifyBridgeProvider") && !manifest.contains("spotifybridge"),
                "SpotifyBridgeProvider removed from AndroidManifest.xml");
        }
        if (requireApk || Files.isRegularFile(apkPath)) {
            check(Files.isRegularFile(apkPath), "dist/Launcher-fix.171-fixed.apk exists");
            long sizeBytes = Files.size(apkPath);
            check(sizeBytes > 1_000_000L && sizeBytes < 3_500_000L,
                "APK size slimmed (<3.5 MB without Kuromoji), got " + sizeBytes + " bytes");
            boolean hasDex1 = false, hasDex2 = false, hasArm32 = false, hasArm64 = false;
            try (ZipFile zf = new ZipFile(apkPath.toFile())) {
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    String lower = name.toLowerCase(java.util.Locale.ROOT);
                    check(!lower.contains("kuromoji"), "no kuromoji entry in APK: " + name);
                    check(!name.startsWith("com/atilika/"), "no com/atilika/ resource in APK: " + name);
                    if ("classes.dex".equals(name)) hasDex1 = true;
                    if ("classes2.dex".equals(name)) hasDex2 = true;
                    if ("lib/armeabi-v7a/libliquid_blur.so".equals(name)) hasArm32 = true;
                    if ("lib/arm64-v8a/libliquid_blur.so".equals(name)) hasArm64 = true;
                }
            }
            check(hasDex1 && hasDex2, "classes.dex and classes2.dex present in APK");
            check(hasArm32 && hasArm64, "32-bit and 64-bit Rust JNI hotpath libraries present in APK");
        }

        System.out.println("FIX171_HOST_TEST_OK cases=" + checks);
    }
}
