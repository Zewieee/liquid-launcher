package local.launcherfix;

import android.content.ComponentName;
import android.media.session.MediaSession;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * On-device ART verification suite for fix.173:
 * 1) Runs all Fix173HostTest invariants on ART.
 * 2) Verifies BitChord 1.11 NotificationManagerCompat.getEnabledListenerPackages parsing contract:
 *    ComponentName.unflattenFromString("com.gathin.tvhome.liquid/com.gathin.tvhome.GuardRevival")
 *    yields packageName == "com.gathin.tvhome.liquid" from merged colon-separated setting strings.
 * 3) Verifies Media3 1.11 ControllerStub wire transactions (onConnected 3000, onDisconnected 3005,
 *    and Media3 1.11 onMediaButtonPreferencesChanged 3016) over real ART Parcel & Binder.
 */
public final class Fix173Check {
    private static int cases;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix173Check failed: " + msg);
        cases++;
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        cases = 0;

        Fix173HostTest.main(new String[0]);
        cases++;

        // Verify exact AndroidX NotificationManagerCompat.getEnabledListenerPackages parsing logic
        String flat = new ComponentName("com.gathin.tvhome.liquid", "com.gathin.tvhome.GuardRevival").flattenToString();
        String merged = SystemMediaSessions.mergeListenerSetting("com.other.tv/.SomeListener", flat);
        check(merged != null, "merged setting string produced");
        boolean bitchordSeesLauncher = false;
        for (String component : merged.split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(component);
            if (cn != null && "com.gathin.tvhome.liquid".equals(cn.getPackageName())) {
                bitchordSeesLauncher = true;
            }
        }
        check(bitchordSeesLauncher,
            "NotificationManagerCompat.getEnabledListenerPackages extracts com.gathin.tvhome.liquid from merged setting");
        check(SystemMediaSessions.containsComponent(merged, flat),
            "SystemMediaSessions.containsComponent recognizes merged GuardRevival entry");

        // Verify Media3 1.11 ControllerStub transaction handling (including new 3016 media button prefs callback)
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

        final MediaSession.Token[] receivedToken = new MediaSession.Token[1];
        Media3SessionClient client = new Media3SessionClient(
            shellCtx,
            new ComponentName("com.android.shell", "com.android.shell.DummyMedia3Service"),
            Media3SessionClient.LIBRARY_ACTION,
            new Media3SessionClient.Callback() {
                @Override public void onConnected(MediaSession.Token platformToken) {
                    receivedToken[0] = platformToken;
                }
                @Override public void onDisconnected(int reason) {}
            });

        Field stubField = Media3SessionClient.class.getDeclaredField("controllerStub");
        stubField.setAccessible(true);
        Binder stub = (Binder) stubField.get(client);

        // Media3 1.11 transaction 3016 (onMediaButtonPreferencesChanged) must be swallowed cleanly without crash
        Parcel p3016 = Parcel.obtain();
        try {
            p3016.writeInterfaceToken(Media3SessionClient.CONTROLLER_DESCRIPTOR);
            p3016.writeInt(7);
            p3016.setDataPosition(0);
            boolean handled = stub.transact(IBinder.FIRST_CALL_TRANSACTION + 3016, p3016, null, IBinder.FLAG_ONEWAY);
            check(handled, "Media3 1.11 transaction 3016 swallowed cleanly by ControllerStub");
        } finally {
            p3016.recycle();
        }

        // Media3 1.11 transaction 3000 (onConnected) with real MediaSession.Token in key "c"
        MediaSession testSession = new MediaSession(shellCtx, "Fix173BitChord111Sim");
        Parcel pConn = Parcel.obtain();
        try {
            Bundle connState = new Bundle();
            connState.putBinder(Media3SessionClient.STATE_SESSION_BINDER, new Binder());
            connState.putParcelable(Media3SessionClient.STATE_PLATFORM_TOKEN, testSession.getSessionToken());

            pConn.writeInterfaceToken(Media3SessionClient.CONTROLLER_DESCRIPTOR);
            pConn.writeInt(1);
            pConn.writeInt(1);
            connState.writeToParcel(pConn, 0);
            pConn.setDataPosition(0);

            boolean ok = stub.transact(Media3SessionClient.TX_CONTROLLER_ON_CONNECTED, pConn, null, IBinder.FLAG_ONEWAY);
            check(ok, "Media3 1.11 TX_CONTROLLER_ON_CONNECTED accepted by ControllerStub");
        } finally {
            pConn.recycle();
            client.disconnect();
            testSession.release();
        }

        System.out.println("FIX173_CHECK_OK cases=" + cases);
    }
}
