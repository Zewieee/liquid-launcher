package local.launcherfix;

/**
 * Pure-JVM host test suite for fix.158:
 * - Verifies MusicSleepState and MusicSleepTimer are completely removed
 * - Verifies 3-style MusicStageEngine (Glass / Vinyl / Drift) stays intact
 */
public final class Fix158HostTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("Fix158HostTest failed: " + msg);
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, Fix158HostTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException expected) {
            return false;
        }
    }

    public static void main(String[] args) {
        // 1. Sleep timer classes completely removed
        check(!classExists("local.launcherfix.MusicSleepState"),
            "MusicSleepState class must be removed");
        check(!classExists("local.launcherfix.MusicSleepTimer"),
            "MusicSleepTimer class must be removed");

        // 2. Stage visual engine stays cleanly at 3 styles
        check(MusicStageEngine.STYLE_COUNT == 3, "3 stage styles kept");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_GLASS) == MusicStageEngine.STYLE_VINYL, "GLASS -> VINYL");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_VINYL) == MusicStageEngine.STYLE_STARFIELD, "VINYL -> STARFIELD");
        check(MusicStageEngine.nextStyle(MusicStageEngine.STYLE_STARFIELD) == MusicStageEngine.STYLE_GLASS, "STARFIELD -> GLASS");

        System.out.println("FIX158_HOST_TEST_OK cases=" + checks);
    }
}
