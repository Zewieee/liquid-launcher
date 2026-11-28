package local.launcherfix;

import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.text.SpannableString;
import java.lang.reflect.Method;

/**
 * Isolated ART verification for fix.148 multi-tier media app discovery:
 * 1) Title-aware MediaSources.choose (empty-title sessions never hijack music apps)
 * 2) Media3SessionClient wire protocol (ConnectionRequest / ConnectionState token & binder extraction)
 * 3) GenericMediaBrowser strict progressive cooldowns (zero retry storm) & expanded player detection
 * 4) SpotifyMetadata.mergeSources multi-source deduplication & cap
 * 5) SystemMediaSessions component matching & CharSequence/MediaDescription metadata handling
 */
public final class Fix148MediaDiscoveryCheck {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix148MediaDiscoveryCheck failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        String a = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String b = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String c = "cccccccccccccccccccccccccccccccc";

        // 1. Title-aware MediaSources.choose
        // Paused empty-title video app (a) ahead of paused music app with title (b) -> picks b
        check(MediaSources.choose(new String[]{a, b}, new int[]{2, 2}, new boolean[]{false, true}, "") == 1,
            "titled paused music app beats untitled paused session");
        // Playing untitled session (a) vs paused titled music app (b) -> titled wins over blank
        check(MediaSources.choose(new String[]{a, b}, new int[]{3, 2}, new boolean[]{false, true}, "") == 1,
            "titled paused music app beats untitled playing session");
        // Playing titled (b) beats paused titled (a)
        check(MediaSources.choose(new String[]{a, b}, new int[]{2, 3}, new boolean[]{true, true}, "") == 1,
            "titled playing beats titled paused");
        // Buffering titled (c) beats paused titled (a)
        check(MediaSources.choose(new String[]{a, b, c}, new int[]{2, 0, 6}, new boolean[]{true, false, true}, "") == 2,
            "titled buffering beats titled paused and untitled idle");
        // Manual selection still overrides even when untitled
        check(MediaSources.choose(new String[]{a, b}, new int[]{2, 3}, new boolean[]{false, true}, a) == 0,
            "manual selection still respected");
        // All untitled falls back to legacy state priority
        check(MediaSources.choose(new String[]{a, b}, new int[]{2, 3}, new boolean[]{false, false}, "") == 1,
            "all-untitled falls back cleanly to state priority");

        // 2. Media3SessionClient wire bundle contract
        Bundle req = Media3SessionClient.buildConnectionRequest("com.gathin.tvhome.liquid", 4321);
        check(req.getInt(Media3SessionClient.REQ_LIBRARY_VERSION) == Media3SessionClient.MEDIA3_LIBRARY_VERSION,
            "Media3 request encodes libraryVersion under key '0'");
        check("com.gathin.tvhome.liquid".equals(req.getString(Media3SessionClient.REQ_PACKAGE_NAME)),
            "Media3 request encodes packageName under key '1'");
        check(req.getInt(Media3SessionClient.REQ_PID) == 4321,
            "Media3 request encodes pid under key '2'");
        check(req.getBundle(Media3SessionClient.REQ_CONNECTION_HINTS) != null,
            "Media3 request includes non-null connectionHints under key '3'");
        check(req.getInt(Media3SessionClient.REQ_CONTROLLER_INTERFACE_VERSION) == Media3SessionClient.MEDIA3_CONTROLLER_INTERFACE_VERSION,
            "Media3 request encodes controllerInterfaceVersion under key '4'");
        check(req.getInt(Media3SessionClient.REQ_MAX_COMMANDS_FOR_MEDIA_ITEM) == 0,
            "Media3 request encodes maxCommandsForMediaItems under key '5'");
        check("c".equals(Media3SessionClient.STATE_PLATFORM_TOKEN),
            "ConnectionState.FIELD_PLATFORM_TOKEN matches Util.intToStringMaxRadix(12) == 'c'");
        check(Media3SessionClient.extractPlatformToken(null) == null && Media3SessionClient.extractSessionBinder(null) == null,
            "Media3 extractors handle null bundle safely");

        // Verify Binder & MediaSession.Token extraction using a real platform MediaSession
        Binder dummyBinder = new Binder();
        Bundle stateBundle = new Bundle();
        stateBundle.putBinder(Media3SessionClient.STATE_SESSION_BINDER, dummyBinder);
        check(Media3SessionClient.extractSessionBinder(stateBundle) == dummyBinder,
            "extractSessionBinder extracts IBinder from key '1'");
        // Obtain system context to verify real MediaSession.Token roundtrip through Bundle key 'c'
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Method curAt = atClass.getDeclaredMethod("currentActivityThread");
        curAt.setAccessible(true);
        Object thread = curAt.invoke(null);
        if (thread == null) {
            Method sysMain = atClass.getDeclaredMethod("systemMain");
            sysMain.setAccessible(true);
            thread = sysMain.invoke(null);
        }
        Method getSysCtx = atClass.getDeclaredMethod("getSystemContext");
        getSysCtx.setAccessible(true);
        android.content.Context sysCtx = (android.content.Context) getSysCtx.invoke(thread);
        android.content.Context shellCtx = sysCtx.createPackageContext("com.android.shell", 0);
        MediaSession testSession = new MediaSession(shellCtx, "Fix148TestSession");
        try {
            MediaSession.Token token = testSession.getSessionToken();
            stateBundle.putParcelable(Media3SessionClient.STATE_PLATFORM_TOKEN, token);
            MediaSession.Token extracted = Media3SessionClient.extractPlatformToken(stateBundle);
            check(token.equals(extracted), "extractPlatformToken recovers real MediaSession.Token from key 'c'");
        } finally {
            testSession.release();
        }

