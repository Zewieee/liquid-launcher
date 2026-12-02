package local.launcherfix;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Isolated Android ART verification suite for fix.156:
 * - Runs all pure-JVM assertions in Fix156HostTest
 * - Verifies LauncherBackupManager typed JSON serialization/deserialization & strict secret stripping
 * - Verifies real loopback TCP LanCompanionServer (403 bad token, 200 HTML, 200 backup download,
 *   200 backup upload, 400 invalid font magic, clean socket shutdown)
 * - Verifies real Skia Canvas QR bitmap rendering (white quiet zone + high-contrast dark modules)
 */
public final class Fix156Check {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix156Check failed: " + msg);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Run pure-JVM policy, QR, protocol & RAM cleaner suite
        Fix156HostTest.main(args);
        checks++;

        // 2. LauncherBackupManager JSON build/parse round-trip & strict secret stripping
        Map<String, Map<String, Object>> stores = new LinkedHashMap<>();
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("columns", 6);
        settings.put("animations", true);
        settings.put("settings_revision", 42L);
        settings.put("scale", 1.25f);
        settings.put("wallpaper_choice", "/storage/emulated/0/wp.jpg");
        settings.put("tags", new LinkedHashSet<>(Arrays.asList("a", "b")));
        settings.put("secret_token", "MUST_BE_STRIPPED");
        settings.put("sp_dc", "MUST_BE_STRIPPED_TOO");
        stores.put("launcher_settings", settings);

        Map<String, Object> leakedStore = new LinkedHashMap<>();
        leakedStore.put("token", "SHOULD_NEVER_EXPORT");
        stores.put("lyrics_access", leakedStore);
        stores.put("local_bridge_auto", Collections.<String, Object>singletonMap("private_key", "RSA_SECRET"));

        String orderText = "tvhome-order 1\ndock com.example/.Main\ndocked 1\ncom.example/.Main\n";
        String foldersJson = "{\"version\":1,\"folders\":[{\"id\":\"11111111-2222-3333-4444-555555555555\",\"name\":\"Media\",\"packages\":[\"com.music.bitchord.tv\"]}]}";

        String exported = LauncherBackupManager.encodePayload(stores, foldersJson, orderText, "3.3-liquid-sdf-fix.156", 1700000000000L);
        check(!exported.contains("MUST_BE_STRIPPED") && !exported.contains("SHOULD_NEVER_EXPORT")
            && !exported.contains("RSA_SECRET") && !exported.contains("lyrics_access")
            && !exported.contains("local_bridge_auto"),
            "backup export strips all secrets and forbidden stores");

        LauncherBackupManager.ParsedBackup parsed = LauncherBackupManager.parsePayload(exported);
        check(parsed.prefs.containsKey("launcher_settings") && !parsed.prefs.containsKey("lyrics_access"),
            "parsed backup retains whitelisted stores only");
        Map<String, Object> pSet = parsed.prefs.get("launcher_settings");
        check(Integer.valueOf(6).equals(pSet.get("columns")), "round-trip Integer");
        check(Boolean.TRUE.equals(pSet.get("animations")), "round-trip Boolean");
        check(Long.valueOf(42L).equals(pSet.get("settings_revision")), "round-trip Long");
        check(Math.abs(((Float) pSet.get("scale")) - 1.25f) < 1e-4f, "round-trip Float");
        check("/storage/emulated/0/wp.jpg".equals(pSet.get("wallpaper_choice")), "round-trip String");
        check(pSet.get("tags") instanceof java.util.Set && ((java.util.Set<?>) pSet.get("tags")).size() == 2,
            "round-trip StringSet");
        check(orderText.equals(parsed.orderText), "round-trip order.txt");
        check(parsed.foldersJson != null && parsed.foldersJson.contains("com.music.bitchord.tv"), "round-trip foldersJson");

        // Malicious backup containing forbidden store / secret keys must ignore them on parse
        String tampered = "{\"schema\":\"liquid-launcher-backup\",\"version\":1,\"prefs\":{"
            + "\"lyrics_access\":{\"token\":{\"t\":\"s\",\"v\":\"evil\"}},"
            + "\"launcher_settings\":{\"auth_cookie\":{\"t\":\"s\",\"v\":\"evil\"},\"columns\":{\"t\":\"i\",\"v\":5}}"
            + "}}";
        LauncherBackupManager.ParsedBackup safeParsed = LauncherBackupManager.parsePayload(tampered);
        check(!safeParsed.prefs.containsKey("lyrics_access"), "tampered forbidden store rejected on parse");
        check(!safeParsed.prefs.get("launcher_settings").containsKey("auth_cookie"), "tampered secret key rejected on parse");
        check(Integer.valueOf(5).equals(safeParsed.prefs.get("launcher_settings").get("columns")), "valid key preserved");

