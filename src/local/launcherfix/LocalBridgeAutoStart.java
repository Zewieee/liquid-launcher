package local.launcherfix;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;

/**
 * Pure-Java, zero-dependency, user-authorized local ADB loopback (127.0.0.1:5555) starter for
 * SpotifyMediaBridge.
 *
 * Security & consent model:
 * - Connects strictly to IPv4 loopback 127.0.0.1:5555 (never any remote address).
 * - Uses a private RSA-2048 keypair stored only inside Context.getFilesDir().
 * - Never triggers Android's "Allow USB debugging?" dialog in background mode; the dialog is only
 *   shown when the user explicitly clicks "Enable bridge" / "Bật cầu nối" in Music Player and taps
 *   "Always allow" -> OK once.
 * - Thereafter, after any TV reboot (when adbd is listening on loopback 5555), automatically
 *   restarts liquid_spotify_bridge directly from the launcher's own base.apk so future music app
 *   updates that restrict external Media3/MediaBrowser access remain readable via MediaSessionManager.
 */
final class LocalBridgeAutoStart {
    static final int ADB_PORT = 5555;
    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_CLSE = 0x45534c43;
    static final int A_WRTE = 0x45545257;

    static final int A_VERSION = 0x01000000;
    static final int MAX_DATA = 4096;
    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;

    static final int STATUS_STARTED = 1;
    static final int STATUS_WAITING_APPROVAL = 2;
    static final int STATUS_UNAVAILABLE = 3;
    static final int STATUS_NEEDS_APPROVAL = 4;
    static final int STATUS_FAILED = 5;
    static final int STATUS_STARTED_ONCE = 6;

    static final int ANDROID_PUBKEY_MODULUS_SIZE = 256; // 2048-bit RSA
    static final int ANDROID_PUBKEY_MODULUS_WORDS = ANDROID_PUBKEY_MODULUS_SIZE / 4; // 64
    static final int ANDROID_PUBKEY_STRUCT_SIZE = 4 + 4 + ANDROID_PUBKEY_MODULUS_SIZE * 2 + 4; // 524

