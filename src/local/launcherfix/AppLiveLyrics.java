package local.launcherfix;

import java.util.ArrayList;

/**
 * Rolling in-memory buffer for live lyric lines published directly by the active music app
 * via public MediaMetadata DISPLAY_SUBTITLE (e.g. BitChord TV's "♪ <line>").
 * Never fabricates future lines or word timings; zero background worker threads.
 */
final class AppLiveLyrics {
    interface Listener {
        void onAppLyrics(Lyrics lyrics, int activeIndex, boolean appended);
    }

    static final int MAX_LINES = 8;

    private final Listener listener;
    private final boolean vi;
    private final ArrayList<String> lines = new ArrayList<>(MAX_LINES);
    private String trackKey = "";
    private String credit = "";
    private Lyrics current;
    private volatile boolean closed;

    AppLiveLyrics(boolean vi, Listener listener) {
        this.vi = vi;
        this.listener = listener;
    }

    void update(boolean connected, String source, String sourceLabel, String title, String artist,
                String youtubeId, long duration, String liveLyric) {
        if (closed) return;
        String safeSource = source == null ? "" : source;
        String safeLabel = sourceLabel == null ? "" : sourceLabel;
        String safeTitle = title == null ? "" : title;
        String safeArtist = artist == null ? "" : artist;
        String safeVideo = youtubeId == null ? "" : youtubeId;
        String nextTrack = !connected || safeTitle.isEmpty() ? ""
            : safeSource + "\n" + safeTitle + "\n" + safeArtist + "\n" + safeVideo + "\n" + duration;

        if (!connected || nextTrack.isEmpty()) {
            boolean hadState = !trackKey.isEmpty() || !lines.isEmpty() || current != null;
            if (hadState) {
                resetState("", "");
                listener.onAppLyrics(null, -1, false);
            }
            return;
        }

        String line = MediaSources.sanitizeLiveLyric(liveLyric);
        if (!nextTrack.equals(trackKey)) {
            resetState(nextTrack, formatCredit(safeLabel, safeSource, vi));
            if (line.isEmpty()) {
                listener.onAppLyrics(null, -1, false);
                return;
            }
        } else {
            String nextCredit = formatCredit(safeLabel, safeSource, vi);
            if (!nextCredit.isEmpty()) credit = nextCredit;
            if (line.isEmpty()) return;
        }
        if (!lines.isEmpty() && lines.get(lines.size() - 1).equals(line)) return;

        if (lines.size() >= MAX_LINES) lines.remove(0);
        lines.add(line);
        current = buildLyrics(lines, credit);
        int activeIndex = lines.size() - 1;
        listener.onAppLyrics(current, activeIndex, true);
    }

    void clear() {
        if (closed) return;
        if (trackKey.isEmpty() && lines.isEmpty() && current == null) return;
        resetState("", "");
        listener.onAppLyrics(null, -1, false);
    }

    void close() {
        if (closed) return;
        closed = true;
        lines.clear();
        current = null;
    }

    Lyrics currentLyrics() { return current; }

    int activeIndex() { return lines.isEmpty() ? -1 : lines.size() - 1; }

    private void resetState(String nextTrack, String nextCredit) {
        trackKey = nextTrack;
        credit = nextCredit;
        lines.clear();
        current = null;
    }

    static String formatCredit(String sourceLabel, String sourcePackage, boolean vi) {
        String name = sourceLabel != null && !sourceLabel.trim().isEmpty() ? sourceLabel.trim()
            : sourcePackage != null ? sourcePackage.trim() : "";
        String suffix = vi ? "Lời trực tiếp" : "Live from app";
        return name.isEmpty() ? suffix : name + " · " + suffix;
    }

    static Lyrics buildLyrics(ArrayList<String> items, String sourceName) {
        int n = items.size();
        long[] times = new long[n];
        String[] text = new String[n];
        for (int i = 0; i < n; i++) {
            times[i] = i;
            text[i] = items.get(i);
        }
        return Lyrics.timed(times, text, null).fromSource(sourceName);
    }
}
