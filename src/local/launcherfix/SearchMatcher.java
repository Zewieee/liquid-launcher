package local.launcherfix;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Normalize once per app, and once per query; filtering does no package or image work. */
public final class SearchMatcher {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private SearchMatcher() {}

    public static String normalize(String value) {
        if (value == null) return "";
        String text = Normalizer.normalize(value, Normalizer.Form.NFD).toLowerCase(Locale.ROOT);
        return SPACE.matcher(MARKS.matcher(text).replaceAll("").replace('\u0111', 'd')).replaceAll(" ").trim();
    }

    public static String[] terms(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty()) return new String[0];
        return normalizedQuery.split(" ");
    }

    public static boolean matchesTerms(String normalizedName, String[] queryTerms) {
        if (queryTerms == null || queryTerms.length == 0) return true;
        if (normalizedName == null) return false;
        for (String word : queryTerms) {
            if (!word.isEmpty() && !normalizedName.contains(word)) return false;
        }
        return true;
    }

    public static boolean matches(String normalizedName, String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty()) return true;
        if (normalizedName == null) return false;
        return matchesTerms(normalizedName, terms(normalizedQuery));
    }
}
