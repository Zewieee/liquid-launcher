package local.launcherfix;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Locale;

/**
 * Pure HTTP/1.1 routing, LAN client filtering, magic-byte sniffing, and offline mobile web UI
 * for the ephemeral QR Phone Transfer & Backup Companion (zero Android dependencies).
 */
final class LanCompanionProtocol {
    static final int MAGIC_UNKNOWN = 0;
    static final int MAGIC_IMAGE = 1;
    static final int MAGIC_VIDEO = 2;
    static final int MAGIC_FONT = 3;
    static final int MAGIC_JSON = 4;

    static final long MAX_IMAGE_BYTES = 35L * 1024 * 1024;
    static final long MAX_VIDEO_BYTES = 200L * 1024 * 1024;
    static final long MAX_FONT_BYTES = 20L * 1024 * 1024;

    static final class Route {
        static final int KIND_INVALID = 0;
        static final int KIND_FORBIDDEN = 1;
        static final int KIND_INDEX = 2;
        static final int KIND_BACKUP_GET = 3;
        static final int KIND_UPLOAD = 4;

        final int kind;
        final String uploadKind;
        final String fileName;

        Route(int kind, String uploadKind, String fileName) {
            this.kind = kind;
            this.uploadKind = uploadKind == null ? "" : uploadKind;
            this.fileName = fileName == null ? "" : fileName;
        }
    }

