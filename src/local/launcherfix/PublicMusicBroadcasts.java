package local.launcherfix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Tier-4 zero-ADB, zero-permission direct media discovery via standard public music broadcasts
 * (Spotify Device Broadcast Status, MIUI Music, Poweramp, AIMP, Musicolet, Android Music).
 * Registered dynamically only while Dock or Music Player holds DirectHub; never wakes in background.
 * Transport controls dispatch standard media keys via AudioManager.dispatchMediaKeyEvent.
 */
final class PublicMusicBroadcasts {
    static final long STALE_PAUSED_MS = 15L * 60L * 1000L;
    static final long MAX_DURATION_MS = 86_400_000L;
    static final long SUPPORTED_ACTIONS =
        PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_PLAY
            | PlaybackState.ACTION_PAUSE
            | PlaybackState.ACTION_SKIP_TO_NEXT
            | PlaybackState.ACTION_SKIP_TO_PREVIOUS;

    static final String[] ACTIONS = {
        "com.spotify.music.metadatachanged",
        "com.spotify.music.playbackstatechanged",
        "com.android.music.metachanged",
        "com.android.music.playstatechanged",
        "com.android.music.playbackcomplete",
        "com.miui.player.metachanged",
        "com.miui.player.playstatechanged",
        "com.htc.music.metachanged",
        "fm.last.android.metachanged"
    };

    static final class Snapshot {
        final String id, packageName, label, title, artist, album, spotifyId;
        final long durationMs, positionMs, timestampMs;
        final boolean playing;

        Snapshot(String id, String packageName, String label, String title, String artist,
                 String album, String spotifyId, long durationMs, long positionMs,
                 long timestampMs, boolean playing) {
            this.id = id;
            this.packageName = packageName;
            this.label = label;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.spotifyId = spotifyId;
            this.durationMs = durationMs;
            this.positionMs = positionMs;
            this.timestampMs = timestampMs;
            this.playing = playing;
        }
    }

