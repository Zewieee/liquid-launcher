package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM host unit test suite for fix.173:
 * 1) BitChord 1.11+ Media3 onConnect authorization on low-RAM Android TVs:
 *    SystemMediaSessions writes GuardRevival into enabled_notification_listeners even on
 *    ro.config.low_ram=true TVs whenever WRITE_SECURE_SETTINGS is granted (so AndroidX
 *    NotificationManagerCompat.getEnabledListenerPackages trusts com.gathin.tvhome.liquid),
 *    without retry-looping MediaSessionManager.getActiveSessions() on low-RAM firmware.
 * 2) GenericMediaBrowser cooldown recovery on Home return, app launch, interactive MiniPlayer
 *    open, and listener authorization upgrade (never locks out a newly opened music app for
 *    5-30 minutes after an earlier NOT_RUNNING probe).
 * 3) Media3SessionClient package UID resolution fallback safety.
 */
public final class Fix173HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix173HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        final String flat = "com.gathin.tvhome.liquid/com.gathin.tvhome.GuardRevival";

        // 1. Low-RAM listener setting policy (BitChord 1.11 NotificationManagerCompat gate)
        check(SystemMediaSessions.shouldWriteListenerSetting(true, true),
            "WRITE_SECURE_SETTINGS granted on low-RAM TV must register GuardRevival in enabled_notification_listeners");
        check(SystemMediaSessions.shouldWriteListenerSetting(true, false),
            "WRITE_SECURE_SETTINGS granted on standard TV must register GuardRevival");
        check(!SystemMediaSessions.shouldWriteListenerSetting(false, true),
            "missing WRITE_SECURE_SETTINGS must not attempt Settings.Secure write on low-RAM TV");
        check(!SystemMediaSessions.shouldWriteListenerSetting(false, false),
            "missing WRITE_SECURE_SETTINGS must not attempt Settings.Secure write on standard TV");

        // Low-RAM firmware must NOT schedule 500ms getActiveSessions() retry after SecurityException
        check(!SystemMediaSessions.shouldRetryActiveSessionsAfterEnable(true, false, true),
            "low-RAM TV skips getActiveSessions() retry loop even right after writing enabled_notification_listeners");
        check(SystemMediaSessions.shouldRetryActiveSessionsAfterEnable(true, false, false),
            "non-low-RAM TV retries getActiveSessions() once 500ms after enabling listener");
        check(!SystemMediaSessions.shouldRetryActiveSessionsAfterEnable(true, true, false),
            "non-low-RAM TV retries getActiveSessions() at most once");
        check(!SystemMediaSessions.shouldRetryActiveSessionsAfterEnable(false, false, false),
            "no retry when listener was not newly enabled");

        // Pure string merge for enabled_notification_listeners (safe on pure JVM without ComponentName stub!)
        check(flat.equals(SystemMediaSessions.mergeListenerSetting(null, flat)),
            "null setting merges to GuardRevival component");
        check(flat.equals(SystemMediaSessions.mergeListenerSetting("", flat)),
            "empty setting merges to GuardRevival component");
        check(flat.equals(SystemMediaSessions.mergeListenerSetting("   ", flat)),
            "whitespace setting merges to GuardRevival component");
        check(SystemMediaSessions.mergeListenerSetting(flat, flat) == null,
            "already-registered full component returns null (idempotent, zero redundant writes)");
        check(SystemMediaSessions.mergeListenerSetting("com.gathin.tvhome.liquid/.GuardRevival",
            "com.gathin.tvhome.liquid/com.gathin.tvhome.liquid.GuardRevival") == null,
            "already-registered short component returns null (idempotent)");
        check(("com.other.tv/.Listener:" + flat).equals(
            SystemMediaSessions.mergeListenerSetting("com.other.tv/.Listener", flat)),
            "existing notification listeners are preserved when appending GuardRevival");
        check(SystemMediaSessions.mergeListenerSetting("com.other.tv/.Listener:" + flat + ":com.third/.Svc", flat) == null,
            "middle match in colon-separated list is recognized as already registered");

        // 2. GenericMediaBrowser cooldown anti-poisoning & targeted recovery
        final String bitchordKey = "com.music.bitchord.tv/com.music.bitchord.playback.PlaybackService";
        final String otherPlayerKey = "com.metrolist.music/com.metrolist.music.playback.MusicService";
        final String rejectingKey = "com.closed.vendor.music/com.closed.vendor.music.LockedService";

        GenericMediaBrowser.clearCooldowns();
        try {
            long t0 = 100_000L;
            GenericMediaBrowser.recordFailureForTest(bitchordKey, "com.music.bitchord.tv", t0, false);
            GenericMediaBrowser.recordFailureForTest(otherPlayerKey, "com.metrolist.music", t0, false);
            GenericMediaBrowser.recordFailureForTest(rejectingKey, "com.closed.vendor.music", t0, true);

            check(GenericMediaBrowser.isKeyCooledForTest(bitchordKey, t0 + 1_000L),
                "BitChord NOT_RUNNING failure cools down during continuous idle Home polling");
            check(GenericMediaBrowser.isKeyCooledForTest(rejectingKey, t0 + 1_000L),
                "explicitly rejected service cools down");

            // Returning to Home from an external app (or opening MiniPlayer) clears transient NOT_RUNNING cooldowns
            // while keeping explicitly-rejected services cooled!
            GenericMediaBrowser.resetTransientCooldowns();
            check(!GenericMediaBrowser.isKeyCooledForTest(bitchordKey, t0 + 1_000L),
                "resetTransientCooldowns immediately un-cools BitChord NOT_RUNNING entry when returning to Home");
            check(!GenericMediaBrowser.isKeyCooledForTest(otherPlayerKey, t0 + 1_000L),
                "resetTransientCooldowns immediately un-cools other NOT_RUNNING players");
            check(GenericMediaBrowser.isKeyCooledForTest(rejectingKey, t0 + 1_000L),
                "resetTransientCooldowns preserves cooldown on explicitly rejected service to avoid Binder spam");

            // Launching a specific package clears even a rejected cooldown for that package only
            GenericMediaBrowser.recordFailureForTest(bitchordKey, "com.music.bitchord.tv", t0, true);
            check(GenericMediaBrowser.isKeyCooledForTest(bitchordKey, t0 + 1_000L),
                "BitChord rejected cooldown recorded");
            GenericMediaBrowser.clearPackageCooldown("com.music.bitchord.tv");
            check(!GenericMediaBrowser.isKeyCooledForTest(bitchordKey, t0 + 1_000L),
                "clearPackageCooldown un-cools launched package immediately");
            check(GenericMediaBrowser.isKeyCooledForTest(rejectingKey, t0 + 1_000L),
                "clearPackageCooldown leaves unrelated packages untouched");

            // Newly registering GuardRevival in enabled_notification_listeners clears ALL cooldowns
            GenericMediaBrowser.clearCooldowns();
            check(!GenericMediaBrowser.isKeyCooledForTest(rejectingKey, t0 + 1_000L),
                "clearCooldowns wipes all rejected cooldowns after permission/listener upgrade");
        } finally {
            GenericMediaBrowser.clearCooldowns();
        }

        // 3. Media3SessionClient UID resolver null-safety
        check(Media3SessionClient.resolveServiceUid(null, "com.music.bitchord.tv") == -1,
            "resolveServiceUid handles null PackageManager safely");
        check(Media3SessionClient.resolveServiceUid(null, "") == -1,
            "resolveServiceUid handles empty package safely");

        // 4. Source tree wiring checks on host build
        Path sysPath = Paths.get("src/local/launcherfix/SystemMediaSessions.java");
        if (requireFiles || Files.exists(sysPath)) {
            check(Files.exists(sysPath), "SystemMediaSessions.java exists");
            String sysSrc = new String(Files.readAllBytes(sysPath), StandardCharsets.UTF_8);
            check(sysSrc.contains("ensureListenerRegistered("),
                "SystemMediaSessions exposes ensureListenerRegistered(Context)");
            check(!sysSrc.contains("if (isLowRamDevice(context)) return false;\r\n        try {\r\n            if (context.checkSelfPermission")
                && !sysSrc.contains("if (isLowRamDevice(context)) return false;\n        try {\n            if (context.checkSelfPermission"),
                "SystemMediaSessions no longer blocks enabled_notification_listeners registration on low-RAM TVs");

            String genSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/GenericMediaBrowser.java")), StandardCharsets.UTF_8);
            check(genSrc.contains("SystemMediaSessions.ensureListenerRegistered("),
                "GenericMediaBrowser ensures GuardRevival is registered before Media3 connect");
            check(genSrc.contains("resetTransientCooldowns()"),
                "GenericMediaBrowser resets transient NOT_RUNNING cooldowns on fresh start / interactive wake");

            String miniSrc = new String(Files.readAllBytes(Paths.get("src/local/launcherfix/MiniPlayer.java")), StandardCharsets.UTF_8);
            check(miniSrc.contains("wakeForInteractiveOpen()"),
                "MiniPlayer wakes direct Media3 discovery on interactive open");
        }

        System.out.println("FIX173_HOST_TEST_OK passed=" + passed);
    }
}