    private LanCompanionProtocol() {}

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= (a.charAt(i) ^ b.charAt(i));
        }
        return diff == 0;
    }

    /** Strictly permits RFC1918 LAN peers and 127.0.0.1 loopback only. */
    static boolean isAllowedLanClient(String ip) {
        if (ip == null || ip.isEmpty()) return false;
        String clean = ip.startsWith("/") ? ip.substring(1) : ip;
        if ("127.0.0.1".equals(clean)) return true;
        if (clean.startsWith("10.") || clean.startsWith("192.168.")) return isValidIpv4(clean);
        if (clean.startsWith("172.")) {
            if (!isValidIpv4(clean)) return false;
            int dot = clean.indexOf('.', 4);
            if (dot <= 4) return false;
            try {
                int second = Integer.parseInt(clean.substring(4, dot));
                return second >= 16 && second <= 31;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    /** Blocks DNS-rebinding domains by requiring Host to be a literal allowed LAN/loopback IPv4:port. */
    static boolean isValidHostHeader(String hostHeader, int expectedPort) {
        if (hostHeader == null) return false;
        String trimmed = hostHeader.trim();
        if (trimmed.isEmpty()) return false;
        int colon = trimmed.indexOf(':');
        String ipPart;
        if (colon > 0) {
            ipPart = trimmed.substring(0, colon);
            try {
                int port = Integer.parseInt(trimmed.substring(colon + 1));
                if (expectedPort > 0 && port != expectedPort) return false;
            } catch (NumberFormatException badPort) {
                return false;
            }
        } else {
            if (expectedPort > 0 && expectedPort != 80) return false;
            ipPart = trimmed;
        }
        return isAllowedLanClient(ipPart);
    }

    /** Blocks cross-origin browser Simple-Request CSRF while allowing same-origin phone XHR & local CLI tests. */
    static boolean isCrossOriginBrowserRequest(String originHeader, String secFetchSiteHeader, String hostHeader) {
        if (secFetchSiteHeader != null && !secFetchSiteHeader.trim().isEmpty()) {
            String site = secFetchSiteHeader.trim().toLowerCase(Locale.ROOT);
            if (!"same-origin".equals(site) && !"none".equals(site)) return true;
        }
        if (originHeader != null && !originHeader.trim().isEmpty()) {
            String origin = originHeader.trim().toLowerCase(Locale.ROOT);
            String expected = "http://" + (hostHeader == null ? "" : hostHeader.trim().toLowerCase(Locale.ROOT));
            if (!origin.equals(expected)) return true;
        }
        return false;
    }

    private static boolean isValidIpv4(String ip) {
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            try {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    static Route parseRoute(String requestLine, String expectedToken) {
        if (requestLine == null || expectedToken == null || expectedToken.isEmpty()) {
            return new Route(Route.KIND_INVALID, "", "");
        }
        String[] parts = requestLine.trim().split("\\s+");
        if (parts.length < 2) return new Route(Route.KIND_INVALID, "", "");
        String method = parts[0];
        String rawTarget = parts[1];
        if (!"GET".equals(method) && !"POST".equals(method)) {
            return new Route(Route.KIND_INVALID, "", "");
        }
        if (rawTarget.contains("..") || rawTarget.contains("\\")) {
            return new Route(Route.KIND_INVALID, "", "");
        }
        int qIdx = rawTarget.indexOf('?');
        String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
        String query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : "";
        if (!path.startsWith("/")) return new Route(Route.KIND_INVALID, "", "");

        String trimmed = path.substring(1);
        int slash = trimmed.indexOf('/');
        String tokenPart = slash >= 0 ? trimmed.substring(0, slash) : trimmed;
        String subPath = slash >= 0 ? trimmed.substring(slash + 1) : "";

        if (!constantTimeEquals(tokenPart, expectedToken)) {
            return new Route(Route.KIND_FORBIDDEN, "", "");
        }

        if ("GET".equals(method)) {
            if (subPath.isEmpty()) return new Route(Route.KIND_INDEX, "", "");
            if ("backup.json".equals(subPath)) return new Route(Route.KIND_BACKUP_GET, "", "");
            return new Route(Route.KIND_INVALID, "", "");
        }

        // POST /<token>/upload?kind=wallpaper|font|backup&name=...
        if ("upload".equals(subPath)) {
            String kind = "";
            String name = "";
            for (String kv : query.split("&")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                String k = kv.substring(0, eq);
                String v = urlDecode(kv.substring(eq + 1));
                if ("kind".equals(k)) kind = v.toLowerCase(Locale.ROOT);
                else if ("name".equals(k)) name = v;
            }
            if (maxBytesForUploadKind(kind) <= 0L) {
                return new Route(Route.KIND_INVALID, "", "");
            }
            return new Route(Route.KIND_UPLOAD, kind, sanitizeFilename(name, kind));
        }
        return new Route(Route.KIND_INVALID, "", "");
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
            return s;
        }
    }

    static String sanitizeFilename(String raw, String fallback) {
        String safeFallback = (fallback == null || fallback.isEmpty()) ? "file" : fallback;
        if (raw == null || raw.isEmpty()) return safeFallback;
        int lastSlash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String base = lastSlash >= 0 ? raw.substring(lastSlash + 1) : raw;
        StringBuilder sb = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isISOControl(c) || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        while (out.startsWith(".")) out = out.substring(1).trim();
        if (out.isEmpty()) return safeFallback;
        return out.length() > 64 ? out.substring(0, 64) : out;
    }

    static long maxBytesForUploadKind(String kind) {
        if ("backup".equals(kind)) return LauncherBackupPolicy.MAX_BACKUP_BYTES;
        if ("font".equals(kind)) return MAX_FONT_BYTES;
        if ("wallpaper".equals(kind)) return MAX_VIDEO_BYTES;
        return 0L;
    }

    static int sniffMagic(byte[] h, int len) {
        if (h == null || len < 4) return MAGIC_UNKNOWN;
        // JPEG
        if ((h[0] & 0xff) == 0xff && (h[1] & 0xff) == 0xd8 && (h[2] & 0xff) == 0xff) return MAGIC_IMAGE;
        // PNG
        if (len >= 8 && (h[0] & 0xff) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return MAGIC_IMAGE;
        // WEBP
        if (len >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return MAGIC_IMAGE;
        // MP4 / ISO BMFF ftyp box
        if (len >= 8 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') return MAGIC_VIDEO;
        // TTF / OTF / TrueType
        int sig = ((h[0] & 0xff) << 24) | ((h[1] & 0xff) << 16) | ((h[2] & 0xff) << 8) | (h[3] & 0xff);
        if (sig == 0x00010000 || sig == 0x4f54544f || sig == 0x74727565) return MAGIC_FONT;
        // JSON object (skip optional UTF-8 BOM & leading whitespace)
        int i = 0;
        if (len >= 3 && (h[0] & 0xff) == 0xef && (h[1] & 0xff) == 0xbb && (h[2] & 0xff) == 0xbf) i = 3;
        while (i < len && (h[i] == ' ' || h[i] == '\t' || h[i] == '\r' || h[i] == '\n')) i++;
        if (i < len && h[i] == '{') return MAGIC_JSON;
        return MAGIC_UNKNOWN;
    }

    static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') sb.append("&amp;");
            else if (c == '<') sb.append("&lt;");
            else if (c == '>') sb.append("&gt;");
            else if (c == '"') sb.append("&quot;");
            else sb.append(c);
        }
        return sb.toString();
    }

    /** 100% offline responsive mobile dark-glass transfer page (zero CDN dependencies). */
    static String buildMobileHtml(String token, boolean vi, String model) {
        String safeModel = escapeHtml(model == null || model.isEmpty() ? "Android TV" : model);
        String title = vi ? "Liquid Launcher · Gửi lên TV" : "Liquid Launcher · Send to TV";
        String sub = vi ? ("Đã nối trực tiếp tới " + safeModel + " qua Wi-Fi nội bộ")
            : ("Connected directly to " + safeModel + " over local Wi-Fi");
        String wpTitle = vi ? "Hình nền & Video MP4" : "Wallpaper & MP4 Video";
        String wpHint = vi ? "Chọn ảnh JPG/PNG/WEBP (≤35 MB) hoặc video MP4 (≤200 MB)"
            : "Pick JPG/PNG/WEBP (≤35 MB) or MP4 video (≤200 MB)";
        String fontTitle = vi ? "Phông chữ tùy chỉnh" : "Custom Font";
        String fontHint = vi ? "Chọn tệp phông .ttf hoặc .otf (≤20 MB)" : "Pick a .ttf or .otf font file (≤20 MB)";
        String bakTitle = vi ? "Sao lưu & Khôi phục" : "Backup & Restore";
        String bakDl = vi ? "⬇ Tải tệp sao lưu JSON về điện thoại" : "⬇ Download Backup JSON";
        String bakUp = vi ? "⬆ Nạp tệp sao lưu JSON lên TV" : "⬆ Restore Backup JSON to TV";
        String ready = vi ? "Sẵn sàng" : "Ready";
        String sending = vi ? "Đang gửi… " : "Uploading… ";
        String doneOk = vi ? "✓ Hoàn tất: " : "✓ Done: ";
        String errPrefix = vi ? "Lỗi: " : "Error: ";

        return "<!doctype html><html><head><meta charset='utf-8'>"
            + "<meta name='referrer' content='no-referrer'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<title>" + title + "</title>"
            + "<style>"
            + "body{margin:0;padding:20px;font-family:system-ui,-apple-system,sans-serif;background:linear-gradient(160deg,#0f1722,#1a2638);color:#f4f7fb;min-height:100vh;box-sizing:border-box}"
            + ".wrap{max-width:460px;margin:0 auto}"
            + "h1{font-size:20px;margin:0 0 6px;font-weight:700}"
            + ".sub{font-size:13px;color:#b8c7dc;margin:0 0 18px}"
            + ".card{background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.14);border-radius:18px;padding:16px;margin-bottom:14px;backdrop-filter:blur(12px)}"
            + ".card h2{font-size:15px;margin:0 0 4px}"
            + ".hint{font-size:12px;color:#adc0d8;margin:0 0 12px}"
            + ".btn{display:block;width:100%;padding:12px 14px;border-radius:12px;border:0;background:rgba(169,203,234,.22);color:#fff;font-size:14px;font-weight:600;text-align:center;text-decoration:none;box-sizing:border-box;cursor:pointer}"
            + ".btn:active{background:rgba(169,203,234,.36)}"
            + ".btn2{margin-top:8px;background:rgba(255,255,255,.12)}"
            + "input[type=file]{display:none}"
            + ".bar{height:6px;background:rgba(255,255,255,.12);border-radius:6px;overflow:hidden;margin-top:12px;display:none}"
            + ".fill{height:100%;width:0%;background:#a9cbea;transition:width .12s}"
            + "#st{font-size:13px;color:#d6e7fa;margin-top:10px;min-height:20px;word-break:break-word}"
            + "</style></head><body><div class='wrap'>"
            + "<h1>" + title + "</h1><p class='sub'>" + sub + "</p>"
            + "<div class='card'><h2>" + wpTitle + "</h2><p class='hint'>" + wpHint + "</p>"
            + "<label class='btn'>" + (vi ? "Chọn ảnh / video MP4" : "Choose photo / MP4")
            + "<input type='file' accept='image/*,video/mp4,.mp4' onchange=\"up('wallpaper',this)\"></label></div>"
            + "<div class='card'><h2>" + fontTitle + "</h2><p class='hint'>" + fontHint + "</p>"
            + "<label class='btn'>" + (vi ? "Chọn tệp .TTF / .OTF" : "Choose .TTF / .OTF")
            + "<input type='file' accept='.ttf,.otf,font/ttf,font/otf,application/octet-stream' onchange=\"up('font',this)\"></label></div>"
            + "<div class='card'><h2>" + bakTitle + "</h2>"
            + "<a class='btn' href='/" + token + "/backup.json'>" + bakDl + "</a>"
            + "<label class='btn btn2'>" + bakUp
            + "<input type='file' accept='.json,application/json' onchange=\"up('backup',this)\"></label></div>"
            + "<div class='bar' id='bar'><div class='fill' id='fill'></div></div><div id='st'>" + ready + "</div>"
            + "</div><script>"
            + "function up(kind,el){var f=el.files&&el.files[0];if(!f)return;var st=document.getElementById('st'),bar=document.getElementById('bar'),fill=document.getElementById('fill');"
            + "bar.style.display='block';fill.style.width='0%';st.textContent='" + sending + "0%';"
            + "var x=new XMLHttpRequest();x.open('POST','/" + token + "/upload?kind='+encodeURIComponent(kind)+'&name='+encodeURIComponent(f.name));"
            + "x.setRequestHeader('X-Liquid-Companion','1');"
            + "x.upload.onprogress=function(e){if(e.lengthComputable){var p=Math.round(e.loaded*100/e.total);fill.style.width=p+'%';st.textContent='" + sending + "'+p+'%';}};"
            + "x.onload=function(){el.value='';if(x.status>=200&&x.status<300){fill.style.width='100%';st.textContent='" + doneOk + "'+x.responseText;}else{st.textContent='" + errPrefix + "'+x.responseText;}};"
            + "x.onerror=function(){el.value='';st.textContent='" + errPrefix + "Network';};x.send(f);}"
            + "</script></body></html>";
    }
}
