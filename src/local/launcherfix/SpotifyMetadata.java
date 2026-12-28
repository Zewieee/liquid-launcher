package local.launcherfix;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounded local reads only while Dock or Music Player holds focus; shares warm direct MediaBrowser handoff. */
final class SpotifyMetadata {
    interface Listener { void onMetadata(Response response, boolean connected); }
    static final long HANDOFF_GRACE_MS = 750L;

    private static final ThreadPoolExecutor WORKER = createWorker();
    private static ThreadPoolExecutor createWorker() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(() -> {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "spotify-metadata");
                thread.setDaemon(true);
                return thread;
            });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    /**
     * Ref-counted shared direct MediaBrowser hub with a 750ms grace handoff window:
     * keeps live BitChord/Mochy/Media3 bindings warm across Dock <-> Music Player focus switches
     * while disconnecting cleanly once Home goes idle or backgrounded.
     */
    static final class DirectHub {
        private static volatile DirectHub instance;
        final SystemMediaSessions system;
        final MochyMediaBrowser direct;
        final GenericMediaBrowser generic;
        final PublicMusicBroadcasts broadcasts;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final LinkedHashSet<Runnable> systemHolders = new LinkedHashSet<>();
        private final LinkedHashSet<Runnable> directHolders = new LinkedHashSet<>();
        private final LinkedHashSet<Runnable> genericHolders = new LinkedHashSet<>();
        private final Runnable delayedStopSystem;
        private final Runnable delayedStopDirect;
        private final Runnable delayedStopGeneric;

        private DirectHub(Context appContext) {
            Runnable dispatch = this::notifyHolders;
            system = new SystemMediaSessions(appContext, dispatch);
            direct = new MochyMediaBrowser(appContext, dispatch);
            generic = new GenericMediaBrowser(appContext, dispatch);
            broadcasts = new PublicMusicBroadcasts(appContext, dispatch);
            delayedStopSystem = () -> {
                if (systemHolders.isEmpty()) system.stop();
            };
            delayedStopDirect = () -> {
                if (directHolders.isEmpty()) direct.stop();
            };
            delayedStopGeneric = () -> {
                if (genericHolders.isEmpty()) {
                    generic.stop();
                    broadcasts.stop();
                }
            };
        }

        static DirectHub obtain(Context context) {
            DirectHub current = instance;
            if (current != null) return current;
            synchronized (DirectHub.class) {
                if (instance == null) {
                    Context app = context.getApplicationContext();
                    instance = new DirectHub(app != null ? app : context);
                }
                return instance;
            }
        }

        static DirectHub peek() { return instance; }

        private void notifyHolders() {
            if (systemHolders.isEmpty() && directHolders.isEmpty() && genericHolders.isEmpty()) return;
            ArrayList<Runnable> targets = new ArrayList<>(systemHolders.size() + directHolders.size() + genericHolders.size());
            targets.addAll(systemHolders);
            for (Runnable r : directHolders) {
                if (!targets.contains(r)) targets.add(r);
            }
            for (Runnable r : genericHolders) {
                if (!targets.contains(r)) targets.add(r);
            }
            for (int i = 0; i < targets.size(); i++) {
                targets.get(i).run();
            }
        }

        boolean hold(Runnable listener, boolean wantSystem, boolean wantDirect, boolean wantGeneric) {
            boolean wasSystemAvailable = system.isAvailable();
            if (wantSystem) {
                main.removeCallbacks(delayedStopSystem);
                systemHolders.add(listener);
                system.start();
            } else {
                systemHolders.remove(listener);
                if (systemHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopSystem);
                    main.postDelayed(delayedStopSystem, HANDOFF_GRACE_MS);
                }
            }
            boolean systemReady = system.isAvailable();
            boolean effectiveDirect = wantDirect && !systemReady;
            boolean effectiveGeneric = wantGeneric && !systemReady;
            if (effectiveDirect) {
                main.removeCallbacks(delayedStopDirect);
                directHolders.add(listener);
                direct.start();
            } else {
                directHolders.remove(listener);
                if (directHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopDirect);
                    main.postDelayed(delayedStopDirect, HANDOFF_GRACE_MS);
                }
            }
            if (effectiveGeneric) {
                main.removeCallbacks(delayedStopGeneric);
                genericHolders.add(listener);
                generic.start();
                broadcasts.start();
            } else {
                genericHolders.remove(listener);
                if (genericHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopGeneric);
                    main.postDelayed(delayedStopGeneric, HANDOFF_GRACE_MS);
                }
            }
            return !wasSystemAvailable && systemReady;
        }

        void release(Runnable listener) {
            hold(listener, false, false, false);
        }

        void trimImmediate() {
            Runnable task = () -> {
                if (systemHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopSystem);
                    system.stop();
                }
                if (directHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopDirect);
                    direct.stop();
                }
                if (genericHolders.isEmpty()) {
                    main.removeCallbacks(delayedStopGeneric);
                    generic.stop();
                    broadcasts.stop();
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) task.run();
            else main.post(task);
        }
    }

    /** Pure deterministic ref-counted handoff state machine for ART unit verification. */
    static final class HandoffPolicy {
        int holders;
        boolean connected;
        long disconnectAt = -1L;

        void acquire(long nowMs) {
            holders++;
            connected = true;
            disconnectAt = -1L;
        }

        void release(long nowMs) {
            if (holders > 0) holders--;
            if (holders == 0 && connected && disconnectAt < 0L) {
                disconnectAt = nowMs + HANDOFF_GRACE_MS;
            }
        }

        boolean tick(long nowMs) {
            if (holders == 0 && connected && disconnectAt >= 0L && nowMs >= disconnectAt) {
                connected = false;
                disconnectAt = -1L;
                return true;
            }
            return false;
        }

        boolean trimNow() {
            if (holders == 0 && connected) {
                connected = false;
                disconnectAt = -1L;
                return true;
            }
            return false;
        }
    }

    static void trimMemory(int level) {
        if (level >= 20 || level == 10 || level == 15) {
            MochyMediaBrowser.trimMemory();
            DirectHub hub = DirectHub.peek();
            if (hub != null) hub.trimImmediate();
        }
    }

    static boolean workerAllowsCoreTimeout() {
        return WORKER.allowsCoreThreadTimeOut();
    }

    private static volatile String[] sLastActiveMedia;

    static void recordActiveMediaForTest(String pkg, String label) {
        if (pkg == null || pkg.isEmpty()) {
            sLastActiveMedia = null;
        } else {
            sLastActiveMedia = new String[]{pkg, (label == null || label.isEmpty()) ? pkg : label};
        }
    }

    static void clearActiveMediaForTest() {
        sLastActiveMedia = null;
    }

    /** Non-UI lookup of active direct music package + display label for RAM cleaner protection. */
    static String[] activeDirectPackageAndLabel() {
        DirectHub hub = DirectHub.peek();
        Response snap = null;
        if (hub != null) {
            try {
                if (hub.system.isAvailable()) {
                    snap = hub.system.read("", 32, "");
                } else {
                    snap = hub.generic.read("", 32, "");
                    if (snap == null) snap = hub.direct.read("", 32);
                    if (snap == null) snap = hub.broadcasts.read("", "");
                }
            } catch (Exception ignored) {
                snap = null;
            }
        }
        if (snap != null) {
            if (snap.art != null && !snap.art.isRecycled()) {
                snap.art.recycle();
            }
            snap.art = null;
            if (snap.source != null && !snap.source.isEmpty() && snap.title != null && !snap.title.isEmpty()) {
                String label = snap.sourceLabel();
                String resolvedLabel = (label == null || label.isEmpty()) ? snap.source : label;
                String[] active = new String[]{snap.source, resolvedLabel};
                sLastActiveMedia = active;
                return new String[]{active[0], active[1]};
            }
        }
        String[] cached = sLastActiveMedia;
        return cached == null ? null : new String[]{cached[0], cached[1]};
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Runnable poll = this::read;
    private final Runnable onHubChanged;
    private final LinkedHashSet<Object> activeOwners = new LinkedHashSet<>();
    private volatile boolean running;
    private volatile boolean closed;
    private volatile boolean fastPoll;
    private volatile long generation;
    private boolean reading, readAgain;
    private final DirectHub hub;
    private final SystemMediaSessions system;
    private final MochyMediaBrowser direct;
    private final GenericMediaBrowser generic;
    private final PublicMusicBroadcasts broadcasts;
    private String revision = "";
    private final long activeIntervalMs;
    private final int maxDecodeSide;
    private Bitmap artwork;
    private String preferred = "";

    boolean automatic() { return preferred.isEmpty(); }

    void select(String id) {
        if (!id.isEmpty() && !MediaSources.validId(id)) throw new IllegalArgumentException("Invalid source");
        preferred = id;
        generation++;
        main.removeCallbacks(poll);
        if (running) read();
    }

    void setFastPoll(boolean enabled) {
        if (fastPoll == enabled) return;
        fastPoll = enabled;
        if (enabled && running && !closed && !reading) {
            main.removeCallbacks(poll);
            main.postDelayed(poll, 500L);
        }
    }

    void control(String id, int key, java.util.function.Consumer<Boolean> done) {
        if (closed || !running || !MediaSources.validId(id)) {
            done.accept(false);
            return;
        }
        final long token = generation;
        WORKER.execute(() -> {
            boolean sent = false;
            if (!closed && running && token == generation) {
                try {
                    if (system.owns(id)) {
                        sent = system.control(id, key);
                    } else if (direct.owns(id)) {
                        sent = direct.control(id, key);
                    } else if (generic.owns(id)) {
                        sent = generic.control(id, key);
                    } else if (broadcasts.owns(id)) {
                        sent = broadcasts.control(id, key);
                    }
                } catch (Exception unavailable) {}
            }
            final boolean accepted = sent;
            main.post(() -> {
                if (!closed) {
                    done.accept(accepted);
                    main.removeCallbacks(poll);
                    if (running) read();
                }
            });
        });
    }

    SpotifyMetadata(Context context, Listener listener, long activeIntervalMs, int maxDecodeSide) {
        this.listener = listener;
        this.activeIntervalMs = Math.max(1000L, activeIntervalMs);
        this.maxDecodeSide = Math.max(32, Math.min(1024, maxDecodeSide));
        this.onHubChanged = () -> {
            main.removeCallbacks(poll);
            if (running && !closed) read();
        };
        hub = DirectHub.obtain(context);
        system = hub.system;
        direct = hub.direct;
        generic = hub.generic;
        broadcasts = hub.broadcasts;
    }

    void start() { start(this); }
    void stop() { stop(this); }

    void wakeForInteractiveOpen() {
        if (closed) return;
        Runnable task = () -> {
            if (closed) return;
            hub.generic.wakeForInteractiveOpen();
            if (running) {
                generation++;
                main.removeCallbacks(poll);
                read();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else main.post(task);
    }

    void start(Object owner) {
        if (closed) return;
        activeOwners.add(owner != null ? owner : this);
        if (running) return;
        running = true;
        generation++;
        main.post(poll);
    }

    void stop(Object owner) {
        activeOwners.remove(owner != null ? owner : this);
        if (!activeOwners.isEmpty()) return;
        stopAll();
    }

    void stopAll() {
        activeOwners.clear();
        running = false;
        generation++;
        main.removeCallbacks(poll);
        hub.release(onHubChanged);
    }

    void close() {
        if (closed) return;
        closed = true;
        stopAll();
        artwork = null;
    }

    private void read() {
        if (!running || closed) return;
        if (reading) {
            readAgain = true;
            return;
        }
        reading = true;
        readAgain = false;
        final long token = generation;
        final String knownRevision = revision;
        final String requestedSource = preferred;
        WORKER.execute(() -> {
            Response response = new Response();
            boolean connected = false;
            boolean needsGeneric = false;
            Response systemFallback = null;
            try {
                if (system.isAvailable()) {
                    systemFallback = system.read(knownRevision, maxDecodeSide, requestedSource);
                }
            } catch (Exception unavailable) {}

            if (systemFallback != null) {
                response = systemFallback;
                connected = true;
            } else {
                boolean requestedUnknown = !requestedSource.isEmpty()
                    && !direct.owns(requestedSource) && !generic.owns(requestedSource)
                    && !broadcasts.owns(requestedSource);
                needsGeneric = requestedSource.isEmpty() || generic.owns(requestedSource)
                    || broadcasts.owns(requestedSource) || requestedUnknown;
                if (!requestedUnknown) {
                    Response directFallback = null, genericFallback = null, broadcastFallback = null;
                    try {
                        if (requestedSource.isEmpty() || direct.owns(requestedSource)) {
                            directFallback = direct.read(knownRevision, maxDecodeSide);
                        }
                        if (requestedSource.isEmpty() || generic.owns(requestedSource)) {
                            genericFallback = generic.read(knownRevision, maxDecodeSide, requestedSource);
                        }
                        if (requestedSource.isEmpty() || broadcasts.owns(requestedSource)) {
                            broadcastFallback = broadcasts.read(knownRevision, requestedSource);
                        }
                        // Public broadcasts are unauthenticated: when platform sessions are
                        // readable, only trust one whose claimed player really owns a session.
                        if (broadcastFallback != null && system.isAvailable()
                                && !system.hasSessionFor(broadcastFallback.source)) {
                            broadcastFallback = null;
                        }
                        if (genericFallback != null && (directFallback == null
                                || genericFallback.playback.playing() && !directFallback.playback.playing())) {
                            if (directFallback != null && directFallback.art != null && !directFallback.art.isRecycled()) {
                                directFallback.art.recycle();
                            }
                            response = mergeSources(genericFallback, directFallback);
                            connected = true;
                        } else if (directFallback != null) {
                            if (genericFallback != null && genericFallback.art != null && !genericFallback.art.isRecycled()) {
                                genericFallback.art.recycle();
                            }
                            response = mergeSources(directFallback, genericFallback);
                            connected = true;
                        } else if (broadcastFallback != null) {
                            response = broadcastFallback;
                            connected = true;
                        }
                        if (connected && broadcastFallback != null && response != broadcastFallback
                                && !broadcastFallback.source.equals(response.source)) {
                            response = mergeSources(response, broadcastFallback);
                        }
                    } catch (Exception unavailable) {
                        if (directFallback != null && directFallback.art != null && !directFallback.art.isRecycled()) {
                            directFallback.art.recycle();
                        }
                        if (genericFallback != null && genericFallback.art != null && !genericFallback.art.isRecycled()) {
                            genericFallback.art.recycle();
                        }
                        needsGeneric = true;
                    }
                } else {
                    response = new Response();
                }
            }

            final Response value = response;
            final boolean available = connected, genericNeeded = needsGeneric;
            main.post(() -> {
                reading = false;
                if (!running || closed) {
                    if (!value.unchanged && value.art != null && value.art != artwork && !value.art.isRecycled()) {
                        value.art.recycle();
                    }
                    return;
                }
                if (token != generation) {
                    if (!value.unchanged && value.art != null && value.art != artwork && !value.art.isRecycled()) {
                        value.art.recycle();
                    }
                    main.removeCallbacks(poll);
                    main.post(poll);
                    return;
                }
                boolean systemJustReady = hub.hold(onHubChanged, true, true, genericNeeded);
                if (!available && systemJustReady && system.hasLiveEntries()) {
                    main.removeCallbacks(poll);
                    main.post(poll);
                    return;
                }
                // Rebinding after a popup closes is pending, not an empty music session.
                if (!available && !system.isAvailable()
                        && (direct.isConnecting() || (genericNeeded && generic.isConnecting()) || readAgain)) {
                    if (readAgain) main.post(poll);
                    return;
                }
                // Auto-fallback if a manually selected source disappeared once direct/generic settle.
                if (!available && !preferred.isEmpty()
                        && !direct.isConnecting() && !generic.isConnecting()) {
                    preferred = "";
                    generation++;
                    main.removeCallbacks(poll);
                    main.post(poll);
                    return;
                }
                revision = value.revision;
                if (!value.unchanged) artwork = value.art;
                value.art = artwork;
                if (available && value.version == 2 && !preferred.isEmpty() && value.sources.length > 0) {
                    boolean found = false;
                    for (Source source : value.sources) {
                        if (source.id.equals(preferred)) found = true;
                    }
                    if (!found) preferred = "";
                }
                if (available && !value.source.isEmpty() && !value.title.isEmpty()) {
                    String lbl = value.sourceLabel();
                    sLastActiveMedia = new String[]{value.source, (lbl == null || lbl.isEmpty()) ? value.source : lbl};
                } else if (preferred.isEmpty() && !direct.isConnecting() && !generic.isConnecting()) {
                    sLastActiveMedia = null;
                }
                listener.onMetadata(value, available);
                if (running && !closed) {
                    main.removeCallbacks(poll);
                    long nextDelay = readAgain ? 0L : !available ? 5000L
                        : (fastPoll ? 500L : activeIntervalMs);
                    main.postDelayed(poll, nextDelay);
                }
            });
        });
    }

    static Response mergeSources(Response primary, Response secondary) {
        if (primary == null || secondary == null || secondary.sources == null || secondary.sources.length == 0) {
            return primary;
        }
        ArrayList<Source> merged = new ArrayList<>(primary.sources.length + secondary.sources.length);
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (Source s : primary.sources) {
            if (s != null && seen.add(s.id)) merged.add(s);
        }
        for (Source s : secondary.sources) {
            if (s != null && merged.size() < 16 && seen.add(s.id)) merged.add(s);
        }
        primary.sources = merged.toArray(new Source[0]);
        return primary;
    }

    static final class Source {
        final String id, packageName, label;
        final int state;
        Source(String id, String packageName, String label, int state) {
            this.id = id;
            this.packageName = packageName;
            this.label = label;
            this.state = state;
        }
    }

    static final class Response {
        String title = "", artist = "", revision = "";
        int version;
        long actions;
        String source = "", sessionId = "";
        Source[] sources = new Source[0];
        String sourceLabel() {
            for (Source item : sources) {
                if (item.id.equals(sessionId)) return item.label;
            }
            return source;
        }

        String album = "";
        String spotifyId = "";
        String youtubeId = "";
        String liveLyric = "";
        Bitmap art;
        boolean unchanged;
        MusicPlayback playback = MusicPlayback.UNKNOWN;
    }
}
