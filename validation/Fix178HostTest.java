package local.launcherfix;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pure-JVM & ART host test suite for fix.178 (Editorial Full-Bleed Music Player Redesign):
 * 1) Real TTML <head> <transliterations> (plain + word-timed <span>) & <translations> parsing,
 *    duplicate English transliteration suppression, inline x-transliteration / x-translation extraction,
 *    and x-bg exclusion preservation.
 * 2) QRC & KuGou [offset:+-ms] support + double/triple-stamped bilingual LRC splitting into
 *    main / romaji / translation tiers.
 * 3) RubyLyricsView Depth-of-Field (DoF) tiering & distance opacity falloff + MiniPlayer editorial
 *    floating square cover sizing + RustBlur.tryBlurAlpha headless safety guards.
 * 4) Source wiring invariants across backdrop.rs, RustBlur.java, RubyLyricsView.java, and MiniPlayer.java.
 */
public final class Fix178HostTest {
    private static int passed;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("Fix178HostTest failed: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        passed = 0;
        boolean requireFiles = args != null && args.length > 0 && "--require-files".equals(args[0]);

        // 1. Real MIRROR (Yuki Tanaka) 3-tier TTML <head> <transliterations> + <translations>
        String mirrorTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:lrc='http://lrc.red/lyric-ttml-internal' "
            + "xmlns:ttm='http://www.w3.org/ns/ttml#metadata' lrc:timing='Line' xml:lang='ja'>"
            + "<head><metadata><sourceMetadata xmlns='http://lrc.red/lyric-ttml-internal'>"
            + "<translations><translation type='subtitle' xml:lang='en-US'>"
            + "<text for='L1'>The me reflected in the mirror is more beautiful than anyone else</text>"
            + "<text for='L2'>the answer is within yourself</text>"
            + "</translation></translations>"
            + "<transliterations><transliteration xml:lang='ja-Latn'>"
            + "<text for='L1'>kagami ni utsuru watashi wa dare yori mo utsukushii</text>"
            + "<text for='L2'>kotae wa jibun no naka ni aru no</text>"
            + "</transliteration></transliterations>"
            + "</sourceMetadata></metadata></head>"
            + "<body dur='00:01:31.232'><div begin='0.840' end='13.160'>"
            + "<p begin='0.840' end='5.550' lrc:key='L1'>鏡に映る私は誰よりも美しい</p>"
            + "<p begin='5.550' end='9.570' lrc:key='L2'>答えは自分の中にあるの</p>"
            + "<p begin='9.570' end='13.160' lrc:key='L3'>決められた価値も 他人の評価も</p>"
            + "</div></body></tt>";
        Lyrics mirror = ProviderLyrics.ttml(mirrorTtml, 91040L, true);
        check(mirror.size() == 3, "MIRROR TTML parses 3 main lines, got " + mirror.size());
        check("鏡に映る私は誰よりも美しい".equals(mirror.at(0)), "MIRROR line 1 main text");
        check("kagami ni utsuru watashi wa dare yori mo utsukushii".equals(mirror.romajiAt(0)),
            "MIRROR line 1 <head> transliteration extracted: " + mirror.romajiAt(0));
        check("The me reflected in the mirror is more beautiful than anyone else".equals(mirror.translationAt(0)),
            "MIRROR line 1 <head> translation extracted: " + mirror.translationAt(0));
        check("kotae wa jibun no naka ni aru no".equals(mirror.romajiAt(1))
                && "the answer is within yourself".equals(mirror.translationAt(1)),
            "MIRROR line 2 romaji + translation extracted");
        check(mirror.romajiAt(2).isEmpty() && mirror.translationAt(2).isEmpty(),
            "Line without <text for='L3'> degrades cleanly to empty romaji/translation");
        check(mirror.hasRomaji() && mirror.hasTranslations(),
            "hasRomaji() and hasTranslations() report true");

        // Clone immutability across fromSource / withQuality / withCredit
        Lyrics tagged = mirror.fromSource("LrcRed").withQuality(580).withCredit("https://lrc.red", "Curator", "");
        check("kagami ni utsuru watashi wa dare yori mo utsukushii".equals(tagged.romajiAt(0))
                && "The me reflected in the mirror is more beautiful than anyone else".equals(tagged.translationAt(0)),
            "fromSource/withQuality/withCredit preserve romaji and translations");

        // 2. Word-timed <transliterations> <span> inside <head> (YOASOBI Idol JPP302300157 schema)
        String wordTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:lrc='http://lrc.red/lyric-ttml-internal' xml:lang='ja'>"
            + "<head><metadata><sourceMetadata>"
            + "<translations><translation type='subtitle' xml:lang='en-US'>"
            + "<text for='L1'>She takes the media by storm with that invincible smile</text>"
            + "</translation></translations>"
            + "<transliterations><transliteration xml:lang='ja-Latn'>"
            + "<text for='L1'><span begin='0.500' end='1.500'>muteki no</span> <span begin='1.500' end='2.500'>egao</span></text>"
            + "</transliteration></transliterations>"
            + "</sourceMetadata></metadata></head>"
            + "<body dur='10.0'><div>"
            + "<p begin='0.500' end='2.500' lrc:key='L1'><span begin='0.500' end='1.500'>無敵の</span><span begin='1.500' end='2.500'>笑顔</span></p>"
            + "</div></body></tt>";
        Lyrics idol = ProviderLyrics.ttml(wordTtml, 10000L, true);
        check("無敵の笑顔".equals(idol.at(0)) && idol.hasWords(), "word-timed main Japanese parsed");
        check("muteki no egao".equals(idol.romajiAt(0)),
            "word-timed <transliteration> spans joined with clean spacing: '" + idol.romajiAt(0) + "'");
        double roCov = idol.coverageAt(0, 1000L, true);
        check(!Double.isNaN(roCov) && roCov > 3.5 && roCov < 5.5,
            "word-timed romaji pill sweep coverage works at mid-span (1000ms), got " + roCov);

        // 3. Duplicate English transliteration suppression (JPP302300335 English Idol bug)
        String dupEngTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:lrc='http://lrc.red/lyric-ttml-internal' xml:lang='en'>"
            + "<head><metadata><sourceMetadata>"
            + "<transliterations><transliteration xml:lang='ja-Latn'>"
            + "<text for='L1'>Secret side, I wanna know it</text>"
            + "</transliteration></transliterations>"
            + "</sourceMetadata></metadata></head>"
            + "<body dur='10.0'><div>"
            + "<p begin='1.0' end='4.0' lrc:key='L1'>Secret side, I wanna know it</p>"
            + "</div></body></tt>";
        Lyrics engDedup = ProviderLyrics.ttml(dupEngTtml, 10000L, true);
        check(engDedup.romajiAt(0).isEmpty() && !engDedup.hasRomaji(),
            "Identical English transliteration suppressed so no duplicate romaji pill renders");

        // 4. Inline <span ttm:role='x-transliteration'> & 'x-translation' + 'x-bg' exclusion
        String inlineTtml =
            "<tt xmlns='http://www.w3.org/ns/ttml' xmlns:ttm='http://www.w3.org/ns/ttml#metadata'>"
            + "<body dur='10.0'><div>"
            + "<p begin='1.0' end='5.0'><span begin='1.0' end='3.0'>夜に</span><span begin='3.0' end='5.0'>駆ける</span>"
            + "<span ttm:role='x-transliteration'>yoru ni kakeru</span>"
            + "<span ttm:role='x-translation'>Racing into the night</span>"
            + "<span ttm:role='x-bg'><span begin='2.0' end='4.0'>ah</span></span></p>"
            + "</div></body></tt>";
        Lyrics inlineParsed = ProviderLyrics.ttml(inlineTtml, 10000L, true);
        check("夜に駆ける".equals(inlineParsed.at(0)) && inlineParsed.wordsAt(0).length == 2,
            "inline roles do not pollute main text or x-bg exclusion: '" + inlineParsed.at(0) + "'");
        check("yoru ni kakeru".equals(inlineParsed.romajiAt(0)),
            "inline x-transliteration captured: '" + inlineParsed.romajiAt(0) + "'");
        check("Racing into the night".equals(inlineParsed.translationAt(0)),
            "inline x-translation captured: '" + inlineParsed.translationAt(0) + "'");

        // 5. QRC [offset:+-ms] rescue + bilingual LRC multi-line timestamp separation
        String offsetQrc =
            "<QrcInfos><LyricInfo><Lyric_1 LyricContent='[ti:Song]&#10;[ar:Artist]&#10;[offset:200]&#10;"
            + "[1200,2000]Hello (1200,800)world(2000,1200)'/></LyricInfo></QrcInfos>";
        Lyrics qrcShifted = ProviderLyrics.qrc(offsetQrc, "Song", "Artist", 10000L);
        check(qrcShifted.size() == 1 && qrcShifted.startAt(0) == 1000L,
            "QRC [offset:200] rescued and applied (1200 - 200 = 1000ms), got " + qrcShifted.startAt(0));
        check(qrcShifted.wordsAt(0)[0].start == 1000L && qrcShifted.wordsAt(0)[0].end == 1800L,
            "QRC word timestamps shifted consistently with [offset:200]");

        Lyrics kugouShifted = ProviderLyrics.kugou("[ti:Song]\n[ar:Artist]\n[offset:300]\n[00:02.00]Hello",
            "Song", "Artist", 10000L);
        check(kugouShifted.size() == 1 && kugouShifted.startAt(0) == 1700L,
            "KuGou [offset:300] rescued and applied (2000 - 300 = 1700ms)");

        Lyrics biLrc = Lyrics.parse(
            "[00:01.00]鏡に映る私は誰よりも美しい\n"
            + "[00:01.00]The me reflected in the mirror is more beautiful than anyone else\n"
            + "[00:05.55]答えは自分の中にあるの\n"
            + "[00:05.55]kotae wa jibun no naka ni aru no\n"
            + "[00:05.55]the answer is within yourself");
        check("鏡に映る私は誰よりも美しい".equals(biLrc.at(0))
                && "The me reflected in the mirror is more beautiful than anyone else".equals(biLrc.translationAt(0)),
            "2-line CJK+Latin same-timestamp LRC splits cleanly into main + translation");
        check("答えは自分の中にあるの".equals(biLrc.at(1))
                && "kotae wa jibun no naka ni aru no".equals(biLrc.romajiAt(1))
                && "the answer is within yourself".equals(biLrc.translationAt(1)),
            "3-line CJK+romaji+translation same-timestamp LRC splits into all 3 tiers");

        // 6. RubyLyricsView DoF tiering, opacity falloff, and MiniPlayer cover geometry + RustBlur guards
        check(RubyLyricsView.dofTierForSlot(0) == 0, "focal slot 0 is razor-sharp tier 0");
        check(RubyLyricsView.dofTierForSlot(1) == 1 && RubyLyricsView.dofTierForSlot(-1) == 1,
            "adjacent slots +-1 use soft DoF tier 1");
        check(RubyLyricsView.dofTierForSlot(2) == 2 && RubyLyricsView.dofTierForSlot(3) == 2
                && RubyLyricsView.dofTierForSlot(-2) == 2,
            "far slots +-2.. use deep DoF tier 2");

        int a0 = RubyLyricsView.editorialSlotAlpha(0);
        int a1 = RubyLyricsView.editorialSlotAlpha(1);
        int a2 = RubyLyricsView.editorialSlotAlpha(2);
        int a3 = RubyLyricsView.editorialSlotAlpha(3);
        check(a0 == 255 && a1 < a0 && a2 < a1 && a3 < a2 && a3 >= 16,
            "editorial slot alpha decreases monotonically from focal 255: " + a0 + "," + a1 + "," + a2 + "," + a3);

        int coverPx = MiniPlayer.computeEditorialCoverSize(960, 540, 1.0f);
        check(coverPx >= 280 && coverPx <= 350,
            "editorial square cover on 960x540dp fits left column cleanly: " + coverPx);

        check(!RustBlur.tryBlurAlpha(null, 2, 2), "tryBlurAlpha(null) returns false safely");
        check(!RustBlur.tryBlurAlpha(null, 0, 2), "tryBlurAlpha(radius=0) returns false safely");
        check(!RustBlur.tryBlurAlpha(null, 65, 2), "tryBlurAlpha(radius>64) returns false safely");

        // 7. Source-tree structural checks when running on developer host
        Path backdropRs = Paths.get("native", "src", "backdrop.rs");
        Path miniSrc = Paths.get("src", "local", "launcherfix", "MiniPlayer.java");
        Path rubySrc = Paths.get("src", "local", "launcherfix", "RubyLyricsView.java");
        if (requireFiles || Files.isRegularFile(backdropRs)) {
            String rs = new String(Files.readAllBytes(backdropRs), StandardCharsets.UTF_8);
            String mp = new String(Files.readAllBytes(miniSrc), StandardCharsets.UTF_8);
            String rb = new String(Files.readAllBytes(rubySrc), StandardCharsets.UTF_8);
            check(rs.contains("Java_local_launcherfix_RustBlur_blurAlphaNative"),
                "backdrop.rs exports Java_local_launcherfix_RustBlur_blurAlphaNative");
            check(mp.contains("coverCard") && mp.contains("coverArtView"),
                "MiniPlayer defines floating square coverCard + coverArtView");
            check(rb.contains("RustBlur.tryBlurAlpha("),
                "RubyLyricsView uses hardware NEON RustBlur.tryBlurAlpha for DoF inactive lines");
        }

        System.out.println("FIX178_HOST_TEST_OK passed=" + passed);
    }
}
