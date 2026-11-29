package local.launcherfix;

import android.media.MediaMetadata;
import android.os.Looper;
import android.util.Base64;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import local.launcherbridge.SpotifyMediaBridge;

/**
 * Isolated ART verification suite for fix.153:
 * 1) LocalBridgeAutoStart AOSP RSAPublicKey 524-byte Montgomery encoding & PKCS#1 v1.5 SHA-1 token signature
 * 2) ADB packet header/checksum/magic framing & strict base.apk path validation
 * 3) MediaSources.isSafeArtUri / isSafeRemoteHost SSRF & scheme guards
 * 4) SpotifyMediaBridge.extractArtUri priority chain across ALBUM_ART_URI / ART_URI / DISPLAY_ICON_URI
 * 5) MediaSources.effectiveActions zero-actions fallback (strictly preserving explicit bitmasks)
 */
public final class Fix153Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix153Check failed: " + msg);
        cases++;
    }

    private static BigInteger readLittleEndianUnsigned(byte[] src, int offset, int len) {
        byte[] be = new byte[len + 1];
        for (int i = 0; i < len; i++) {
            be[len - i] = src[offset + i];
        }
        return new BigInteger(be);
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. RSA-2048 AOSP public key binary struct + Montgomery math + token signature verification
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) pair.getPublic();
        byte[] struct = LocalBridgeAutoStart.encodeAndroidPublicKey(pub);
        check(struct.length == 524, "AOSP RSAPublicKey struct is exactly 524 bytes");
        ByteBuffer bb = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN);
        int words = bb.getInt();
        int n0inv = bb.getInt();
        check(words == 64, "modulus_size_words == 64 for 2048-bit RSA");
        BigInteger n = readLittleEndianUnsigned(struct, 8, 256);
        BigInteger rr = readLittleEndianUnsigned(struct, 264, 256);
        int exp = ByteBuffer.wrap(struct, 520, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        check(n.equals(pub.getModulus()), "little-endian modulus round-trips identically");
        check(BigInteger.valueOf(exp & 0xffffffffL).equals(pub.getPublicExponent()), "exponent preserved");
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0 = n.mod(r32);
        BigInteger n0invUnsigned = BigInteger.valueOf(n0inv & 0xffffffffL);
        check(n0.multiply(n0invUnsigned).mod(r32).equals(r32.subtract(BigInteger.ONE)),
            "Montgomery identity n * n0inv === -1 (mod 2^32)");
        BigInteger expectedRr = BigInteger.ONE.shiftLeft(4096).mod(n);
        check(rr.equals(expectedRr), "rr == 2^4096 mod n");

        byte[] payload = LocalBridgeAutoStart.formatPublicKeyPayload(pub);
        check(payload[payload.length - 1] == 0, "public key payload is NUL-terminated");
        String payloadStr = new String(payload, 0, payload.length - 1, StandardCharsets.UTF_8);
        check(payloadStr.endsWith(" liquid-launcher@tv"), "public key includes user@host comment");
        byte[] decodedStruct = Base64.decode(payloadStr.substring(0, payloadStr.indexOf(' ')), Base64.DEFAULT);
        check(java.util.Arrays.equals(struct, decodedStruct), "Base64 round-trip matches 524-byte struct");

        // Verify raw RSA PKCS#1 v1.5 SHA-1 DigestInfo signature matches AOSP adbd RSA_verify(NID_sha1)
        byte[] token = new byte[20];
        for (int i = 0; i < 20; i++) token[i] = (byte) (0x41 + i);
        byte[] sig = LocalBridgeAutoStart.signAdbToken(pair.getPrivate(), token);
        check(sig.length == 256, "RSA-2048 signature is 256 bytes");
        BigInteger decrypted = new BigInteger(1, sig).modPow(pub.getPublicExponent(), n);
        byte[] em = decrypted.toByteArray();
        // Leading 0x00 is omitted by BigInteger, so em starts with 0x01 followed by 0xFF padding, 0x00, prefix, token
        check(em.length == 255 && em[0] == 0x01, "PKCS#1 v1.5 Type 1 block header 0x00 0x01");
        int sepIdx = 1;
        while (sepIdx < em.length && em[sepIdx] == (byte) 0xff) sepIdx++;
        check(sepIdx == 255 - 1 - 15 - 20 && em[sepIdx] == 0x00, "PKCS#1 v1.5 0xFF padding and 0x00 separator");
        for (int i = 0; i < 15; i++) {
            if (em[sepIdx + 1 + i] != LocalBridgeAutoStart.SHA1_DIGEST_INFO_PREFIX[i]) {
                throw new AssertionError("DigestInfo prefix byte mismatch at " + i);
            }
        }
        cases++;
        for (int i = 0; i < 20; i++) {
            if (em[sepIdx + 16 + i] != token[i]) {
                throw new AssertionError("Signed token byte mismatch at " + i);
            }
        }
        cases++;

        // 2. ADB packet framing & safe base.apk launch command
        byte[] cnxn = LocalBridgeAutoStart.buildPacket(
            LocalBridgeAutoStart.A_CNXN, LocalBridgeAutoStart.A_VERSION, LocalBridgeAutoStart.MAX_DATA,
            "host::features=cmd\0".getBytes(StandardCharsets.UTF_8));
        ByteBuffer p = ByteBuffer.wrap(cnxn).order(ByteOrder.LITTLE_ENDIAN);
        check(p.getInt() == LocalBridgeAutoStart.A_CNXN, "packet command matches A_CNXN");
        check(p.getInt() == LocalBridgeAutoStart.A_VERSION, "packet arg0 matches A_VERSION");
        check(p.getInt() == LocalBridgeAutoStart.MAX_DATA, "packet arg1 matches MAX_DATA");
        int dlen = p.getInt();
        int dchk = p.getInt();
        int magic = p.getInt();
        check(dlen == 19 && dchk == LocalBridgeAutoStart.checksum("host::features=cmd\0".getBytes(StandardCharsets.UTF_8)),
            "packet length and byte-sum checksum valid");
        check(magic == (LocalBridgeAutoStart.A_CNXN ^ 0xffffffff), "packet magic == command ^ 0xffffffff");

        check(LocalBridgeAutoStart.isSafeApkPath("/data/app/com.gathin.tvhome.liquid-2h9qDVEF_9nO6v-ytZilCg==/base.apk"),
            "valid Android 10 /data/app base.apk accepted");
        check(LocalBridgeAutoStart.isSafeApkPath("/data/app/~~abc123==/com.gathin.tvhome.liquid-xyz==/base.apk"),
            "valid Android 11+ /data/app/~~... base.apk accepted");
        check(!LocalBridgeAutoStart.isSafeApkPath("/data/app/foo'; rm -rf /; '/base.apk"),
            "shell injection path rejected");
        check(!LocalBridgeAutoStart.isSafeApkPath("/data/app/../local/tmp/base.apk"),
            "path traversal rejected");
        String cmd = LocalBridgeAutoStart.buildStartCommand("/data/app/com.gathin.tvhome.liquid-abc==/base.apk");
        check(cmd.contains("CLASSPATH='/data/app/com.gathin.tvhome.liquid-abc==/base.apk'")
            && cmd.contains("local.launcherbridge.SpotifyMediaBridge"),
            "start command launches bundled bridge directly from base.apk");
        String fallbackCmd = LocalBridgeAutoStart.buildStartCommand("bad;id");
        check(fallbackCmd.contains("/data/local/tmp/liquid-spotify-bridge.dex"),
            "invalid apk path safely falls back to fixed dex constant");
        check(LocalBridgeAutoStart.computeRetryDelayMs(1) == 30_000L
            && LocalBridgeAutoStart.computeRetryDelayMs(2) == 120_000L
            && LocalBridgeAutoStart.computeRetryDelayMs(3) == 600_000L,
            "auto-start backoff progresses 30s -> 2m -> 10m");

        // 3. Cover art URI safety & extraction priority
        check(MediaSources.isSafeArtUri("https://lh3.googleusercontent.com/cover.jpg"),
            "public HTTPS cover URI allowed");
        check(MediaSources.isSafeArtUri("content://com.music.bitchord.tv.provider/art/123"),
            "content:// cover URI allowed");
        check(!MediaSources.isSafeArtUri("http://example.com/art.jpg"), "cleartext http:// rejected");
        check(!MediaSources.isSafeArtUri("file:///data/data/secret"), "file:// rejected");
        check(!MediaSources.isSafeArtUri("https://127.0.0.1/art.jpg"), "loopback HTTPS rejected");
        check(!MediaSources.isSafeArtUri("https://192.168.1.5/art.jpg"), "RFC1918 192.168 rejected");
        check(!MediaSources.isSafeArtUri("https://10.0.0.1/art.jpg"), "RFC1918 10.x rejected");
        check(!MediaSources.isSafeArtUri("https://172.16.0.1/art.jpg"), "RFC1918 172.16 rejected");
        check(!MediaSources.isSafeArtUri("https://localhost/art.jpg"), "localhost rejected");
        check(!MediaSources.isSafeArtUri("https://tv.local/art.jpg"), ".local rejected");

        MediaMetadata uriMeta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, "file:///etc/hosts")
            .putString(MediaMetadata.METADATA_KEY_ART_URI, "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg")
            .build();
        check("https://i.ytimg.com/vi/abc12345678/hqdefault.jpg".equals(SpotifyMediaBridge.extractArtUri(uriMeta)),
            "extractArtUri skips unsafe file:// and selects valid ART_URI");

        // 4. Zero-actions fallback policy (strictly preserving explicit bitmasks)
        check(MediaSources.effectiveActions(0L, 3) == 566L, "active PLAYING with actions=0 gets basic controls");
        check(MediaSources.effectiveActions(0L, 2) == 566L, "active PAUSED with actions=0 gets basic controls");
        check(MediaSources.effectiveActions(0L, 0) == 0L, "idle STATE_NONE with actions=0 stays 0");
        check(MediaSources.effectiveActions(2L, 3) == 2L, "explicit actions=2 preserved strictly");
        check(MediaSources.effectiveActions(4L, 2) == 4L, "explicit actions=4 preserved strictly");

        System.out.println("FIX153_CHECK_OK cases=" + cases);
    }
}
