package local.launcherfix;

/** Shared selection policy; IDs belong to a single live platform session. */
public final class MediaSources {
    private MediaSources() {}
    public static boolean validId(String id) { return id != null && id.matches("[a-f0-9]{32}"); }
    public static boolean validPackage(String value) {
        return value != null && value.length() <= 200 && value.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+");
    }
    public static int choose(String[] ids, int[] states, String preferred) {
        for (int i=0;i<ids.length;i++) if (ids[i].equals(preferred)) return i;
        for (int i=0;i<ids.length;i++) if (states[i]==3) return i;
        for (int i=0;i<ids.length;i++) if (states[i]==6 || states[i]==8) return i;
        for (int i=0;i<ids.length;i++) if (states[i]==2) return i;
        return ids.length==0 ? -1 : 0;
    }
    public static int choose(String[] ids, int[] states, boolean[] hasTitle, String preferred) {
        if (hasTitle == null || hasTitle.length != ids.length) return choose(ids, states, preferred);
        for (int i=0;i<ids.length;i++) if (ids[i].equals(preferred)) return i;
        for (int i=0;i<ids.length;i++) if (states[i]==3 && hasTitle[i]) return i;
        for (int i=0;i<ids.length;i++) if ((states[i]==6 || states[i]==8) && hasTitle[i]) return i;
        for (int i=0;i<ids.length;i++) if (states[i]==2 && hasTitle[i]) return i;
        for (int i=0;i<ids.length;i++) if (hasTitle[i]) return i;
        return choose(ids, states, preferred);
    }
    public static boolean supports(long actions, int key, boolean playing) {
        if (key==87) return (actions & 32)!=0;
        if (key==88) return (actions & 16)!=0;
        if (key==85) return (actions & (512 | (playing ? 2 : 4)))!=0;
        if (key==127) return playing && (actions & (512L | 2L))!=0;
        if (key==89 || key==90) return (actions & 256L)!=0;
        return false;
    }
    /**
     * Preserve explicit PlaybackState actions bitmasks strictly; only when an active playing,
     * paused, or buffering app completely omits actions (0L) fall back to basic transport keys
     * (PLAY | PAUSE | PLAY_PAUSE | PREVIOUS | NEXT = 566L).
     */
    public static long effectiveActions(long declaredActions, int playbackState) {
        if (declaredActions > 0L) return declaredActions;
        if (declaredActions == 0L && (playbackState == 3 || playbackState == 2 || playbackState == 6)) {
            return 566L;
        }
        return 0L;
    }
    /** Validate public MediaMetadata artwork URIs (https:// remote or content:// provider only). */
    public static boolean isSafeArtUri(String uri) {
        if (uri == null || uri.isEmpty() || uri.length() > 2048) return false;
        for (int i = 0; i < uri.length(); i++) {
            char c = uri.charAt(i);
            if (c <= 0x20 || c == 0x7f) return false;
        }
        if (uri.startsWith("content://")) {
            return uri.length() <= 1024 && uri.length() > 10 && !uri.contains("..");
        }
        if (uri.startsWith("https://")) {
            try {
                java.net.URI parsed = java.net.URI.create(uri);
                return "https".equalsIgnoreCase(parsed.getScheme()) && isSafeRemoteHost(parsed.getHost());
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }
    /** Reject loopback, link-local, RFC1918 private, and .local hosts for remote artwork fetches. */
    public static boolean isSafeRemoteHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 255) return false;
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("[") && lower.endsWith("]")) {
            lower = lower.substring(1, lower.length() - 1);
        }
        if ("localhost".equals(lower) || lower.endsWith(".localhost") || lower.endsWith(".local")) {
            return false;
        }
        if (lower.indexOf(':') >= 0) {
            // IPv6 literal: loopback, unspecified, link-local and unique-local (fc00::/7) are private.
            if (lower.equals("::1") || lower.equals("::") || lower.startsWith("fe80:")
                    || lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("::ffff:")) {
                return false;
            }
        }
        if (lower.startsWith("127.") || lower.startsWith("10.") || lower.startsWith("0.")
                || lower.startsWith("169.254.") || lower.startsWith("192.168.")) {
            return false;
        }
        if (lower.startsWith("172.")) {
            int dot = lower.indexOf('.', 4);
            if (dot > 4) {
                try {
                    int second = Integer.parseInt(lower.substring(4, dot));
                    if (second >= 16 && second <= 31) return false;
                } catch (NumberFormatException ignored) {}
            }
        }
        return lower.indexOf('.') > 0;
    }
    /** Compute clamped +/-10s seek destination for KEYCODE_MEDIA_REWIND (89) / FAST_FORWARD (90). */
    public static long seekTarget(long position, long updatedAt, float speed, int state, long duration, long nowElapsed, int key) {
        if ((key != 89 && key != 90) || position < 0) return -1L;
        long current = position;
        if (state == 3 && updatedAt > 0 && nowElapsed > updatedAt) {
            float rate = (!Float.isNaN(speed) && !Float.isInfinite(speed) && speed > 0f && speed <= 16f) ? speed : 1f;
            current = position + Math.round((nowElapsed - updatedAt) * rate);
        }
        if (duration > 0) current = Math.max(0L, Math.min(duration, current));
        else current = Math.max(0L, current);
        long next = current + (key == 90 ? 10_000L : -10_000L);
        if (next < 0L) next = 0L;
        if (duration > 0 && next > duration) next = duration;
        return next;
    }
    /**
     * Extract a live lyric line published in public MediaMetadata DISPLAY_SUBTITLE
     * (e.g. BitChord TV emits "♪ <current line>"). Non-lyric subtitles return "".
     */
    public static String extractLiveLyric(String subtitle) {
        if (subtitle == null || subtitle.isEmpty()) return "";
        String trimmed = subtitle.trim();
        String body = stripLeadingNote(trimmed);
        if (body == null) return "";
        body = body.trim();
        String next;
        while ((next = stripLeadingNote(body)) != null) body = next.trim();
        while ((next = stripTrailingNote(body)) != null) body = next.trim();
        return sanitizeLiveLyric(body);
    }
    private static String stripLeadingNote(String value) {
        if (value.startsWith("\u266A") || value.startsWith("\u266B") || value.startsWith("\u266C")) {
            return value.substring(1);
        }
        if (value.startsWith("\uD83C\uDFB5") || value.startsWith("\uD83C\uDFB6")) {
            return value.substring(2);
        }
        return null;
    }
    private static String stripTrailingNote(String value) {
        if (value.endsWith("\u266A") || value.endsWith("\u266B") || value.endsWith("\u266C")) {
            return value.substring(0, value.length() - 1);
        }
        if (value.endsWith("\uD83C\uDFB5") || value.endsWith("\uD83C\uDFB6")) {
            return value.substring(0, value.length() - 2);
        }
        return null;
    }
    public static String sanitizeLiveLyric(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder out = new StringBuilder(Math.min(512, value.length()));
        boolean prevSpace = true;
        for (int i = 0; i < value.length() && out.length() < 512; i++) {
            char c = value.charAt(i);
            if ((c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069)) return "";
            if (c == '\r' || c == '\n' || c == '\t' || c == ' ') {
                if (!prevSpace) { out.append(' '); prevSpace = true; }
                continue;
            }
            if (Character.isISOControl(c)) continue;
            out.append(c);
            prevSpace = false;
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') end--;
        return end == 0 ? "" : out.substring(0, end);
    }
}
