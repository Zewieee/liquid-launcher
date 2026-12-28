package local.launcherfix;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Ephemeral LAN-only HTTP/1.1 transfer server active strictly while LanTransferDialog is open.
 * Streams uploads straight to disk using a fixed 64 KB buffer (zero full-file RAM buffering)
 * and rejects non-LAN peers, invalid tokens, oversized uploads, and bad file headers.
 */
final class LanCompanionServer implements Closeable {
    interface HandlerCallbacks {
        String exportBackupJson() throws IOException;
        String handleUpload(String kind, String fileName, File tempFile) throws IOException;
    }

    private final File tempDir;
    private final boolean vi;
    private final String model;
    private final HandlerCallbacks callbacks;
    private final String sessionToken;
    private final ThreadPoolExecutor requestPool;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean closed;

    LanCompanionServer(File tempDir, boolean vi, String model, HandlerCallbacks callbacks) {
        this.tempDir = tempDir;
        this.vi = vi;
        this.model = model;
        this.callbacks = callbacks;
        this.sessionToken = generateToken();
        this.requestPool = new ThreadPoolExecutor(1, 3, 15L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), task -> {
                Thread t = new Thread(task, "liquid-lan-req");
                t.setDaemon(true);
                return t;
            });
        this.requestPool.allowCoreThreadTimeOut(true);
    }

    private static String generateToken() {
        byte[] bytes = new byte[8];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(16);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    void start() throws IOException {
        start(null);
    }

    void start(InetAddress bindAddress) throws IOException {
        if (closed) throw new IOException("Server already closed");
        serverSocket = bindAddress == null ? new ServerSocket(0, 8) : new ServerSocket(0, 8, bindAddress);
        acceptThread = new Thread(this::acceptLoop, "liquid-lan-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    int port() {
        ServerSocket ss = serverSocket;
        return ss == null ? -1 : ss.getLocalPort();
    }

    String token() {
        return sessionToken;
    }

    static String resolveLanIpv4() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (!LanCompanionProtocol.isAllowedLanClient(ip)) continue;
                    if (name.startsWith("wlan") || name.startsWith("eth")) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    private void acceptLoop() {
        // close() nulls the field: read it once so a racing close cannot NPE this thread.
        final ServerSocket ss = serverSocket;
        if (ss == null) return;
        while (!closed) {
            try {
                final Socket client = ss.accept();
                try {
                    requestPool.execute(() -> handleClient(client));
                } catch (RejectedExecutionException busy) {
                    try { client.close(); } catch (IOException ignored) {}
                }
            } catch (IOException | RuntimeException ignored) {
                if (closed || ss.isClosed()) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30_000);
            InetAddress remote = s.getInetAddress();
            String remoteIp = remote == null ? "" : remote.getHostAddress();
            OutputStream out = s.getOutputStream();
            if (!LanCompanionProtocol.isAllowedLanClient(remoteIp)) {
                writeText(out, 403, "Forbidden", "text/plain; charset=utf-8", "LAN only");
                return;
            }
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 16 * 1024);
            String requestLine = readLine(in, 2048);
            if (requestLine == null || requestLine.isEmpty()) return;

            long contentLength = -1L;
            String hostHeader = null;
            String originHeader = null;
            String secFetchSite = null;
            String header;
            int headerCount = 0;
            while ((header = readLine(in, 4096)) != null && !header.isEmpty()) {
                if (++headerCount > 64) {
                    writeText(out, 431, "Headers Too Large", "text/plain; charset=utf-8", "Too many headers");
                    return;
                }
                int colon = header.indexOf(':');
                if (colon > 0) {
                    String key = header.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = header.substring(colon + 1).trim();
                    if ("content-length".equals(key)) {
                        try {
                            contentLength = Long.parseLong(val);
                        } catch (NumberFormatException ignored) {
                            contentLength = -1L;
                        }
                    } else if ("host".equals(key)) {
                        hostHeader = val;
                    } else if ("origin".equals(key)) {
                        originHeader = val;
                    } else if ("sec-fetch-site".equals(key)) {
                        secFetchSite = val;
                    }
                }
            }

            if (!LanCompanionProtocol.isValidHostHeader(hostHeader, s.getLocalPort())) {
                writeText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Invalid Host header");
                return;
            }

            LanCompanionProtocol.Route route = LanCompanionProtocol.parseRoute(requestLine, sessionToken);
            if (route.kind == LanCompanionProtocol.Route.KIND_FORBIDDEN) {
                writeText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Invalid session token");
                return;
            }
            if (route.kind == LanCompanionProtocol.Route.KIND_INVALID) {
                writeText(out, 404, "Not Found", "text/plain; charset=utf-8", "Not found");
                return;
            }
            if (route.kind == LanCompanionProtocol.Route.KIND_INDEX) {
                String html = LanCompanionProtocol.buildMobileHtml(sessionToken, vi, model);
                writeText(out, 200, "OK", "text/html; charset=utf-8", html);
                return;
            }
            if (route.kind == LanCompanionProtocol.Route.KIND_BACKUP_GET) {
                String json = callbacks.exportBackupJson();
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Disposition: attachment; filename=\"" + LauncherBackupPolicy.BACKUP_FILENAME + "\"\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
                return;
            }
            if (route.kind == LanCompanionProtocol.Route.KIND_UPLOAD) {
                if (LanCompanionProtocol.isCrossOriginBrowserRequest(originHeader, secFetchSite, hostHeader)) {
                    writeText(out, 403, "Forbidden", "text/plain; charset=utf-8", "Cross-origin upload blocked");
                    return;
                }
                handleUploadStream(in, out, route, contentLength);
            }
        } catch (Throwable ignored) {}
    }

    private void handleUploadStream(BufferedInputStream in, OutputStream out,
                                    LanCompanionProtocol.Route route, long contentLength) throws IOException {
        long maxBytes = LanCompanionProtocol.maxBytesForUploadKind(route.uploadKind);
        if (contentLength <= 0L || contentLength > maxBytes) {
            writeText(out, 413, "Payload Too Large", "text/plain; charset=utf-8",
                vi ? "Tệp rỗng hoặc vượt giới hạn dung lượng" : "Empty or oversized file");
            return;
        }
        if (!tempDir.isDirectory()) tempDir.mkdirs();
        String baseName = route.fileName;
        int dot = baseName.lastIndexOf('.');
        if (dot > 0) baseName = baseName.substring(0, dot);
        baseName = baseName.replaceAll("[^A-Za-z0-9_-]", "_");
        if (baseName.length() < 3) baseName = "phone";
        if (baseName.length() > 32) baseName = baseName.substring(0, 32);
        File tmp = File.createTempFile(baseName + "-", ".tmp", tempDir);
        try {
            byte[] headerBuf = new byte[16];
            int headerRead = 0;
            byte[] buf = new byte[64 * 1024];
            long remaining = contentLength;
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                while (remaining > 0L) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = in.read(buf, 0, want);
                    if (n < 0) throw new IOException("Truncated upload");
                    if (headerRead < headerBuf.length) {
                        int copy = Math.min(headerBuf.length - headerRead, n);
                        System.arraycopy(buf, 0, headerBuf, headerRead, copy);
                        headerRead += copy;
                        if (headerRead >= headerBuf.length || remaining - n <= 0L) {
                            int magic = LanCompanionProtocol.sniffMagic(headerBuf, headerRead);
                            if (!matchesKind(route.uploadKind, magic, contentLength)) {
                                writeText(out, 400, "Bad Request", "text/plain; charset=utf-8",
                                    vi ? "Định dạng tệp không hợp lệ" : "Unsupported file format");
                                return;
                            }
                        }
                    }
                    fos.write(buf, 0, n);
                    remaining -= n;
                }
                fos.getFD().sync();
            }
            int finalMagic = LanCompanionProtocol.sniffMagic(headerBuf, headerRead);
            if (!matchesKind(route.uploadKind, finalMagic, contentLength)) {
                writeText(out, 400, "Bad Request", "text/plain; charset=utf-8",
                    vi ? "Định dạng tệp không hợp lệ" : "Unsupported file format");
                return;
            }
            String msg = callbacks.handleUpload(route.uploadKind, route.fileName, tmp);
            writeText(out, 200, "OK", "text/plain; charset=utf-8", msg == null ? "OK" : msg);
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("LanCompanion", "Upload failed", e);
            writeText(out, 400, "Bad Request", "text/plain; charset=utf-8",
                vi ? "Tải lên thất bại" : "Upload failed");
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static boolean matchesKind(String kind, int magic, long length) {
        if ("backup".equals(kind)) return magic == LanCompanionProtocol.MAGIC_JSON && length <= LauncherBackupPolicy.MAX_BACKUP_BYTES;
        if ("font".equals(kind)) return magic == LanCompanionProtocol.MAGIC_FONT && length <= LanCompanionProtocol.MAX_FONT_BYTES;
        if ("wallpaper".equals(kind)) {
            if (magic == LanCompanionProtocol.MAGIC_IMAGE) return length <= LanCompanionProtocol.MAX_IMAGE_BYTES;
            if (magic == LanCompanionProtocol.MAGIC_VIDEO) return length <= LanCompanionProtocol.MAX_VIDEO_BYTES;
            return false;
        }
        return false;
    }

    private static String readLine(InputStream in, int maxLen) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') {
                sb.append((char) b);
                if (sb.length() > maxLen) throw new IOException("Header line too long");
            }
        }
        if (b == -1 && sb.length() == 0) return null;
        return sb.toString();
    }

    private static void writeText(OutputStream out, int code, String reason, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Referrer-Policy: no-referrer\r\n"
            + "X-Content-Type-Options: nosniff\r\n"
            + "Cache-Control: no-store\r\n"
            + "Content-Length: " + bytes.length + "\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    @Override
    public void close() {
        closed = true;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) {}
        }
        requestPool.shutdownNow();
    }
}