        // 3. GenericMediaBrowser progressive cooldowns & expanded player detection
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 1) == GenericMediaBrowser.MEDIA_FIRST_COOLDOWN_MS,
            "media player first failure cools down 15s (not 5 min)");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 2) == GenericMediaBrowser.MEDIA_REPEAT_COOLDOWN_MS,
            "media player repeat failure cools down 60s");
        check(GenericMediaBrowser.computeCooldownMs("com.cxinventor.file.explorer", 1) == GenericMediaBrowser.OTHER_COOLDOWN_MS,
            "non-player service immediately cools down 5 min");
        check(GenericMediaBrowser.isCooled(1000L, 16000L), "service cooled before expiry");
        check(!GenericMediaBrowser.isCooled(16000L, 16000L), "service uncooled at exact expiry");
        check(!GenericMediaBrowser.isCooled(1000L, null), "null blockedUntil is not cooled");

        for (String playerPkg : new String[]{
            "com.music.bitchord.tv", "com.metrolist.music", "com.zionhuang.music",
            "com.dd3boh.outertune", "it.fast4x.rimusic", "com.maxrave.simpmusic",
            "org.smarttube.beta", "com.xiaomi.mimusic2", "org.schabi.newpipe"
        }) {
            check(GenericMediaBrowser.looksLikeMediaPlayer(playerPkg), "recognized media player: " + playerPkg);
        }
        check(!GenericMediaBrowser.looksLikeMediaPlayer("com.cxinventor.file.explorer"),
            "file explorer remains deprioritized");

        // 4. SpotifyMetadata.mergeSources deduplication & cap
        SpotifyMetadata.Response r1 = new SpotifyMetadata.Response();
        r1.sources = new SpotifyMetadata.Source[]{
            new SpotifyMetadata.Source(a, "com.music.bitchord.tv", "BitChord TV", 3)
        };
        SpotifyMetadata.Response r2 = new SpotifyMetadata.Response();
        r2.sources = new SpotifyMetadata.Source[]{
            new SpotifyMetadata.Source(a, "com.music.bitchord.tv", "BitChord TV", 3),
            new SpotifyMetadata.Source(b, "com.mochyy.mochymusic", "Mochy Music", 2)
        };
        SpotifyMetadata.Response merged = SpotifyMetadata.mergeSources(r1, r2);
        check(merged.sources.length == 2 && merged.sources[0].id.equals(a) && merged.sources[1].id.equals(b),
            "mergeSources deduplicates and preserves both direct players");

        // 5. SystemMediaSessions colon-separated component matcher
        String flat = "com.gathin.tvhome.liquid/com.gathin.tvhome.GuardRevival";
        check(SystemMediaSessions.containsComponent(flat, flat), "exact listener match");
        check(SystemMediaSessions.containsComponent("com.other/.Svc:" + flat + ":com.third/.Svc", flat),
            "colon-separated listener match");
        check(!SystemMediaSessions.containsComponent("com.other/.Svc", flat), "non-matching listener rejected");
        check(!SystemMediaSessions.containsComponent("", flat), "empty listener list rejected");

        // 6. CharSequence (SpannableString) metadata handling in MochyMediaBrowser.snapshot
        Bitmap art = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xff4070a0);
        MediaMetadata spanned = new MediaMetadata.Builder()
            .putText(MediaMetadata.METADATA_KEY_TITLE, new SpannableString("シンカ - Shinka"))
            .putText(MediaMetadata.METADATA_KEY_ARTIST, new SpannableString("Ado"))
            .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, art)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 199741L)
            .build();
        PlaybackState paused = new PlaybackState.Builder()
            .setState(PlaybackState.STATE_PAUSED, 2868L, 0f, 1000L)
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_SEEK_TO)
            .build();
        SpotifyMetadata.Response snap = MochyMediaBrowser.snapshot(
            spanned, paused, a, "", 96, "com.music.bitchord.tv", "BitChord TV");
        check(snap != null && "シンカ - Shinka".equals(snap.title) && "Ado".equals(snap.artist) && snap.art != null,
            "SpannableString metadata and artwork parsed cleanly");
        if (snap != null && snap.art != null) snap.art.recycle();
        art.recycle();

        System.out.println("FIX148_MEDIA_DISCOVERY_CHECK_OK cases=" + cases);
    }
}
