package local.launcherfix;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-source direct fallback for public AndroidX Media3 (MediaSessionService /
 * MediaLibraryService) and legacy MediaBrowserService players when neither the shell bridge
 * nor system NotificationListener access is available.
 *
 * Connects up to 6 prioritized music players concurrently, preferring Media3 IMediaSessionService
 * (with automatic legacy MediaBrowser fallback), strictly honors failure cooldowns to prevent
 * Binder retry storms, and incrementally reconnects newly opened/uncooled players.
 */
final class GenericMediaBrowser {
    private static final String MEDIA_BROWSER_ACTION = "android.media.browse.MediaBrowserService";
    private static final long CONNECT_TIMEOUT_MS = 4500L;
    private static final long LEGACY_PROBE_TIMEOUT_MS = 1800L;
    static final long MEDIA_FIRST_COOLDOWN_MS = 15_000L;
    static final long MEDIA_REPEAT_COOLDOWN_MS = 60_000L;
    static final long MEDIA_BACKOFF_COOLDOWN_MS = 300_000L;
    static final long MEDIA_REJECTED_COOLDOWN_MS = 1_800_000L;
    static final long OTHER_COOLDOWN_MS = 300_000L;
    private static final long USER_WAKE_DEBOUNCE_MS = 2_500L;
    private static final int MAX_CANDIDATES = 6;

    private static volatile String lastConnectedPackage = "";
    private static final Map<String, Long> FAILED_UNTIL = Collections.synchronizedMap(new HashMap<>());
    private static final Map<String, Integer> FAIL_STREAK = Collections.synchronizedMap(new HashMap<>());
    private static final Map<String, Boolean> REJECTED_KEYS = Collections.synchronizedMap(new HashMap<>());

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final ArrayList<Slot> slots = new ArrayList<>();
    private final Map<String, String> sessionIdsByComponent = new HashMap<>();
    private final Runnable retryTask = () -> {
        if (this.wanted) reconcile();
    };
    private volatile List<Entry> liveEntries = Collections.emptyList();
    private long generation;
    private boolean wanted;
    private long scheduledRetryAt;
    private long lastUserWakeAt;

    static final class Candidate {
        final String key;
        final ServiceInfo service;
        final String media3Action; // non-null if service exposes Media3 MediaSessionService/MediaLibraryService
        final boolean hasLegacyBrowser;

        Candidate(String key, ServiceInfo service, String media3Action, boolean hasLegacyBrowser) {
            this.key = key;
            this.service = service;
            this.media3Action = media3Action;
            this.hasLegacyBrowser = hasLegacyBrowser;
        }
    }

    private static final class Entry {
        final MediaController controller;
        final String id, packageName, serviceName, label;
        MediaController.Callback callback;
        volatile boolean probed;
        volatile boolean hasTrack;
        volatile boolean activePlayback;
        Entry(MediaController controller, String id, String packageName, String serviceName, String label) {
            this.controller = controller; this.id = id;
            this.packageName = packageName; this.serviceName = serviceName; this.label = label;
        }
    }

    private static final class Slot {
        final Candidate candidate;
        Media3SessionClient media3;
        ServiceConnection legacyProbe;
        MediaBrowser browser;
        Entry entry;
        Runnable timeout;
        boolean connecting;
        boolean triedLegacyFallback;
        Slot(Candidate candidate) { this.candidate = candidate; }
    }

    GenericMediaBrowser(Context applicationContext, Runnable changed) {
        context = applicationContext.getApplicationContext();
        this.changed = changed;
    }

    void start() {
        requireMain();
        boolean wasWanted = wanted;
        wanted = true;
        SystemMediaSessions.ensureListenerRegistered(context);
        if (!wasWanted) {
            resetTransientCooldowns();
        }
        reconcile();
    }

    void wakeForInteractiveOpen() {
        requireMain();
        long now = SystemClock.elapsedRealtime();
        if (lastUserWakeAt != 0L && now - lastUserWakeAt < USER_WAKE_DEBOUNCE_MS) return;
        lastUserWakeAt = now;
        SystemMediaSessions.ensureListenerRegistered(context);
        resetTransientCooldowns();
        if (wanted) {
            scheduledRetryAt = 0L;
            main.removeCallbacks(retryTask);
            reconcile();
        }
    }

    void stop() {
        requireMain();
        wanted = false;
        generation++;
        scheduledRetryAt = 0L;
        main.removeCallbacks(retryTask);
        disconnectAll();
    }

