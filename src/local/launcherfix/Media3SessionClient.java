package local.launcherfix;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.session.MediaSession;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

/**
 * Lightweight zero-dependency client for public AndroidX Media3 MediaSessionService /
 * MediaLibraryService endpoints. Performs the standard IMediaSessionService.connect handshake
 * and extracts the platform MediaSession.Token (ConnectionState.FIELD_PLATFORM_TOKEN) so the
 * launcher can observe metadata/playback and dispatch controls through Android's standard
 * MediaController without requiring MediaBrowser onGetRoot() approval or an ADB bridge.
 */
final class Media3SessionClient {
    static final String SERVICE_ACTION = "androidx.media3.session.MediaSessionService";
    static final String LIBRARY_ACTION = "androidx.media3.session.MediaLibraryService";

    static final String SERVICE_DESCRIPTOR = "androidx.media3.session.IMediaSessionService";
    static final String CONTROLLER_DESCRIPTOR = "androidx.media3.session.IMediaController";
    static final String SESSION_DESCRIPTOR = "androidx.media3.session.IMediaSession";

    // AIDL oneway transaction codes defined in androidx.media3.session (3000-offset block).
    static final int TX_SERVICE_CONNECT = IBinder.FIRST_CALL_TRANSACTION + 3000;
    static final int TX_CONTROLLER_ON_CONNECTED = IBinder.FIRST_CALL_TRANSACTION + 3000;
    static final int TX_CONTROLLER_ON_DISCONNECTED = IBinder.FIRST_CALL_TRANSACTION + 3005;
    static final int TX_SESSION_RELEASE = IBinder.FIRST_CALL_TRANSACTION + 3034;

    // Util.intToStringMaxRadix field keys in Media3 ConnectionRequest / ConnectionState.
    static final String REQ_LIBRARY_VERSION = "0";
    static final String REQ_PACKAGE_NAME = "1";
    static final String REQ_PID = "2";
    static final String REQ_CONNECTION_HINTS = "3";
    static final String REQ_CONTROLLER_INTERFACE_VERSION = "4";
    static final String REQ_MAX_COMMANDS_FOR_MEDIA_ITEM = "5";

    static final String STATE_SESSION_BINDER = "1";
    static final String STATE_PLATFORM_TOKEN = "c"; // Integer.toString(12, 36)

    // Media3 1.5.1 library version int + MediaControllerStub interface version 2.
    static final int MEDIA3_LIBRARY_VERSION = 1_005_001_300;
    static final int MEDIA3_CONTROLLER_INTERFACE_VERSION = 2;

    static final int DISCONNECT_DROPPED = 0;
    static final int DISCONNECT_NOT_RUNNING = 1;
    static final int DISCONNECT_REJECTED = 2;
    static final int DISCONNECT_MISSING_TOKEN = 3;

    interface Callback {
        void onConnected(MediaSession.Token platformToken);
        void onDisconnected(int reason);
    }

    /**
     * Omit Context.BIND_AUTO_CREATE so closed players (e.g. WebView-heavy TV music apps) are
     * never cold-started in the background just to probe whether they have a session.
     */
    static int bindFlags() {
        return 0;
    }

    private final Context context;
    private final ComponentName component;
    private final String action;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Callback callback;
    private final ControllerStub controllerStub = new ControllerStub();
    private final int expectedServiceUid;

    private ServiceConnection connection;
    private IBinder sessionBinder;
    private boolean bound;
    private boolean serviceBoundReached;
    private boolean connected;
    private boolean closed;

    static int resolveServiceUid(android.content.pm.PackageManager pm, String packageName) {
        if (pm == null || packageName == null || packageName.isEmpty()) return -1;
        try {
            int uid = pm.getPackageUid(packageName, 0);
            if (uid > 0) return uid;
        } catch (Exception ignored) {}
        try {
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            if (ai != null && ai.uid > 0) return ai.uid;
        } catch (Exception ignored) {}
        return -1;
    }

    Media3SessionClient(Context appContext, ComponentName component, String action, Callback callback) {
        this.context = appContext.getApplicationContext();
        this.component = component;
        this.action = (action == null || action.isEmpty()) ? SERVICE_ACTION : action;
        this.callback = callback;
        this.expectedServiceUid = (this.context != null && component != null)
            ? resolveServiceUid(this.context.getPackageManager(), component.getPackageName())
            : -1;
    }

    static Bundle buildConnectionRequest(String packageName, int pid) {
        Bundle req = new Bundle();
        req.putInt(REQ_LIBRARY_VERSION, MEDIA3_LIBRARY_VERSION);
        req.putString(REQ_PACKAGE_NAME, packageName == null ? "" : packageName);
        req.putInt(REQ_PID, pid);
        req.putBundle(REQ_CONNECTION_HINTS, new Bundle());
        req.putInt(REQ_CONTROLLER_INTERFACE_VERSION, MEDIA3_CONTROLLER_INTERFACE_VERSION);
        req.putInt(REQ_MAX_COMMANDS_FOR_MEDIA_ITEM, 0);
        return req;
    }

