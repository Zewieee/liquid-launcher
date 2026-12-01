package local.launcherfix;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import java.util.concurrent.CopyOnWriteArrayList;

/** Only the user-started ADB helper can publish a reader; no files or notifications are exposed. */
public final class SpotifyBridgeProvider extends ContentProvider {
    private static volatile IBinder reader;
    private static final CopyOnWriteArrayList<Runnable> CONNECT_LISTENERS = new CopyOnWriteArrayList<>();
    private final Binder lifetime = new Binder();
    static IBinder reader() {
        IBinder value = reader;
        return value != null && value.isBinderAlive() ? value : null;
    }
    static boolean isConnected() {
        return reader() != null;
    }
    static void addConnectListener(Runnable listener) {
        if (listener != null) CONNECT_LISTENERS.addIfAbsent(listener);
    }
    static void removeConnectListener(Runnable listener) {
        if (listener != null) CONNECT_LISTENERS.remove(listener);
    }
    private static void notifyConnectListeners() {
        for (Runnable r : CONNECT_LISTENERS) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }
    static void notifyConnectListenersForTest() {
        notifyConnectListeners();
    }
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String argument, Bundle extras) {
        if (Binder.getCallingUid() != 2000) throw new SecurityException("Only authorized ADB shell can connect");
        if (!"connect".equals(method) || extras == null || extras.getBinder("reader") == null)
            throw new IllegalArgumentException("Missing media reader");
        reader = extras.getBinder("reader");
        LocalBridgeAutoStart.onBridgeConnected();
        notifyConnectListeners();
        Bundle result = new Bundle(); result.putBinder("owner", lifetime); return result;
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
