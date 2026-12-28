package local.launcherfix;

import android.os.Looper;

/** On-device ART verification wrapper for fix.171 (zero-bridge + zero-Kuromoji build). */
public final class Fix171Check {
    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Fix171HostTest.main(new String[0]);
        SpotifyMetadata.HandoffPolicy policy = new SpotifyMetadata.HandoffPolicy();
        policy.acquire(1000L);
        policy.release(1200L);
        if (policy.tick(1500L)) throw new AssertionError("grace window expired early");
        if (!policy.tick(1200L + SpotifyMetadata.HANDOFF_GRACE_MS)) {
            throw new AssertionError("grace window did not disconnect cleanly");
        }
        System.out.println("FIX171_CHECK_OK");
    }
}