        // 3. Real Skia Canvas QR rendering check
        boolean[][] qr = QrMatrixEncoder.encode("http://192.168.1.50:45678/0123456789abcdef/");
        Bitmap qrBmp = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888);
        Canvas qrCanvas = new Canvas(qrBmp);
        LanTransferDialog.drawQrOnCanvas(qrCanvas, qr, 260, 260);
        int cornerPx = qrBmp.getPixel(4, 4);
        check(cornerPx == 0xffffffff, "QR quiet zone border is pure white for instant camera lock");
        int darkCount = 0;
        for (int y = 0; y < 260; y += 2) {
            for (int x = 0; x < 260; x += 2) {
                if ((qrBmp.getPixel(x, y) & 0x00ffffff) < 0x202020) darkCount++;
            }
        }
        check(darkCount > 2500 && darkCount < 13000, "QR draws balanced dark/light modules: darkSamples=" + darkCount);
        qrBmp.recycle();

        // 4. Real loopback TCP LanCompanionServer E2E
        File tempDir = new File("/data/local/tmp/liquid-fix156-test");
        tempDir.mkdirs();
        final AtomicReference<String> uploadedKind = new AtomicReference<>("");
        final AtomicReference<Long> uploadedSize = new AtomicReference<>(0L);
        LanCompanionServer server = new LanCompanionServer(tempDir, true, "TestTV",
            new LanCompanionServer.HandlerCallbacks() {
                @Override public String exportBackupJson() { return exported; }
                @Override public String handleUpload(String kind, String fileName, File tempFile) {
                    uploadedKind.set(kind + ":" + fileName);
                    uploadedSize.set(tempFile.length());
                    return "OK";
                }
            });
        try {
            server.start();
            String base = "http://127.0.0.1:" + server.port();
            String token = server.token();
            check(token.length() == 16, "ephemeral 64-bit hex session token");

            // Wrong token -> 403
            HttpURLConnection c403 = (HttpURLConnection) new URL(base + "/0000000000000000/").openConnection();
            c403.setConnectTimeout(2000); c403.setReadTimeout(2000);
            check(c403.getResponseCode() == 403, "wrong token returns 403, got " + c403.getResponseCode());
            c403.disconnect();

            // Index HTML -> 200
            HttpURLConnection cIdx = (HttpURLConnection) new URL(base + "/" + token + "/").openConnection();
            cIdx.setConnectTimeout(2000); cIdx.setReadTimeout(2000);
            check(cIdx.getResponseCode() == 200, "index returns 200");
            String body = readAll(cIdx.getInputStream());
            check(body.contains("Liquid") && body.contains("/" + token + "/upload"), "index HTML valid");
            cIdx.disconnect();

            // Backup download -> 200
            HttpURLConnection cBak = (HttpURLConnection) new URL(base + "/" + token + "/backup.json").openConnection();
            cBak.setConnectTimeout(2000); cBak.setReadTimeout(2000);
            check(cBak.getResponseCode() == 200, "backup download returns 200");
            String dlJson = readAll(cBak.getInputStream());
            check(dlJson.contains("\"liquid-launcher-backup\""), "backup download payload matches");
            cBak.disconnect();

            // Valid backup upload -> 200
            HttpURLConnection cUp = (HttpURLConnection) new URL(base + "/" + token + "/upload?kind=backup&name=my.json").openConnection();
            cUp.setRequestMethod("POST");
            cUp.setDoOutput(true);
            byte[] payloadBytes = exported.getBytes(StandardCharsets.UTF_8);
            cUp.setFixedLengthStreamingMode(payloadBytes.length);
            try (OutputStream os = cUp.getOutputStream()) { os.write(payloadBytes); }
            check(cUp.getResponseCode() == 200, "valid backup upload returns 200, got " + cUp.getResponseCode());
            check("backup:my.json".equals(uploadedKind.get()) && uploadedSize.get() == payloadBytes.length,
                "server streamed exact backup upload to handler");
            cUp.disconnect();

            // Invalid magic font upload -> 400
            HttpURLConnection cBad = (HttpURLConnection) new URL(base + "/" + token + "/upload?kind=font&name=fake.ttf").openConnection();
            cBad.setRequestMethod("POST");
            cBad.setDoOutput(true);
            byte[] junk = "not a real font file".getBytes(StandardCharsets.UTF_8);
            cBad.setFixedLengthStreamingMode(junk.length);
            try (OutputStream os = cBad.getOutputStream()) { os.write(junk); }
            check(cBad.getResponseCode() == 400, "invalid font magic rejected with 400, got " + cBad.getResponseCode());
            cBad.disconnect();
        } finally {
            server.close();
            File[] left = tempDir.listFiles();
            if (left != null) for (File f : left) f.delete();
            tempDir.delete();
        }

        System.out.println("FIX156_CHECK_OK cases=" + checks + " qr_size=" + qr.length + " dark=" + darkCount);
    }
}
