package local.launcherfix;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Direct system-wide MediaSession reader via MediaSessionManager.getActiveSessions(NotificationListener).
 * Works across all media apps (including apps without MediaBrowserService/Media3) on non-low-RAM
 * Android TV devices where the launcher's GuardRevival NotificationListenerService is authorized.
 * On low-RAM Android TV firmware (ro.config.low_ram=true), backs off cleanly without log spam.
 */
final class SystemMediaSessions {
    private static final String LISTENER_CLASS = "com.gathin.tvhome.GuardRevival";
    private static final long ENABLE_RETRY_MS = 500L;
    private static final long UNAVAILABLE_BACKOFF_MS = 60_000L;
    private static final int MAX_SESSIONS = 16;

    private final Context context;
    private final ComponentName listenerComponent;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final Map<MediaSession.Token, String> idsByToken = new HashMap<>();
    private final Map<MediaSession.Token, MediaController> boundControllers = new HashMap<>();
    private final Map<MediaSession.Token, MediaController.Callback> callbacks = new HashMap<>();
    private final Runnable retryStart = () -> {
        if (this.wanted && !this.started) startInternal(true);
    };

    private MediaSessionManager manager;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionListener;
    private volatile List<Entry> liveEntries = Collections.emptyList();
    private volatile boolean started;
    private boolean wanted;
    private boolean listenerRegistered;
    private boolean usedEnableRetry;
    private long blockedUntil;

    private static final class Entry {
        final MediaController controller;
        final String id, packageName, label;
        Entry(MediaController controller, String id, String packageName, String label) {
            this.controller = controller;
            this.id = id;
            this.packageName = packageName;
            this.label = label;
        }
    }

    SystemMediaSessions(Context applicationContext, Runnable changed) {
        this.context = applicationContext.getApplicationContext();
        this.listenerComponent = new ComponentName(this.context.getPackageName(), LISTENER_CLASS);
        this.changed = changed;
    }