    // ASN.1 DER DigestInfo prefix for SHA-1 (RFC 3447 / AOSP adbd RSA_verify(NID_sha1, token, 20, ...))
    static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[]{
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final String PREFS = "local_bridge_auto";
    private static final String KEY_AUTHORIZED = "adb_authorized";
    private static final String PRIV_FILE = "local_adb_rsa.p8";
    private static final String PUB_FILE = "local_adb_rsa.pub";
    private static final String BRIDGE_CLASS = "local.launcherbridge.SpotifyMediaBridge";
    private static final String FALLBACK_DEX = "/data/local/tmp/liquid-spotify-bridge.dex";

    private static final int CONNECT_TIMEOUT_MS = 1500;
    private static final int HANDSHAKE_TIMEOUT_MS = 4000;
    private static final int PROBE_TIMEOUT_MS = 2500;
    private static final int APPROVAL_TIMEOUT_MS = 45_000;
    private static final int SHELL_TIMEOUT_MS = 9000;
    private static final long BOOT_WINDOW_MS = 90_000L;

    interface Listener {
        void onStatus(int status);
    }

    private static final ThreadPoolExecutor WORKER = createWorker();
    private static ThreadPoolExecutor createWorker() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread t = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "local-adb-bridge");
                t.setDaemon(true);
                return t;
            });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static volatile Handler sMain;
    private static Handler mainHandler() {
        Handler h = sMain;
        if (h == null) {
            Looper l = Looper.getMainLooper();
            if (l != null) {
                h = new Handler(l);
                sMain = h;
            }
        }
        return h;
    }
    private static void postMain(Runnable r) {
        if (r == null) return;
        Handler h = mainHandler();
        if (h != null) h.post(r);
        else r.run();
    }
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static volatile long nextAutoAttemptAt;
    private static volatile int consecutiveFailures;

    private LocalBridgeAutoStart() {}

    static boolean isAuthorized(Context context) {
        if (context == null) return false;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return prefs.getBoolean(KEY_AUTHORIZED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void setAuthorized(Context context, boolean value) {
        if (context == null) return;
        try {
            context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTHORIZED, value).apply();
        } catch (Throwable ignored) {}
    }

    static void onBridgeConnected() {
        consecutiveFailures = 0;
        nextAutoAttemptAt = 0L;
    }

    static long computeRetryDelayMs(int failures) {
        return computeRetryDelayMs(failures, false);
    }

    static long computeRetryDelayMs(int failures, boolean bootWindow) {
        if (bootWindow) {
            if (failures <= 1) return 4_000L;
            if (failures == 2) return 12_000L;
            return 30_000L;
        }
        if (failures <= 1) return 30_000L;
        if (failures == 2) return 120_000L;
        return 600_000L;
    }

    /**
     * Background auto-heal after TV reboot: runs ONLY if the user previously authorized this
     * launcher's local ADB key via the system dialog. Never pops a dialog unprompted.
     */
    static void maybeAutoStart(Context context, Runnable onLaunched) {
        if (context == null || SpotifyBridgeProvider.isConnected()) return;
        final Context app = context.getApplicationContext();
        if (!isAuthorized(app)) return;
        long now = SystemClock.elapsedRealtime();
        if (now < nextAutoAttemptAt) return;
        if (!IN_FLIGHT.compareAndSet(false, true)) return;
        WORKER.execute(() -> {
            try {
                if (SpotifyBridgeProvider.isConnected()) return;
                int status = connectAndLaunch(app, false, null);
                if (status == STATUS_STARTED || status == STATUS_STARTED_ONCE) {
                    consecutiveFailures = 0;
                    nextAutoAttemptAt = SystemClock.elapsedRealtime() + 8_000L;
                    if (onLaunched != null) postMain(onLaunched);
                } else {
                    if (status == STATUS_NEEDS_APPROVAL) {
                        // User revoked USB debugging authorization; stop silent retries until re-approved.
                        setAuthorized(app, false);
                    }
                    int count = ++consecutiveFailures;
                    boolean bootWindow = SystemClock.elapsedRealtime() < BOOT_WINDOW_MS;
                    nextAutoAttemptAt = SystemClock.elapsedRealtime() + computeRetryDelayMs(count, bootWindow);
                }
            } finally {
                IN_FLIGHT.set(false);
            }
        });
    }

    /**
     * User-initiated start / one-time pairing from MiniPlayer UI.
     */
    static void requestStart(Context context, Listener listener) {
        if (context == null) {
            if (listener != null) postMain(() -> listener.onStatus(STATUS_FAILED));
            return;
        }
        final Context app = context.getApplicationContext();
        if (SpotifyBridgeProvider.isConnected() && isAuthorized(app)) {
            if (listener != null) postMain(() -> listener.onStatus(STATUS_STARTED));
            return;
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            if (listener != null) postMain(() -> listener.onStatus(STATUS_WAITING_APPROVAL));
            return;
        }
        consecutiveFailures = 0;
        nextAutoAttemptAt = 0L;
        WORKER.execute(() -> {
            try {
                int status = connectAndLaunch(app, true, listener);
                if (listener != null) {
                    final int finalStatus = status;
                    postMain(() -> listener.onStatus(finalStatus));
                }
            } finally {
                IN_FLIGHT.set(false);
            }
        });
    }

    private static int connectAndLaunch(Context app, boolean interactive, Listener listener) {
        String apkPath = "";
        try {
            apkPath = app.getApplicationInfo().sourceDir;
        } catch (Throwable ignored) {}
        String command = buildStartCommand(apkPath);
        if (command == null) return STATUS_FAILED;

        KeyPair keys;
        try {
            keys = loadOrCreateKeyPair(app);
        } catch (Exception keyError) {
            return STATUS_FAILED;
        }

        int status = executeHandshake(ADB_PORT, keys, command, interactive, interactive, listener);
        if (status == STATUS_STARTED || status == STATUS_STARTED_ONCE) {
            long waitEnd = SystemClock.elapsedRealtime() + 1200L;
            while (!SpotifyBridgeProvider.isConnected() && SystemClock.elapsedRealtime() < waitEnd) {
                try { Thread.sleep(100L); } catch (InterruptedException ie) { break; }
            }
            if (!SpotifyBridgeProvider.isConnected()) {
                android.util.Log.w("LocalBridgeAuto", "Bridge process exited or did not bind to provider");
                return STATUS_FAILED;
            }
            setAuthorized(app, status == STATUS_STARTED);
            return status;
        }
        return status;
    }

    static int runHandshakeForTest(int port, KeyPair keys, String apkPath,
                                   boolean interactive, boolean verifyPersist) {
        return executeHandshake(port, keys, buildStartCommand(apkPath), interactive, verifyPersist, null);
    }

    private static int executeHandshake(int port, KeyPair keys, String command,
                                        boolean interactive, boolean verifyPersist, Listener listener) {
        Socket socket = new Socket();
        boolean sentPublicKey = false;
        try {
            InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
            socket.connect(new InetSocketAddress(loopback, port), CONNECT_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            writePacket(out, A_CNXN, A_VERSION, MAX_DATA,
                "host::features=cmd\0".getBytes(StandardCharsets.UTF_8));

            Packet reply = readPacket(in);
            boolean sentSignature = false;

            while (reply.command == A_AUTH) {
                if (reply.arg0 != AUTH_TOKEN || reply.payload.length == 0 || reply.payload.length > 64) {
                    return STATUS_FAILED;
                }
                if (!sentSignature) {
                    sentSignature = true;
                    byte[] sig = signAdbToken(keys.getPrivate(), reply.payload);
                    writePacket(out, A_AUTH, AUTH_SIGNATURE, 0, sig);
                    reply = readPacket(in);
                } else if (interactive && !sentPublicKey) {
                    sentPublicKey = true;
                    if (listener != null) {
                        postMain(() -> listener.onStatus(STATUS_WAITING_APPROVAL));
                    }
                    socket.setSoTimeout(APPROVAL_TIMEOUT_MS);
                    byte[] pubPayload = formatPublicKeyPayload((RSAPublicKey) keys.getPublic());
                    writePacket(out, A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload);
                    reply = readPacket(in);
                } else {
                    return STATUS_NEEDS_APPROVAL;
                }
            }

            if (reply.command != A_CNXN) {
                return STATUS_FAILED;
            }

            socket.setSoTimeout(SHELL_TIMEOUT_MS);
            int localId = 1;
            int remoteId = 0;
            writePacket(out, A_OPEN, localId, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));

            StringBuilder stdout = new StringBuilder();
            long deadline = SystemClock.elapsedRealtime() + SHELL_TIMEOUT_MS;
            while (SystemClock.elapsedRealtime() < deadline) {
                Packet msg;
                try {
                    msg = readPacket(in);
                } catch (EOFException eof) {
                    break;
                }
                if (msg.command == A_OKAY && msg.arg1 == localId) {
                    if (remoteId == 0) remoteId = msg.arg0;
                } else if (msg.command == A_WRTE && msg.arg1 == localId) {
                    if (remoteId == 0) remoteId = msg.arg0;
                    if (msg.payload.length > 0 && stdout.length() < 512) {
                        stdout.append(new String(msg.payload, StandardCharsets.UTF_8));
                    }
                    writePacket(out, A_OKAY, localId, remoteId, new byte[0]);
                } else if (msg.command == A_CLSE && msg.arg1 == localId) {
                    if (remoteId == 0) remoteId = msg.arg0;
                    writePacket(out, A_CLSE, localId, remoteId, new byte[0]);
                    break;
                }
            }

            String text = stdout.toString();
            if (text.contains("BRIDGE_FAILED")
                    || (!text.contains("BRIDGE_READY") && !text.contains("BRIDGE_ALREADY"))) {
                android.util.Log.w("LocalBridgeAuto", "Bridge shell launch failed: " + text.trim());
                return STATUS_FAILED;
            }
            android.util.Log.i("LocalBridgeAuto", "Bridge shell launch ok: " + text.trim());
        } catch (IOException io) {
            return STATUS_UNAVAILABLE;
        } catch (Exception err) {
            return STATUS_FAILED;
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }

        if (sentPublicKey && verifyPersist) {
            return probeAlwaysAllow(port, keys) ? STATUS_STARTED : STATUS_STARTED_ONCE;
        }
        return STATUS_STARTED;
    }

    /**
     * Non-interactive 2nd-connection check: sends ONLY AUTH_SIGNATURE (never AUTH_RSAPUBLICKEY)
     * to verify whether the user checked "Always allow" on Android's USB debugging prompt.
     */
    private static boolean probeAlwaysAllow(int port, KeyPair keys) {
        Socket socket = new Socket();
        try {
            InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
            socket.connect(new InetSocketAddress(loopback, port), CONNECT_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(PROBE_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            writePacket(out, A_CNXN, A_VERSION, MAX_DATA,
                "host::features=cmd\0".getBytes(StandardCharsets.UTF_8));
            Packet reply = readPacket(in);
            if (reply.command == A_CNXN) return true;
            if (reply.command != A_AUTH || reply.arg0 != AUTH_TOKEN
                    || reply.payload.length == 0 || reply.payload.length > 64) {
                return false;
            }
            byte[] sig = signAdbToken(keys.getPrivate(), reply.payload);
            writePacket(out, A_AUTH, AUTH_SIGNATURE, 0, sig);
            Packet authReply = readPacket(in);
            return authReply.command == A_CNXN;
        } catch (Exception ignored) {
            return false;
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    static boolean isSafeApkPath(String path) {
        if (path == null || path.isEmpty() || path.length() > 512) return false;
        if (path.contains("..")) return false;
        return path.matches("^/data/app/[A-Za-z0-9._/~=+-]+/base\\.apk$");
    }

    static String buildStartCommand(String apkSourceDir) {
        String cp = isSafeApkPath(apkSourceDir) ? apkSourceDir : FALLBACK_DEX;
        return "if pidof liquid_spotify_bridge >/dev/null 2>&1; then echo BRIDGE_ALREADY; "
            + "else rm -f /data/local/tmp/liquid-spotify-bridge.log; "
            + "(trap '' HUP; CLASSPATH='" + cp + "' setsid app_process /system/bin "
            + "--nice-name=liquid_spotify_bridge " + BRIDGE_CLASS
            + " </dev/null >/data/local/tmp/liquid-spotify-bridge.log 2>&1 &); "
            + "i=0; while [ $i -lt 25 ]; do "
            + "if grep -q SPOTIFY_BRIDGE_READY /data/local/tmp/liquid-spotify-bridge.log 2>/dev/null "
            + "&& pidof liquid_spotify_bridge >/dev/null 2>&1; then echo BRIDGE_READY; exit 0; fi; "
            + "sleep 0.2; i=$((i+1)); done; "
            + "if pidof liquid_spotify_bridge >/dev/null 2>&1; then echo BRIDGE_READY; else echo BRIDGE_FAILED; fi; fi";
    }

    private static synchronized KeyPair loadOrCreateKeyPair(Context app) throws Exception {
        File dir = app.getFilesDir();
        File privFile = new File(dir, PRIV_FILE);
        File pubFile = new File(dir, PUB_FILE);
        if (privFile.isFile() && pubFile.isFile() && privFile.length() > 64 && pubFile.length() > 64) {
            try {
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(readBytes(privFile)));
                RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new X509EncodedKeySpec(readBytes(pubFile)));
                if (pub.getModulus().bitLength() == 2048) {
                    return new KeyPair(pub, priv);
                }
            } catch (Exception ignored) {}
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        writeBytes(privFile, pair.getPrivate().getEncoded());
        writeBytes(pubFile, pair.getPublic().getEncoded());
        return pair;
    }

    private static byte[] readBytes(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static void writeBytes(File file, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
            out.flush();
        }
    }

    /**
     * Signs an ADB 20-byte AUTH_TOKEN with RSASSA-PKCS1-v1_5 SHA-1 DigestInfo (matching AOSP adbd's
     * RSA_verify(NID_sha1, token, 20, sig, sig_len, pubkey)).
     */
    static byte[] signAdbToken(PrivateKey privateKey, byte[] token) throws Exception {
        if (privateKey == null || token == null || token.length == 0 || token.length > 64) {
            throw new IllegalArgumentException("Invalid ADB auth token");
        }
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(digestInfo);
    }

    /**
     * Encodes an RSA-2048 public key into AOSP's 524-byte RSAPublicKey binary struct:
     * uint32 len(64) | uint32 n0inv | uint32[64] n (LE) | uint32[64] rr (LE) | uint32 exponent.
     */
    static byte[] encodeAndroidPublicKey(RSAPublicKey pub) {
        if (pub == null) throw new IllegalArgumentException("Missing RSA public key");
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();
        if (n.bitLength() != 2048) throw new IllegalArgumentException("Expected 2048-bit RSA key");

        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0 = n.mod(r32);
        int n0inv = n0.modInverse(r32).negate().mod(r32).intValue();

        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(ANDROID_PUBKEY_STRUCT_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ANDROID_PUBKEY_MODULUS_WORDS);
        buf.putInt(n0inv);
        putLittleEndianUnsigned(buf, n, ANDROID_PUBKEY_MODULUS_SIZE);
        putLittleEndianUnsigned(buf, rr, ANDROID_PUBKEY_MODULUS_SIZE);
        buf.putInt(e.intValue());
        return buf.array();
    }

    private static void putLittleEndianUnsigned(ByteBuffer out, BigInteger value, int sizeBytes) {
        byte[] be = value.toByteArray();
        int start = (be.length > 0 && be[0] == 0) ? 1 : 0;
        int len = be.length - start;
        for (int i = 0; i < sizeBytes; i++) {
            int idx = be.length - 1 - i;
            out.put((i < len && idx >= start) ? be[idx] : (byte) 0);
        }
    }

    static byte[] formatPublicKeyPayload(RSAPublicKey pub) {
        byte[] struct = encodeAndroidPublicKey(pub);
        String encoded = Base64.encodeToString(struct, Base64.NO_WRAP) + " liquid-launcher@tv\0";
        return encoded.getBytes(StandardCharsets.UTF_8);
    }

    static int checksum(byte[] payload) {
        if (payload == null) return 0;
        int sum = 0;
        for (byte b : payload) sum += (b & 0xFF);
        return sum;
    }

    static byte[] buildPacket(int command, int arg0, int arg1, byte[] payload) {
        byte[] data = payload == null ? new byte[0] : payload;
        ByteBuffer buf = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(command);
        buf.putInt(arg0);
        buf.putInt(arg1);
        buf.putInt(data.length);
        buf.putInt(checksum(data));
        buf.putInt(command ^ 0xffffffff);
        if (data.length > 0) buf.put(data);
        return buf.array();
    }

    private static void writePacket(OutputStream out, int command, int arg0, int arg1, byte[] payload)
            throws IOException {
        out.write(buildPacket(command, arg0, arg1, payload));
        out.flush();
    }

    private static Packet readPacket(InputStream in) throws IOException {
        byte[] header = new byte[24];
        readFully(in, header);
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = buf.getInt();
        int arg0 = buf.getInt();
        int arg1 = buf.getInt();
        int len = buf.getInt();
        int check = buf.getInt();
        int magic = buf.getInt();
        if ((cmd ^ 0xffffffff) != magic || len < 0 || len > 1024 * 1024) {
            throw new IOException("Malformed ADB header");
        }
        byte[] payload = len == 0 ? new byte[0] : new byte[len];
        if (len > 0) readFully(in, payload);
        if (checksum(payload) != check && len > 0) {
            // Note: ADB protocol v2+ sets checksum=0; accept either matching sum or 0.
            if (check != 0) throw new IOException("ADB checksum mismatch");
        }
        return new Packet(cmd, arg0, arg1, payload);
    }

    private static void readFully(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) throw new EOFException("ADB stream closed");
            off += n;
        }
    }

    static final class Packet {
        final int command, arg0, arg1;
        final byte[] payload;
        Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }
}