    boolean isConnecting() {
        requireMain();
        if (!wanted || !liveEntries.isEmpty()) return false;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).connecting) return true;
        }
        return false;
    }

    boolean owns(String id) {
        if (id == null || id.isEmpty()) return false;
        List<Entry> current = liveEntries;
        for (int i = 0; i < current.size(); i++) {
            if (id.equals(current.get(i).id)) return true;
        }
        return false;
    }

    SpotifyMetadata.Response read(String knownRevision, int maxSide) {
        return read(knownRevision, maxSide, "");
    }

    SpotifyMetadata.Response read(String knownRevision, int maxSide, String preferredId) {
        List<Entry> entries = liveEntries;
        if (entries.isEmpty()) return null;
        ArrayList<Entry> ready = new ArrayList<>(entries.size());
        ArrayList<MediaMetadata> metas = new ArrayList<>(entries.size());
        ArrayList<PlaybackState> states = new ArrayList<>(entries.size());
        ArrayList<Boolean> hasTitles = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            try {
                MediaMetadata m = e.controller.getMetadata();
                PlaybackState s = e.controller.getPlaybackState();
                boolean hasTitle = hasNonEmptyTitle(m);
                e.hasTrack = hasTitle;
                e.activePlayback = isActivePlayback(s);
                e.probed = true;
                if (m == null || s == null || !hasTitle || !MochyMediaBrowser.validState(s)) continue;
                ready.add(e);
                metas.add(m);
                states.add(s);
                hasTitles.add(Boolean.TRUE);
            } catch (Exception ignored) {}
        }
        if (ready.isEmpty()) return null;

        int n = ready.size();
        String[] ids = new String[n];
        int[] stateCodes = new int[n];
        boolean[] titleFlags = new boolean[n];
        SpotifyMetadata.Source[] choices = new SpotifyMetadata.Source[n];
        for (int i = 0; i < n; i++) {
            Entry e = ready.get(i);
            ids[i] = e.id;
            stateCodes[i] = states.get(i).getState();
            titleFlags[i] = hasTitles.get(i);
            choices[i] = new SpotifyMetadata.Source(e.id, e.packageName, e.label, stateCodes[i]);
        }
        int chosenIdx = MediaSources.choose(ids, stateCodes, titleFlags, preferredId == null ? "" : preferredId);
        if (chosenIdx < 0 || chosenIdx >= n) return null;
        Entry chosen = ready.get(chosenIdx);
        try {
            SpotifyMetadata.Response value = MochyMediaBrowser.snapshot(
                metas.get(chosenIdx), states.get(chosenIdx), chosen.id,
                knownRevision, maxSide, chosen.packageName, chosen.label);
            if (value != null) {
                value.sources = choices;
                lastConnectedPackage = chosen.packageName;
                clearFailure(componentKey(chosen.packageName, chosen.serviceName));
                return value;
            }
        } catch (Exception ignored) {}
        return null;
    }

    boolean control(String id, int key) {
        if (id == null || id.isEmpty()) return false;
        Entry entry = null;
        List<Entry> entries = liveEntries;
        for (int i = 0; i < entries.size(); i++) {
            if (id.equals(entries.get(i).id)) { entry = entries.get(i); break; }
        }
        if (entry == null) return false;
        try {
            PlaybackState state = entry.controller.getPlaybackState();
            if (!MochyMediaBrowser.canControl(entry.id, id, state, key)) return false;
            return MochyMediaBrowser.dispatchControl(entry.controller, state, key);
        } catch (Exception ignored) { return false; }
    }

    private void reconcile() {
        if (!wanted) return;
        SystemMediaSessions.ensureListenerRegistered(context);
        long now = SystemClock.elapsedRealtime();
        long[] nextRetryHolder = new long[]{Long.MAX_VALUE};
        List<String> recent = RecentApps.list(context);
        String last = lastConnectedPackage;
        List<Candidate> fresh = discoverFresh(context, now, nextRetryHolder, last, recent);
        if (fresh.isEmpty()) {
            scheduleNextRetry(nextRetryHolder[0], now);
            return;
        }
        final long attempt = generation == 0L ? ++generation : generation;
        for (int i = 0; i < fresh.size(); i++) {
            Candidate candidate = fresh.get(i);
            if (hasSlot(candidate.key)) continue;
            if (slots.size() >= MAX_CANDIDATES) {
                Slot victim = findEvictableSlot(packagePriority(candidate.service.packageName, last, recent), last, recent);
                if (victim == null) break;
                cleanupSlot(victim);
                slots.remove(victim);
                publishEntries();
            }
            connectSlot(candidate, attempt);
        }
        scheduleNextRetry(nextRetryHolder[0], now);
    }

    private Slot findEvictableSlot(int incomingPriority, String last, List<String> recent) {
        Slot worst = null;
        int worstPriority = incomingPriority;
        for (int i = 0; i < slots.size(); i++) {
            Slot s = slots.get(i);
            if (s.connecting || s.entry == null || !s.entry.probed || s.entry.hasTrack || s.entry.activePlayback) {
                continue;
            }
            int prio = packagePriority(s.candidate.service.packageName, last, recent);
            if (prio > worstPriority) {
                worstPriority = prio;
                worst = s;
            }
        }
        return worst;
    }

    private void scheduleNextRetry(long nextRetryAt, long now) {
        if (!wanted || nextRetryAt == Long.MAX_VALUE) return;
        long delay = Math.max(1000L, nextRetryAt - now);
        if (scheduledRetryAt > now && scheduledRetryAt <= nextRetryAt) return;
        scheduledRetryAt = now + delay;
        main.removeCallbacks(retryTask);
        main.postDelayed(retryTask, delay);
    }

    private boolean hasSlot(String key) {
        for (int i = 0; i < slots.size(); i++) {
            if (key.equals(slots.get(i).candidate.key)) return true;
        }
        return false;
    }

    private void connectSlot(Candidate candidate, final long attempt) {
        final Slot slot = new Slot(candidate);
        slots.add(slot);
        if (candidate.media3Action != null) {
            connectMedia3(slot, attempt);
        } else {
            probeAndConnectLegacyBrowser(slot, attempt);
        }
    }

    private void connectMedia3(final Slot slot, final long attempt) {
        slot.connecting = true;
        ComponentName component = new ComponentName(slot.candidate.service.packageName, slot.candidate.service.name);
        slot.timeout = () -> {
            if (!valid(attempt) || !slots.contains(slot) || slot.entry != null) return;
            boolean reached = slot.media3 != null && slot.media3.reachedService();
            fallbackOrDrop(slot, attempt, reached
                ? Media3SessionClient.DISCONNECT_REJECTED
                : Media3SessionClient.DISCONNECT_NOT_RUNNING);
        };
        main.postDelayed(slot.timeout, CONNECT_TIMEOUT_MS);
        slot.media3 = new Media3SessionClient(context, component, slot.candidate.media3Action,
            new Media3SessionClient.Callback() {
                @Override
                public void onConnected(MediaSession.Token platformToken) {
                    if (!valid(attempt) || !slots.contains(slot)) return;
                    attachController(slot, platformToken, attempt, true);
                }

                @Override
                public void onDisconnected(int reason) {
                    if (!valid(attempt) || !slots.contains(slot)) return;
                    if (slot.entry != null) {
                        dropSlot(slot, false, false);
                    } else {
                        fallbackOrDrop(slot, attempt, reason);
                    }
                }
            });
        slot.media3.connect();
    }

    static boolean shouldFallbackToLegacy(boolean hasLegacyBrowser, boolean triedLegacy, int media3DisconnectReason) {
        return hasLegacyBrowser && !triedLegacy && media3DisconnectReason == Media3SessionClient.DISCONNECT_MISSING_TOKEN;
    }

    private void fallbackOrDrop(Slot slot, long attempt, int disconnectReason) {
        if (slot.timeout != null) { main.removeCallbacks(slot.timeout); slot.timeout = null; }
        if (slot.media3 != null) {
            Media3SessionClient old = slot.media3;
            slot.media3 = null;
            old.disconnect();
        }
        if (shouldFallbackToLegacy(slot.candidate.hasLegacyBrowser, slot.triedLegacyFallback, disconnectReason)) {
            slot.triedLegacyFallback = true;
            connectLegacyBrowser(slot, attempt);
        } else {
            boolean coolDown = disconnectReason != Media3SessionClient.DISCONNECT_DROPPED;
            boolean rejected = disconnectReason == Media3SessionClient.DISCONNECT_REJECTED;
            dropSlot(slot, coolDown, rejected);
        }
    }

    /**
     * Legacy android.media.browse.MediaBrowser.connect() hardcodes Context.BIND_AUTO_CREATE inside
     * the framework. Probe with flags=0 first so closed apps are never cold-started; only connect
     * MediaBrowser once onServiceConnected proves the playback service is already running.
     */
    private void probeAndConnectLegacyBrowser(final Slot slot, final long attempt) {
        final ServiceInfo service = slot.candidate.service;
        slot.connecting = true;
        ComponentName component = new ComponentName(service.packageName, service.name);
        Intent intent = new Intent(MEDIA_BROWSER_ACTION);
        intent.setComponent(component);
        final ServiceConnection probe = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                if (!valid(attempt) || !slots.contains(slot) || slot.legacyProbe != this) {
                    try { context.unbindService(this); } catch (Exception ignored) {}
                    return;
                }
                if (slot.timeout != null) { main.removeCallbacks(slot.timeout); slot.timeout = null; }
                slot.legacyProbe = null;
                connectLegacyBrowser(slot, attempt);
                try { context.unbindService(this); } catch (Exception ignored) {}
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {}

            @Override
            public void onNullBinding(ComponentName name) {
                if (valid(attempt) && slots.contains(slot) && slot.legacyProbe == this) {
                    dropSlot(slot, true, true);
                }
            }
        };
        slot.legacyProbe = probe;
        slot.timeout = () -> {
            if (valid(attempt) && slots.contains(slot) && slot.legacyProbe == probe) {
                dropSlot(slot, true, false);
            }
        };
        main.postDelayed(slot.timeout, LEGACY_PROBE_TIMEOUT_MS);
        try {
            if (!context.bindService(intent, probe, Media3SessionClient.bindFlags())) {
                slot.legacyProbe = null;
                try { context.unbindService(probe); } catch (Exception ignored) {}
                dropSlot(slot, true, false);
            }
        } catch (Exception unavailable) {
            slot.legacyProbe = null;
            try { context.unbindService(probe); } catch (Exception ignored) {}
            dropSlot(slot, true, false);
        }
    }

    private void connectLegacyBrowser(final Slot slot, final long attempt) {
        final ServiceInfo service = slot.candidate.service;
        slot.connecting = true;
        try {
            ComponentName component = new ComponentName(service.packageName, service.name);
            slot.browser = new MediaBrowser(context, component, new MediaBrowser.ConnectionCallback() {
                @Override public void onConnected() {
                    if (!valid(attempt) || !slots.contains(slot)) return;
                    MediaSession.Token token = null;
                    try { token = slot.browser.getSessionToken(); } catch (Exception ignored) {}
                    attachController(slot, token, attempt, false);
                }
                @Override public void onConnectionSuspended() {
                    if (valid(attempt) && slots.contains(slot)) dropSlot(slot, false, false);
                }
                @Override public void onConnectionFailed() {
                    if (valid(attempt) && slots.contains(slot)) dropSlot(slot, true, true);
                }
            }, new Bundle());
            slot.timeout = () -> {
                if (valid(attempt) && slots.contains(slot) && slot.entry == null) {
                    dropSlot(slot, true, false);
                }
            };
            main.postDelayed(slot.timeout, CONNECT_TIMEOUT_MS);
            slot.browser.connect();
        } catch (Exception unavailable) {
            dropSlot(slot, true, false);
        }
    }

    private void attachController(final Slot slot, MediaSession.Token token, final long attempt, boolean viaMedia3) {
        slot.connecting = false;
        if (slot.timeout != null) { main.removeCallbacks(slot.timeout); slot.timeout = null; }
        ServiceInfo service = slot.candidate.service;
        try {
            if (token == null) throw new IllegalStateException("missing session token");
            MediaController controller = new MediaController(context, token);
            if (!service.packageName.equals(controller.getPackageName())) throw new IllegalStateException("package mismatch");
            String id = sessionIdsByComponent.get(slot.candidate.key);
            if (id == null || !MediaSources.validId(id)) {
                id = UUID.randomUUID().toString().replace("-", "");
                sessionIdsByComponent.put(slot.candidate.key, id);
            }
            String label = appLabel(context, service.packageName);
            final Entry entry = new Entry(controller, id, service.packageName, service.name, label);
            entry.callback = new MediaController.Callback() {
                @Override public void onMetadataChanged(MediaMetadata value) {
                    entry.probed = true;
                    entry.hasTrack = hasNonEmptyTitle(value);
                    if (valid(attempt)) changed.run();
                }
                @Override public void onPlaybackStateChanged(PlaybackState value) {
                    entry.activePlayback = isActivePlayback(value);
                    if (valid(attempt)) changed.run();
                }
                @Override public void onSessionDestroyed() { if (valid(attempt) && slot.entry == entry) dropSlot(slot, false, false); }
            };
            controller.registerCallback(entry.callback, main);
            slot.entry = entry;
            if (!viaMedia3 && slot.browser != null) {
                // The controller talks to the session binder directly. Keeping the legacy browser
                // connected (BIND_AUTO_CREATE) only pins the player's service in RAM on this TV.
                MediaBrowser held = slot.browser;
                slot.browser = null;
                try { held.disconnect(); } catch (Exception ignored) {}
            }
            clearFailure(slot.candidate.key);
            android.util.Log.i("GenericMedia", "Connected " + service.packageName + (viaMedia3 ? " (media3)" : " (browser)"));
            publishEntries();
            changed.run();
        } catch (Exception unavailable) {
            if (viaMedia3) fallbackOrDrop(slot, attempt, Media3SessionClient.DISCONNECT_REJECTED);
            else dropSlot(slot, true, true);
        }
    }

    private void dropSlot(Slot slot, boolean coolDown, boolean rejected) {
        boolean hadEntry = slot.entry != null;
        if (coolDown) markFailed(slot.candidate.key, slot.candidate.service.packageName, rejected);
        cleanupSlot(slot);
        slots.remove(slot);
        publishEntries();
        long now = SystemClock.elapsedRealtime();
        Long blocked = FAILED_UNTIL.get(slot.candidate.key);
        if (blocked != null && blocked > now) scheduleNextRetry(blocked, now);
        // Only notify upstream when an active entry dropped or the last pending connect settled.
        if (hadEntry || (!isConnecting() && liveEntries.isEmpty())) {
            changed.run();
        }
    }

    private void cleanupSlot(Slot slot) {
        slot.connecting = false;
        if (slot.timeout != null) { main.removeCallbacks(slot.timeout); slot.timeout = null; }
        Entry entry = slot.entry;
        slot.entry = null;
        if (entry != null) {
            try { entry.controller.unregisterCallback(entry.callback); } catch (Exception ignored) {}
        }
        ServiceConnection oldProbe = slot.legacyProbe;
        slot.legacyProbe = null;
        if (oldProbe != null) try { context.unbindService(oldProbe); } catch (Exception ignored) {}
        Media3SessionClient oldM3 = slot.media3;
        slot.media3 = null;
        if (oldM3 != null) try { oldM3.disconnect(); } catch (Exception ignored) {}
        MediaBrowser old = slot.browser;
        slot.browser = null;
        if (old != null) try { old.disconnect(); } catch (Exception ignored) {}
    }

    private void disconnectAll() {
        for (int i = 0; i < slots.size(); i++) cleanupSlot(slots.get(i));
        slots.clear();
        liveEntries = Collections.emptyList();
    }

    private void publishEntries() {
        ArrayList<Entry> next = new ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            Entry e = slots.get(i).entry;
            if (e != null) next.add(e);
        }
        liveEntries = next.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(next);
    }

    static long computeCooldownMs(String pkg, int failCount) {
        return computeCooldownMs(pkg, failCount, false);
    }

    static long computeCooldownMs(String pkg, int failCount, boolean rejected) {
        if (!looksLikeMediaPlayer(pkg)) return OTHER_COOLDOWN_MS;
        if (rejected) {
            return failCount <= 1 ? MEDIA_BACKOFF_COOLDOWN_MS : MEDIA_REJECTED_COOLDOWN_MS;
        }
        if (failCount <= 1) return MEDIA_FIRST_COOLDOWN_MS;
        if (failCount == 2) return MEDIA_REPEAT_COOLDOWN_MS;
        if (failCount == 3) return MEDIA_BACKOFF_COOLDOWN_MS;
        return MEDIA_REJECTED_COOLDOWN_MS;
    }

    private static void markFailed(String key, String pkg, boolean rejected) {
        recordFailureAt(key, pkg, SystemClock.elapsedRealtime(), rejected);
    }

    private static void recordFailureAt(String key, String pkg, long nowMs, boolean rejected) {
        if (key == null || key.isEmpty()) return;
        int count;
        synchronized (FAIL_STREAK) {
            Integer prev = FAIL_STREAK.get(key);
            count = (prev == null ? 0 : prev) + 1;
            FAIL_STREAK.put(key, count);
            if (rejected) REJECTED_KEYS.put(key, Boolean.TRUE);
            else REJECTED_KEYS.remove(key);
            FAILED_UNTIL.put(key, nowMs + computeCooldownMs(pkg, count, rejected));
        }
    }

    static void recordFailureForTest(String key, String pkg, long nowMs, boolean rejected) {
        recordFailureAt(key, pkg, nowMs, rejected);
    }

    static boolean isKeyCooledForTest(String key, long nowMs) {
        synchronized (FAIL_STREAK) {
            return isCooled(nowMs, FAILED_UNTIL.get(key));
        }
    }

    private static void clearFailure(String key) {
        if (key == null || key.isEmpty()) return;
        synchronized (FAIL_STREAK) {
            FAILED_UNTIL.remove(key);
            FAIL_STREAK.remove(key);
            REJECTED_KEYS.remove(key);
        }
    }

    /**
     * Clears non-rejected (DISCONNECT_NOT_RUNNING) cooldowns when Home regains focus from another
     * app or the user explicitly opens MiniPlayer, so newly opened players (e.g. BitChord) connect
     * immediately while explicitly-rejected services stay cooled.
     */
    static void resetTransientCooldowns() {
        synchronized (FAIL_STREAK) {
            if (FAILED_UNTIL.isEmpty()) return;
            ArrayList<String> keys = new ArrayList<>(FAILED_UNTIL.keySet());
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                if (!Boolean.TRUE.equals(REJECTED_KEYS.get(k))) {
                    FAILED_UNTIL.remove(k);
                    FAIL_STREAK.remove(k);
                }
            }
        }
    }

    static void clearPackageCooldown(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        String prefix = packageName + "/";
        synchronized (FAIL_STREAK) {
            if (FAILED_UNTIL.isEmpty() && FAIL_STREAK.isEmpty()) return;
            ArrayList<String> keys = new ArrayList<>(FAILED_UNTIL.keySet());
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                if (k != null && k.startsWith(prefix)) {
                    FAILED_UNTIL.remove(k);
                    FAIL_STREAK.remove(k);
                    REJECTED_KEYS.remove(k);
                }
            }
        }
    }

    static void clearCooldowns() {
        synchronized (FAIL_STREAK) {
            FAILED_UNTIL.clear();
            FAIL_STREAK.clear();
            REJECTED_KEYS.clear();
        }
    }

    static boolean isCooled(long nowMs, Long blockedUntil) {
        return blockedUntil != null && nowMs < blockedUntil;
    }

    static void clearCooldownsForTests() {
        clearCooldowns();
    }

    private static String componentKey(String pkg, String cls) {
        return (pkg == null ? "" : pkg) + "/" + (cls == null ? "" : cls);
    }

    private boolean valid(long attempt) { return wanted && generation == attempt; }

    private static boolean hasNonEmptyTitle(MediaMetadata m) {
        if (m == null) return false;
        CharSequence t = m.getText(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null || t.length() == 0) t = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t != null && t.length() > 0;
    }

    private static boolean isActivePlayback(PlaybackState s) {
        if (s == null) return false;
        int st = s.getState();
        return st == PlaybackState.STATE_PLAYING
            || st == PlaybackState.STATE_BUFFERING
            || st == PlaybackState.STATE_CONNECTING;
    }

    static int packagePriority(String pkg, String lastPkg, List<String> recent) {
        if (pkg != null && pkg.equals(lastPkg)) return 0;
        if (recent != null && pkg != null) {
            int idx = recent.indexOf(pkg);
            if (idx >= 0) return 100 + idx;
        }
        if (looksLikeMediaPlayer(pkg)) return 500;
        return 1000;
    }

    static int packagePriority(String pkg, String lastPkg, List<String> recent, boolean coolingDown) {
        return coolingDown ? 4000 : packagePriority(pkg, lastPkg, recent);
    }

    static boolean looksLikeMediaPlayer(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        if (lower.contains("file.explorer") || lower.contains("filemanager") || lower.contains("files")) return false;
        return lower.contains("music") || lower.contains("bitchord") || lower.contains("audio")
            || lower.contains("player") || lower.contains("spotify") || lower.contains("vlc")
            || lower.contains("kodi") || lower.contains("plex") || lower.contains("jellyfin")
            || lower.contains("symfonium") || lower.contains("musicolet") || lower.contains("poweramp")
            || lower.contains("tidal") || lower.contains("deezer") || lower.contains("soundcloud")
            || lower.contains("foobar") || lower.contains("aimp") || lower.contains("ytm")
            || lower.contains("metrolist") || lower.contains("innertune") || lower.contains("outertune")
            || lower.contains("rimusic") || lower.contains("simpmusic") || lower.contains("vimusic")
            || lower.contains("auxio") || lower.contains("namida") || lower.contains("gramophone")
            || lower.contains("smarttube") || lower.contains("youtube") || lower.contains("newpipe");
    }

    static boolean shouldDiscoverPackage(String pkg, String lastPkg, List<String> recent) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (looksLikeMediaPlayer(pkg)) return true;
        if (pkg.equals(lastPkg)) return true;
        return recent != null && recent.contains(pkg);
    }

    private static List<Candidate> discoverFresh(Context context, long now, long[] nextRetryOut,
                                                 String last, List<String> recent) {
        LinkedHashMap<String, Candidate> merged = new LinkedHashMap<>();
        String selfPkg = context.getPackageName();
        PackageManager pm = context.getPackageManager();

        collectAction(pm, Media3SessionClient.SERVICE_ACTION, selfPkg, true, merged);
        collectAction(pm, Media3SessionClient.LIBRARY_ACTION, selfPkg, true, merged);
        collectAction(pm, MEDIA_BROWSER_ACTION, selfPkg, false, merged);

        ArrayList<Candidate> fresh = new ArrayList<>();
        long earliestRetry = Long.MAX_VALUE;
        for (Candidate c : merged.values()) {
            if (!shouldDiscoverPackage(c.service.packageName, last, recent)) continue;
            Long blocked = FAILED_UNTIL.get(c.key);
            if (isCooled(now, blocked)) {
                if (blocked < earliestRetry) earliestRetry = blocked;
                continue;
            }
            fresh.add(c);
        }
        if (nextRetryOut != null && nextRetryOut.length > 0) nextRetryOut[0] = earliestRetry;
        if (fresh.isEmpty()) return Collections.emptyList();

        fresh.sort(Comparator
            .comparingInt((Candidate c) -> packagePriority(c.service.packageName, last, recent))
            .thenComparingInt(c -> c.media3Action != null ? 0 : 1)
            .thenComparing(c -> c.service.packageName)
            .thenComparing(c -> c.service.name));
        return fresh.size() > MAX_CANDIDATES ? new ArrayList<>(fresh.subList(0, MAX_CANDIDATES)) : fresh;
    }

    private static void collectAction(PackageManager pm, String action, String selfPkg,
                                      boolean isMedia3, Map<String, Candidate> merged) {
        List<ResolveInfo> found;
        try {
            found = pm.queryIntentServices(new Intent(action), PackageManager.MATCH_ALL);
        } catch (Exception ignored) {
            return;
        }
        if (found == null) return;
        for (ResolveInfo item : found) {
            ServiceInfo service = item.serviceInfo;
            if (service == null || !service.exported || !MediaSources.validPackage(service.packageName)) continue;
            if (selfPkg.equals(service.packageName) || MochyMediaBrowser.PACKAGE.equals(service.packageName)) continue;
            if (service.permission != null && !service.permission.isEmpty()) continue;
            String key = componentKey(service.packageName, service.name);
            Candidate prev = merged.get(key);
            if (prev == null) {
                merged.put(key, new Candidate(key, service, isMedia3 ? action : null, !isMedia3));
            } else {
                String m3 = prev.media3Action != null ? prev.media3Action : (isMedia3 ? action : null);
                boolean legacy = prev.hasLegacyBrowser || !isMedia3;
                merged.put(key, new Candidate(key, prev.service, m3, legacy));
            }
        }
    }

    private static String appLabel(Context context, String packageName) {
        try {
            CharSequence value = context.getPackageManager().getApplicationLabel(
                context.getPackageManager().getApplicationInfo(packageName, 0));
            if (value != null && value.length() > 0) return value.subSequence(0, Math.min(80, value.length())).toString();
        } catch (Exception ignored) {}
        return packageName.substring(0, Math.min(80, packageName.length()));
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Browser lifecycle requires main thread");
    }
}
