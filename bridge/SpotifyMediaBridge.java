package local.launcherbridge;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.media.session.MediaSession;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.Looper;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import local.launcherfix.MediaSources;
import local.launcherfix.YouTubeTrack;

/** Shell-owned local bridge. Only the launcher UID can read or control a live session. */
public final class SpotifyMediaBridge {
    private static final int MAGIC = 0x4c4d4231;
    private static final String DESCRIPTOR = "local.launcherbridge.SpotifyMetadata.v1";
    private static final String LAUNCHER = "com.gathin.tvhome.liquid", SPOTIFY = "com.spotify.tv.android";
    private static String cachedRevision = "";
    private static byte[] cachedArt = new byte[0];
    private static volatile int launcherUid;
    private static IBinder owner;
    private static Context shell;
    private static final Map<MediaSession.Token,String> ids = new LinkedHashMap<>();
    private static final int MAX_URI_ART_BYTES = 2 * 1024 * 1024;
    private static final LinkedHashMap<String, byte[]> URI_ART_CACHE = new LinkedHashMap<String, byte[]>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 4;
        }
    };
    private static final Set<String> URI_ART_INFLIGHT = new HashSet<>();
    private static final ThreadPoolExecutor URI_FETCHER = createUriFetcher();
    private static ThreadPoolExecutor createUriFetcher() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread t = new Thread(() -> {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "bridge-art-uri");
                t.setDaemon(true);
                return t;
            });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static Context shellContext() throws Exception {
        Class<?> type = Class.forName("android.app.ActivityThread");
        Object thread = type.getDeclaredMethod("systemMain").invoke(null);
        Context system = (Context) type.getDeclaredMethod("getSystemContext").invoke(thread);
        return system.createPackageContext("com.android.shell", 0);
    }

    private static Bundle publish(Bundle connection) throws Exception {
        // app_process has no registered application thread. Use Android's own shell-content path.
        Class<?> type = Class.forName("android.app.ActivityManager");
        java.lang.reflect.Method service = type.getDeclaredMethod("getService"); service.setAccessible(true);
        Object manager = service.invoke(null);
        String authority = LAUNCHER + ".spotifybridge";
        IBinder token = new Binder();
        Object holder;
        try {
            java.lang.reflect.Method acquire = manager.getClass().getMethod("getContentProviderExternal",
                String.class, int.class, IBinder.class, String.class); acquire.setAccessible(true);
            holder = acquire.invoke(manager, authority, 0, token, "liquid_spotify_bridge");
        } catch (NoSuchMethodException olderApi) {
            java.lang.reflect.Method acquire = manager.getClass().getMethod("getContentProviderExternal",
                String.class, int.class, IBinder.class); acquire.setAccessible(true);
            holder = acquire.invoke(manager, authority, 0, token);
        }
        if (holder == null) throw new IllegalStateException("Launcher provider unavailable");
        try {
            java.lang.reflect.Field field = holder.getClass().getField("provider"); field.setAccessible(true);
            Object provider = field.get(holder);
            return invokeProviderCall(provider, authority, "connect", null, connection);
        } finally {
            try {
                java.lang.reflect.Method release = manager.getClass().getMethod("removeContentProviderExternalAsUser",
                    String.class, IBinder.class, int.class); release.setAccessible(true);
                release.invoke(manager, authority, token, 0);
            } catch (NoSuchMethodException olderApi) {
                java.lang.reflect.Method release = manager.getClass().getMethod("removeContentProviderExternal",
                    String.class, IBinder.class); release.setAccessible(true);
                release.invoke(manager, authority, token);
            }
        }
    }

    private static Bundle invokeProviderCall(Object provider, String authority, String method,
                                             String arg, Bundle extras) throws Exception {
        Class<?> type = provider.getClass();
        // Prefer newest IContentProvider.call signature first; getMethods() order is unspecified
        // and Android 10 still keeps the deprecated 4-arg stub that passes "unknown" authority.
        try {
            Class<?> attrType = Class.forName("android.content.AttributionSource");
            java.lang.reflect.Method call = type.getMethod("call", attrType, String.class, String.class, String.class, Bundle.class);
            call.setAccessible(true);
            Object attr = shell != null ? shell.getClass().getMethod("getAttributionSource").invoke(shell) : null;
            return (Bundle) call.invoke(provider, attr, authority, method, arg, extras);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {}
        try {
            java.lang.reflect.Method call = type.getMethod("call", String.class, String.class, String.class, String.class, String.class, Bundle.class);
            call.setAccessible(true);
            return (Bundle) call.invoke(provider, "com.android.shell", null, authority, method, arg, extras);
        } catch (NoSuchMethodException ignored) {}
        try {
            java.lang.reflect.Method call = type.getMethod("call", String.class, String.class, String.class, String.class, Bundle.class);
            call.setAccessible(true);
            return (Bundle) call.invoke(provider, "com.android.shell", authority, method, arg, extras);
        } catch (NoSuchMethodException ignored) {}
        java.lang.reflect.Method call = type.getMethod("call", String.class, String.class, String.class, Bundle.class);
        call.setAccessible(true);
        return (Bundle) call.invoke(provider, "com.android.shell", method, arg, extras);
    }

    public static void main(String[] args) throws Exception {
        if (android.os.Process.myUid() != 2000) throw new SecurityException("Start through authorized ADB shell");
        Looper.prepareMainLooper();
        Context context = shellContext();
        shell = context;
        MediaSessionManager manager = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
        // Prove platform authorization before publishing the reader. Do not change permissions.
        manager.getActiveSessions(null);
        Handler main = new Handler(Looper.getMainLooper());
        Binder reader = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != 1 && code != 2) return super.onTransact(code, data, reply, flags);
                if (Binder.getCallingUid() != launcherUid) throw new SecurityException("Only launcher can read metadata");
                data.enforceInterface(DESCRIPTOR);
                String known = data.readString();
                if (known == null || known.length() > 64) throw new IllegalArgumentException("Invalid reference");
                String preferred = code==1 && data.dataAvail()>0 ? data.readString() : "";
                if (preferred==null || (!preferred.isEmpty() && !MediaSources.validId(preferred)))
                    throw new IllegalArgumentException("Invalid selected session");
                int key = code==2 ? data.readInt() : 0;
                if (data.dataAvail()!=0) throw new IllegalArgumentException("Unexpected fields");
                long identity = Binder.clearCallingIdentity();
                try {
                    if (code==2) {
                        boolean sent=control(manager,known,key);
                        reply.writeNoException();reply.writeInt(sent ? 1 : 0);return true;
                    }
                    byte[] packet = packet(manager, known, preferred);
                    reply.writeNoException(); reply.writeByteArray(packet); return true;
                } catch (Exception unavailable) { throw new IllegalStateException("Media session unavailable", unavailable); }
                finally { Binder.restoreCallingIdentity(identity); }
            }
        };
        Runnable register = new Runnable() {
            boolean reported;
            @Override public void run() {
                if (owner != null && owner.isBinderAlive()) return;
                try {
                    launcherUid = context.getPackageManager().getApplicationInfo(LAUNCHER, 0).uid;
                    Bundle connection = new Bundle(); connection.putBinder("reader", reader);
                    Bundle result = publish(connection);
                    IBinder lifetime = result == null ? null : result.getBinder("owner");
                    if (lifetime == null) throw new IllegalStateException("Launcher not ready");
                    owner = lifetime;
                    lifetime.linkToDeath(() -> main.post(() -> {
                        if (owner == lifetime) { owner = null; main.postDelayed(this, 500); }
                    }), 0);
                    System.out.println("SPOTIFY_BRIDGE_READY uid=2000 binderOnly=true launcherUid=" + launcherUid);
                    System.out.flush();
                    reported = false;
                } catch (Exception unavailable) {
                    if (!reported) { System.err.println("SPOTIFY_BRIDGE_CONNECT_WAIT " + unavailable); unavailable.printStackTrace(System.err); reported = true; }
                    owner = null; main.postDelayed(this, 5000);
                }
            }
        };
        main.post(register); Looper.loop();
    }

    private static synchronized byte[] packet(MediaSessionManager manager, String known, String preferred) throws Exception {
        Snapshot snapshot = read(manager, preferred);
        byte[] json = snapshot.info.toString().getBytes(StandardCharsets.UTF_8);
        if (json.length>24576) throw new IllegalStateException("Metadata too large");
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC); output.writeInt(json.length); output.write(json);
            boolean unchanged = snapshot.revision.equals(known);
            output.writeInt(unchanged ? -1 : snapshot.art.length);
            if (!unchanged) output.write(snapshot.art);
            output.flush(); return bytes.toByteArray();
        }
    }

    private static final class SessionEntry {
        final MediaController controller;
        final MediaSession.Token token;
        final String id, packageName;
        final MediaMetadata metadata;
        final PlaybackState playback;
        SessionEntry(MediaController controller, MediaSession.Token token, String id,
                     String packageName, MediaMetadata metadata, PlaybackState playback) {
            this.controller = controller;
            this.token = token;
            this.id = id;
            this.packageName = packageName;
            this.metadata = metadata;
            this.playback = playback;
        }
    }

    private static List<SessionEntry> sessions(MediaSessionManager manager) {
        List<SessionEntry> live = new ArrayList<>();
        java.util.HashSet<MediaSession.Token> tokens = new java.util.HashSet<>();
        List<MediaController> raw = manager.getActiveSessions(null);
        if (raw != null) {
            for (MediaController controller : raw) {
                if (live.size() >= 16) break;
                if (controller == null) continue;
                try {
                    String pkg = controller.getPackageName();
                    if (LAUNCHER.equals(pkg) || !MediaSources.validPackage(pkg)) continue;
                    MediaSession.Token token = controller.getSessionToken();
                    if (token == null || tokens.contains(token)) continue;
                    PlaybackState state = controller.getPlaybackState();
                    MediaMetadata meta = controller.getMetadata();
                    if (state == null && meta == null) continue;
                    if (state != null && state.getState() == PlaybackState.STATE_NONE && meta == null) continue;
                    tokens.add(token);
                    String id = ids.get(token);
                    if (id == null) {
                        id = UUID.randomUUID().toString().replace("-", "");
                        ids.put(token, id);
                    }
                    live.add(new SessionEntry(controller, token, id, pkg, meta, state));
                } catch (Exception ignored) {}
            }
        }
        ids.keySet().retainAll(tokens);
        return live;
    }

    private static synchronized boolean control(MediaSessionManager manager,String id,int key) {
        if (!MediaSources.validId(id)) return false;
        for (SessionEntry entry : sessions(manager)) {
            if (!id.equals(entry.id)) continue;
            try {
                PlaybackState state = entry.playback;
                if (state == null) return false;
                int st = sanitizeState(state);
                boolean playing = st == PlaybackState.STATE_PLAYING;
                long effective = MediaSources.effectiveActions(state.getActions() >= 0L ? state.getActions() : 0L, st);
                if (!MediaSources.supports(effective, key, playing)) return false;
                MediaController.TransportControls controls = entry.controller.getTransportControls();
                if (controls == null) return false;
                if (key == 87) controls.skipToNext();
                else if (key == 88) controls.skipToPrevious();
                else if (key == 127) {
                    if (!playing) return false;
                    controls.pause();
                } else if (key == 89 || key == 90) {
                    MediaMetadata meta = entry.metadata;
                    long duration = meta == null ? 0L : Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION));
                    long target = MediaSources.seekTarget(state.getPosition(), state.getLastPositionUpdateTime(),
                        state.getPlaybackSpeed(), state.getState(), duration, android.os.SystemClock.elapsedRealtime(), key);
                    if (target < 0L) return false;
                    controls.seekTo(target);
                }
                else if (playing) controls.pause(); else controls.play();
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }

    private static int sanitizeState(PlaybackState state) {
        if (state == null) return PlaybackState.STATE_NONE;
        int raw = state.getState();
        return (raw >= 0 && raw <= 11) ? raw : PlaybackState.STATE_NONE;
    }

    private static Snapshot read(MediaSessionManager manager,String preferred) throws Exception {
        List<SessionEntry> entries = sessions(manager);
        String[] references = new String[entries.size()];
        int[] states = new int[entries.size()];
        boolean[] hasTitles = new boolean[entries.size()];
        JSONArray choices = new JSONArray();
        for (int i = 0; i < entries.size(); i++) {
            SessionEntry entry = entries.get(i);
            references[i] = entry.id;
            states[i] = sanitizeState(entry.playback);
            MediaMetadata cm = entry.metadata;
            String ct = text(cm, MediaMetadata.METADATA_KEY_TITLE);
            if (ct.isEmpty()) ct = text(cm, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            hasTitles[i] = !ct.isEmpty();
            String label = entry.packageName;
            try { label = shell.getPackageManager().getApplicationLabel(shell.getPackageManager().getApplicationInfo(label, 0)).toString(); }
            catch (Exception ignored) {}
            label = label.substring(0, Math.min(80, label.length()));
            choices.put(new JSONObject().put("id", references[i]).put("package", entry.packageName)
                .put("label", label).put("state", states[i]));
        }
        int index = MediaSources.choose(references, states, hasTitles, preferred);
        SessionEntry selected = index < 0 ? null : entries.get(index);
        String sessionId = index < 0 ? "" : references[index];
        String source = selected == null ? "" : selected.packageName;
        MediaMetadata metadata = selected == null ? null : selected.metadata;
        String title = text(metadata, MediaMetadata.METADATA_KEY_TITLE);
        if (title.isEmpty()) title = text(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        String displaySubtitle = text(metadata, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        String liveLyric = MediaSources.extractLiveLyric(displaySubtitle);
        String artist = text(metadata, MediaMetadata.METADATA_KEY_ARTIST);
        if (artist.isEmpty()) artist = text(metadata, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (artist.isEmpty() && liveLyric.isEmpty()) artist = displaySubtitle;
        if (artist.isEmpty()) artist = text(metadata, MediaMetadata.METADATA_KEY_AUTHOR);
        Bitmap art = null;
        if (metadata != null) {
            for (String key : new String[]{MediaMetadata.METADATA_KEY_ALBUM_ART,
                    MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
                try {
                    Bitmap candidate = metadata.getBitmap(key);
                    if (candidate != null && !candidate.isRecycled() && candidate.getWidth() > 0 && candidate.getHeight() > 0) {
                        art = candidate; break;
                    }
                } catch (RuntimeException ignored) {}
            }
            if (art == null) {
                try {
                    android.media.MediaDescription desc = metadata.getDescription();
                    Bitmap icon = desc == null ? null : desc.getIconBitmap();
                    if (icon != null && !icon.isRecycled() && icon.getWidth() > 0 && icon.getHeight() > 0) art = icon;
                } catch (RuntimeException ignored) {}
            }
        }
        String artUri = art == null ? extractArtUri(metadata) : "";
        byte[] readyUriArt = null;
        if (art == null && !artUri.isEmpty()) {
            readyUriArt = lookupOrScheduleUriArt(artUri);
        }
        String mediaId = text(metadata, MediaMetadata.METADATA_KEY_MEDIA_ID);
        String mediaUri = text(metadata, MediaMetadata.METADATA_KEY_MEDIA_URI);
        String youtubeId = YouTubeTrack.extract(source, mediaId, mediaUri);
        StringBuilder identity = new StringBuilder(sessionId).append('\n').append(youtubeId).append('\n').append(title).append('\n').append(artist).append('\n')
            .append(mediaId);
        if (art != null && !art.isRecycled()) {
            int withoutArt = identity.length();
            try {
                int aw = art.getWidth(), ah = art.getHeight();
                if (aw > 0 && ah > 0) {
                    identity.append(':').append(aw).append('x').append(ah);
                    for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++)
                        identity.append(':').append(art.getPixel((2*x+1)*aw/16, (2*y+1)*ah/16));
                } else {
                    art = null;
                }
            } catch (RuntimeException unreadableArt) {
                identity.setLength(withoutArt);
                art = null;
            }
        } else if (readyUriArt != null && readyUriArt.length > 0) {
            identity.append(":uri:").append(artUri);
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        String revision = hex.toString();
        if (!revision.equals(cachedRevision)) {
            byte[] encoded = new byte[0];
            if (art != null && !art.isRecycled()) {
                encoded = encodeArtwork(art);
            } else if (readyUriArt != null && readyUriArt.length > 0) {
                encoded = readyUriArt;
            }
            cachedArt = encoded; cachedRevision = revision;
        }
        String spId = "";
        if (SPOTIFY.equals(source)) {
            spId = spotifyId(mediaId);
            if (spId.isEmpty()) spId = spotifyId(mediaUri);
        }
        JSONObject info = new JSONObject().put("version", 2).put("source", source)
            .put("sessionId", sessionId).put("sources", choices)
            .put("revision", revision).put("title", title).put("artist", artist)
            .put("album", text(metadata, MediaMetadata.METADATA_KEY_ALBUM))
            .put("youtubeId", youtubeId)
            .put("spotifyId", spId);
        if (!liveLyric.isEmpty()) info.put("liveLyric", liveLyric);
        PlaybackState playback = selected == null ? null : selected.playback;
        if (playback != null) {
            long duration = metadata == null ? 0L : Math.max(0L, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION));
            long position = playback.getPosition() >= -1L ? playback.getPosition() : -1L;
            long updated = playback.getLastPositionUpdateTime() >= 0L ? playback.getLastPositionUpdateTime() : 0L;
            float rawSpeed = playback.getPlaybackSpeed();
            float speed = (Float.isNaN(rawSpeed) || Float.isInfinite(rawSpeed)) ? 1.0f
                : Math.max(-16f, Math.min(16f, rawSpeed));
            int st = sanitizeState(playback);
            long rawActions = playback.getActions() >= 0L ? playback.getActions() : 0L;
            long actions = MediaSources.effectiveActions(rawActions, st);
            info.put("playback", new JSONObject().put("duration", duration)
                .put("position", position).put("updated", updated)
                .put("speed", speed).put("state", st).put("actions", actions));
        }
        return new Snapshot(info, revision, cachedArt);
    }

    private static byte[] encodeArtwork(Bitmap art) {
        int width, height, maxDim;
        try {
            width = art.getWidth();
            height = art.getHeight();
            maxDim = Math.max(width, height);
            if (width < 1 || height < 1) return new byte[0];
        } catch (RuntimeException unreadable) {
            return new byte[0];
        }
        if (maxDim <= 320) {
            try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                if (art.compress(Bitmap.CompressFormat.PNG, 100, bytes) && bytes.size() <= 524288)
                    return bytes.toByteArray();
            } catch (Exception ignored) {}
        }
        float scale = Math.min(1f, 1024f / maxDim);
        Bitmap scaled = null;
        try {
            scaled = scale < 1f ? Bitmap.createScaledBitmap(art,
                Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), true) : art;
            if (!scaled.hasAlpha()) {
                for (int quality : new int[]{92, 82}) {
                    try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= 458752)
                            return bytes.toByteArray();
                    } catch (Exception ignored) {}
                }
            } else {
                try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    if (scaled.compress(Bitmap.CompressFormat.PNG, 100, bytes) && bytes.size() <= 458752)
                        return bytes.toByteArray();
                } catch (Exception ignored) {}
                Bitmap opaque = Bitmap.createBitmap(scaled.getWidth(), scaled.getHeight(), Bitmap.Config.ARGB_8888);
                try {
                    android.graphics.Canvas canvas = new android.graphics.Canvas(opaque);
                    canvas.drawColor(0xff0b0b0f);
                    canvas.drawBitmap(scaled, 0f, 0f, null);
                    try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        if (opaque.compress(Bitmap.CompressFormat.JPEG, 90, bytes) && bytes.size() <= 458752)
                            return bytes.toByteArray();
                    }
                } catch (Exception ignored) {
                } finally { opaque.recycle(); }
            }
        } catch (RuntimeException | OutOfMemoryError ignored) {
        } finally { if (scaled != null && scaled != art) scaled.recycle(); }
        float fallbackScale = Math.min(1f, 320f / maxDim);
        Bitmap fallback = null;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            fallback = fallbackScale < 1f ? Bitmap.createScaledBitmap(art,
                Math.max(1, Math.round(width * fallbackScale)), Math.max(1, Math.round(height * fallbackScale)), true) : art;
            if (fallback.compress(Bitmap.CompressFormat.PNG, 100, bytes) && bytes.size() <= 524288)
                return bytes.toByteArray();
        } catch (Exception | OutOfMemoryError ignored) {
        } finally { if (fallback != null && fallback != art) fallback.recycle(); }
        return new byte[0];
    }

    public static String extractArtUri(MediaMetadata metadata) {
        if (metadata == null) return "";
        for (String key : new String[]{
                MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI}) {
            CharSequence cs = metadata.getText(key);
            String raw = cs == null ? "" : cs.toString().trim();
            if (MediaSources.isSafeArtUri(raw)) return raw;
        }
        try {
            android.media.MediaDescription desc = metadata.getDescription();
            Uri iconUri = desc == null ? null : desc.getIconUri();
            String raw = iconUri == null ? "" : iconUri.toString().trim();
            if (MediaSources.isSafeArtUri(raw)) return raw;
        } catch (RuntimeException ignored) {}
        return "";
    }

    private static byte[] lookupOrScheduleUriArt(final String uri) {
        synchronized (URI_ART_CACHE) {
            byte[] hit = URI_ART_CACHE.get(uri);
            if (hit != null) return hit;
            if (!URI_ART_INFLIGHT.add(uri)) return null;
        }
        URI_FETCHER.execute(() -> {
            byte[] encoded = new byte[0];
            try {
                Bitmap decoded = loadUriBitmap(uri);
                if (decoded != null) {
                    try {
                        encoded = encodeArtwork(decoded);
                    } finally {
                        if (!decoded.isRecycled()) decoded.recycle();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                synchronized (URI_ART_CACHE) {
                    URI_ART_CACHE.put(uri, encoded);
                    URI_ART_INFLIGHT.remove(uri);
                }
            }
        });
        return null;
    }

    private static Bitmap loadUriBitmap(String uri) throws Exception {
        byte[] rawBytes;
        if (uri.startsWith("content://")) {
            Context ctx = shell;
            if (ctx == null) return null;
            try (InputStream in = ctx.getContentResolver().openInputStream(Uri.parse(uri))) {
                if (in == null) return null;
                rawBytes = readBounded(in, MAX_URI_ART_BYTES);
            }
        } else if (uri.startsWith("https://")) {
            rawBytes = fetchHttpsBounded(uri, MAX_URI_ART_BYTES);
        } else {
            return null;
        }
        if (rawBytes == null || rawBytes.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
        if (bounds.outWidth < 1 || bounds.outHeight < 1) return null;
        int sample = 1;
        while ((bounds.outWidth / (sample * 2)) >= 1024 && (bounds.outHeight / (sample * 2)) >= 1024) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, opts);
    }

    private static byte[] fetchHttpsBounded(String startUri, int maxBytes) throws Exception {
        String current = startUri;
        for (int hop = 0; hop < 3; hop++) {
            if (!MediaSources.isSafeArtUri(current) || !current.startsWith("https://")) return null;
            URL url = new URL(current);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || !MediaSources.isSafeRemoteHost(url.getHost())) {
                return null;
            }
            for (InetAddress addr : InetAddress.getAllByName(url.getHost())) {
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
                    return null;
                }
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "LiquidLauncher/3.3");
            try {
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) return null;
                    current = new URL(url, loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream()) {
                    return readBounded(in, maxBytes);
                }
            } finally {
                conn.disconnect();
            }
        }
        return null;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String spotifyId(String mediaId) {
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("^(?:spotify:track:|https://open\\.spotify\\.com/track/)([A-Za-z0-9]{22})(?:\\?[^\\s#]*)?$").matcher(mediaId);
        return match.matches() ? match.group(1) : "";
    }
    private static String text(MediaMetadata metadata, String key) {
        if (metadata == null) return "";
        CharSequence value = metadata.getText(key);
        return value == null ? "" : value.subSequence(0, Math.min(512, value.length())).toString();
    }
    private static final class Snapshot {
        final JSONObject info; final String revision; final byte[] art;
        Snapshot(JSONObject info, String revision, byte[] art) { this.info=info; this.revision=revision; this.art=art; }
    }
}
