package local.launcherfix;

import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ECC TDD regression & loopback E2E verification suite for fix.154:
 * Reproduces the exact post-reboot / PTY-SIGHUP / alwaysAllow=false failures observed on TV
 * against a real in-process loopback TCP mock adbd server on 127.0.0.1.
 */
public final class Fix154Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix154Check failed: " + msg);
        cases++;
    }

    private static final class MockAdbd implements AutoCloseable {
        final ServerSocket server;
        final boolean acceptSignatureInitially;
        final boolean persistAfterPublicKey;
        final String shellReply;
        final AtomicBoolean sawPublicKey = new AtomicBoolean(false);
        final AtomicInteger connections = new AtomicInteger(0);
        final AtomicReference<String> lastShellCmd = new AtomicReference<>("");
        final AtomicBoolean authorizedOnLaterConn;
        volatile boolean stopped;
        final Thread loop;

        MockAdbd(boolean acceptSignatureInitially, boolean persistAfterPublicKey, String shellReply) throws IOException {
            this.acceptSignatureInitially = acceptSignatureInitially;
            this.persistAfterPublicKey = persistAfterPublicKey;
            this.shellReply = shellReply;
            this.authorizedOnLaterConn = new AtomicBoolean(acceptSignatureInitially);
            this.server = new ServerSocket(0, 4, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            this.server.setSoTimeout(4000);
            this.loop = new Thread(this::serve, "mock-adbd");
            this.loop.setDaemon(true);
            this.loop.start();
        }

        int port() { return server.getLocalPort(); }

        private void serve() {
            while (!stopped) {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(3000);
                    connections.incrementAndGet();
                    handleClient(s);
                } catch (IOException ignored) {
                    if (stopped) break;
                }
            }
        }

        private void handleClient(Socket s) throws IOException {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            LocalBridgeAutoStart.Packet cnxn = readPkt(in);
            if (cnxn.command != LocalBridgeAutoStart.A_CNXN) return;

            byte[] token = new byte[20];
            for (int i = 0; i < 20; i++) token[i] = (byte) (0x11 + i);
            writePkt(out, LocalBridgeAutoStart.A_AUTH, LocalBridgeAutoStart.AUTH_TOKEN, 0, token);

            LocalBridgeAutoStart.Packet auth1 = readPkt(in);
            if (auth1.command != LocalBridgeAutoStart.A_AUTH || auth1.arg0 != LocalBridgeAutoStart.AUTH_SIGNATURE) {
                return;
            }
            if (authorizedOnLaterConn.get()) {
                writePkt(out, LocalBridgeAutoStart.A_CNXN, LocalBridgeAutoStart.A_VERSION, 4096,
                    "device::ro.product.name=test\0".getBytes(StandardCharsets.UTF_8));
            } else {
                // Reject signature and issue a new token (same as real adbd when key not in adb_keys)
                writePkt(out, LocalBridgeAutoStart.A_AUTH, LocalBridgeAutoStart.AUTH_TOKEN, 0, token);
                LocalBridgeAutoStart.Packet auth2;
                try {
                    auth2 = readPkt(in);
                } catch (EOFException eof) {
                    return; // non-interactive probe closed cleanly without sending pubkey
                }
                if (auth2.command != LocalBridgeAutoStart.A_AUTH || auth2.arg0 != LocalBridgeAutoStart.AUTH_RSAPUBLICKEY) {
                    return;
                }
                sawPublicKey.set(true);
                if (persistAfterPublicKey) {
                    authorizedOnLaterConn.set(true);
                }
                writePkt(out, LocalBridgeAutoStart.A_CNXN, LocalBridgeAutoStart.A_VERSION, 4096,
                    "device::ro.product.name=test\0".getBytes(StandardCharsets.UTF_8));
            }

            // Wait for optional A_OPEN shell command (verification probe disconnects after CNXN)
            LocalBridgeAutoStart.Packet open;
            try {
                open = readPkt(in);
            } catch (EOFException eof) {
                return;
            }
            if (open.command != LocalBridgeAutoStart.A_OPEN) return;
            String dest = new String(open.payload, StandardCharsets.UTF_8);
            if (dest.endsWith("\0")) dest = dest.substring(0, dest.length() - 1);
            lastShellCmd.set(dest);
            int clientId = open.arg0;
            int serverId = 77;
            writePkt(out, LocalBridgeAutoStart.A_OKAY, serverId, clientId, new byte[0]);
            if (shellReply != null && !shellReply.isEmpty()) {
                writePkt(out, LocalBridgeAutoStart.A_WRTE, serverId, clientId,
                    shellReply.getBytes(StandardCharsets.UTF_8));
                readPkt(in); // A_OKAY from client
            }
            writePkt(out, LocalBridgeAutoStart.A_CLSE, serverId, clientId, new byte[0]);
            try { readPkt(in); } catch (IOException ignored) {}
        }

        private static void writePkt(OutputStream out, int cmd, int arg0, int arg1, byte[] payload) throws IOException {
            out.write(LocalBridgeAutoStart.buildPacket(cmd, arg0, arg1, payload));
            out.flush();
        }

        private static LocalBridgeAutoStart.Packet readPkt(InputStream in) throws IOException {
            byte[] hdr = new byte[24];
            readExact(in, hdr);
            ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
            int cmd = bb.getInt(), arg0 = bb.getInt(), arg1 = bb.getInt(), len = bb.getInt();
            bb.getInt(); bb.getInt();
            byte[] data = len > 0 ? new byte[len] : new byte[0];
            if (len > 0) readExact(in, data);
            return new LocalBridgeAutoStart.Packet(cmd, arg0, arg1, data);
        }

        private static void readExact(InputStream in, byte[] dst) throws IOException {
            int off = 0;
            while (off < dst.length) {
                int n = in.read(dst, off, dst.length - off);
                if (n < 0) throw new EOFException();
                off += n;
            }
        }

        @Override public void close() throws IOException {
            stopped = true;
            server.close();
        }
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Shell launch command MUST detach from PTY (setsid + trap HUP) and verify SPOTIFY_BRIDGE_READY
        String cmd = LocalBridgeAutoStart.buildStartCommand("/data/app/com.gathin.tvhome.liquid-abc==/base.apk");
        check(cmd.contains("setsid"), "start command must detach session via setsid to prevent PTY SIGHUP kill");
        check(cmd.contains("HUP"), "start command must trap SIGHUP before detaching");
        check(cmd.contains("SPOTIFY_BRIDGE_READY"), "start command must wait for SPOTIFY_BRIDGE_READY before closing socket");
        check(cmd.contains("BRIDGE_READY") && cmd.contains("BRIDGE_FAILED"),
            "start command reports distinct BRIDGE_READY vs BRIDGE_FAILED outcomes");

        // 2. Boot-window fast retry backoff (4s -> 12s -> 30s) while keeping steady-state 30s -> 2m -> 10m
        check(LocalBridgeAutoStart.computeRetryDelayMs(1, true) == 4_000L, "boot window retry #1 is 4s");
        check(LocalBridgeAutoStart.computeRetryDelayMs(2, true) == 12_000L, "boot window retry #2 is 12s");
        check(LocalBridgeAutoStart.computeRetryDelayMs(3, true) == 30_000L, "boot window retry #3 is 30s");
        check(LocalBridgeAutoStart.computeRetryDelayMs(1, false) == 30_000L, "steady-state retry #1 remains 30s");

        // 3. MiniPlayer bridge pill visibility & mode policy
        check(MiniPlayer.bridgeButtonMode(false, false) == MiniPlayer.BRIDGE_BTN_ENABLE,
            "disconnected + unauthorized shows Enable bridge");
        check(MiniPlayer.bridgeButtonMode(false, true) == MiniPlayer.BRIDGE_BTN_ENABLE,
            "disconnected + authorized shows Enable bridge");
        check(MiniPlayer.bridgeButtonMode(true, false) == MiniPlayer.BRIDGE_BTN_PERSIST,
            "connected + unauthorized shows Save auto-start so user can approve Always allow before reboot");
        check(MiniPlayer.bridgeButtonMode(true, true) == MiniPlayer.BRIDGE_BTN_HIDDEN,
            "connected + authorized hides bridge pill completely");

        // 4. SpotifyBridgeProvider instant connect notification listener
        AtomicInteger bridgeSignals = new AtomicInteger(0);
        Runnable listener = bridgeSignals::incrementAndGet;
        SpotifyBridgeProvider.addConnectListener(listener);
        try {
            SpotifyBridgeProvider.notifyConnectListenersForTest();
            check(bridgeSignals.get() == 1, "SpotifyBridgeProvider notifies active listeners immediately on connect");
        } finally {
            SpotifyBridgeProvider.removeConnectListener(listener);
        }
        SpotifyBridgeProvider.notifyConnectListenersForTest();
        check(bridgeSignals.get() == 1, "removed listener no longer receives notifications");

        // 5. Real loopback TCP mock adbd E2E scenarios
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair keys = gen.generateKeyPair();
        String apk = "/data/app/com.gathin.tvhome.liquid-test==/base.apk";

        // Scenario A: Interactive pair where user ticks "Always allow" -> verified persistent!
        try (MockAdbd mock = new MockAdbd(false, true, "BRIDGE_READY\n")) {
            int res = LocalBridgeAutoStart.runHandshakeForTest(mock.port(), keys, apk, true, true);
            check(res == LocalBridgeAutoStart.STATUS_STARTED,
                "alwaysAllow=true + BRIDGE_READY returns STATUS_STARTED, got " + res);
            check(mock.sawPublicKey.get(), "interactive pair sent AUTH_RSAPUBLICKEY");
            check(mock.connections.get() == 2, "2nd probe connection verified alwaysAllow=true");
            check(mock.lastShellCmd.get().startsWith("shell:") && mock.lastShellCmd.get().contains("setsid"),
                "shell command sent over ADB contains setsid");
        }

        // Scenario B: Interactive pair where user clicks OK WITHOUT ticking "Always allow" (exact 17:58:47 TV bug!)
        try (MockAdbd mock = new MockAdbd(false, false, "BRIDGE_READY\n")) {
            int res = LocalBridgeAutoStart.runHandshakeForTest(mock.port(), keys, apk, true, true);
            check(res == LocalBridgeAutoStart.STATUS_STARTED_ONCE,
                "alwaysAllow=false MUST return STATUS_STARTED_ONCE (not STATUS_STARTED), got " + res);
            check(mock.connections.get() == 2, "2nd probe detected alwaysAllow=false cleanly without triggering a 2nd dialog");
        }

        // Scenario C: Post-reboot silent auto-start when already authorized (zero dialog, zero pubkey!)
        try (MockAdbd mock = new MockAdbd(true, true, "BRIDGE_READY\n")) {
            int res = LocalBridgeAutoStart.runHandshakeForTest(mock.port(), keys, apk, false, false);
            check(res == LocalBridgeAutoStart.STATUS_STARTED,
                "post-reboot silent auto-start returns STATUS_STARTED, got " + res);
            check(!mock.sawPublicKey.get(), "silent auto-start never sends AUTH_RSAPUBLICKEY");
            check(mock.connections.get() == 1, "post-reboot already-authorized flow completes in 1 connection");
        }

        // Scenario D: Bridge child died / failed to print BRIDGE_READY -> MUST NOT claim STATUS_STARTED!
        try (MockAdbd mock = new MockAdbd(true, true, "BRIDGE_FAILED\n")) {
            int res = LocalBridgeAutoStart.runHandshakeForTest(mock.port(), keys, apk, true, false);
            check(res == LocalBridgeAutoStart.STATUS_FAILED,
                "BRIDGE_FAILED must return STATUS_FAILED, never fake success, got " + res);
        }

        // Scenario E: Silent auto-start after user revoked USB debugging -> returns STATUS_NEEDS_APPROVAL cleanly
        try (MockAdbd mock = new MockAdbd(false, false, "BRIDGE_READY\n")) {
            int res = LocalBridgeAutoStart.runHandshakeForTest(mock.port(), keys, apk, false, false);
            check(res == LocalBridgeAutoStart.STATUS_NEEDS_APPROVAL,
                "revoked key in silent mode returns STATUS_NEEDS_APPROVAL without popping dialog, got " + res);
            check(!mock.sawPublicKey.get(), "silent mode never sends AUTH_RSAPUBLICKEY on revoked key");
        }

        System.out.println("FIX154_CHECK_OK cases=" + cases);
    }
}
