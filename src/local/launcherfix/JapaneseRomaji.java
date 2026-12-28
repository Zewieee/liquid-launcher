package local.launcherfix;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;

/** Zero-dictionary pure Kana-to-Romaji table (~3 KB) for Japanese Kana title normalization. */
final class JapaneseRomaji {
    private static final Map<String, String> KANA = new HashMap<>();
    static {
        String letters = "ぁあぃいぅうぇえぉおかがきぎくぐけげこごさざしじすずせぜそぞただちぢっつづてでとどなにぬねのはばぱひびぴふぶぷへべぺほぼぽまみむめもゃやゅゆょよらりるれろゎわゐゑをんゔゕゖ";
        String[] values = ("a a i i u u e e o o ka ga ki gi ku gu ke ge ko go sa za shi ji su zu se ze so zo ta da chi ji tsu tsu zu te de to do na ni nu ne no ha ba pa hi bi pi fu bu pu he be pe ho bo po ma mi mu me mo ya ya yu yu yo yo ra ri ru re ro wa wa wi we o n vu ka ke").split(" ");
        if (letters.length() != values.length) throw new AssertionError("Kana table length");
        for (int i = 0; i < letters.length(); i++) KANA.put(letters.substring(i, i + 1), values[i]);
        String[] stems = {"き", "ぎ", "し", "じ", "ち", "ぢ", "に", "ひ", "び", "ぴ", "み", "り"};
        String[] latin = {"ky", "gy", "sh", "j", "ch", "j", "ny", "hy", "by", "py", "my", "ry"};
        for (int i = 0; i < stems.length; i++) {
            for (int j = 0; j < 3; j++) {
                KANA.put(stems[i] + "ゃゅょ".charAt(j), latin[i] + "auo".charAt(j));
            }
        }
        String[] extra = {"ふぁ:fa", "ふぃ:fi", "ふぇ:fe", "ふぉ:fo", "ふゅ:fyu", "ゔぁ:va", "ゔぃ:vi", "ゔぇ:ve", "ゔぉ:vo", "ゔゅ:vyu",
            "てぃ:ti", "でぃ:di", "とぅ:tu", "どぅ:du", "ちぇ:che", "しぇ:she", "じぇ:je", "いぇ:ye", "うぃ:wi", "うぇ:we", "うぉ:wo",
            "くぁ:kwa", "くぃ:kwi", "くぇ:kwe", "くぉ:kwo", "ぐぁ:gwa", "つぁ:tsa", "つぃ:tsi", "つぇ:tse", "つぉ:tso", "てゅ:tyu", "でゅ:dyu"};
        for (String pair : extra) {
            String[] parts = pair.split(":");
            KANA.put(parts[0], parts[1]);
        }
    }

    private JapaneseRomaji() {}

    static String kana(String text) {
        if (text == null || text.isEmpty()) return "";
        text = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder normalized = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            normalized.append(c >= 0x30a1 && c <= 0x30f6 ? (char) (c - 0x60) : c);
        }
        text = normalized.toString();
        StringBuilder result = new StringBuilder();
        boolean doubled = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 'っ') {
                doubled = true;
                continue;
            }
            if (c == 'ー') {
                if (result.length() > 0 && "aeiou".indexOf(result.charAt(result.length() - 1)) >= 0) {
                    result.append(result.charAt(result.length() - 1));
                }
                continue;
            }
            String word = null;
            if (i + 1 < text.length()) word = KANA.get(text.substring(i, i + 2));
            if (word != null) i++;
            else word = KANA.get(text.substring(i, i + 1));
            if (word == null) word = String.valueOf(c);
            if (doubled && word.length() > 0) {
                char first = word.charAt(0);
                if (first >= 'a' && first <= 'z' && "aeioun".indexOf(first) < 0) {
                    result.append(word.startsWith("ch") ? 't' : first);
                }
            }
            doubled = false;
            result.append(word);
            if (c == 'ん' && i + 1 < text.length() && "あいうえおやゆよ".indexOf(text.charAt(i + 1)) >= 0) {
                result.append('\'');
            }
        }
        return result.toString();
    }
}
