package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.180 (Unified Single-Style Original-Only Lyrics):
 * 1) Single-style policy flags on RubyLyricsView: UNIFIED_ORIGINAL_ONLY == true and
 *    UNIFIED_WHOLE_LINE_STYLE == true (no word-sweep divergence, no romaji pill / translation tiers).
 * 2) Lyrics.nextLineDelay(...) skips 50ms mid-word wakeups so word-timed TTML tracks sleep cleanly
 *    between line transitions like line-synced LRC tracks.
 * 3) MiniPlayer.selectEffectiveLyrics(...) holds off AppLiveLyrics (1-line BitChord push) while
 *    network lyrics are still "loading", preventing mid-song style switching, while still falling back
 *    to AppLiveLyrics or Plain lyrics once network lookup completes without synced lyrics.
 * 4) Source invariants verifying MiniPlayer never passes word coverage or runs 60fps word-sweep loop.
 */
public final class Fix180HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix180HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Unified single-style display constants on RubyLyricsView
        check(RubyLyricsView.UNIFIED_ORIGINAL_ONLY,
            "RubyLyricsView.UNIFIED_ORIGINAL_ONLY must be enabled (original main text only)");
        check(RubyLyricsView.UNIFIED_WHOLE_LINE_STYLE,
            "RubyLyricsView.UNIFIED_WHOLE_LINE_STYLE must be enabled (no word-sweep divergence)");

        // 2. Lyrics.nextLineDelay ignores word-level 50ms wakeups and targets next line boundary / 1s clock
        String wordTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml'><body dur='10.0'><div>"
            + "<p begin='1.0' end='5.0'><span begin='1.0' end='2.0'>Hello</span> <span begin='2.5' end='4.5'>world</span></p>"
            + "<p begin='5.0' end='8.0'>Second line</p>"
            + "</div></body></tt>";
        Lyrics timed = ProviderLyrics.ttml(wordTtml, 10000L, true);
        check(timed.refreshDelay(0, 1500L) == 50L, "legacy refreshDelay wakes every 50ms mid-word");
        check(timed.nextLineDelay(0, 1500L) == 1000L,
            "nextLineDelay stays at 1000ms clock tick mid-line instead of 50ms word wakeup: "
            + timed.nextLineDelay(0, 1500L));
        check(timed.nextLineDelay(0, 4650L) == 350L,
            "nextLineDelay wakes accurately at exact next-line boundary (5000 - 4650 = 350ms)");
        check(timed.nextLineDelay(1, 6000L) == 1000L,
            "nextLineDelay on final line stays at 1000ms clock tick");

        // 3. MiniPlayer.selectEffectiveLyrics suppresses premature BitChord 1-line flash during "loading"
        Lyrics netSynced = Lyrics.parse("[00:01.00]Line one\n[00:05.00]Line two");
        Lyrics netPlain = Lyrics.plain("Plain line one\nPlain line two");
        Lyrics appLive = Lyrics.parse("[00:01.00]Live single line");

        check(MiniPlayer.selectEffectiveLyrics(netSynced, "ready", appLive) == netSynced,
            "network synced lyrics always win over appLive");
        check(MiniPlayer.selectEffectiveLyrics(null, "loading", appLive) == null,
            "appLive 1-line push is held back while network lookup is still loading");
        check(MiniPlayer.selectEffectiveLyrics(netPlain, "loading", appLive) == null,
            "even with plain preview during loading, wait for network synced completion");
        check(MiniPlayer.selectEffectiveLyrics(null, "missing", appLive) == appLive,
            "once network lookup finishes missing, fall back cleanly to appLive");
        check(MiniPlayer.selectEffectiveLyrics(netPlain, "ready", appLive) == netPlain,
            "full Plain lyrics win over rolling AppLiveLyrics once lookup completes (fix.182)");
        check(MiniPlayer.selectEffectiveLyrics(netPlain, "ready", null) == netPlain,
            "if network only found unsynced plain and no appLive, return plain lyrics");
        check(MiniPlayer.selectEffectiveLyrics(null, "waiting", null) == null,
            "empty waiting state returns null");

        // 4. Source invariants
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        if (requireFiles || Files.isRegularFile(miniSrc)) {
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            check(!mp.contains("isActivelySweeping("),
                "MiniPlayer no longer spins 60fps word-sweep loop in unified whole-line mode");
            check(mp.contains("nextLineDelay("),
                "MiniPlayer schedules line transitions with Lyrics.nextLineDelay");
        }

        System.out.println("FIX180_HOST_TEST_OK passed=" + passed);
    }
}
