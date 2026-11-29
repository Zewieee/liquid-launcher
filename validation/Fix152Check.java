package local.launcherfix;

import android.content.Context;
import android.os.Looper;
import java.util.Arrays;
import java.util.Collections;

/**
 * Isolated ART verification suite for fix.152:
 * - Zero direct Media3/MediaBrowser fallback while the shell bridge is connected
 * - Non-creating bind flags (never Context.BIND_AUTO_CREATE) so closed players are never cold-started
 * - Strict legacy MediaBrowser fallback gate (only on DISCONNECT_MISSING_TOKEN when service is running)
 * - Progressive rejection backoff & non-media package discovery filter
 * - MiniPlayer artwork cap and MemoryTrimmer.trimBeforePopup safety
 */
public final class Fix152Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix152Check failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();

        // 1. Bridge-connected never triggers direct fallback even when 0 active sessions
        check(!SpotifyMetadata.needsDirectFallback(true, 2, 0),
            "connected bridge with 0 sources must NOT trigger direct fallback");
        check(!SpotifyMetadata.needsDirectFallback(true, 2, 2),
            "connected bridge with active sources must NOT trigger direct fallback");
        check(!SpotifyMetadata.needsDirectFallback(true, 1, 0),
            "connected v1 bridge must NOT trigger direct fallback");
        check(SpotifyMetadata.needsDirectFallback(false, 0, 0),
            "disconnected bridge triggers direct fallback");
        check(SpotifyMetadata.needsDirectFallback(false, 2, 0),
            "disconnected v2 state triggers direct fallback");

        // 2. Non-creating bind flags (never BIND_AUTO_CREATE)
        int flags = Media3SessionClient.bindFlags();
        check((flags & Context.BIND_AUTO_CREATE) == 0,
            "Media3SessionClient.bindFlags() must never include Context.BIND_AUTO_CREATE");
        check(flags == 0, "bindFlags() should be 0 for passive already-running binding");

        // 3. Legacy MediaBrowser fallback gate
        check(!GenericMediaBrowser.shouldFallbackToLegacy(true, false, Media3SessionClient.DISCONNECT_NOT_RUNNING),
            "closed service (NOT_RUNNING) must NOT fall back to BIND_AUTO_CREATE legacy MediaBrowser");
        check(!GenericMediaBrowser.shouldFallbackToLegacy(true, false, Media3SessionClient.DISCONNECT_REJECTED),
            "explicitly rejected Media3 service (e.g. BitChord) must NOT fall back to legacy MediaBrowser");
        check(!GenericMediaBrowser.shouldFallbackToLegacy(true, false, Media3SessionClient.DISCONNECT_DROPPED),
            "dropped active session must NOT fall back to legacy MediaBrowser");
        check(GenericMediaBrowser.shouldFallbackToLegacy(true, false, Media3SessionClient.DISCONNECT_MISSING_TOKEN),
            "running permissive older Media3 (<1.4) missing token may fall back to legacy MediaBrowser");
        check(!GenericMediaBrowser.shouldFallbackToLegacy(true, true, Media3SessionClient.DISCONNECT_MISSING_TOKEN),
            "already-tried legacy fallback does not loop");
        check(!GenericMediaBrowser.shouldFallbackToLegacy(false, false, Media3SessionClient.DISCONNECT_MISSING_TOKEN),
            "service without legacy MediaBrowserService does not fall back");

        // 4. Progressive rejection & repeat backoff (keeping Fix148 contract intact)
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 1, false) == 15_000L,
            "non-rejected 1st failure remains 15s");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 2, false) == 60_000L,
            "non-rejected 2nd failure remains 60s");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 3, false) == 300_000L,
            "non-rejected 3rd failure escalates to 5 min");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 4, false) == 1_800_000L,
            "non-rejected 4th+ failure escalates to 30 min");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 1, true) == 300_000L,
            "explicit rejection backs off immediately to 5 min");
        check(GenericMediaBrowser.computeCooldownMs("com.music.bitchord.tv", 2, true) == 1_800_000L,
            "repeat rejection backs off to 30 min");
        check(GenericMediaBrowser.computeCooldownMs("com.cxinventor.file.explorer", 1, false) == 300_000L,
            "non-media package always cools down 5 min");

        // 5. Discovery filter skips non-media packages unless recent/last-connected
        check(GenericMediaBrowser.shouldDiscoverPackage("com.music.bitchord.tv", "", Collections.emptyList()),
            "media player package discovered");
        check(!GenericMediaBrowser.shouldDiscoverPackage("com.cxinventor.file.explorer", "", Collections.emptyList()),
            "file explorer skipped when not recent or last connected");
        check(GenericMediaBrowser.shouldDiscoverPackage("com.cxinventor.file.explorer", "com.cxinventor.file.explorer", Collections.emptyList()),
            "non-media package allowed if last connected");
        check(GenericMediaBrowser.shouldDiscoverPackage("com.cxinventor.file.explorer", "", Arrays.asList("com.cxinventor.file.explorer")),
            "non-media package allowed if in recent apps");
        check(!GenericMediaBrowser.shouldDiscoverPackage("", "", Collections.emptyList()),
            "empty package skipped");

        // 6. MiniPlayer artwork cap & MemoryTrimmer.trimBeforePopup null-safety
        check(MiniPlayer.ARTWORK_DECODE_CAP == 768,
            "MiniPlayer artwork cap reduced from 1024 to 768 to cut popup RAM spike");
        MemoryTrimmer.trimBeforePopup(null);
        cases++;

        System.out.println("FIX152_CHECK_OK cases=" + cases);
    }
}
