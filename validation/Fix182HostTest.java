package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.182 (Eliminating 2-line lyric regressions):
 * (a) Multi-line past history rendering in AppLiveLyrics mode (focal line drops to lower-middle,
 *     drawing up to 5 receding past lines above instead of capping at 1).
 * (b) Full Plain lyrics take precedence over 1-line AppLiveLyrics fallback; bilingual "JP - English"
 *     fallback extraction & strict artist+duration-bounded title matching (never stripping version tags).
 * (c) Lighter optical DoF tier-2 blur (2.1dp x 1 pass) and gentler editorialSlotAlpha falloff so
 *     upcoming lines +2..+4 stay readable on light/pastel/lavender covers.
 */
public final class Fix182HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix182HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // (a) Multi-line AppLiveLyrics helper constants & focal positioning
        check(RubyLyricsView.MAX_LIVE_HISTORY_PAST >= 4,
            "live history mode displays at least 4 past lines: " + RubyLyricsView.MAX_LIVE_HISTORY_PAST);
        float normalFocal = RubyLyricsView.computeStageFocalY(916, 2.0f, false, 5);
        float liveFocal = RubyLyricsView.computeStageFocalY(916, 2.0f, true, 5);
        check(normalFocal == Math.max(46f * 2.0f, 916 * 0.275f),
            "normal synced focalY unchanged: " + normalFocal);
        check(liveFocal > 916 * 0.50f && liveFocal < 916 * 0.72f,
            "live history focalY drops lower to make room for stacked past lines: " + liveFocal);

        // (b1) Full Plain lyrics win over 1-2 line AppLiveLyrics after lookup completes
        Lyrics netSynced = Lyrics.parse("[00:01.00]One\n[00:05.00]Two");
        Lyrics netPlain = Lyrics.plain("Line 1\nLine 2\nLine 3\nLine 4");
        Lyrics appLive = Lyrics.parse("[00:01.00]Live line 1\n[00:02.00]Live line 2");
        check(MiniPlayer.selectEffectiveLyrics(netSynced, "ready", appLive) == netSynced,
            "network synced always wins");
        check(MiniPlayer.selectEffectiveLyrics(netPlain, "loading", appLive) == null,
            "during loading still hold back both plain and appLive");
        check(MiniPlayer.selectEffectiveLyrics(netPlain, "ready", appLive) == netPlain,
            "full Plain lyrics win over rolling 1-2 line AppLiveLyrics");
        check(MiniPlayer.selectEffectiveLyrics(null, "missing", appLive) == appLive,
            "AppLiveLyrics still serves fallback when network finds nothing");

        // (b2) Bilingual "JP - English" fallback extraction & safe matching
        check("ダンスホールノベル".equals(LyricMatch.bilingualHalfFallback("ダンスホールノベル - dancehall novel", "Seren Azuma")),
            "extracts JP half from 'JP - English' title: "
            + LyricMatch.bilingualHalfFallback("ダンスホールノベル - dancehall novel", "Seren Azuma"));
        check("夜に駆ける".equals(LyricMatch.bilingualHalfFallback("夜に駆ける / Racing into the Night", "YOASOBI")),
            "extracts JP half from slash-separated bilingual title");
        check("".equals(LyricMatch.bilingualHalfFallback("ダンスホールノベル - TV Size", "Seren Azuma")),
            "never strips version words like TV Size");
        check("".equals(LyricMatch.bilingualHalfFallback("Song - Live", "Artist")),
            "never strips version words like Live");
        check("".equals(LyricMatch.bilingualHalfFallback("Pure English - Subtitle", "Artist")),
            "ignores non-CJK Latin-Latin titles");
        check("".equals(LyricMatch.bilingualHalfFallback("ダンスホールノベル - Seren Azuma", "Seren Azuma")),
            "ignores Artist suffix handled by searchTitle");

        LyricMatch match = new LyricMatch();
        check(match.record("ダンスホールノベル - dancehall novel", "Seren Azuma", 214_000L,
                "ダンスホールノベル", "Seren Azuma", 214.0),
            "matches JP-only record for 'JP - English' title with matching artist + duration");
        check(!match.record("ダンスホールノベル - dancehall novel", "Seren Azuma", 214_000L,
                "ダンスホールノベル", "Other Artist", 214.0),
            "rejects mismatched artist even if JP half matches");
        check(!match.record("ダンスホールノベル - dancehall novel", "Seren Azuma", 214_000L,
                "ダンスホールノベル", "Seren Azuma", 120.0),
            "rejects mismatched duration even if JP half matches");
        check(!match.record("ダンスホールノベル - TV Size", "Seren Azuma", 90_000L,
                "ダンスホールノベル", "Seren Azuma", 90.0),
            "rejects dropping version tag TV Size");

        // (c) Readable DoF alpha ramp & single-pass tier-2 blur
        check(RubyLyricsView.editorialSlotAlpha(1) >= 0xb0,
            "slot +1 stays crisp enough on mid-tone backdrops: " + RubyLyricsView.editorialSlotAlpha(1));
        check(RubyLyricsView.editorialSlotAlpha(2) >= 0x70,
            "slot +2 stays legible instead of dissolving into faint smudge: " + RubyLyricsView.editorialSlotAlpha(2));
        check(RubyLyricsView.editorialSlotAlpha(3) >= 0x40,
            "slot +3 stays legible: " + RubyLyricsView.editorialSlotAlpha(3));
        check(RubyLyricsView.editorialSlotAlpha(-2) >= 0x48,
            "live history past line -2 stays legible: " + RubyLyricsView.editorialSlotAlpha(-2));
        check(RubyLyricsView.dofBlurPasses(2) == 1,
            "tier-2 DoF drops from 2 passes to 1 lighter, crisper pass: " + RubyLyricsView.dofBlurPasses(2));
        check(RubyLyricsView.dofBlurRadiusPx(2, 2.0f) >= 4 && RubyLyricsView.dofBlurRadiusPx(2, 2.0f) <= 5,
            "tier-2 DoF radius tuned around 2.1dp (4px at 2.0x): " + RubyLyricsView.dofBlurRadiusPx(2, 2.0f));

        // 4. Source invariants
        Path liveSrc = Paths.get("src", "local", "launcherfix", "LiveLyrics.java");
        if (requireFiles || Files.isRegularFile(liveSrc)) {
            String ll = new String(Files.readAllBytes(liveSrc), StandardCharsets.UTF_8);
            check(ll.contains("LyricMatch.bilingualHalfFallback("),
                "LiveLyrics invokes bilingualHalfFallback in fallback tasks");
        }

        System.out.println("FIX182_HOST_TEST_OK passed=" + passed);
    }
}
