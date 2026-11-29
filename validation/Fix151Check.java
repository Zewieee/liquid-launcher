package local.launcherfix;

import android.content.Intent;
import android.os.Looper;
import android.view.KeyEvent;

/**
 * Isolated ART verification suite for fix.151:
 * LiquidGlassRoot/GlassPolicy retirement no-ops and Tier-4 PublicMusicBroadcasts discovery.
 */
public final class Fix151Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix151Check failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. GlassPolicy.pulse is a safe zero-op
        GlassPolicy.pulse(null, 0.75f);
        cases++;

        // 2. Spotify Device Broadcast metadata + track ID + playbackstatechanged update
        Intent spMeta = new Intent("com.spotify.music.metadatachanged");
        spMeta.putExtra("id", "spotify:track:4cOdK2wGLETKBW3PvgPWqT");
        spMeta.putExtra("artist", "YOASOBI");
        spMeta.putExtra("album", "THE BOOK");
        spMeta.putExtra("track", "Idol");
        spMeta.putExtra("length", 213_000L);
        spMeta.putExtra("playing", true);
        spMeta.putExtra("playbackPosition", 15_000L);
        PublicMusicBroadcasts.Snapshot s1 = PublicMusicBroadcasts.parseIntent(spMeta, null, 100_000L, null);
        check(s1 != null, "Spotify metadata broadcast parsed");
        check("Idol".equals(s1.title) && "YOASOBI".equals(s1.artist) && "THE BOOK".equals(s1.album),
            "Spotify title/artist/album extracted");
        check("4cOdK2wGLETKBW3PvgPWqT".equals(s1.spotifyId), "Spotify track ID extracted");
        check("com.spotify.music".equals(s1.packageName) && "Spotify".equals(s1.label),
            "Spotify package/label inferred");
        check(s1.durationMs == 213_000L && s1.positionMs == 15_000L && s1.playing,
            "Spotify duration/position/playing parsed");
        check(MediaSources.validId(s1.id), "stableSourceId is valid 32-hex media source ID");

        Intent spPause = new Intent("com.spotify.music.playbackstatechanged");
        spPause.putExtra("playing", false);
        spPause.putExtra("playbackPosition", 42_000L);
        PublicMusicBroadcasts.Snapshot s2 = PublicMusicBroadcasts.parseIntent(spPause, s1, 127_000L, null);
        check(s2 != null && !s2.playing && "Idol".equals(s2.title) && "4cOdK2wGLETKBW3PvgPWqT".equals(s2.spotifyId),
            "Spotify playbackstatechanged retains metadata and updates playing=false");
        check(s2.positionMs == 42_000L && s2.durationMs == 213_000L, "Spotify pause updates position");

        // 3. MIUI Music broadcast + seconds-vs-milliseconds duration normalization
        Intent miui = new Intent("com.miui.player.metachanged");
        miui.putExtra("track", "Night Dancer");
        miui.putExtra("artist", "imase");
        miui.putExtra("duration", 210); // seconds (< 10000) -> 210000 ms
        miui.putExtra("playing", true);
        PublicMusicBroadcasts.Snapshot sMiui = PublicMusicBroadcasts.parseIntent(miui, null, 200_000L, null);
        check(sMiui != null && "com.xiaomi.mimusic2".equals(sMiui.packageName) && "Mi Music".equals(sMiui.label),
            "MIUI Music broadcast maps to com.xiaomi.mimusic2");
        check(sMiui.durationMs == 210_000L, "duration in seconds normalized to ms");

        // 4. Generic com.android.music.metachanged with custom package (e.g. Poweramp) + playbackcomplete clears
        Intent poweramp = new Intent("com.android.music.metachanged");
        poweramp.putExtra("package", "com.maxmpz.audioplayer");
        poweramp.putExtra("track", "Racing Into The Night");
        poweramp.putExtra("artist", "YOASOBI");
        poweramp.putExtra("duration", 259_000L);
        poweramp.putExtra("playing", true);
        PublicMusicBroadcasts.Snapshot sPa = PublicMusicBroadcasts.parseIntent(poweramp, null, 300_000L, null);
        check(sPa != null && "com.maxmpz.audioplayer".equals(sPa.packageName), "custom package preserved");
        check(!sPa.id.equals(s1.id), "distinct packages produce distinct stableSourceIds");

        Intent complete = new Intent("com.android.music.playbackcomplete");
        check(PublicMusicBroadcasts.parseIntent(complete, sPa, 310_000L, null) == null,
            "playbackcomplete clears active broadcast snapshot");

        // 5. Empty/invalid track ignored without prior state
        Intent empty = new Intent("com.android.music.metachanged");
        empty.putExtra("artist", "Nobody");
        check(PublicMusicBroadcasts.parseIntent(empty, null, 400_000L, null) == null,
            "broadcast without track title ignored");

        // 6. Control key mapping for AudioManager.dispatchMediaKeyEvent (real Android KeyEvent codes)
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "key PLAY_PAUSE -> PLAY_PAUSE");
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_PLAY) == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "key PLAY -> PLAY_PAUSE");
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_NEXT) == KeyEvent.KEYCODE_MEDIA_NEXT,
            "key NEXT -> NEXT");
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) == KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            "key PREVIOUS -> PREVIOUS");
        check(PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) == 0
            && PublicMusicBroadcasts.mapControlKey(KeyEvent.KEYCODE_MEDIA_REWIND) == 0,
            "unsupported seek keys return 0");
        check(PublicMusicBroadcasts.stableRevision(s1).matches("[a-f0-9]{64}"),
            "stableRevision is 64-hex SHA-256");

        System.out.println("FIX151_CHECK_OK cases=" + cases);
    }
}