    static boolean isLowRamDevice(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            return am != null && am.isLowRamDevice();
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean shouldWriteListenerSetting(boolean hasWriteSecureSettingsPerm, boolean isLowRamDevice) {
        // Always register GuardRevival in enabled_notification_listeners when WRITE_SECURE_SETTINGS
        // is granted — even on low-RAM Android TVs. NotificationManagerService will not spawn listener
        // processes on low_ram firmware (0 extra RAM), while Media3 apps (e.g. BitChord 1.11+) check
        // NotificationManagerCompat.getEnabledListenerPackages(context) via Settings.Secure to authorize
        // external Media3 IMediaController connections in onConnect().
        return hasWriteSecureSettingsPerm;
    }

    static boolean shouldRetryActiveSessionsAfterEnable(boolean justEnabled, boolean usedEnableRetry, boolean isLowRamDevice) {
        return justEnabled && !usedEnableRetry && !isLowRamDevice;
    }

    static String normalizeComponent(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int sep = s.indexOf('/');
        if (sep <= 0 || sep + 1 >= s.length()) return s;
        String pkg = s.substring(0, sep);
        String cls = s.substring(sep + 1);
        if (cls.charAt(0) == '.') {
            return pkg + "/" + pkg + cls;
        }
        return pkg + "/" + cls;
    }

    static String mergeListenerSetting(String current, String flatComponent) {
        if (flatComponent == null || flatComponent.trim().isEmpty()) return null;
        String normalizedFlat = normalizeComponent(flatComponent);
        if (current != null && containsComponent(current, normalizedFlat)) return null;
        String trimmedCurrent = current == null ? "" : current.trim();
        return trimmedCurrent.isEmpty() ? normalizedFlat : (trimmedCurrent + ":" + normalizedFlat);
    }

    /**
     * When WRITE_SECURE_SETTINGS is granted, ensure GuardRevival is listed in
     * enabled_notification_listeners (preserving all existing listeners). Safe on both standard
     * and low-RAM Android TVs, and clears stale Media3 rejection cooldowns when newly added.
     */
    static boolean ensureListenerRegistered(Context context) {
        if (context == null) return false;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            boolean hasPerm = app.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (!shouldWriteListenerSetting(hasPerm, isLowRamDevice(app))) return false;
            String flat = app.getPackageName() + "/" + LISTENER_CLASS;
            String current = Settings.Secure.getString(app.getContentResolver(), "enabled_notification_listeners");
            String next = mergeListenerSetting(current, flat);
            if (next == null) return false;
            boolean wrote = Settings.Secure.putString(app.getContentResolver(), "enabled_notification_listeners", next);
            if (wrote) {
                GenericMediaBrowser.clearCooldowns();
            }
            return wrote;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean containsComponent(String list, String target) {
        if (list == null || list.isEmpty() || target == null || target.isEmpty()) return false;
        String fullTarget = normalizeComponent(target);
        if (fullTarget.isEmpty()) return false;
        String[] parts = list.split(":");
        for (String raw : parts) {
            String part = raw.trim();
            if (part.isEmpty()) continue;
            if (fullTarget.equals(normalizeComponent(part))) return true;
        }
        return false;
    }

    void start() {
        requireMain();
        wanted = true;
        startInternal(false);
    }

    private void startInternal(boolean fromRetry) {
        if (started) return;
        long now = SystemClock.elapsedRealtime();
        if (now < blockedUntil) return;
        boolean justEnabled = ensureListenerRegistered(context);
        try {
            if (manager == null) {
                manager = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            }
            if (manager == null) {
                blockedUntil = now + UNAVAILABLE_BACKOFF_MS;
                return;
            }
            List<MediaController> active = manager.getActiveSessions(listenerComponent);
            started = true;
            blockedUntil = 0L;
            usedEnableRetry = false;
            main.removeCallbacks(retryStart);
            if (sessionListener == null) {
                sessionListener = controllers -> {
                    if (!started) return;
                    syncControllers(controllers);
                    changed.run();
                };
            }
            if (!listenerRegistered) {
                manager.addOnActiveSessionsChangedListener(sessionListener, listenerComponent, main);
                listenerRegistered = true;
            }
            syncControllers(active);
            if (fromRetry) {
                changed.run();
            }
        } catch (SecurityException denied) {
            stopInternal();
            if (shouldRetryActiveSessionsAfterEnable(justEnabled, usedEnableRetry, isLowRamDevice(context))) {
                usedEnableRetry = true;
                blockedUntil = now + ENABLE_RETRY_MS;
                main.removeCallbacks(retryStart);
                main.postDelayed(retryStart, ENABLE_RETRY_MS);
            } else {
                blockedUntil = now + UNAVAILABLE_BACKOFF_MS;
            }
        } catch (Exception unavailable) {
            blockedUntil = now + UNAVAILABLE_BACKOFF_MS;
            stopInternal();
        }
    }

    void stop() {
        requireMain();
        wanted = false;
        main.removeCallbacks(retryStart);
        stopInternal();
    }

    private void stopInternal() {
        started = false;
        if (listenerRegistered && manager != null && sessionListener != null) {
            try { manager.removeOnActiveSessionsChangedListener(sessionListener); } catch (Exception ignored) {}
        }
        listenerRegistered = false;
        for (Map.Entry<MediaSession.Token, MediaController> item : boundControllers.entrySet()) {
            MediaController.Callback cb = callbacks.get(item.getKey());
            if (cb != null) {
                try { item.getValue().unregisterCallback(cb); } catch (Exception ignored) {}
            }
        }
        boundControllers.clear();
        callbacks.clear();
        liveEntries = Collections.emptyList();
    }

    boolean isAvailable() {
        return started;
    }

    /** True when the platform reports a live media session owned by {@code pkg}. */
    boolean hasSessionFor(String pkg) {
        if (!started || pkg == null || pkg.isEmpty()) return false;
        List<Entry> entries = liveEntries;
        for (int i = 0; i < entries.size(); i++) {
            if (pkg.equals(entries.get(i).packageName)) return true;
        }
        return false;
    }

    boolean hasLiveEntries() {
        return started && !liveEntries.isEmpty();
    }

    boolean owns(String id) {
        if (id == null || id.isEmpty()) return false;
        List<Entry> entries = liveEntries;
        for (int i = 0; i < entries.size(); i++) {
            if (id.equals(entries.get(i).id)) return true;
        }
        return false;
    }

    private void syncControllers(List<MediaController> controllers) {
        String selfPkg = context.getPackageName();
        HashSet<MediaSession.Token> activeTokens = new HashSet<>();
        ArrayList<Entry> nextEntries = new ArrayList<>();
        if (controllers != null) {
            for (MediaController controller : controllers) {
                if (nextEntries.size() >= MAX_SESSIONS) break;
                if (controller == null) continue;
                String pkg = controller.getPackageName();
                if (selfPkg.equals(pkg) || !MediaSources.validPackage(pkg)) continue;
                MediaSession.Token token = controller.getSessionToken();
                if (token == null || !activeTokens.add(token)) continue;
                String id = idsByToken.get(token);
                if (id == null || !MediaSources.validId(id)) {
                    id = UUID.randomUUID().toString().replace("-", "");
                    idsByToken.put(token, id);
                }
                if (!boundControllers.containsKey(token)) {
                    MediaController.Callback cb = new MediaController.Callback() {
                        @Override public void onMetadataChanged(MediaMetadata value) { if (started) changed.run(); }
                        @Override public void onPlaybackStateChanged(PlaybackState value) { if (started) changed.run(); }
                        @Override public void onSessionDestroyed() {
                            if (started) {
                                try { syncControllers(manager.getActiveSessions(listenerComponent)); } catch (Exception ignored) {}
                                changed.run();
                            }
                        }
                    };
                    try {
                        controller.registerCallback(cb, main);
                        boundControllers.put(token, controller);
                        callbacks.put(token, cb);
                    } catch (Exception ignored) {
                        continue;
                    }
                }
                nextEntries.add(new Entry(boundControllers.get(token), id, pkg, appLabel(context, pkg)));
            }
        }
        ArrayList<MediaSession.Token> stale = new ArrayList<>();
        for (MediaSession.Token token : boundControllers.keySet()) {
            if (!activeTokens.contains(token)) stale.add(token);
        }
        for (MediaSession.Token token : stale) {
            MediaController old = boundControllers.remove(token);
            MediaController.Callback cb = callbacks.remove(token);
            if (old != null && cb != null) {
                try { old.unregisterCallback(cb); } catch (Exception ignored) {}
            }
        }
        idsByToken.keySet().retainAll(activeTokens);
        liveEntries = nextEntries.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(nextEntries);
    }

    SpotifyMetadata.Response read(String knownRevision, int maxSide, String preferredId) {
        if (!started) return null;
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
                if (m == null) continue;
                if (s == null) {
                    s = new PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0L, 0f, 0L).setActions(0L).build();
                }
                if (!MochyMediaBrowser.validState(s) || !hasNonEmptyTitle(m)) continue;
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
        MediaMetadata chosenMeta = metas.get(chosenIdx);
        PlaybackState chosenState = states.get(chosenIdx);
        try {
            SpotifyMetadata.Response value = MochyMediaBrowser.snapshot(
                chosenMeta, chosenState, chosen.id, knownRevision, maxSide, chosen.packageName, chosen.label);
            if (value != null) {
                value.sources = choices;
                return value;
            }
        } catch (Exception ignored) {}
        return null;
    }

    boolean control(String id, int key) {
        if (!started || id == null || id.isEmpty()) return false;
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
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean hasNonEmptyTitle(MediaMetadata m) {
        if (m == null) return false;
        CharSequence t = m.getText(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null || t.length() == 0) t = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t != null && t.length() > 0;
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
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("SystemMediaSessions requires main thread");
    }
}