    private final Context context;
    private final Runnable changed;
    private volatile Snapshot latest;
    private boolean registered;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            long now = SystemClock.elapsedRealtime();
            Snapshot prev = latest;
            Snapshot next = parseIntent(intent, prev, now, ctx);
            if (next != prev) {
                latest = next;
                changed.run();
            }
        }
    };

    PublicMusicBroadcasts(Context applicationContext, Runnable changed) {
        this.context = applicationContext.getApplicationContext();
        this.changed = changed;
    }

    void start() {
        requireMain();
        if (registered) return;
        IntentFilter filter = new IntentFilter();
        for (String action : ACTIONS) filter.addAction(action);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            registered = true;
        } catch (Throwable ignored) {}
    }

    void stop() {
        requireMain();
        if (!registered) return;
        registered = false;
        try { context.unregisterReceiver(receiver); } catch (Throwable ignored) {}
    }

    boolean owns(String id) {
        Snapshot snap = activeSnapshot(SystemClock.elapsedRealtime());
        return snap != null && snap.id.equals(id);
    }

    boolean hasLiveSnapshot() {
        return activeSnapshot(SystemClock.elapsedRealtime()) != null;
    }

    SpotifyMetadata.Response read(String knownRevision, String preferredId) {
        Snapshot snap = activeSnapshot(SystemClock.elapsedRealtime());
        if (snap == null) return null;
        if (preferredId != null && !preferredId.isEmpty() && !snap.id.equals(preferredId)) {
            return null;
        }
        int state = snap.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        float speed = snap.playing ? 1.0f : 0.0f;
        SpotifyMetadata.Response res = new SpotifyMetadata.Response();
        res.version = 2;
        res.title = snap.title;
        res.artist = snap.artist;
        res.album = snap.album;
        res.spotifyId = snap.spotifyId;
        res.source = snap.packageName;
        res.sessionId = snap.id;
        res.actions = SUPPORTED_ACTIONS;
        res.revision = stableRevision(snap);
        res.unchanged = res.revision.equals(knownRevision);
        res.playback = new MusicPlayback(true, snap.durationMs, snap.positionMs, snap.timestampMs, speed, state);
        res.sources = new SpotifyMetadata.Source[]{
            new SpotifyMetadata.Source(snap.id, snap.packageName, snap.label, state)
        };
        return res;
    }

    boolean control(String id, int key) {
        if (!owns(id)) return false;
        int keyCode = mapControlKey(key);
        if (keyCode == 0) return false;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            long eventTime = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int mapControlKey(int key) {
        if (key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            return KeyEvent.KEYCODE_MEDIA_PAUSE;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || key == KeyEvent.KEYCODE_MEDIA_PLAY) {
            return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_NEXT) return KeyEvent.KEYCODE_MEDIA_NEXT;
        if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        return 0;
    }

    private Snapshot activeSnapshot(long nowElapsedMs) {
        Snapshot snap = latest;
        if (snap == null) return null;
        if (!snap.playing && nowElapsedMs - snap.timestampMs > STALE_PAUSED_MS) {
            latest = null;
            return null;
        }
        return snap;
    }

    static Snapshot parseIntent(Intent intent, Snapshot previous, long nowElapsedMs, Context ctx) {
        if (intent == null) return previous;
        String action = intent.getAction();
        if (action == null || action.isEmpty()) return previous;
        if ("com.android.music.playbackcomplete".equals(action)) {
            return null;
        }
        Bundle extras = intent.getExtras();
        if (extras == null) return previous;

        String rawTrack = trimText(firstString(extras, "track", "title"), 160);
        String rawArtist = trimText(firstString(extras, "artist"), 120);
        String rawAlbum = trimText(firstString(extras, "album"), 120);
        String rawId = trimText(firstString(extras, "id"), 128);
        String spotifyId = extractSpotifyId(rawId);

        boolean stateOnly = action.endsWith("playbackstatechanged") || action.endsWith("playstatechanged");
        if (rawTrack.isEmpty() && (!stateOnly || previous == null)) {
            return previous;
        }

        String title = rawTrack.isEmpty() ? previous.title : rawTrack;
        String artist = rawTrack.isEmpty() ? previous.artist : rawArtist;
        String album = rawTrack.isEmpty() ? previous.album : rawAlbum;
        if (rawTrack.isEmpty() && spotifyId.isEmpty() && previous != null) {
            spotifyId = previous.spotifyId;
        }

        String pkg = resolvePackage(action, extras, previous);
        // Any app can send these public broadcasts: at least the claimed player must be installed.
        if (ctx != null && !isInstalled(ctx, pkg)) return previous;
        String label = resolveLabel(ctx, pkg, action);
        String sourceId = stableSourceId(pkg);

        long durationMs = readDurationMs(extras, rawTrack.isEmpty() && previous != null ? previous.durationMs : 0L);
        long fallbackPos = rawTrack.isEmpty() && previous != null ? currentPosition(previous, nowElapsedMs) : 0L;
        long positionMs = readPositionMs(extras, durationMs, fallbackPos);
        boolean playing = readPlaying(extras, previous != null ? previous.playing : true);

        return new Snapshot(sourceId, pkg, label, title, artist, album, spotifyId,
            durationMs, positionMs, nowElapsedMs, playing);
    }

    private static long currentPosition(Snapshot snap, long nowElapsedMs) {
        if (!snap.playing) return snap.positionMs;
        long advanced = snap.positionMs + Math.max(0L, nowElapsedMs - snap.timestampMs);
        return snap.durationMs > 0L ? Math.min(snap.durationMs, advanced) : advanced;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> INSTALLED_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, String> LABEL_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    static void invalidatePackageCache(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        INSTALLED_CACHE.remove(pkg);
        LABEL_CACHE.remove(pkg);
    }

    static boolean isInstalled(Context ctx, String pkg) {
        if (ctx == null || !MediaSources.validPackage(pkg)) return false;
        Boolean hit = INSTALLED_CACHE.get(pkg);
        if (hit != null) return hit;
        try {
            ctx.getPackageManager().getApplicationInfo(pkg, 0);
            if (INSTALLED_CACHE.size() > 128) INSTALLED_CACHE.clear();
            INSTALLED_CACHE.put(pkg, Boolean.TRUE);
            return true;
        } catch (Exception missing) {
            if (INSTALLED_CACHE.size() > 128) INSTALLED_CACHE.clear();
            INSTALLED_CACHE.put(pkg, Boolean.FALSE);
            return false;
        }
    }

    private static String resolvePackage(String action, Bundle extras, Snapshot previous) {
        String candidate = trimText(firstString(extras, "package", "scrobbling_source", "player"), 120);
        if (MediaSources.validPackage(candidate) && GenericMediaBrowser.looksLikeMediaPlayer(candidate)) {
            return candidate;
        }
        if (action.startsWith("com.spotify.music.")) return "com.spotify.music";
        if (action.startsWith("com.miui.player.")) return "com.xiaomi.mimusic2";
        if (previous != null && MediaSources.validPackage(previous.packageName)) return previous.packageName;
        return "com.android.music";
    }

    private static String resolveLabel(Context ctx, String pkg, String action) {
        if (ctx != null && MediaSources.validPackage(pkg)) {
            String cached = LABEL_CACHE.get(pkg);
            if (cached != null) return cached;
            try {
                CharSequence value = ctx.getPackageManager().getApplicationLabel(
                    ctx.getPackageManager().getApplicationInfo(pkg, 0));
                if (value != null && value.length() > 0) {
                    String resolved = value.subSequence(0, Math.min(80, value.length())).toString();
                    if (LABEL_CACHE.size() > 128) LABEL_CACHE.clear();
                    LABEL_CACHE.put(pkg, resolved);
                    return resolved;
                }
            } catch (Throwable ignored) {}
        }
        if ("com.spotify.music".equals(pkg) || action.startsWith("com.spotify.music.")) return "Spotify";
        if ("com.xiaomi.mimusic2".equals(pkg) || action.startsWith("com.miui.player.")) return "Mi Music";
        return "Music";
    }

    static String stableSourceId(String packageName) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(("broadcast:" + (packageName == null ? "" : packageName)).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return hex.toString();
        } catch (Exception fallback) {
            return "b0adca57000000000000000000000001";
        }
    }

    static String stableRevision(Snapshot snap) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String identity = snap.packageName + "\n" + snap.title + "\n" + snap.artist
                + "\n" + snap.album + "\n" + snap.durationMs + "\n" + snap.spotifyId;
            byte[] digest = md.digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (Exception fallback) {
            return "0000000000000000000000000000000000000000000000000000000000000000";
        }
    }

    static String extractSpotifyId(String raw) {
        return MochyMediaBrowser.extractSpotifyId("com.spotify.music", raw, "");
    }

    private static String firstString(Bundle extras, String... keys) {
        for (String key : keys) {
            Object val = extras.get(key);
            if (val instanceof CharSequence) {
                String s = val.toString();
                if (!s.trim().isEmpty()) return s;
            }
        }
        return "";
    }

    private static long readDurationMs(Bundle extras, long fallback) {
        long raw = readLong(extras, -1L, "length", "duration");
        if (raw <= 0L) return fallback;
        // Some legacy players broadcast duration in seconds (< 10000) instead of milliseconds.
        long ms = raw < 10_000L ? raw * 1000L : raw;
        return Math.min(MAX_DURATION_MS, ms);
    }

    private static long readPositionMs(Bundle extras, long durationMs, long fallback) {
        long raw = readLong(extras, -1L, "playbackPosition", "position");
        if (raw < 0L) return fallback;
        return durationMs > 0L ? Math.min(durationMs, raw) : Math.min(MAX_DURATION_MS, raw);
    }

    private static boolean readPlaying(Bundle extras, boolean fallback) {
        if (extras.containsKey("playing")) {
            Object v = extras.get("playing");
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
        }
        if (extras.containsKey("playstate")) {
            Object v = extras.get("playstate");
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
        }
        return fallback;
    }

    private static long readLong(Bundle extras, long fallback, String... keys) {
        for (String key : keys) {
            if (!extras.containsKey(key)) continue;
            Object v = extras.get(key);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v instanceof String) {
                try { return Long.parseLong(((String) v).trim()); } catch (NumberFormatException ignored) {}
            }
        }
        return fallback;
    }

    private static String trimText(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("PublicMusicBroadcasts requires main thread");
        }
    }
}