    @SuppressWarnings("deprecation")
    static MediaSession.Token extractPlatformToken(Bundle connectionState) {
        if (connectionState == null) return null;
        try {
            connectionState.setClassLoader(MediaSession.Token.class.getClassLoader());
            Object raw = connectionState.getParcelable(STATE_PLATFORM_TOKEN);
            return raw instanceof MediaSession.Token ? (MediaSession.Token) raw : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static IBinder extractSessionBinder(Bundle connectionState) {
        if (connectionState == null) return null;
        try {
            connectionState.setClassLoader(MediaSession.Token.class.getClassLoader());
            return connectionState.getBinder(STATE_SESSION_BINDER);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    boolean reachedService() {
        return serviceBoundReached;
    }

    void connect() {
        if (closed || bound) return;
        Intent intent = new Intent(action);
        intent.setComponent(component);
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                if (closed || connection != this) return;
                serviceBoundReached = true;
                if (service == null) {
                    fail(DISCONNECT_REJECTED);
                    return;
                }
                Parcel data = Parcel.obtain();
                try {
                    Bundle req = buildConnectionRequest(context.getPackageName(), Process.myPid());
                    data.writeInterfaceToken(SERVICE_DESCRIPTOR);
                    data.writeStrongBinder(controllerStub);
                    data.writeInt(1);
                    req.writeToParcel(data, 0);
                    if (!service.transact(TX_SERVICE_CONNECT, data, null, IBinder.FLAG_ONEWAY)) {
                        fail(DISCONNECT_REJECTED);
                    }
                } catch (Exception unavailable) {
                    fail(DISCONNECT_REJECTED);
                } finally {
                    data.recycle();
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                if (!closed && connection == this) {
                    fail(connected ? DISCONNECT_DROPPED : DISCONNECT_NOT_RUNNING);
                }
            }

            @Override
            public void onBindingDied(ComponentName name) {
                if (!closed && connection == this) {
                    fail(connected ? DISCONNECT_DROPPED : DISCONNECT_NOT_RUNNING);
                }
            }

            @Override
            public void onNullBinding(ComponentName name) {
                if (!closed && connection == this) {
                    serviceBoundReached = true;
                    fail(DISCONNECT_REJECTED);
                }
            }
        };
        connection = conn;
        try {
            bound = context.bindService(intent, conn, bindFlags());
            if (!bound) {
                connection = null;
                try { context.unbindService(conn); } catch (Exception ignored) {}
                fail(DISCONNECT_NOT_RUNNING);
            }
        } catch (Exception unavailable) {
            connection = null;
            bound = false;
            try { context.unbindService(conn); } catch (Exception ignored) {}
            fail(DISCONNECT_NOT_RUNNING);
        }
    }

    void disconnect() {
        if (closed) return;
        closed = true;
        releaseRemoteSession();
        unbindQuietly();
    }

    private void fail(int reason) {
        if (closed) return;
        closed = true;
        releaseRemoteSession();
        unbindQuietly();
        callback.onDisconnected(reason);
    }

    private void releaseRemoteSession() {
        IBinder session = sessionBinder;
        sessionBinder = null;
        if (session == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(SESSION_DESCRIPTOR);
            data.writeStrongBinder(controllerStub);
            data.writeInt(0);
            session.transact(TX_SESSION_RELEASE, data, null, IBinder.FLAG_ONEWAY);
        } catch (Exception ignored) {
        } finally {
            data.recycle();
        }
    }

    private void unbindQuietly() {
        ServiceConnection conn = connection;
        connection = null;
        boolean wasBound = bound;
        bound = false;
        if (wasBound && conn != null) {
            try { context.unbindService(conn); } catch (Exception ignored) {}
        }
    }

    private final class ControllerStub extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CONTROLLER_DESCRIPTOR);
                return true;
            }
            if (expectedServiceUid > 0 && Binder.getCallingUid() != expectedServiceUid) {
                return false;
            }
            if (data != null && data.dataSize() > 524_288) {
                return false;
            }
            if (code == TX_CONTROLLER_ON_CONNECTED) {
                data.enforceInterface(CONTROLLER_DESCRIPTOR);
                data.readInt(); // seq
                final Bundle state;
                try {
                    state = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                } catch (RuntimeException malformed) {
                    main.post(() -> fail(DISCONNECT_REJECTED));
                    return true;
                }
                if (state != null) {
                    state.setClassLoader(MediaSession.Token.class.getClassLoader());
                }
                final IBinder remoteSession = extractSessionBinder(state);
                final MediaSession.Token token = extractPlatformToken(state);
                main.post(() -> {
                    if (closed) {
                        if (remoteSession != null) {
                            sessionBinder = remoteSession;
                            releaseRemoteSession();
                        }
                        return;
                    }
                    sessionBinder = remoteSession;
                    if (token == null) {
                        // Older Media3 (<1.4) without platformToken: service is confirmed running & permissive.
                        fail(DISCONNECT_MISSING_TOKEN);
                        return;
                    }
                    connected = true;
                    callback.onConnected(token);
                });
                return true;
            }
            if (code == TX_CONTROLLER_ON_DISCONNECTED) {
                data.enforceInterface(CONTROLLER_DESCRIPTOR);
                data.readInt(); // seq
                main.post(() -> fail(connected ? DISCONNECT_DROPPED : DISCONNECT_REJECTED));
                return true;
            }
            // Swallow all other oneway IMediaController updates cleanly; platform MediaController handles live events.
            if (code >= IBinder.FIRST_CALL_TRANSACTION + 3000 && code <= IBinder.FIRST_CALL_TRANSACTION + 4020) {
                data.enforceInterface(CONTROLLER_DESCRIPTOR);
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }
}
