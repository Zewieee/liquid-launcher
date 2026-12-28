package local.launcherfix;

import java.nio.charset.StandardCharsets;

/**
 * Pure-JVM host test suite for fix.156:
 * - #1 LauncherBackupPolicy (whitelist/denylist, secret key stripping, order validation)
 * - #2 QrMatrixEncoder (ISO/IEC 18004 finder/timing/dark-module + GF(256) Reed-Solomon check)
 *      & LanCompanionProtocol (token constant-time check, LAN IP filter, routes, magic sniff, offline HTML)
 * - #7 RamCleanerPolicy (active music app & system protection, result formatting)
 */
public final class Fix156HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix156HostTest failed: " + msg);
    }

    public static void main(String[] args) {
        // 1. LauncherBackupPolicy whitelist & strict secret denylist
        check(LauncherBackupPolicy.ALLOWED_STORES.length == 8, "8 whitelisted backup pref stores (offsets removed in fix.169, ui sound removed in fix.187)");
        check(LauncherBackupPolicy.isAllowedPrefStore("launcher_settings"), "allows launcher_settings");
        check(LauncherBackupPolicy.isAllowedPrefStore("liquid_music_stage"), "allows liquid_music_stage");
        check(LauncherBackupPolicy.isAllowedPrefStore("liquid_lyric_choices"), "allows liquid_lyric_choices");
        check(!LauncherBackupPolicy.isAllowedPrefStore("crystal_ui_sound"), "dead crystal_ui_sound store no longer exported");
        check(!LauncherBackupPolicy.isAllowedPrefStore("liquid_lyric_offsets"), "dead liquid_lyric_offsets store no longer exported");
        check(!LauncherBackupPolicy.isAllowedPrefStore("lyrics_access"), "blocks lyrics_access (token store)");
        check(!LauncherBackupPolicy.isAllowedPrefStore("local_bridge_auto"), "blocks local_bridge_auto (RSA private key)");
        check(!LauncherBackupPolicy.isAllowedPrefStore("spotify_access"), "blocks spotify_access (cookie store)");
        check(!LauncherBackupPolicy.isAllowedPrefStore("guard"), "blocks ephemeral guard store");
        check(!LauncherBackupPolicy.isAllowedPrefStore("boot"), "blocks ephemeral boot store");
        check(!LauncherBackupPolicy.isAllowedPrefStore("unknown_store"), "blocks arbitrary store");

        check(LauncherBackupPolicy.isAllowedPrefKey("wallpaper_choice"), "allows wallpaper_choice");
        check(LauncherBackupPolicy.isAllowedPrefKey("stage_style"), "allows stage_style");
        check(!LauncherBackupPolicy.isAllowedPrefKey("musixmatch_token"), "strips token key");
        check(!LauncherBackupPolicy.isAllowedPrefKey("sp_dc_cookie"), "strips cookie/sp_dc key");
        check(!LauncherBackupPolicy.isAllowedPrefKey("adb_private_key"), "strips private key");
        check(!LauncherBackupPolicy.isAllowedPrefKey("auth_secret"), "strips secret/auth key");
        check(!LauncherBackupPolicy.isAllowedPrefKey("rsa_priv"), "strips rsa_ key");
        check(!LauncherBackupPolicy.isAllowedPrefKey(""), "rejects empty key");
        check(!LauncherBackupPolicy.isAllowedPrefKey(null), "rejects null key");

        check(LauncherBackupPolicy.isValidOrderText("tvhome-order 1\ndock com.a/.A\ndocked 1\ncom.a/.A\n"),
            "valid order.txt accepted");
        check(!LauncherBackupPolicy.isValidOrderText("random garbage"), "invalid order header rejected");
        check(!LauncherBackupPolicy.isValidOrderText("tvhome-order 1\n\u0000bad"), "control char in order rejected");

        // 2. QrMatrixEncoder ISO/IEC 18004 geometry & Reed-Solomon verification
        String[] urls = {
            "http://192.168.1.5:8080/a1b2c3d4/",
            "http://192.168.1.42:49152/0123456789abcdef/",
            "http://10.0.0.42:54321/deadbeefcafebabe/?lang=vi&mode=upload"
        };
        for (String url : urls) {
            boolean[][] m = QrMatrixEncoder.encode(url);
            int n = m.length;
            check(n >= 21 && n <= 41 && (n - 17) % 4 == 0, "valid QR version dimension n=" + n);
            check(m[0].length == n, "QR matrix is square");
            // Verify 3 finder patterns (7x7 outer dark border, 5x5 white ring, 3x3 dark core)
            int[][] origins = {{0, 0}, {0, n - 7}, {n - 7, 0}};
            for (int[] o : origins) {
                int r0 = o[0], c0 = o[1];
                for (int dr = 0; dr < 7; dr++) {
                    for (int dc = 0; dc < 7; dc++) {
                        boolean expectDark = (dr == 0 || dr == 6 || dc == 0 || dc == 6)
                            || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4);
                        check(m[r0 + dr][c0 + dc] == expectDark,
                            "finder pattern mismatch at (" + (r0 + dr) + "," + (c0 + dc) + ")");
                    }
                }
            }
            // Verify timing patterns (row 6 and col 6 alternating dark/light starting dark at index 8)
            for (int i = 8; i < n - 8; i++) {
                boolean expectDark = (i % 2) == 0;
                check(m[6][i] == expectDark && m[i][6] == expectDark, "timing pattern mismatch at " + i);
            }
            // Verify dark module at (n - 8, 8)
            check(m[n - 8][8], "fixed dark module present at (4v+9, 8)");
            // Verify Reed-Solomon ECC codeword syndrome == 0
            check(QrMatrixEncoder.verifyPayloadEccForTest(url.getBytes(StandardCharsets.UTF_8)),
                "Reed-Solomon ECC syndrome is zero for " + url);
        }
        boolean threwEmpty = false;
        try { QrMatrixEncoder.encode(""); } catch (IllegalArgumentException e) { threwEmpty = true; }
        check(threwEmpty, "empty QR payload throws IllegalArgumentException");

        // 3. LanCompanionProtocol security & parsing
        check(LanCompanionProtocol.constantTimeEquals("abcdef0123456789", "abcdef0123456789"), "equal tokens match");
        check(!LanCompanionProtocol.constantTimeEquals("abcdef0123456789", "abcdef0123456780"), "diff tokens fail");
        check(!LanCompanionProtocol.constantTimeEquals("short", "longer"), "diff lengths fail");

        check(LanCompanionProtocol.isAllowedLanClient("127.0.0.1"), "loopback allowed");
        check(LanCompanionProtocol.isAllowedLanClient("192.168.1.55"), "192.168.x allowed");
        check(LanCompanionProtocol.isAllowedLanClient("10.0.0.8"), "10.x allowed");
        check(LanCompanionProtocol.isAllowedLanClient("172.16.0.2"), "172.16.x allowed");
        check(LanCompanionProtocol.isAllowedLanClient("172.31.255.254"), "172.31.x allowed");
        check(!LanCompanionProtocol.isAllowedLanClient("172.15.0.1"), "172.15.x rejected");
        check(!LanCompanionProtocol.isAllowedLanClient("172.32.0.1"), "172.32.x rejected");
        check(!LanCompanionProtocol.isAllowedLanClient("8.8.8.8"), "public IPv4 rejected");
        check(!LanCompanionProtocol.isAllowedLanClient(""), "empty IP rejected");

        String tok = "0123456789abcdef";
        LanCompanionProtocol.Route rIdx = LanCompanionProtocol.parseRoute("GET /" + tok + "/ HTTP/1.1", tok);
        check(rIdx.kind == LanCompanionProtocol.Route.KIND_INDEX, "parses index route");
        LanCompanionProtocol.Route rBak = LanCompanionProtocol.parseRoute("GET /" + tok + "/backup.json HTTP/1.1", tok);
        check(rBak.kind == LanCompanionProtocol.Route.KIND_BACKUP_GET, "parses backup download route");
        LanCompanionProtocol.Route rUp = LanCompanionProtocol.parseRoute(
            "POST /" + tok + "/upload?kind=wallpaper&name=my%20sunset.jpg HTTP/1.1", tok);
        check(rUp.kind == LanCompanionProtocol.Route.KIND_UPLOAD
            && "wallpaper".equals(rUp.uploadKind) && "my sunset.jpg".equals(rUp.fileName),
            "parses upload route & URL-decoded filename: got " + rUp.fileName);
        check(LanCompanionProtocol.parseRoute("GET /wrongtoken000000/ HTTP/1.1", tok).kind == LanCompanionProtocol.Route.KIND_FORBIDDEN,
            "wrong token returns FORBIDDEN");
        check(LanCompanionProtocol.parseRoute("GET /" + tok + "/../etc/passwd HTTP/1.1", tok).kind == LanCompanionProtocol.Route.KIND_INVALID,
            "path traversal rejected");
        check(LanCompanionProtocol.parseRoute("DELETE /" + tok + "/backup.json HTTP/1.1", tok).kind == LanCompanionProtocol.Route.KIND_INVALID,
            "unsupported HTTP verb rejected");

        check("photo_1.jpg".equals(LanCompanionProtocol.sanitizeFilename("../../etc/photo_1.jpg", "file")),
            "filename sanitizer strips directory traversal");
        check("fallback".equals(LanCompanionProtocol.sanitizeFilename("...", "fallback")),
            "dots-only filename falls back cleanly");

        // Magic byte sniffing
        check(LanCompanionProtocol.sniffMagic(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0}, 4) == LanCompanionProtocol.MAGIC_IMAGE, "JPEG magic");
        check(LanCompanionProtocol.sniffMagic(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}, 8) == LanCompanionProtocol.MAGIC_IMAGE, "PNG magic");
        check(LanCompanionProtocol.sniffMagic(new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'}, 12) == LanCompanionProtocol.MAGIC_IMAGE, "WEBP magic");
        check(LanCompanionProtocol.sniffMagic(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'}, 12) == LanCompanionProtocol.MAGIC_VIDEO, "MP4 ftyp magic");
        check(LanCompanionProtocol.sniffMagic(new byte[]{0, 1, 0, 0, 0, 12}, 6) == LanCompanionProtocol.MAGIC_FONT, "TTF magic");
        check(LanCompanionProtocol.sniffMagic(new byte[]{'O', 'T', 'T', 'O', 0, 12}, 6) == LanCompanionProtocol.MAGIC_FONT, "OTF magic");
        check(LanCompanionProtocol.sniffMagic("  \n {\"schema\":".getBytes(StandardCharsets.UTF_8), 12) == LanCompanionProtocol.MAGIC_JSON, "JSON magic");
        check(LanCompanionProtocol.sniffMagic("not a file".getBytes(StandardCharsets.UTF_8), 10) == LanCompanionProtocol.MAGIC_UNKNOWN, "unknown magic");

        check(LanCompanionProtocol.maxBytesForUploadKind("backup") == LauncherBackupPolicy.MAX_BACKUP_BYTES, "backup max 1 MiB");
        check(LanCompanionProtocol.maxBytesForUploadKind("font") == 20L * 1024 * 1024, "font max 20 MiB");
        check(LanCompanionProtocol.maxBytesForUploadKind("wallpaper") == 200L * 1024 * 1024, "wallpaper max 200 MiB");
        check(LanCompanionProtocol.maxBytesForUploadKind("exe") == 0L, "unknown upload kind max 0");

        String html = LanCompanionProtocol.buildMobileHtml(tok, true, "MiTV <Test>");
        check(html.contains("/" + tok + "/upload") && html.contains("/" + tok + "/backup.json"), "mobile HTML embeds token routes");
        check(html.contains("MiTV &lt;Test&gt;") && !html.contains("<Test>"), "mobile HTML escapes model string");
        check(!html.contains("https://") && !html.contains("http://"), "mobile HTML has zero external CDN dependencies");

        // 4. RamCleanerPolicy active-music & system protection
        String launcher = "com.gathin.tvhome.liquid";
        String music = "com.music.bitchord.tv";
        String ime = "com.google.android.inputmethod.latin";
        check(RamCleanerPolicy.shouldPreservePackage(launcher, launcher, music, ime), "preserves launcher itself");
        check(RamCleanerPolicy.shouldPreservePackage(music, launcher, music, ime), "preserves active music app BitChord");
        check(RamCleanerPolicy.shouldPreservePackage(ime, launcher, music, ime), "preserves active IME");
        check(RamCleanerPolicy.shouldPreservePackage("com.android.systemui", launcher, music, ime), "preserves Android systemui");
        check(RamCleanerPolicy.shouldPreservePackage("com.google.android.gms", launcher, music, ime), "preserves Play Services");
        check(RamCleanerPolicy.shouldPreservePackage("com.xiaomi.mitv.settings", launcher, music, ime), "preserves Xiaomi TV system");
        check(RamCleanerPolicy.shouldPreservePackage("com.mitv.tvhome", launcher, music, ime), "preserves MiTV system");
        check(!RamCleanerPolicy.shouldPreservePackage("com.netflix.ninja", launcher, music, ime), "allows cleaning background Netflix");
        check(!RamCleanerPolicy.shouldPreservePackage("org.xbmc.kodi", launcher, music, ime), "allows cleaning background Kodi");
        check(!RamCleanerPolicy.shouldPreservePackage("com.music.bitchord.tv", launcher, "", ime),
            "allows cleaning BitChord only when NOT active music app");

        String msgVi = RamCleanerPolicy.formatResultToast(64L, 612L, 34, 3, "BitChord", true);
        check(msgVi.contains("+64 MB") && msgVi.contains("612 MB") && msgVi.contains("BitChord"), "VI toast shows freed, free & protected music");
        String msgEn = RamCleanerPolicy.formatResultToast(0L, 580L, 32, 2, "", false);
        check(msgEn.contains("580 MB") && msgEn.contains("32%"), "EN toast handles zero delta cleanly");

        System.out.println("FIX156_HOST_TEST_OK cases=" + checks);
    }
}
