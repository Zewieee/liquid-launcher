package local.launcherfix;

public final class RomajiCheck {
    static int checks;
    static void check(boolean condition, String name) { checks++; if (!condition) throw new AssertionError(name); }
    public static void main(String[] args) {
        long start = System.nanoTime();
        check(JapaneseRomaji.kana("きゃく").equals("kyaku"), "digraph");
        check(JapaneseRomaji.kana("がっこう").equals("gakkou"), "small tsu");
        check(JapaneseRomaji.kana("マッチャ").equals("matcha"), "ch gemination");
        check(JapaneseRomaji.kana("コーヒー").equals("koohii"), "long vowel");
        check(JapaneseRomaji.kana("しんよう").equals("shin'you"), "syllabic n");
        check(JapaneseRomaji.kana("ファイト").equals("faito"), "loanword");
        check(JapaneseRomaji.kana("ｶﾞｯｺｳ").equals("gakkou"), "half width");
        check(JapaneseRomaji.kana("じゃじゅじょ").equals("jajujo"), "voiced digraph");
        check(JapaneseRomaji.kana("ミュージック").equals("myuujikku"), "mixed loanword");
        check(JapaneseRomaji.kana("ティッシュ").equals("tisshu"), "small tsu sh");
        check(JapaneseRomaji.kana("ABC 123").equals("ABC 123"), "Latin retained");
        LyricMatch match = new LyricMatch();
        check("aidoru".equals(match.reading("アイドル")), "pure kana reading without dictionary");
        check("アイドル".equals(match.dedupeBilingualTitle("アイドル - Aidoru")), "kana bilingual dedup");
        System.out.println("ROMAJI_CHECK_OK cases=" + checks + " elapsed_ms=" + (System.nanoTime() - start) / 1000000);
    }
}
